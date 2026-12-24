package org.melodist.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AudioMetadataParserTest {
    @Test
    fun `test parse empty and small bytes`() {
        val result = AudioMetadataParser.parse(ByteArray(10))
        assertNull(result.title)
        assertNull(result.lyrics)
    }

    @Test
    fun `test parse id3v2 without lyrics does not recurse or crash`() {
        // Minimal valid ID3v2.3 header (10 bytes: 'ID3', ver 3, rev 0, flags 0, size 100) + 100 bytes of zeros
        val bytes = ByteArray(110)
        bytes[0] = 'I'.code.toByte()
        bytes[1] = 'D'.code.toByte()
        bytes[2] = '3'.code.toByte()
        bytes[3] = 3
        bytes[4] = 0
        bytes[5] = 0
        bytes[6] = 0
        bytes[7] = 0
        bytes[8] = 0
        bytes[9] = 100

        val metadata = AudioMetadataParser.parse(bytes)
        assertNull(metadata.lyrics)

        val webdavLyrics = WebDavService.extractEmbeddedLyricsFromBytes(bytes)
        assertNull(webdavLyrics)
    }

    @Test
    fun `test fallback lyrics extraction with vorbis comment`() {
        val sampleLyric = "[00:01.00]Hello world\n[00:05.00]Line 2"
        val payload = "SomePrefix LYRICS=$sampleLyric\u0000SomeSuffix".toByteArray(Charsets.UTF_8)
        val metadata = AudioMetadataParser.parse(payload)
        assertEquals(sampleLyric, metadata.lyrics)

        val webdavLyrics = WebDavService.extractEmbeddedLyricsFromBytes(payload)
        assertEquals(sampleLyric, webdavLyrics)
    }

    @Test
    fun `test parse mp4 stsd reads sample entry at standard +12 offset`() {
        // Minimal ISOBMFF buffer: size(4) + "stsd"(4) + version/flags(4) + entry_count(4) + AudioSampleEntry(36)
        val bytes = ByteArray(4 + 4 + 4 + 4 + 36)
        // "stsd" at index 4
        bytes[4] = 's'.code.toByte()
        bytes[5] = 't'.code.toByte()
        bytes[6] = 's'.code.toByte()
        bytes[7] = 'd'.code.toByte()
        // entry_count = 1 at stsdIdx + 8 = 12
        bytes[15] = 1
        // SampleEntry starts at stsdIdx + 12 = 16; FourCC "mp4a" at entryStart + 4 = 20
        bytes[20] = 'm'.code.toByte()
        bytes[21] = 'p'.code.toByte()
        bytes[22] = '4'.code.toByte()
        bytes[23] = 'a'.code.toByte()
        // channels = 2 at entryStart + 24 = 40
        bytes[41] = 2
        // bitDepth = 16 at entryStart + 26 = 42
        bytes[43] = 16
        // sampleRate = 48000 (0xBB80) at entryStart + 32 = 48
        bytes[48] = 0xBB.toByte()
        bytes[49] = 0x80.toByte()

        val parsed = AudioMetadataParser.parse(bytes)
        assertEquals(48000, parsed.sampleRate)
        assertEquals(16, parsed.bitsPerSample)
        assertEquals(2, parsed.channels)
    }

    @Test
    fun `test malformed flac and id3v2 signed lengths do not throw`() {
        // FLAC with negative vendorLen (0xFFFFFFFF LE) in VORBIS_COMMENT
        val flac = ByteArray(24)
        flac[0] = 'f'.code.toByte()
        flac[1] = 'L'.code.toByte()
        flac[2] = 'a'.code.toByte()
        flac[3] = 'C'.code.toByte()
        flac[4] = (0x80 or 4).toByte()
        flac[7] = 16
        flac[8] = 0xFF.toByte()
        flac[9] = 0xFF.toByte()
        flac[10] = 0xFF.toByte()
        flac[11] = 0xFF.toByte()
        assertNull(AudioMetadataParser.parse(flac).title)

        // ID3v2.3 with Int.MAX_VALUE frameSize
        val id3 = ByteArray(32)
        id3[0] = 'I'.code.toByte()
        id3[1] = 'D'.code.toByte()
        id3[2] = '3'.code.toByte()
        id3[3] = 3
        id3[9] = 22
        id3[10] = 'T'.code.toByte()
        id3[11] = 'I'.code.toByte()
        id3[12] = 'T'.code.toByte()
        id3[13] = '2'.code.toByte()
        id3[14] = 0x7F
        id3[15] = 0xFF.toByte()
        id3[16] = 0xFF.toByte()
        id3[17] = 0xFF.toByte()
        assertNull(AudioMetadataParser.parse(id3).title)
    }
}
