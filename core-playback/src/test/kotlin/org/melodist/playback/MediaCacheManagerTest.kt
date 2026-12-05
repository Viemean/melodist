package org.melodist.playback

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class MediaCacheManagerTest {
    @Test
    fun `formatBytes formats various byte sizes correctly`() {
        assertEquals("0 B", MediaCacheManager.formatBytes(0L))
        assertEquals("0 B", MediaCacheManager.formatBytes(-100L))
        assertEquals("512 B", MediaCacheManager.formatBytes(512L))
        assertEquals("1 KB", MediaCacheManager.formatBytes(1024L))
        assertEquals("1.5 MB", MediaCacheManager.formatBytes((1.5 * 1024 * 1024).toLong()))
        assertEquals("256 MB", MediaCacheManager.formatBytes(256L * 1024L * 1024L))
        assertEquals("1 GB", MediaCacheManager.formatBytes(1024L * 1024L * 1024L))
        assertEquals("2 GB", MediaCacheManager.formatBytes(2048L * 1024L * 1024L))
    }

    @Test
    fun `calculateAdaptiveCacheQuotaBytes clamps to safe boundaries`(
        @TempDir tempDir: File,
    ) {
        val calculated = MediaCacheManager.calculateAdaptiveCacheQuotaBytes(tempDir)
        // 验证计算结果在安全边界内：介于 128MB 与 2GB 之间
        assertTrue(calculated >= MediaCacheManager.MIN_PROTECT_QUOTA_BYTES)
        assertTrue(calculated <= MediaCacheManager.DEFAULT_MAX_QUOTA_BYTES)
    }

    @Test
    fun `calculateAdaptiveCacheQuotaBytes clamps with custom profile quota overrides`(
        @TempDir tempDir: File,
    ) {
        val customQuota = 500L * 1024 * 1024
        val calculated = MediaCacheManager.calculateAdaptiveCacheQuotaBytes(tempDir, maxLimit = customQuota)
        assertTrue(calculated <= customQuota)

        // 验证传入更严格的配额上限时有效截断
        val tinyQuota = 10L * 1024 * 1024
        val capped = MediaCacheManager.calculateAdaptiveCacheQuotaBytes(tempDir, maxLimit = tinyQuota)
        assertEquals(tinyQuota, capped)
    }

    @Test
    fun `cache eviction routines handle uninitialized state safely`() {
        MediaCacheManager.evictIncompleteCacheAsync("non_existent_mid")
        MediaCacheManager.evictIncompleteCacheAsync("non_existent_mid", org.melodist.model.AudioQualityTier.SQ)
        MediaCacheManager.pruneLowerTierCacheAsync("non_existent_mid", org.melodist.model.AudioQualityTier.SQ)
        assertEquals(0L, MediaCacheManager.getCacheSizeBytes())
        assertEquals(0, MediaCacheManager.getCachedKeyCount())
    }

    @Test
    fun `calculateAdaptiveCacheQuotaBytes gracefully handles nonexistent path`() {
        val nonExistent = File("/path/to/nonexistent/directory/test")
        val fallback = MediaCacheManager.calculateAdaptiveCacheQuotaBytes(nonExistent)
        assertEquals(MediaCacheManager.MIN_PROTECT_QUOTA_BYTES, fallback)
    }

    @Test
    fun `smart admission rules distinguish favorite vs ordinary songs`() {
        val songMid = "test_song_mid_001"
        MediaCacheManager.onNewSongStarted()

        // 初始状态：0次有效播放
        assertFalse(MediaCacheManager.shouldCacheSong(songMid, isFavorite = false))
        assertFalse(MediaCacheManager.shouldCacheSong(songMid, isFavorite = true))

        // 模拟播放未满 80% (例如 10s / 200s = 5%)
        MediaCacheManager.recordPlayProgress(songMid, positionMs = 10_000L, durationMs = 200_000L)
        assertEquals(0, MediaCacheManager.getPlayCount(songMid))

        // 模拟播放达到 85% (170s / 200s = 85%) -> 计为第 1 次有效播放
        MediaCacheManager.recordPlayProgress(songMid, positionMs = 170_000L, durationMs = 200_000L)
        assertEquals(1, MediaCacheManager.getPlayCount(songMid))

        // 同一次会话中重复触发不重复加计数
        MediaCacheManager.recordPlayProgress(songMid, positionMs = 180_000L, durationMs = 200_000L)
        assertEquals(1, MediaCacheManager.getPlayCount(songMid))

        // 达到 1 次：收藏曲目准入成功，普通曲目仍不准入
        assertTrue(MediaCacheManager.shouldCacheSong(songMid, isFavorite = true))
        assertFalse(MediaCacheManager.shouldCacheSong(songMid, isFavorite = false))

        // 开启新一轮播放会话，并再次播完 80%
        MediaCacheManager.onNewSongStarted()
        MediaCacheManager.recordPlayProgress(songMid, positionMs = 165_000L, durationMs = 200_000L)
        assertEquals(2, MediaCacheManager.getPlayCount(songMid))

        // 达到 2 次：普通曲目也准入成功
        assertTrue(MediaCacheManager.shouldCacheSong(songMid, isFavorite = true))
        assertTrue(MediaCacheManager.shouldCacheSong(songMid, isFavorite = false))
    }

    @Test
    fun `playback profile calculates trial thresholds and adheres to quotas`() {
        // TV 试探期：min(15s, 20%)
        val tv = PlaybackProfile.TV
        assertEquals(2L * 1024 * 1024 * 1024, tv.maxCacheQuotaBytes)
        assertFalse(tv.allowMasterDiskCache)
        // 歌曲 200s: 200 * 20% = 40s > 15s -> 15s
        assertEquals(15_000L, tv.getTrialThresholdMs(200_000L))
        // 歌曲 50s: 50 * 20% = 10s < 15s -> 10s
        assertEquals(10_000L, tv.getTrialThresholdMs(50_000L))

        // Mobile 试探期：min(10s, 15%)
        val mobile = PlaybackProfile.Mobile
        assertEquals(6L * 1024 * 1024 * 1024, mobile.maxCacheQuotaBytes)
        assertTrue(mobile.allowMasterDiskCache)
        // 歌曲 200s: 200 * 15% = 30s > 10s -> 10s
        assertEquals(10_000L, mobile.getTrialThresholdMs(200_000L))
        // 歌曲 50s: 50 * 15% = 7.5s < 10s -> 7500ms
        assertEquals(7_500L, mobile.getTrialThresholdMs(50_000L))
    }

    @Test
    fun `getCacheKey generates normalized format`() {
        assertEquals("melodist_001_HQ", MediaCacheManager.getCacheKey("001", org.melodist.model.AudioQualityTier.HQ))
        assertEquals("melodist_001_HiRes", MediaCacheManager.getCacheKey("001", org.melodist.model.AudioQualityTier.HiRes))
        assertEquals("melodist_001", MediaCacheManager.getCacheKey("001", null))
    }

    @Test
    fun `master tier is strictly stream-only when allowMasterDiskCache is false`() {
        val songMid = "test_master_song"
        MediaCacheManager.onNewSongStarted()
        MediaCacheManager.recordPlayProgress(songMid, positionMs = 180_000L, durationMs = 200_000L)
        MediaCacheManager.onNewSongStarted()
        MediaCacheManager.recordPlayProgress(songMid, positionMs = 180_000L, durationMs = 200_000L)
        assertEquals(2, MediaCacheManager.getPlayCount(songMid))

        MediaCacheManager.currentProfile = PlaybackProfile.TV
        assertFalse(MediaCacheManager.shouldCacheSong(songMid, isFavorite = true, tier = org.melodist.model.AudioQualityTier.Master))
        // 非 Master 音质在 TV 端准入成功
        assertTrue(MediaCacheManager.shouldCacheSong(songMid, isFavorite = true, tier = org.melodist.model.AudioQualityTier.HiRes))

        MediaCacheManager.currentProfile = PlaybackProfile.Mobile
        assertTrue(MediaCacheManager.shouldCacheSong(songMid, isFavorite = true, tier = org.melodist.model.AudioQualityTier.Master))
    }

    @Test
    fun `stereo rank ordering follows physical audio quality hierarchy`() {
        val stdRank =
            org.melodist.model.AudioQualityTier
                .getStereoRank(org.melodist.model.AudioQualityTier.Standard)
        val hqRank =
            org.melodist.model.AudioQualityTier
                .getStereoRank(org.melodist.model.AudioQualityTier.HQ)
        val sqRank =
            org.melodist.model.AudioQualityTier
                .getStereoRank(org.melodist.model.AudioQualityTier.SQ)
        val hiResRank =
            org.melodist.model.AudioQualityTier
                .getStereoRank(org.melodist.model.AudioQualityTier.HiRes)
        val masterRank =
            org.melodist.model.AudioQualityTier
                .getStereoRank(org.melodist.model.AudioQualityTier.Master)
        val atmosRank =
            org.melodist.model.AudioQualityTier
                .getStereoRank(org.melodist.model.AudioQualityTier.Atmos)

        assertTrue(stdRank in 1..<hqRank)
        assertTrue(hqRank < sqRank)
        assertTrue(sqRank < hiResRank)
        assertTrue(hiResRank < masterRank)
        assertEquals(0, atmosRank) // 非立体声轨道不参与立体声收敛
    }

    @Test
    fun `uninitialized cache manager returns safe defaults`() {
        assertEquals(0L, MediaCacheManager.getCacheSizeBytes())
        assertEquals(0, MediaCacheManager.getCachedKeyCount())
        assertFalse(MediaCacheManager.isKeyCached("test_key"))
        assertFalse(MediaCacheManager.isKeyFullyCached("test_key"))
        assertFalse(MediaCacheManager.isSongTierCached("test_mid", org.melodist.model.AudioQualityTier.SQ))
        assertFalse(MediaCacheManager.isSongTierFullyCached("test_mid", org.melodist.model.AudioQualityTier.SQ))
        assertFalse(MediaCacheManager.isTierFullyCached("test_mid", org.melodist.model.AudioQualityTier.SQ))
        assertFalse(MediaCacheManager.isUriCached("https://example.com/audio.flac"))
    }

    @Test
    fun `detectAudioExtension identifies flac magic bytes`(
        @TempDir tempDir: File,
    ) {
        val file =
            File(tempDir, "sample.flac").apply {
                writeBytes(byteArrayOf(0x66, 0x4C, 0x61, 0x43) + ByteArray(32))
            }
        assertEquals("flac", MediaCacheManager.detectAudioExtension(file))
    }

    @Test
    fun `detectAudioExtension identifies mp3 with id3 tag`(
        @TempDir tempDir: File,
    ) {
        val file =
            File(tempDir, "sample.mp3").apply {
                writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00) + ByteArray(32))
            }
        assertEquals("mp3", MediaCacheManager.detectAudioExtension(file))
    }

    @Test
    fun `detectAudioExtension identifies mp3 raw frame sync`(
        @TempDir tempDir: File,
    ) {
        val file =
            File(tempDir, "sample_raw.mp3").apply {
                writeBytes(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64.toByte()) + ByteArray(32))
            }
        assertEquals("mp3", MediaCacheManager.detectAudioExtension(file))
    }

    @Test
    fun `detectAudioExtension identifies m4a container`(
        @TempDir tempDir: File,
    ) {
        val file =
            File(tempDir, "sample.m4a").apply {
                writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x20, 0x66, 0x74, 0x79, 0x70) + ByteArray(32))
            }
        assertEquals("m4a", MediaCacheManager.detectAudioExtension(file))
    }

    @Test
    fun `detectAudioExtension identifies wav riff container`(
        @TempDir tempDir: File,
    ) {
        val file =
            File(tempDir, "sample.wav").apply {
                writeBytes(byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x41, 0x56, 0x45) + ByteArray(32))
            }
        assertEquals("wav", MediaCacheManager.detectAudioExtension(file))
    }

    @Test
    fun `detectAudioExtension identifies ogg container`(
        @TempDir tempDir: File,
    ) {
        val file =
            File(tempDir, "sample.ogg").apply {
                writeBytes(byteArrayOf(0x4F, 0x67, 0x67, 0x53) + ByteArray(32))
            }
        assertEquals("ogg", MediaCacheManager.detectAudioExtension(file))
    }

    @Test
    fun `detectAudioExtension rejects invalid or truncated headers`(
        @TempDir tempDir: File,
    ) {
        val htmlFile =
            File(tempDir, "error.html").apply {
                writeText("<html><body>404 Not Found</body></html>")
            }
        assertEquals(null, MediaCacheManager.detectAudioExtension(htmlFile))

        val shortFile =
            File(tempDir, "short.bin").apply {
                writeBytes(byteArrayOf(0x01, 0x02))
            }
        assertEquals(null, MediaCacheManager.detectAudioExtension(shortFile))
    }

    @Test
    fun `exportCompleteCachedSong returns null when uninitialized or key missing`(
        @TempDir tempDir: File,
    ) {
        val result =
            MediaCacheManager.exportCompleteCachedSong(
                songMid = "non_existent_mid",
                tier = org.melodist.model.AudioQualityTier.SQ,
                targetDir = tempDir,
                baseName = "test_song",
            )
        assertEquals(null, result)
    }

    @Test
    fun `isKeyFullyCached returns false for blank key or uninitialized cache`() {
        assertFalse(MediaCacheManager.isKeyFullyCached(null))
        assertFalse(MediaCacheManager.isKeyFullyCached(""))
        assertFalse(MediaCacheManager.isKeyFullyCached("non_existent_key"))
    }

    @Test
    fun `clearAllCache resets cached song tiers`() =
        runBlocking {
            MediaCacheManager.recordCachedSongTier("test_song_001", org.melodist.model.AudioQualityTier.SQ)
            assertEquals(org.melodist.model.AudioQualityTier.SQ, MediaCacheManager.getCachedSongTier("test_song_001"))

            MediaCacheManager.clearAllCache()

            assertEquals(null, MediaCacheManager.getCachedSongTier("test_song_001"))
        }
}
