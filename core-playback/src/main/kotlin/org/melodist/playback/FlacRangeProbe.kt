package org.melodist.playback

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import kotlin.math.abs
import kotlin.math.min

/**
 * 基于 FLAC SEEKTABLE 的多点并发 HTTP Range 探测与迷你 FLAC 切片拼接工具。
 */
internal object FlacRangeProbe {
    private const val TAG = "FlacRangeProbe"
    private const val FLAC_HEADER_PROBE_BYTES = 16384L
    private const val MAX_FLAC_METADATA_HOPS = 16
    private const val MIN_SLICE_BYTES = 160L * 1024L
    private const val MAX_SLICE_BYTES = 512L * 1024L
    private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

    data class SeekPoint(
        val sampleNumber: Long,
        val streamOffset: Long,
        val frameSamples: Int,
    )

    data class HeaderInfo(
        val streamInfoPayload: ByteArray,
        val totalSamples: Long,
        val sampleRateHz: Int,
        val bitsPerSample: Int,
        val channels: Int,
        val audioStartOffset: Long,
        val seekPoints: List<SeekPoint>,
    )

    fun parseContentRangeTotal(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        return CONTENT_RANGE_TOTAL_REGEX
            .find(header)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull() ?: -1L
    }

    fun parseFlacHeaderAndSeekTable(
        headerBytes: ByteArray,
        resolvedAudioStartOffset: Long = -1L,
    ): HeaderInfo? {
        if (headerBytes.size < 42) return null
        if (headerBytes[0] != 'f'.code.toByte() ||
            headerBytes[1] != 'L'.code.toByte() ||
            headerBytes[2] != 'a'.code.toByte() ||
            headerBytes[3] != 'C'.code.toByte()
        ) {
            return null
        }

        var pos = 4
        var streamInfo: ByteArray? = null
        val seekPoints = mutableListOf<SeekPoint>()
        var audioStart = resolvedAudioStartOffset

        while (pos + 4 <= headerBytes.size) {
            val isLast = (headerBytes[pos].toInt() and 0x80) != 0
            val blockType = headerBytes[pos].toInt() and 0x7F
            val blockLength =
                ((headerBytes[pos + 1].toInt() and 0xFF) shl 16) or
                    ((headerBytes[pos + 2].toInt() and 0xFF) shl 8) or
                    (headerBytes[pos + 3].toInt() and 0xFF)
            val payloadStart = pos + 4
            val payloadEnd = payloadStart + blockLength
            if (payloadEnd > headerBytes.size) break

            when (blockType) {
                0 -> {
                    if (blockLength == 34) {
                        streamInfo = headerBytes.copyOfRange(payloadStart, payloadEnd)
                    }
                }

                3 -> {
                    var offset = payloadStart
                    while (offset + 18 <= payloadEnd) {
                        var sampleNum = 0L
                        var streamOff = 0L
                        for (i in 0 until 8) {
                            sampleNum = (sampleNum shl 8) or (headerBytes[offset + i].toLong() and 0xFFL)
                            streamOff = (streamOff shl 8) or (headerBytes[offset + 8 + i].toLong() and 0xFFL)
                        }
                        val frameSamples =
                            ((headerBytes[offset + 16].toInt() and 0xFF) shl 8) or
                                (headerBytes[offset + 17].toInt() and 0xFF)
                        if (sampleNum != -1L && frameSamples > 0) {
                            seekPoints.add(SeekPoint(sampleNum, streamOff, frameSamples))
                        }
                        offset += 18
                    }
                }
            }

            pos = payloadEnd
            if (isLast) {
                audioStart = pos.toLong()
                break
            }
        }

        val si = streamInfo ?: return null
        if (audioStart <= 0L) return null

        val sampleRate =
            ((si[10].toInt() and 0xFF) shl 12) or
                ((si[11].toInt() and 0xFF) shl 4) or
                ((si[12].toInt() and 0xF0) ushr 4)
        val channels = ((si[12].toInt() and 0x0E) ushr 1) + 1
        val bitsPerSample = (((si[12].toInt() and 0x01) shl 4) or ((si[13].toInt() and 0xF0) ushr 4)) + 1
        var totalSamples = si[13].toLong() and 0x0FL
        for (i in 14..17) {
            totalSamples = (totalSamples shl 8) or (si[i].toLong() and 0xFFL)
        }
        if (sampleRate <= 0 || channels <= 0) return null

        return HeaderInfo(
            streamInfoPayload = si,
            totalSamples = totalSamples,
            sampleRateHz = sampleRate,
            bitsPerSample = bitsPerSample,
            channels = channels,
            audioStartOffset = audioStart,
            seekPoints = seekPoints,
        )
    }

    fun buildMiniFlacBytes(
        streamInfoPayload: ByteArray,
        frameSlice: ByteArray,
    ): ByteArray {
        val header = ByteArray(42)
        header[0] = 'f'.code.toByte()
        header[1] = 'L'.code.toByte()
        header[2] = 'a'.code.toByte()
        header[3] = 'C'.code.toByte()
        header[4] = 0x80.toByte() // isLast=1, type=STREAMINFO(0)
        header[7] = 0x22 // length = 34
        System.arraycopy(streamInfoPayload, 0, header, 8, 34)
        // 清空 total_samples 与 MD5，避免解码器按全曲长度或哈希校验切片
        header[8 + 13] = (header[8 + 13].toInt() and 0xF0).toByte()
        for (i in 14..33) {
            header[8 + i] = 0
        }
        return header + frameSlice
    }

    fun selectFlacProbeRanges(
        info: HeaderInfo,
        contentLength: Long,
        targetSliceSeconds: Double = 1.5,
    ): List<LongRange> {
        if (info.seekPoints.isEmpty() || info.totalSamples <= 0L || contentLength <= info.audioStartOffset) {
            return emptyList()
        }
        val durationSec = info.totalSamples.toDouble() / info.sampleRateHz.toDouble()
        if (durationSec <= 6.0) return emptyList()
        val bytesPerSec = (contentLength - info.audioStartOffset).toDouble() / durationSec
        val sliceBytes = (bytesPerSec * targetSliceSeconds).toLong().coerceIn(MIN_SLICE_BYTES, MAX_SLICE_BYTES)

        val fractions = if (durationSec > 30.0) listOf(0.30, 0.50, 0.70) else listOf(0.35, 0.70)
        val usedOffsets = mutableSetOf<Long>()
        val ranges = mutableListOf<LongRange>()
        for (frac in fractions) {
            val targetSample = (info.totalSamples * frac).toLong()
            val nearest = info.seekPoints.minByOrNull { abs(it.sampleNumber - targetSample) } ?: continue
            val start = info.audioStartOffset + nearest.streamOffset
            if (start >= contentLength - 16384L || !usedOffsets.add(start)) continue
            val end = min(contentLength - 1L, start + sliceBytes - 1L)
            if (end > start + 8192L) {
                ranges.add(start..end)
            }
        }
        return ranges
    }

    /**
     * 并发拉取多点 FLAC 切片并写入临时迷你 FLAC 文件；调用方负责删除返回的文件。
     */
    suspend fun probeFlacSlices(
        context: Context,
        url: String,
        authHeader: String?,
        client: OkHttpClient,
    ): List<File> =
        try {
            val (headerBytes, contentLength) =
                fetchByteRange(client, url, 0L, FLAC_HEADER_PROBE_BYTES - 1L, authHeader) ?: return emptyList()
            if (contentLength <= FLAC_HEADER_PROBE_BYTES) return emptyList()

            val headerInfo =
                parseFlacHeaderAndSeekTable(headerBytes) ?: run {
                    val audioStart = resolveFlacAudioStartOffset(client, url, headerBytes, contentLength, authHeader)
                    if (audioStart <= 0L) return emptyList()
                    parseFlacHeaderAndSeekTable(headerBytes, resolvedAudioStartOffset = audioStart) ?: return emptyList()
                }

            val ranges = selectFlacProbeRanges(headerInfo, contentLength)
            if (ranges.size < 2) return emptyList()

            val sliceFiles =
                coroutineScope {
                    ranges
                        .mapIndexed { idx, range ->
                            async(Dispatchers.IO) {
                                val (bytes, _) = fetchByteRange(client, url, range.first, range.last, authHeader) ?: return@async null
                                if (bytes.size < 16384) return@async null
                                val miniFlac = buildMiniFlacBytes(headerInfo.streamInfoPayload, bytes)
                                val file = File(context.cacheDir, "audit_probe_${System.currentTimeMillis()}_${idx}_${(1000..9999).random()}.flac")
                                file.writeBytes(miniFlac)
                                file
                            }
                        }.awaitAll()
                        .filterNotNull()
                }

            if (sliceFiles.size < 2) {
                sliceFiles.forEach { it.delete() }
                emptyList()
            } else {
                sliceFiles
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Multi-point FLAC range probe failed, falling back: ${e.message}")
            emptyList()
        }

    private fun fetchByteRange(
        client: OkHttpClient,
        url: String,
        start: Long,
        endInclusive: Long,
        authHeader: String?,
    ): Pair<ByteArray, Long>? {
        val requestBuilder =
            Request
                .Builder()
                .url(url)
                .header("Range", "bytes=$start-$endInclusive")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) MelodistMobile/1.0")
        if (!authHeader.isNullOrBlank()) {
            requestBuilder.header("Authorization", authHeader)
        }
        return client.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) return@use null
            val bytes = response.body.bytes()
            val total =
                parseContentRangeTotal(response.header("Content-Range")).takeIf { it > 0L }
                    ?: if (response.code == 200) bytes.size.toLong() else -1L
            bytes to total
        }
    }

    private fun resolveFlacAudioStartOffset(
        client: OkHttpClient,
        url: String,
        initialHeaderBytes: ByteArray,
        contentLength: Long,
        authHeader: String?,
    ): Long {
        var pos = 4L
        var hops = 0
        while (hops < MAX_FLAC_METADATA_HOPS && pos + 4 <= contentLength) {
            val blockHdr =
                if (pos + 4 <= initialHeaderBytes.size) {
                    initialHeaderBytes.copyOfRange(pos.toInt(), pos.toInt() + 4)
                } else {
                    fetchByteRange(client, url, pos, pos + 3, authHeader)?.first?.takeIf { it.size == 4 } ?: return -1L
                }
            val isLast = (blockHdr[0].toInt() and 0x80) != 0
            val blockLength =
                ((blockHdr[1].toInt() and 0xFF) shl 16) or
                    ((blockHdr[2].toInt() and 0xFF) shl 8) or
                    (blockHdr[3].toInt() and 0xFF)
            pos += 4L + blockLength.toLong()
            if (isLast) return pos
            hops++
        }
        return -1L
    }
}
