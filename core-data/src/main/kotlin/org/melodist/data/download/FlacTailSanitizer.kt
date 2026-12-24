package org.melodist.data.download

import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/**
 * FLAC 文件尾部坏帧与非法填充字节无损净化工具。
 */
object FlacTailSanitizer {
    private const val TAG = "FlacTailSanitizer"
    private const val MAX_SCAN_TAIL_BYTES = 65536
    private const val MAX_TRAILING_GARBAGE_BYTES = 4096
    private const val MIN_FLAC_FILE_SIZE = 42L
    private const val STREAMINFO_BLOCK_LENGTH = 34
    private const val MAX_HEADER_BYTES = 16

    private val CRC8_TABLE =
        IntArray(256) { i ->
            var crc = i
            repeat(8) {
                crc =
                    if ((crc and 0x80) != 0) {
                        ((crc shl 1) xor 0x07) and 0xFF
                    } else {
                        (crc shl 1) and 0xFF
                    }
            }
            crc
        }

    private val CRC16_TABLE =
        IntArray(256) { i ->
            var crc = i shl 8
            repeat(8) {
                crc =
                    if ((crc and 0x8000) != 0) {
                        ((crc shl 1) xor 0x8005) and 0xFFFF
                    } else {
                        (crc shl 1) and 0xFFFF
                    }
            }
            crc
        }

    private data class StreamInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val audioStartOffset: Long,
    )

    private val FIXED_SAMPLE_RATES =
        intArrayOf(
            0,
            88200,
            176400,
            192000,
            8000,
            16000,
            22050,
            24000,
            32000,
            44100,
            48000,
            96000,
        )

    /**
     * 校验并净化 FLAC 文件尾部多余的失步字节。
     *
     * @param file 待净化的音频文件
     * @return 若发生有效截断修复返回 true；若文件本来合规或不符合处理条件返回 false
     */
    fun sanitize(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        val fileLength = file.length()
        if (fileLength < MIN_FLAC_FILE_SIZE) return false

        try {
            RandomAccessFile(file, "rw").use { raf ->
                val streamInfo = parseStreamInfo(raf, fileLength) ?: return false
                if (fileLength <= streamInfo.audioStartOffset + 6L) return false

                // 读取音频区尾部最多 64KB 缓冲区
                val audioBytes = fileLength - streamInfo.audioStartOffset
                val tailSize = minOf(MAX_SCAN_TAIL_BYTES.toLong(), audioBytes).toInt()
                val tailOffset = fileLength - tailSize
                raf.seek(tailOffset)
                val buffer = ByteArray(tailSize)
                raf.readFully(buffer)

                // 从后向前寻找最后一个通过严格 FLAC 帧头校验（含 STREAMINFO 匹配与 CRC-8）的帧
                var lastValidHeaderIdx = -1
                var lastHeaderLen = -1
                for (i in tailSize - 6 downTo 0) {
                    val headerLen = validateFrameHeader(buffer, i, tailSize, streamInfo)
                    if (headerLen > 0) {
                        lastValidHeaderIdx = i
                        lastHeaderLen = headerLen
                        break
                    }
                }

                if (lastValidHeaderIdx < 0) {
                    return false
                }

                val maxFrameBytes = tailSize - lastValidHeaderIdx
                if (maxFrameBytes < lastHeaderLen + 2) {
                    return false
                }

                // 若最后一帧从帧头到文件末尾恰好通过 CRC-16，则文件本身合法无需处理
                val endOffsetCrc = computeCrc16(buffer, lastValidHeaderIdx, maxFrameBytes - 2)
                val eofStoredCrc =
                    ((buffer[tailSize - 2].toInt() and 0xFF) shl 8) or
                        (buffer[tailSize - 1].toInt() and 0xFF)
                if (endOffsetCrc == eofStoredCrc) {
                    return false
                }

                // 从严格合法的帧头向后计算增量 CRC-16，寻找合法帧尾
                var runningCrc = 0
                for (offset in 0 until lastHeaderLen) {
                    val byteVal = buffer[lastValidHeaderIdx + offset].toInt() and 0xFF
                    runningCrc = ((runningCrc shl 8) and 0xFFFF) xor CRC16_TABLE[(runningCrc ushr 8) xor byteVal]
                }

                var validFrameLength = -1
                var trailingMatchCount = 0
                for (offset in lastHeaderLen until maxFrameBytes - 2) {
                    val byteVal = buffer[lastValidHeaderIdx + offset].toInt() and 0xFF
                    runningCrc = ((runningCrc shl 8) and 0xFFFF) xor CRC16_TABLE[(runningCrc ushr 8) xor byteVal]

                    val nextByte0 = buffer[lastValidHeaderIdx + offset + 1].toInt() and 0xFF
                    val nextByte1 = buffer[lastValidHeaderIdx + offset + 2].toInt() and 0xFF
                    val storedCrc = (nextByte0 shl 8) or nextByte1

                    if (runningCrc == storedCrc) {
                        val candidateLen = offset + 3
                        val candidateExtra = maxFrameBytes - candidateLen
                        if (candidateExtra in 1..MAX_TRAILING_GARBAGE_BYTES) {
                            validFrameLength = candidateLen
                            trailingMatchCount++
                        }
                    }
                }

                // 仅在尾部安全窗口内命中唯一合法 CRC-16 时才截断，避免随机 16-bit 碰撞破坏截断帧
                if (validFrameLength <= 0 || trailingMatchCount != 1) {
                    return false
                }

                val expectedEndOffset = tailOffset + lastValidHeaderIdx + validFrameLength
                val extraBytes = fileLength - expectedEndOffset

                if (extraBytes in 1..MAX_TRAILING_GARBAGE_BYTES) {
                    Log.i(TAG, "Truncating $extraBytes trailing corrupted bytes from ${file.name}")
                    raf.setLength(expectedEndOffset)
                    return true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to sanitize FLAC tail for ${file.name}", e)
        }

        return false
    }

    private fun parseStreamInfo(
        raf: RandomAccessFile,
        fileLength: Long,
    ): StreamInfo? {
        raf.seek(0L)
        val magic = ByteArray(4)
        if (raf.read(magic) != 4 || String(magic, Charsets.US_ASCII) != "fLaC") {
            return null
        }

        var offset = 4L
        var sampleRate = 0
        var channels = 0
        var bitsPerSample = 0
        var foundStreamInfo = false
        val header = ByteArray(4)

        while (offset + 4L <= fileLength) {
            raf.seek(offset)
            if (raf.read(header) != 4) return null
            val isLast = (header[0].toInt() and 0x80) != 0
            val blockType = header[0].toInt() and 0x7F
            val blockLength =
                ((header[1].toInt() and 0xFF) shl 16) or
                    ((header[2].toInt() and 0xFF) shl 8) or
                    (header[3].toInt() and 0xFF)
            offset += 4L
            if (offset + blockLength > fileLength) return null

            if (blockType == 0) {
                if (blockLength < STREAMINFO_BLOCK_LENGTH) return null
                val info = ByteArray(STREAMINFO_BLOCK_LENGTH)
                raf.readFully(info)
                // STREAMINFO bytes 10..13 encode 20-bit sample rate, 3-bit (channels-1), 5-bit (bps-1)
                sampleRate =
                    ((info[10].toInt() and 0xFF) shl 12) or
                    ((info[11].toInt() and 0xFF) shl 4) or
                    ((info[12].toInt() and 0xF0) ushr 4)
                channels = ((info[12].toInt() and 0x0E) ushr 1) + 1
                bitsPerSample = (((info[12].toInt() and 0x01) shl 4) or ((info[13].toInt() and 0xF0) ushr 4)) + 1
                if (sampleRate <= 0 || channels !in 1..8 || bitsPerSample !in 4..32) {
                    return null
                }
                foundStreamInfo = true
            }

            offset += blockLength
            if (isLast) {
                return if (foundStreamInfo) {
                    StreamInfo(
                        sampleRate = sampleRate,
                        channels = channels,
                        bitsPerSample = bitsPerSample,
                        audioStartOffset = offset,
                    )
                } else {
                    null
                }
            }
        }
        return null
    }

    /**
     * 按 RFC 9639 校验 FLAC 帧头（同步码、保留位、与 STREAMINFO 一致的参数、UTF-8 编码序号及 CRC-8）。
     *
     * @return 校验通过时返回帧头总字节数（含 CRC-8），否则返回 -1
     */
    private fun validateFrameHeader(
        buffer: ByteArray,
        start: Int,
        limit: Int,
        streamInfo: StreamInfo,
    ): Int {
        if (start + 6 > limit) return -1
        val b0 = buffer[start].toInt() and 0xFF
        val b1 = buffer[start + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xFE) != 0xF8) return -1

        val isVariableBlockSize = (b1 and 0x01) != 0
        val b2 = buffer[start + 2].toInt() and 0xFF
        val b3 = buffer[start + 3].toInt() and 0xFF

        val blockSizeCode = (b2 ushr 4) and 0x0F
        val sampleRateCode = b2 and 0x0F
        if (blockSizeCode == 0 || sampleRateCode == 0x0F) return -1

        // b3 bit 0 is reserved and must be 0
        if ((b3 and 0x01) != 0) return -1

        val channelAssignment = (b3 ushr 4) and 0x0F
        val channelsValid =
            when (channelAssignment) {
                in 0..7 -> channelAssignment + 1 == streamInfo.channels
                in 8..10 -> streamInfo.channels == 2
                else -> false
            }
        if (!channelsValid) return -1

        val sampleSizeCode = (b3 ushr 1) and 0x07
        val expectedBps =
            when (sampleSizeCode) {
                0 -> streamInfo.bitsPerSample
                1 -> 8
                2 -> 12
                4 -> 16
                5 -> 20
                6 -> 24
                else -> return -1
            }
        if (expectedBps != streamInfo.bitsPerSample) return -1

        if (sampleRateCode in 1..11 && FIXED_SAMPLE_RATES[sampleRateCode] != streamInfo.sampleRate) {
            return -1
        }

        val codedLen = validateUtf8CodedNumber(buffer, start + 4, limit, maxBytes = if (isVariableBlockSize) 7 else 6)
        if (codedLen <= 0) return -1

        var pos = start + 4 + codedLen
        when (blockSizeCode) {
            6 -> pos += 1
            7 -> pos += 2
        }

        when (sampleRateCode) {
            12 -> {
                if (pos >= limit) return -1
                val rateKhz = buffer[pos].toInt() and 0xFF
                if (rateKhz * 1000 != streamInfo.sampleRate) return -1
                pos += 1
            }

            13 -> {
                if (pos + 1 >= limit) return -1
                val rateHz = ((buffer[pos].toInt() and 0xFF) shl 8) or (buffer[pos + 1].toInt() and 0xFF)
                if (rateHz != streamInfo.sampleRate) return -1
                pos += 2
            }

            14 -> {
                if (pos + 1 >= limit) return -1
                val rateTensHz = ((buffer[pos].toInt() and 0xFF) shl 8) or (buffer[pos + 1].toInt() and 0xFF)
                if (rateTensHz * 10 != streamInfo.sampleRate) return -1
                pos += 2
            }
        }

        val headerLenWithoutCrc = pos - start
        val totalHeaderLen = headerLenWithoutCrc + 1
        if (totalHeaderLen > MAX_HEADER_BYTES || start + totalHeaderLen > limit) return -1

        val actualCrc8 = buffer[pos].toInt() and 0xFF
        val expectedCrc8 = computeCrc8(buffer, start, headerLenWithoutCrc)
        return if (actualCrc8 == expectedCrc8) totalHeaderLen else -1
    }

    private fun validateUtf8CodedNumber(
        buffer: ByteArray,
        offset: Int,
        limit: Int,
        maxBytes: Int,
    ): Int {
        if (offset >= limit) return -1
        val first = buffer[offset].toInt() and 0xFF
        val length =
            when {
                (first and 0x80) == 0 -> 1
                (first and 0xE0) == 0xC0 -> 2
                (first and 0xF0) == 0xE0 -> 3
                (first and 0xF8) == 0xF0 -> 4
                (first and 0xFC) == 0xF8 -> 5
                (first and 0xFE) == 0xFC -> 6
                first == 0xFE -> 7
                else -> return -1
            }
        if (length > maxBytes || offset + length > limit) return -1
        for (i in 1 until length) {
            if (((buffer[offset + i].toInt() and 0xFF) and 0xC0) != 0x80) {
                return -1
            }
        }
        return length
    }

    private fun computeCrc8(
        data: ByteArray,
        start: Int,
        length: Int,
    ): Int {
        var crc = 0
        for (i in start until start + length) {
            crc = CRC8_TABLE[crc xor (data[i].toInt() and 0xFF)]
        }
        return crc
    }

    private fun computeCrc16(
        data: ByteArray,
        start: Int,
        length: Int,
    ): Int {
        var crc = 0
        for (i in start until start + length) {
            val byteVal = data[i].toInt() and 0xFF
            crc = ((crc shl 8) and 0xFFFF) xor CRC16_TABLE[(crc ushr 8) xor byteVal]
        }
        return crc
    }
}
