package org.melodist.data.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState

    data class Downloading(
        val progress: Float,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : UpdateDownloadState

    data class Completed(
        val apkFile: File,
    ) : UpdateDownloadState

    data class Error(
        val message: String,
    ) : UpdateDownloadState
}

object AppUpdateDownloader {
    private const val TAG = "AppUpdateDownloader"
    private const val MIN_VALID_APK_BYTES = 1024 * 1024L
    private const val INSTALL_RECEIVER_TIMEOUT_MS = 5 * 60 * 1000L

    private val installScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient by lazy {
        OkHttpClient
            .Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun getUpdatesDir(context: Context): File {
        val dir = File(context.cacheDir, "updates")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getCandidateDownloadUrls(rawUrl: String): List<String> {
        if (!rawUrl.contains("github.com")) return listOf(rawUrl)
        return listOf(
            "https://gh-proxy.com/$rawUrl",
            "https://ghproxy.net/$rawUrl",
            rawUrl,
        )
    }

    /**
     * 清理历史残余 APK 及临时文件，保留当前目标文件。
     */
    fun clearOldApks(
        context: Context,
        excludeFile: File? = null,
        excludeFiles: Set<File> = emptySet(),
    ) {
        val excludedPaths =
            buildSet {
                excludeFile?.let { add(it.absolutePath) }
                excludeFiles.forEach { add(it.absolutePath) }
            }
        val dir = getUpdatesDir(context)
        dir.listFiles()?.forEach { file ->
            if (file.absolutePath !in excludedPaths) {
                file.delete()
            }
        }
    }

    /**
     * 流式下载 APK 文件。
     */
    fun downloadApk(
        context: Context,
        downloadUrl: String,
        tagName: String,
    ): Flow<UpdateDownloadState> =
        flow {
            emit(UpdateDownloadState.Idle)
            val dir = getUpdatesDir(context)
            val cleanTag = tagName.removePrefix("v").replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val finalApk = File(dir, "melodist_$cleanTag.apk")
            val tmpApk = File(dir, "melodist_$cleanTag.apk.tmp")

            if (finalApk.exists() && finalApk.length() > MIN_VALID_APK_BYTES) {
                emit(UpdateDownloadState.Completed(finalApk))
                return@flow
            }

            clearOldApks(context, excludeFiles = setOf(finalApk, tmpApk))

            val candidateUrls = getCandidateDownloadUrls(downloadUrl)
            var lastErrorMessage: String? = null
            var downloadSuccess = false
            var maxProgressEmitted = 0f
            var maxBytesEmitted = if (tmpApk.exists()) tmpApk.length() else 0L

            for (url in candidateUrls) {
                var attempt = 0
                while (attempt < 2 && !downloadSuccess) {
                    attempt++
                    val existingBytes = if (tmpApk.exists()) tmpApk.length() else 0L
                    val requestBuilder =
                        Request
                            .Builder()
                            .url(url)
                            .header("User-Agent", "Melodist-UpdateDownloader")
                    if (existingBytes > 0L) {
                        requestBuilder.header("Range", "bytes=$existingBytes-")
                    }

                    val call = httpClient.newCall(requestBuilder.build())
                    val cancelHandle =
                        currentCoroutineContext().job.invokeOnCompletion { cause ->
                            if (cause is CancellationException) {
                                call.cancel()
                            }
                        }
                    try {
                        currentCoroutineContext().ensureActive()
                        call.execute().use { response ->
                            if (response.code == 416) {
                                // 分片范围无效，清理残余文件后从头重下
                                tmpApk.delete()
                                maxBytesEmitted = 0L
                                maxProgressEmitted = 0f
                                lastErrorMessage = "HTTP 416"
                                return@use
                            }
                            if (!response.isSuccessful) {
                                lastErrorMessage = "HTTP ${response.code}"
                                attempt = 2
                                return@use
                            }

                            val isPartialResponse = response.code == 206 && existingBytes > 0L
                            val rangeInfo =
                                if (isPartialResponse) {
                                    org.melodist.data.download.DownloadManager
                                        .parseContentRange(response.header("Content-Range"))
                                } else {
                                    null
                                }
                            if (isPartialResponse && (rangeInfo == null || rangeInfo.start != existingBytes)) {
                                tmpApk.delete()
                                maxBytesEmitted = 0L
                                maxProgressEmitted = 0f
                                lastErrorMessage = "HTTP 206 Content-Range 起始偏移不匹配"
                                return@use
                            }
                            val isPartial = isPartialResponse && rangeInfo != null && rangeInfo.start == existingBytes
                            val body = response.body
                            val bodyLen = body.contentLength()
                            val contentRangeTotal = rangeInfo?.total ?: -1L
                            val totalBytes =
                                when {
                                    contentRangeTotal > 0L -> contentRangeTotal
                                    isPartial && bodyLen > 0L -> existingBytes + bodyLen
                                    else -> bodyLen
                                }
                            var bytesDownloaded = if (isPartial) existingBytes else 0L
                            if (totalBytes > 0L && bytesDownloaded > 0L) {
                                val resumedProgress = (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                                if (resumedProgress > maxProgressEmitted) {
                                    maxProgressEmitted = resumedProgress
                                }
                            }

                            body.byteStream().use { input ->
                                FileOutputStream(tmpApk, isPartial).use { output ->
                                    val buffer = ByteArray(32 * 1024)
                                    var read: Int
                                    var lastEmitTime = 0L
                                    while (input.read(buffer).also { read = it } != -1) {
                                        currentCoroutineContext().ensureActive()
                                        output.write(buffer, 0, read)
                                        bytesDownloaded += read
                                        if (bytesDownloaded > maxBytesEmitted) {
                                            maxBytesEmitted = bytesDownloaded
                                        }
                                        val now = System.currentTimeMillis()
                                        if (now - lastEmitTime >= 100L || (totalBytes > 0L && bytesDownloaded >= totalBytes)) {
                                            lastEmitTime = now
                                            val rawProgress =
                                                if (totalBytes > 0L) {
                                                    (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                                                } else {
                                                    0f
                                                }
                                            if (rawProgress > maxProgressEmitted) {
                                                maxProgressEmitted = rawProgress
                                            }
                                            emit(
                                                UpdateDownloadState.Downloading(
                                                    progress = maxProgressEmitted,
                                                    bytesDownloaded = maxBytesEmitted,
                                                    totalBytes = totalBytes,
                                                ),
                                            )
                                        }
                                    }
                                    output.flush()
                                }
                            }

                            val sizeOk = totalBytes <= 0L || bytesDownloaded == totalBytes
                            if (!sizeOk || !isValidZipHeader(tmpApk)) {
                                tmpApk.delete()
                                maxBytesEmitted = 0L
                                maxProgressEmitted = 0f
                                lastErrorMessage = "安装包校验失败 (非有效 APK 或内容损坏)"
                                attempt = 2
                                return@use
                            }

                            if (finalApk.exists()) {
                                finalApk.delete()
                            }
                            if (tmpApk.renameTo(finalApk)) {
                                emit(UpdateDownloadState.Completed(finalApk))
                                downloadSuccess = true
                            } else {
                                lastErrorMessage = "重命名安装包文件失败"
                                attempt = 2
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastErrorMessage = e.message ?: "下载过程中发生异常"
                        if (tmpApk.exists() && tmpApk.length() == existingBytes) {
                            // 本次未推进任何字节，直接切换下一镜像节点
                            attempt = 2
                        }
                    } finally {
                        cancelHandle.dispose()
                    }
                }
                if (downloadSuccess) break
            }

            if (!downloadSuccess) {
                emit(UpdateDownloadState.Error(lastErrorMessage ?: "所有镜像节点下载均失败"))
            }
        }.flowOn(Dispatchers.IO)

    private fun isValidZipHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return try {
            file.inputStream().use { s ->
                val m = ByteArray(4)
                s.read(m) == 4 &&
                    m[0] == 0x50.toByte() &&
                    m[1] == 0x4B.toByte() &&
                    m[2] == 0x03.toByte() &&
                    m[3] == 0x04.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 优先使用 PackageInstaller 会话安装 APK，失败时自动回退系统安装器
     */
    fun installApk(
        context: Context,
        apkFile: File,
    ): Boolean {
        if (!apkFile.exists() || apkFile.length() <= 0) return false
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!appContext.packageManager.canRequestPackageInstalls()) {
                return try {
                    val manageIntent =
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                            data = Uri.parse("package:${appContext.packageName}")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    context.startActivity(manageIntent)
                    false
                } catch (_: Exception) {
                    false
                }
            }
        }

        val isMainThread =
            try {
                Looper.getMainLooper()?.thread === Thread.currentThread()
            } catch (_: Exception) {
                false
            }
        if (isMainThread) {
            installScope.launch {
                if (!installWithPackageInstaller(appContext, apkFile)) {
                    installWithActionView(appContext, apkFile)
                }
            }
            return true
        }

        if (installWithPackageInstaller(appContext, apkFile)) {
            return true
        }
        return installWithActionView(appContext, apkFile)
    }

    private fun installWithPackageInstaller(
        appContext: Context,
        apkFile: File,
    ): Boolean {
        val packageInstaller = appContext.packageManager.packageInstaller
        var session: PackageInstaller.Session? = null
        var receiver: BroadcastReceiver? = null
        val receiverUnregistered = AtomicBoolean(false)
        return try {
            val params =
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(appContext.packageName)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    }
                }
            val sessionId = packageInstaller.createSession(params)
            session = packageInstaller.openSession(sessionId)

            apkFile.inputStream().use { input ->
                session.openWrite("base.apk", 0, apkFile.length()).use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                    session.fsync(output)
                }
            }

            val action = "${appContext.packageName}.ACTION_UPDATE_INSTALL_$sessionId"
            receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(
                        ctx: Context?,
                        intent: Intent?,
                    ) {
                        if (intent == null) return
                        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                        when (status) {
                            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                                val confirmIntent =
                                    IntentCompat.getParcelableExtra(
                                        intent,
                                        Intent.EXTRA_INTENT,
                                        Intent::class.java,
                                    )
                                if (confirmIntent != null) {
                                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    try {
                                        appContext.startActivity(confirmIntent)
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Failed to launch PackageInstaller confirmation, falling back", e)
                                        safeUnregisterReceiver(appContext, this, receiverUnregistered)
                                        installWithActionView(appContext, apkFile)
                                    }
                                } else {
                                    safeUnregisterReceiver(appContext, this, receiverUnregistered)
                                    installWithActionView(appContext, apkFile)
                                }
                            }

                            PackageInstaller.STATUS_SUCCESS -> {
                                safeUnregisterReceiver(appContext, this, receiverUnregistered)
                            }

                            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                                safeUnregisterReceiver(appContext, this, receiverUnregistered)
                            }

                            else -> {
                                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                                Log.w(TAG, "PackageInstaller failed ($status: $msg), falling back to ACTION_VIEW")
                                safeUnregisterReceiver(appContext, this, receiverUnregistered)
                                installWithActionView(appContext, apkFile)
                            }
                        }
                    }
                }
            val registeredReceiver = receiver
            ContextCompat.registerReceiver(
                appContext,
                registeredReceiver,
                IntentFilter(action),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            installScope.launch {
                delay(INSTALL_RECEIVER_TIMEOUT_MS)
                safeUnregisterReceiver(appContext, registeredReceiver, receiverUnregistered)
            }

            val callbackIntent =
                Intent(action).apply {
                    setPackage(appContext.packageName)
                }
            val piFlags =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
            val pendingIntent = PendingIntent.getBroadcast(appContext, sessionId, callbackIntent, piFlags)
            session.commit(pendingIntent.intentSender)
            session.close()
            true
        } catch (e: Exception) {
            Log.w(TAG, "PackageInstaller session failed, falling back to ACTION_VIEW", e)
            try {
                session?.abandon()
            } catch (abandonError: Exception) {
                Log.w(TAG, "Failed to abandon PackageInstaller session", abandonError)
            }
            receiver?.let { safeUnregisterReceiver(appContext, it, receiverUnregistered) }
            false
        }
    }

    private fun safeUnregisterReceiver(
        context: Context,
        receiver: BroadcastReceiver,
        unregistered: AtomicBoolean,
    ) {
        if (!unregistered.compareAndSet(false, true)) return
        try {
            context.unregisterReceiver(receiver)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister install receiver", e)
        }
    }

    private fun installWithActionView(
        appContext: Context,
        apkFile: File,
    ): Boolean =
        try {
            val authority = "${appContext.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(appContext, authority, apkFile)
            val installIntent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            appContext.startActivity(installIntent)
            true
        } catch (_: Exception) {
            false
        }
}
