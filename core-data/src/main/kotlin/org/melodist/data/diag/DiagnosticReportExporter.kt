package org.melodist.data.diag

import android.content.ContentValues
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Display
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断日志导出结果。
 */
sealed interface DiagnosticExportResult {
    data class SavedToDownloads(
        val fileName: String,
        val displayPath: String,
        val byteCount: Int,
    ) : DiagnosticExportResult

    data class RequiresDocumentPicker(
        val suggestedFileName: String,
    ) : DiagnosticExportResult

    data class Failure(
        val message: String,
    ) : DiagnosticExportResult
}

/**
 * 将内存诊断事件、主线程卡顿堆栈与环境快照格式化并脱敏导出。
 */
object DiagnosticReportExporter {
    private const val MIME_PLAIN_TEXT = "text/plain"
    private const val FILE_TIMESTAMP_PATTERN = "yyyyMMdd-HHmmss"
    private const val LOG_TIMESTAMP_PATTERN = "yyyy-MM-dd HH:mm:ss.SSS"

    /**
     * 生成包含应用名、版本号与当前时间的诊断日志文件名。
     */
    fun buildFileName(
        appName: String,
        versionName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val safeName =
            appName
                .trim()
                .replace(Regex("[^A-Za-z0-9._-]+"), "-")
                .trim('-')
                .ifBlank { "Melodist" }
        val safeVersion =
            versionName
                .trim()
                .removePrefix("v")
                .replace(Regex("[^A-Za-z0-9._-]+"), "-")
                .trim('-')
                .ifBlank { "unknown" }
        val timestamp = SimpleDateFormat(FILE_TIMESTAMP_PATTERN, Locale.US).format(Date(nowMs))
        return "$safeName-v$safeVersion-$timestamp.txt"
    }

    /**
     * 格式化完整的脱敏诊断日志文本。
     */
    fun formatReport(
        context: Context?,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val timeFormat = SimpleDateFormat(LOG_TIMESTAMP_PATTERN, Locale.US)
        val sb = StringBuilder(16 * 1024)

        sb.appendLine("=== Melodist Diagnostic Report ===")
        sb.appendLine("exportedAt=${timeFormat.format(Date(nowMs))}")
        sb.appendLine()

        sb.appendLine("[Environment]")
        for ((k, v) in DiagnosticLogHub.getAppMetadata()) {
            sb.appendLine("$k=${DiagnosticSanitizer.sanitize(v)}")
        }
        for ((k, v) in collectDeviceEnvironment(context)) {
            sb.appendLine("$k=${DiagnosticSanitizer.sanitize(v)}")
        }
        sb.appendLine()

        for ((section, entries) in DiagnosticLogHub.collectSnapshots()) {
            sb.appendLine("[$section]")
            for ((k, v) in entries) {
                sb.appendLine("$k=${DiagnosticSanitizer.sanitize(v)}")
            }
            sb.appendLine()
        }

        val stalls = DiagnosticLogHub.snapshotStalls()
        sb.appendLine("[MainThreadStalls] count=${stalls.size}")
        if (stalls.isEmpty()) {
            sb.appendLine("(none)")
        } else {
            for ((index, stall) in stalls.withIndex()) {
                sb.appendLine(
                    "#${index + 1} at=${timeFormat.format(Date(stall.timestampMs))} stallMs=${stall.stallDurationMs}",
                )
                for (frame in stall.stackFrames) {
                    sb.appendLine("  at ${DiagnosticSanitizer.sanitize(frame)}")
                }
            }
        }
        sb.appendLine()

        val events = DiagnosticLogHub.snapshotEvents()
        sb.appendLine("[RecentEvents] count=${events.size}")
        if (events.isEmpty()) {
            sb.appendLine("(none)")
        } else {
            for (event in events) {
                val ts = timeFormat.format(Date(event.timestampMs))
                val detail = DiagnosticSanitizer.sanitize(event.detail)
                if (detail.isNotEmpty()) {
                    sb.appendLine("$ts [${event.category}] ${event.event} | $detail")
                } else {
                    sb.appendLine("$ts [${event.category}] ${event.event}")
                }
            }
        }

        return sb.toString()
    }

    /**
     * 将诊断报告写入指定输出流，返回写入字节数。
     */
    suspend fun exportToOutputStream(
        context: Context?,
        outputStream: OutputStream,
    ): Int =
        withContext(Dispatchers.IO) {
            val bytes = formatReport(context).toByteArray(StandardCharsets.UTF_8)
            outputStream.write(bytes)
            outputStream.flush()
            bytes.size
        }

    /**
     * 默认导出到系统下载目录；Android 10+ 直接通过 MediaStore 写入，旧版本返回 SAF 文件选择器回退。
     */
    suspend fun exportToDownloads(
        context: Context,
        appName: String,
        versionName: String,
    ): DiagnosticExportResult =
        withContext(Dispatchers.IO) {
            val fileName = buildFileName(appName, versionName)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                return@withContext DiagnosticExportResult.RequiresDocumentPicker(fileName)
            }
            val resolver = context.contentResolver
            val values =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, MIME_PLAIN_TEXT)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            val uri =
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext DiagnosticExportResult.Failure("无法在下载目录创建文件")
            try {
                val bytes = formatReport(context).toByteArray(StandardCharsets.UTF_8)
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: throw IllegalStateException("无法打开输出流")

                val doneValues =
                    ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                resolver.update(uri, doneValues, null, null)
                DiagnosticExportResult.SavedToDownloads(
                    fileName = fileName,
                    displayPath = "${Environment.DIRECTORY_DOWNLOADS}/$fileName",
                    byteCount = bytes.size,
                )
            } catch (e: Exception) {
                val _ = runCatching { resolver.delete(uri, null, null) }
                if (e is kotlinx.coroutines.CancellationException) throw e
                DiagnosticExportResult.Failure(e.message ?: e.javaClass.simpleName)
            }
        }

    private fun collectDeviceEnvironment(context: Context?): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["manufacturer"] = Build.MANUFACTURER.orEmpty()
        map["brand"] = Build.BRAND.orEmpty()
        map["model"] = Build.MODEL.orEmpty()
        map["androidRelease"] = Build.VERSION.RELEASE.orEmpty()
        map["sdkInt"] = Build.VERSION.SDK_INT.toString()
        map["display"] = Build.DISPLAY.orEmpty()
        map["abis"] = Build.SUPPORTED_ABIS?.joinToString(",").orEmpty()
        if (context != null) {
            map["refreshRateHz"] = resolveRefreshRate(context)
            map["audioOutputs"] = resolveAudioOutputs(context)
        }
        return map
    }

    private fun resolveRefreshRate(context: Context): String =
        runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val hz = display?.refreshRate ?: 0f
            if (hz > 0f) String.format(Locale.US, "%.1f", hz) else "unknown"
        }.getOrDefault("unknown")

    private fun resolveAudioOutputs(context: Context): String =
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val devices = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
            devices
                .map { audioDeviceTypeLabel(it.type) }
                .distinct()
                .joinToString(",")
                .ifBlank { "unknown" }
        }.getOrDefault("unknown")

    private fun audioDeviceTypeLabel(type: Int): String =
        when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bt_a2dp"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bt_sco"
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "ble_audio"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb"
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> "hdmi"
            else -> "type_$type"
        }
}
