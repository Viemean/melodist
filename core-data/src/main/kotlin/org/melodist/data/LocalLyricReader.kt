package org.melodist.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.api.AudioMetadataParser
import org.melodist.api.WebDavService
import org.melodist.model.Song
import java.io.File
import java.io.FileInputStream
import java.nio.charset.Charset

/**
 * 本地音频外挂同名 `.lrc` 与内嵌歌词读取器。
 */
internal object LocalLyricReader {
    private const val TAG = "LocalLyricReader"
    private const val MAX_HEADER_READ_BYTES = 512 * 1024L

    suspend fun readLyrics(song: Song): String? =
        withContext(Dispatchers.IO) {
            val filePath = song.localFilePath ?: return@withContext null
            val audioFile = File(filePath)
            if (!audioFile.exists()) return@withContext null

            val lrcFile = File(audioFile.parentFile, "${audioFile.nameWithoutExtension}.lrc")
            if (lrcFile.exists() && lrcFile.isFile) {
                try {
                    return@withContext lrcFile.readText(Charsets.UTF_8)
                } catch (_: Exception) {
                    try {
                        return@withContext lrcFile.readText(Charset.forName("GBK"))
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed to read lrc file: ${lrcFile.name}", e)
                    }
                }
            }

            try {
                if (audioFile.length() > 64) {
                    val readLen = audioFile.length().coerceAtMost(MAX_HEADER_READ_BYTES).toInt()
                    val headerBytes = ByteArray(readLen)
                    FileInputStream(audioFile).use { fis ->
                        var totalRead = 0
                        while (totalRead < readLen) {
                            val r = fis.read(headerBytes, totalRead, readLen - totalRead)
                            if (r <= 0) break
                            totalRead += r
                        }
                    }
                    val parsed = AudioMetadataParser.parse(headerBytes)
                    val lyrics = parsed.lyrics ?: WebDavService.extractEmbeddedLyricsFromBytes(headerBytes)
                    if (!lyrics.isNullOrBlank()) {
                        return@withContext lyrics
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to extract embedded lyrics: ${audioFile.name}", e)
            }

            null
        }
}
