package org.melodist.data.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class FlacTailSanitizerTest {
    private fun computeFlacCrc8(
        data: ByteArray,
        start: Int,
        len: Int,
    ): Int {
        var crc = 0
        for (i in start until start + len) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc =
                    if ((crc and 0x80) != 0) {
                        ((crc shl 1) xor 0x07) and 0xFF
                    } else {
                        (crc shl 1) and 0xFF
                    }
            }
        }
        return crc
    }

    private fun computeFlacCrc16(
        data: ByteArray,
        start: Int,
        len: Int,
    ): Int {
        var crc = 0
        for (i in start until start + len) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc =
                    if ((crc and 0x8000) != 0) {
                        ((crc shl 1) xor 0x8005) and 0xFFFF
                    } else {
                        (crc shl 1) and 0xFFFF
                    }
            }
        }
        return crc
    }

    private fun buildStreamInfoHeader(
        sampleRate: Int = 44100,
        channels: Int = 2,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val header = ByteArray(4 + 4 + 34)
        header[0] = 'f'.code.toByte()
        header[1] = 'L'.code.toByte()
        header[2] = 'a'.code.toByte()
        header[3] = 'C'.code.toByte()
        // Last metadata block flag (0x80) | STREAMINFO type (0)
        header[4] = 0x80.toByte()
        header[5] = 0
        header[6] = 0
        header[7] = 34
        val infoStart = 8
        // min/max block size = 4096
        header[infoStart] = 0x10
        header[infoStart + 1] = 0x00
        header[infoStart + 2] = 0x10
        header[infoStart + 3] = 0x00
        // sampleRate (20 bits), channels-1 (3 bits), bps-1 (5 bits)
        header[infoStart + 10] = ((sampleRate ushr 12) and 0xFF).toByte()
        header[infoStart + 11] = ((sampleRate ushr 4) and 0xFF).toByte()
        header[infoStart + 12] = (((sampleRate and 0x0F) shl 4) or (((channels - 1) and 0x07) shl 1) or (((bitsPerSample - 1) ushr 4) and 0x01)).toByte()
        header[infoStart + 13] = (((bitsPerSample - 1) and 0x0F) shl 4).toByte()
        return header
    }

    private fun buildValidFrame(
        frameNumber: Int = 1,
        payloadLen: Int = 192,
    ): ByteArray {
        val headerWithoutCrc =
            byteArrayOf(
                0xFF.toByte(),
                0xF8.toByte(), // fixed block size
                0xC9.toByte(), // blockSizeCode=12 (4096), sampleRateCode=9 (44100 Hz)
                0x18.toByte(), // stereo (2ch), 16-bit (code=4), reserved=0
                (frameNumber and 0x7F).toByte(), // 1-byte UTF-8 coded frame number
            )
        val crc8 = computeFlacCrc8(headerWithoutCrc, 0, headerWithoutCrc.size).toByte()
        val payload = ByteArray(payloadLen) { ((it + frameNumber) and 0x7F).toByte() }
        val withoutCrc16 = headerWithoutCrc + byteArrayOf(crc8) + payload
        val crc16 = computeFlacCrc16(withoutCrc16, 0, withoutCrc16.size)
        return withoutCrc16 + byteArrayOf(((crc16 ushr 8) and 0xFF).toByte(), (crc16 and 0xFF).toByte())
    }

    @Test
    fun `truncates trailing garbage bytes after valid frame crc`() {
        val tempFile = File.createTempFile("test_flac_tail", ".flac")
        tempFile.deleteOnExit()

        val validFlac = buildStreamInfoHeader() + buildValidFrame(frameNumber = 0, payloadLen = 256) + buildValidFrame(frameNumber = 1, payloadLen = 192)
        val trailingGarbage =
            byteArrayOf(
                0xF0.toByte(),
                0x00,
                0xFF.toByte(),
                0xF8.toByte(), // fake sync bytes inside trailing garbage must not break detection
                0x44,
                0x44,
                0x40,
                0x48,
                0x46,
                0x3C,
                0x36,
                0x0E,
                0x55,
                0xFF.toByte(),
                0xF0.toByte(),
            )
        tempFile.writeBytes(validFlac + trailingGarbage)

        assertEquals(validFlac.size + trailingGarbage.size, tempFile.length().toInt())

        val sanitized = FlacTailSanitizer.sanitize(tempFile)
        assertTrue(sanitized)
        assertEquals(validFlac.size.toLong(), tempFile.length())
    }

    @Test
    fun `leaves already valid flac untouched`() {
        val tempFile = File.createTempFile("test_flac_valid", ".flac")
        tempFile.deleteOnExit()

        val validFlac = buildStreamInfoHeader() + buildValidFrame(frameNumber = 0, payloadLen = 192)
        tempFile.writeBytes(validFlac)

        val sanitized = FlacTailSanitizer.sanitize(tempFile)
        assertFalse(sanitized)
        assertEquals(validFlac.size.toLong(), tempFile.length())
    }

    @Test
    fun `does not truncate on fake sync header with colliding crc16`() {
        val tempFile = File.createTempFile("test_flac_fake_sync", ".flac")
        tempFile.deleteOnExit()

        val fakeFrame = ByteArray(100) { (it and 0x7F).toByte() }
        fakeFrame[0] = 0xFF.toByte()
        fakeFrame[1] = 0xF8.toByte()
        fakeFrame[2] = 0xC9.toByte()
        fakeFrame[3] = 0x18.toByte()
        fakeFrame[4] = 0x01
        // Corrupt CRC-8 intentionally
        fakeFrame[5] = (computeFlacCrc8(fakeFrame, 0, 5) xor 0xFF).toByte()
        val crc16 = computeFlacCrc16(fakeFrame, 0, 98)
        fakeFrame[98] = ((crc16 ushr 8) and 0xFF).toByte()
        fakeFrame[99] = (crc16 and 0xFF).toByte()

        val content = buildStreamInfoHeader() + fakeFrame + byteArrayOf(1, 2, 3, 4, 5)
        tempFile.writeBytes(content)

        val sanitized = FlacTailSanitizer.sanitize(tempFile)
        assertFalse(sanitized)
        assertEquals(content.size.toLong(), tempFile.length())
    }

    @Test
    fun `does not roll back to previous frame when final valid frame is truncated`() {
        val tempFile = File.createTempFile("test_flac_truncated_last", ".flac")
        tempFile.deleteOnExit()

        val firstFrame = buildValidFrame(frameNumber = 0, payloadLen = 128)
        val truncatedLast = buildValidFrame(frameNumber = 1, payloadLen = 128).copyOf(64)
        val content = buildStreamInfoHeader() + firstFrame + truncatedLast
        tempFile.writeBytes(content)

        val sanitized = FlacTailSanitizer.sanitize(tempFile)
        assertFalse(sanitized)
        assertEquals(content.size.toLong(), tempFile.length())
    }

    @Test
    fun `does not truncate when spurious crc16 collision occurs more than 4KB before eof`() {
        val tempFile = File.createTempFile("test_flac_far_collision", ".flac")
        tempFile.deleteOnExit()

        val validFrame = buildValidFrame(frameNumber = 0, payloadLen = 256)
        val extra = ByteArray(5000) { 0x33 }
        val content = buildStreamInfoHeader() + validFrame + extra
        tempFile.writeBytes(content)

        val sanitized = FlacTailSanitizer.sanitize(tempFile)
        assertFalse(sanitized)
        assertEquals(content.size.toLong(), tempFile.length())
    }

    @Test
    fun `does not truncate when trailing window contains ambiguous multiple crc16 matches`() {
        val tempFile = File.createTempFile("test_flac_ambiguous_crc", ".flac")
        tempFile.deleteOnExit()

        val validFrame = buildValidFrame(frameNumber = 0, payloadLen = 192)
        val tailPrefix = validFrame + byteArrayOf(0x11, 0x22, 0x33)
        val secondCrc = computeFlacCrc16(tailPrefix, 0, tailPrefix.size)
        val ambiguousTail =
            tailPrefix +
                byteArrayOf(((secondCrc ushr 8) and 0xFF).toByte(), (secondCrc and 0xFF).toByte()) +
                byteArrayOf(0x55, 0x66)
        val content = buildStreamInfoHeader() + ambiguousTail
        tempFile.writeBytes(content)

        val sanitized = FlacTailSanitizer.sanitize(tempFile)
        assertFalse(sanitized)
        assertEquals(content.size.toLong(), tempFile.length())
    }

    @Test
    fun `ignores non-flac files`() {
        val tempFile = File.createTempFile("test_not_flac", ".mp3")
        tempFile.deleteOnExit()
        tempFile.writeBytes(ByteArray(5000) { 0x55 })

        val sanitized = FlacTailSanitizer.sanitize(tempFile)
        assertFalse(sanitized)
    }
}
