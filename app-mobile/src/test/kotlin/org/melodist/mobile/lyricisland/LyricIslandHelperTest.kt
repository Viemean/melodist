package org.melodist.mobile.lyricisland

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.melodist.model.LyricLine
import org.melodist.model.Song

class LyricIslandHelperTest {
    @Test
    fun `resolveActiveLyricLine picks latest line at or before effective position`() {
        val lyrics =
            listOf(
                LyricLine(timestampMs = 1_000L, text = "First"),
                LyricLine(timestampMs = 3_000L, text = "Second"),
                LyricLine(timestampMs = 6_000L, text = "Third"),
            )

        assertEquals(
            "Second",
            LyricIslandHelper.resolveActiveLyricLine(lyrics, positionMs = 3_500L, offsetMs = 0L)?.text,
        )
        assertEquals(
            "Third",
            LyricIslandHelper.resolveActiveLyricLine(lyrics, positionMs = 5_500L, offsetMs = 600L)?.text,
        )
        assertNull(LyricIslandHelper.resolveActiveLyricLine(emptyList(), positionMs = 1_000L, offsetMs = 0L))
    }

    @Test
    fun `buildSnapshot falls back to song name when lyrics are empty`() {
        val song =
            Song(
                songMid = "mid_001",
                name = "Night Glow",
                singer = "Singer A",
            )
        val snapshot =
            LyricIslandHelper.buildSnapshot(
                song = song,
                lyrics = emptyList(),
                positionMs = 30_000L,
                durationMs = 120_000L,
                offsetMs = 0L,
                isPlaying = true,
                screenInteractive = true,
            )

        assertEquals("Night Glow", snapshot.displayLyric)
        assertEquals("Night Glow - Singer A", snapshot.subtitle)
        assertEquals(25, snapshot.progressPercent)
        assertEquals(5, snapshot.progressBucket)
    }

    @Test
    fun `computeProgressBucket suppresses progress updates when screen is off`() {
        assertEquals(SCREEN_OFF_PROGRESS_BUCKET, LyricIslandHelper.computeProgressBucket(45, screenInteractive = false))
        assertEquals(9, LyricIslandHelper.computeProgressBucket(45, screenInteractive = true))
    }

    @Test
    fun `truncateCapsuleText respects display weight and appends ellipsis`() {
        val short = LyricIslandHelper.truncateCapsuleText("Hello", maxUnits = 10)
        assertEquals("Hello", short)

        val longCjk = LyricIslandHelper.truncateCapsuleText("一二三四五六七八九十十一", maxUnits = 10)
        assertEquals("一二三四五…", longCjk)
    }

    @Test
    fun `buildSnapshot respects showBilingualLyrics and translationOnly flags`() {
        val song = Song(songMid = "mid_002", name = "Track", singer = "Artist")
        val lyrics = listOf(LyricLine(timestampMs = 1_000L, text = "Original", transText = "翻译"))

        val originalOnly =
            LyricIslandHelper.buildSnapshot(
                song = song,
                lyrics = lyrics,
                positionMs = 1_500L,
                durationMs = 10_000L,
                offsetMs = 0L,
                isPlaying = true,
                screenInteractive = true,
                showBilingualLyrics = false,
                translationOnly = true,
            )
        assertEquals("Original", originalOnly.displayLyric)
        assertEquals("", originalOnly.transLyric)
        assertEquals("Original", originalOnly.fullLyric)

        val transOnly =
            LyricIslandHelper.buildSnapshot(
                song = song,
                lyrics = lyrics,
                positionMs = 1_500L,
                durationMs = 10_000L,
                offsetMs = 0L,
                isPlaying = true,
                screenInteractive = true,
                showBilingualLyrics = true,
                translationOnly = true,
            )
        assertEquals("翻译", transOnly.displayLyric)
        assertEquals("", transOnly.transLyric)
        assertEquals("翻译", transOnly.fullLyric)
    }
}
