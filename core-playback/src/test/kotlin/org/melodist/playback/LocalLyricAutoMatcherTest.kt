package org.melodist.playback

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.data.AppSettingsManager
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.model.WordSpan

class LocalLyricAutoMatcherTest {
    @Test
    fun testNeedsMatchingAlwaysPrefersWordSyncedLyricsAndChecksMetadata() {
        val completeSong =
            Song(
                songMid = "local_123",
                name = "晴天",
                singer = "周杰伦",
                album = "叶惠美",
                coverUrl = "file:///cache/cover.jpg",
                localFilePath = "/storage/emulated/0/Music/晴天.flac",
            )

        val lineOnlyLyrics =
            listOf(
                LyricLine(timestampMs = 1000, text = "故事的小黄花"),
                LyricLine(timestampMs = 5000, text = "从出生那年就飘着"),
            )
        val wordSyncedLyrics =
            listOf(
                LyricLine(
                    timestampMs = 1000,
                    text = "故事的小黄花",
                    words = listOf(WordSpan("故事的小黄花", 0L, 1200L)),
                ),
            )

        AppSettingsManager.setEnableAutoMatchLyrics(true)
        // 普通内嵌歌词：始终尝试匹配在线逐字歌词
        assertTrue(LocalLyricAutoMatcher.needsMatching(completeSong, lineOnlyLyrics))
        // 已有逐字歌词且词图信息完整：无需再次匹配
        assertFalse(LocalLyricAutoMatcher.needsMatching(completeSong, wordSyncedLyrics))

        // 已有逐字歌词但缺少封面或元数据未知：仍触发匹配补全
        val missingCoverSong = completeSong.copy(coverUrl = "", rawCoverUrl = "")
        assertTrue(LocalLyricAutoMatcher.needsMatching(missingCoverSong, wordSyncedLyrics))
        val unknownAlbumSong = completeSong.copy(album = "未知专辑")
        assertTrue(LocalLyricAutoMatcher.needsMatching(unknownAlbumSong, wordSyncedLyrics))

        // 全局关闭自动匹配词图：一律返回 false
        AppSettingsManager.setEnableAutoMatchLyrics(false)
        assertFalse(LocalLyricAutoMatcher.needsMatching(missingCoverSong, lineOnlyLyrics))

        AppSettingsManager.setEnableAutoMatchLyrics(true)
    }

    @Test
    fun testApplyMatchedMetadataRepairsUnknownAndSuspiciousFieldsOnly() {
        val brokenSong =
            Song(
                songMid = "local_456",
                name = "01 - 晴天.flac",
                singer = "未知歌手",
                album = "<unknown>",
                coverUrl = "",
                localFilePath = "/storage/emulated/0/Music/01 - 晴天.flac",
            )

        val repaired =
            LocalLyricAutoMatcher.applyMatchedMetadata(
                song = brokenSong,
                matchedTitle = "晴天",
                matchedArtist = "周杰伦",
                matchedAlbum = "叶惠美",
                matchedAlbumMid = "000MkMni19ClKG",
                matchedCoverUrl = "https://example.com/cover.jpg",
            )
        assertNotNull(repaired)
        assertEquals("晴天", repaired?.name)
        assertEquals("周杰伦", repaired?.singer)
        assertEquals("叶惠美", repaired?.album)
        assertEquals("000MkMni19ClKG", repaired?.albumMid)
        assertEquals("https://example.com/cover.jpg", repaired?.coverUrl)

        // 已有合法封面与准确标签的歌曲，不应被覆盖
        val healthySong =
            Song(
                songMid = "local_789",
                name = "晴天 (Live)",
                singer = "周杰伦",
                album = "叶惠美",
                albumMid = "existing_mid",
                coverUrl = "file:///local/custom_cover.jpg",
                rawCoverUrl = "file:///local/custom_cover.jpg",
            )
        val unchanged =
            LocalLyricAutoMatcher.applyMatchedMetadata(
                song = healthySong,
                matchedTitle = "晴天",
                matchedArtist = "周杰伦",
                matchedAlbum = "叶惠美",
                matchedAlbumMid = "000MkMni19ClKG",
                matchedCoverUrl = "https://example.com/cover.jpg",
            )
        assertNull(unchanged)
    }
}
