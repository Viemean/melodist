package org.melodist.data.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import java.io.File

class DownloadManagerCacheTest {
    @Test
    fun `getCleanTierLabel formats standard tier representations without chinese prefixes`() {
        assertEquals("Master", DownloadManager.getCleanTierLabel(AudioQualityTier.Master))
        assertEquals("Hi-Res", DownloadManager.getCleanTierLabel(AudioQualityTier.HiRes))
        assertEquals("SQ", DownloadManager.getCleanTierLabel(AudioQualityTier.SQ))
        assertEquals("HQ", DownloadManager.getCleanTierLabel(AudioQualityTier.HQ))
        assertEquals("Standard", DownloadManager.getCleanTierLabel(AudioQualityTier.Standard))
        assertEquals("Atmos", DownloadManager.getCleanTierLabel(AudioQualityTier.Atmos))
        assertEquals("Dolby", DownloadManager.getCleanTierLabel(AudioQualityTier.Dolby))
        assertEquals("Premium", DownloadManager.getCleanTierLabel(AudioQualityTier.Premium))
    }

    @Test
    fun `getStandardBaseName formats sanitized singer title and tier`() {
        val song =
            Song(
                songMid = "001test",
                songId = 12345L,
                name = "晴天/晴空",
                singer = "周杰伦:Jay",
            )
        val baseName = DownloadManager.getStandardBaseName(song, AudioQualityTier.SQ)
        assertEquals("周杰伦_Jay - 晴天_晴空 - SQ", baseName)
    }

    @Test
    fun `cacheExporter interface allows injecting cache extractor`() {
        var isTierChecked = false
        var isExportCalled = false

        val mockExporter =
            object : MediaCacheExporter {
                override fun isTierFullyCached(
                    songMid: String,
                    tier: AudioQualityTier,
                ): Boolean {
                    isTierChecked = true
                    return songMid == "cached_mid" && tier == AudioQualityTier.SQ
                }

                override fun exportCompleteCache(
                    songMid: String,
                    tier: AudioQualityTier,
                    targetDir: File,
                    baseFileName: String,
                ): File? {
                    isExportCalled = true
                    return if (songMid == "cached_mid") {
                        File(targetDir, "$baseFileName.flac").apply { writeBytes(ByteArray(4096)) }
                    } else {
                        null
                    }
                }
            }

        DownloadManager.cacheExporter = mockExporter

        assertTrue(DownloadManager.cacheExporter?.isTierFullyCached("cached_mid", AudioQualityTier.SQ) == true)
        assertTrue(isTierChecked)

        assertFalse(DownloadManager.cacheExporter?.isTierFullyCached("uncached_mid", AudioQualityTier.SQ) == true)

        val targetDir = File(System.getProperty("java.io.tmpdir"), "melodist_test_${System.currentTimeMillis()}")
        targetDir.mkdirs()
        try {
            val exported = DownloadManager.cacheExporter?.exportCompleteCache("cached_mid", AudioQualityTier.SQ, targetDir, "test_base")
            assertNotNull(exported)
            assertTrue(isExportCalled)
            assertEquals("test_base.flac", exported?.name)
            assertTrue((exported?.length() ?: 0L) > 2048L)

            val unexported = DownloadManager.cacheExporter?.exportCompleteCache("other_mid", AudioQualityTier.SQ, targetDir, "other_base")
            assertNull(unexported)
        } finally {
            targetDir.deleteRecursively()
            DownloadManager.cacheExporter = null
        }
    }

    @Test
    fun `sanitizeCoverArt preserves original bytes when size is within 2_5MB threshold`() {
        val safeBytes = ByteArray(1024 * 1024) { 0x42 } // 1MB
        val result = DownloadManager.sanitizeCoverArt(safeBytes)
        assertEquals(safeBytes.size, result.size)
        assertEquals(safeBytes[0], result[0])
    }

    @Test
    fun `sanitizeCoverArt gracefully handles corrupted non-image bytes above threshold`() {
        val largeInvalidBytes = ByteArray(3 * 1024 * 1024) { 0x11 } // 3MB invalid
        val result = DownloadManager.sanitizeCoverArt(largeInvalidBytes)
        // If decoding fails, it should safely return raw bytes without throwing exception
        assertEquals(largeInvalidBytes.size, result.size)
    }

    @Test
    fun `LyricSaveMode enum has expected labels and values`() {
        assertEquals("内嵌歌词", org.melodist.data.LyricSaveMode.Embedded.label)
        assertEquals("LRC文件", org.melodist.data.LyricSaveMode.LrcFile.label)
        assertEquals("同时保存", org.melodist.data.LyricSaveMode.Both.label)
    }

    @Test
    fun `DownloadStatus has expected enum entries for pause and resume control`() {
        val statuses = DownloadStatus.entries.map { it.name }
        assertTrue(statuses.contains("Pending"))
        assertTrue(statuses.contains("Downloading"))
        assertTrue(statuses.contains("Paused"))
        assertTrue(statuses.contains("Completed"))
        assertTrue(statuses.contains("Failed"))
    }

    @Test
    fun `pauseAll transitions downloading and pending tasks to paused without throwing`() {
        DownloadManager.pauseAll()
        val active = DownloadManager.activeTasks.value
        assertTrue(active.none { it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Pending })
    }

    @Test
    fun `cancelAll clears all active tasks and leaves empty list`() {
        DownloadManager.cancelAll()
        assertTrue(DownloadManager.activeTasks.value.isEmpty())
    }

    @Test
    fun `deduplicateCompletedTasks does not delete file if duplicate task references same path`() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "melodist_dedup_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val audioFile = File(tempDir, "shared_song.flac").apply { writeBytes(ByteArray(1024)) }
            val lrcFile = File(tempDir, "shared_song.lrc").apply { writeText("[00:00.00]test") }

            val song = Song(songMid = "test_mid_shared", songId = 999L, name = "测试", singer = "歌手")
            val task1 = DownloadTask(id = "task_sq", song = song, tier = AudioQualityTier.SQ, filePath = audioFile.absolutePath)
            val task2 = DownloadTask(id = "task_hq", song = song, tier = AudioQualityTier.HQ, filePath = audioFile.absolutePath)

            val kept = DownloadStore.deduplicateCompletedTasks(listOf(task1, task2), prefs = null, context = null)
            assertEquals(1, kept.size)
            assertEquals("task_sq", kept[0].id)
            assertTrue(audioFile.exists())
            assertTrue(lrcFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `writeMetadata embeds mp4 ilst tags and shifts stco offsets for faststart layout`() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "melodist_mp4_tag_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val mp4File = File(tempDir, "test_dolby.mp4")

            fun box(
                type: String,
                payload: ByteArray,
            ): ByteArray {
                val buf =
                    java.nio.ByteBuffer
                        .allocate(8 + payload.size)
                        .order(java.nio.ByteOrder.BIG_ENDIAN)
                buf.putInt(8 + payload.size)
                buf.put(type.toByteArray(Charsets.ISO_8859_1))
                buf.put(payload)
                return buf.array()
            }

            val ftyp = box("ftyp", "mp42\u0000\u0000\u0000\u0000mp42dby1".toByteArray(Charsets.ISO_8859_1))
            val mdatPayload = ByteArray(16) { 0x5A }
            val mdat = box("mdat", mdatPayload)

            val stcoPayload =
                java.nio.ByteBuffer
                    .allocate(12)
                    .order(java.nio.ByteOrder.BIG_ENDIAN)
                    .putInt(0) // version + flags
                    .putInt(1) // entry_count
                    .putInt(0) // placeholder
                    .array()
            val stbl = box("stbl", box("stco", stcoPayload))
            val minf = box("minf", stbl)
            val mdia = box("mdia", minf)
            val trak = box("trak", mdia)
            val moovInitial = box("moov", trak)

            val originalMdatDataOffset = ftyp.size + moovInitial.size + 8
            val stcoOffsetInMoov = moovInitial.size - 4
            java.nio.ByteBuffer
                .wrap(moovInitial, stcoOffsetInMoov, 4)
                .order(java.nio.ByteOrder.BIG_ENDIAN)
                .putInt(originalMdatDataOffset)

            mp4File.writeBytes(ftyp + moovInitial + mdat)

            val payload =
                AudioMetadataWriter.MetadataPayload(
                    title = "Blinding Lights",
                    artist = "The Weeknd",
                    album = "After Hours",
                    lyrics = "[00:00.00]Test",
                    coverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()),
                    coverMime = "image/jpeg",
                )
            assertTrue(AudioMetadataWriter.writeMetadata(mp4File, payload))

            val updated = mp4File.readBytes()
            val newMoovSize =
                java.nio.ByteBuffer
                    .wrap(updated, ftyp.size + 0, 4)
                    .order(java.nio.ByteOrder.BIG_ENDIAN)
                    .int
            val delta = newMoovSize - moovInitial.size
            assertTrue(delta > 0)

            val updatedStcoVal =
                java.nio.ByteBuffer
                    .wrap(updated, ftyp.size + stcoOffsetInMoov, 4)
                    .order(java.nio.ByteOrder.BIG_ENDIAN)
                    .int
            assertEquals(originalMdatDataOffset + delta, updatedStcoVal)
            assertEquals(0x5A.toByte(), updated[updatedStcoVal])

            val updatedStr = String(updated, Charsets.ISO_8859_1)
            assertTrue(updatedStr.contains("ilst"))
            assertTrue(updatedStr.contains("Blinding Lights"))
            assertTrue(updatedStr.contains("The Weeknd"))
            assertTrue(updatedStr.contains("After Hours"))
            assertTrue(updatedStr.contains("[00:00.00]Test"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `writeMetadata rejects truncated flac without overwriting original`() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "melodist_flac_trunc_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val flacFile = File(tempDir, "truncated.flac")
            // fLaC + last STREAMINFO header claiming 34 bytes, but only 10 bytes present
            val truncatedBytes =
                byteArrayOf(
                    'f'.code.toByte(),
                    'L'.code.toByte(),
                    'a'.code.toByte(),
                    'C'.code.toByte(),
                    0x80.toByte(),
                    0x00,
                    0x00,
                    34,
                ) + ByteArray(10) { 0x01 }
            flacFile.writeBytes(truncatedBytes)

            val payload = AudioMetadataWriter.MetadataPayload(title = "T", artist = "A", album = "Al")
            assertFalse(AudioMetadataWriter.writeMetadata(flacFile, payload))
            assertEquals(truncatedBytes.size.toLong(), flacFile.length())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `parseContentRange validates range start end and total`() {
        val parsed = DownloadManager.parseContentRange("bytes 1024-4095/8192")
        assertNotNull(parsed)
        assertEquals(1024L, parsed?.start)
        assertEquals(4095L, parsed?.end)
        assertEquals(8192L, parsed?.total)

        val unknownTotal = DownloadManager.parseContentRange("bytes 0-511/*")
        assertNotNull(unknownTotal)
        assertEquals(0L, unknownTotal?.start)
        assertEquals(-1L, unknownTotal?.total)

        assertNull(DownloadManager.parseContentRange("bytes 500-100/1000"))
        assertNull(DownloadManager.parseContentRange("invalid"))
        assertNull(DownloadManager.parseContentRange(null))
        assertNull(DownloadManager.parseContentRange(""))
    }

    @Test
    fun `isValidAudioFileHeader rejects HTML error pages and accepts valid container headers`() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "melodist_header_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val htmlFile = File(tempDir, "error.flac").apply { writeText("<html><body>403 Forbidden</body></html>") }
            assertFalse(DownloadManager.isValidAudioFileHeader(htmlFile, "flac"))
            assertFalse(DownloadManager.isValidAudioFileHeader(htmlFile, "mp3"))
            assertFalse(DownloadManager.isValidAudioFileHeader(htmlFile, "mp4"))

            val flacFile = File(tempDir, "ok.flac").apply { writeBytes("fLaC0123456789".toByteArray()) }
            assertTrue(DownloadManager.isValidAudioFileHeader(flacFile, "flac"))

            val mp3File = File(tempDir, "ok.mp3").apply { writeBytes("ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000".toByteArray()) }
            assertTrue(DownloadManager.isValidAudioFileHeader(mp3File, "mp3"))

            val mp4Bytes =
                byteArrayOf(
                    0,
                    0,
                    0,
                    24,
                    'f'.code.toByte(),
                    't'.code.toByte(),
                    'y'.code.toByte(),
                    'p'.code.toByte(),
                    'M'.code.toByte(),
                    '4'.code.toByte(),
                    'A'.code.toByte(),
                    ' '.code.toByte(),
                )
            val mp4File = File(tempDir, "ok.m4a").apply { writeBytes(mp4Bytes) }
            assertTrue(DownloadManager.isValidAudioFileHeader(mp4File, "m4a"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
