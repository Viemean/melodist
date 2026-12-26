package org.melodist.data.scrobble

import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.melodist.model.MelodistJson
import org.melodist.model.ScrobbleTrackEvent
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 按年分文件的本地听歌记录存储，采用 JSONL 追加写入。
 */
internal class LocalListeningLogStore(
    private val directory: File,
    private val zoneId: ZoneId = ZoneId.of("GMT+8"),
) {
    private val lock = Any()
    private val json =
        Json(MelodistJson.default) {
            encodeDefaults = true
        }

    companion object {
        private const val TAG = "LocalListeningLogStore"
        private const val FILE_PREFIX = "listening_history_"
        private const val FILE_SUFFIX = ".jsonl"
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
    }

    fun append(event: ScrobbleTrackEvent): Boolean =
        synchronized(lock) {
            try {
                if (!directory.exists()) {
                    directory.mkdirs()
                }
                val year = Instant.ofEpochSecond(event.listenedAtEpochSec).atZone(zoneId).year
                val targetFile = File(directory, "$FILE_PREFIX$year$FILE_SUFFIX")
                val line = json.encodeToString(event) + "\n"
                FileOutputStream(targetFile, true).use { fos ->
                    fos.write(line.toByteArray(Charsets.UTF_8))
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to append listening log entry", e)
                false
            }
        }

    fun countTotalEntries(): Int =
        synchronized(lock) {
            listLogFiles().sumOf { file ->
                runCatching {
                    file.useLines(Charsets.UTF_8) { lines ->
                        lines.count { it.isNotBlank() }
                    }
                }.getOrDefault(0)
            }
        }

    /**
     * 按年份顺序流式导出全部记录到 [outputStream]，返回导出条数。
     */
    fun exportAllTo(outputStream: OutputStream): Int =
        synchronized(lock) {
            var count = 0
            val buffered = BufferedOutputStream(outputStream)
            listLogFiles().forEach { file ->
                file.useLines(Charsets.UTF_8) { lines ->
                    lines.forEach { rawLine ->
                        val line = rawLine.trim()
                        if (line.isNotEmpty()) {
                            buffered.write(line.toByteArray(Charsets.UTF_8))
                            buffered.write('\n'.code)
                            count++
                        }
                    }
                }
            }
            buffered.flush()
            count
        }

    fun getEarliestRecordDateKey(): String? =
        synchronized(lock) {
            val firstFile = listLogFiles().firstOrNull() ?: return@synchronized null
            runCatching {
                firstFile.useLines(Charsets.UTF_8) { lines ->
                    val firstLine = lines.firstOrNull { it.isNotBlank() } ?: return@useLines null
                    val event = json.decodeFromString<ScrobbleTrackEvent>(firstLine)
                    if (event.listenedAtEpochSec > 0L) {
                        Instant.ofEpochSecond(event.listenedAtEpochSec).atZone(zoneId).format(DATE_FORMATTER)
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }

    fun clearAll() {
        synchronized(lock) {
            listLogFiles().forEach { file ->
                try {
                    file.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun listLogFiles(): List<File> {
        if (!directory.exists()) return emptyList()
        return directory
            .listFiles { file ->
                file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)
            }?.sortedBy { it.name }
            ?: emptyList()
    }
}
