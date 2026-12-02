package org.melodist.mobile.widget

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.melodist.model.LyricLine

class MelodistWidgetLyricsTest {
    private val sampleLyrics =
        listOf(
            LyricLine(timestampMs = 1_000L, text = "Line 1", transText = "第一行"),
            LyricLine(timestampMs = 4_000L, text = "Line 2", transText = "第二行"),
        )

    @Test
    fun `resolveExpandedWidgetLyrics returns original and translation in bilingual mode`() {
        val result =
            resolveExpandedWidgetLyrics(
                lyrics = sampleLyrics,
                positionMs = 1_500L,
                offsetMs = 0L,
                showBilingualLyrics = true,
                translationOnly = false,
            )

        assertEquals("Line 1", result.primary)
        assertEquals("第一行", result.secondary)
    }

    @Test
    fun `resolveExpandedWidgetLyrics returns single translation line in translationOnly mode`() {
        val result =
            resolveExpandedWidgetLyrics(
                lyrics = sampleLyrics,
                positionMs = 1_500L,
                offsetMs = 0L,
                showBilingualLyrics = true,
                translationOnly = true,
            )

        assertEquals("第一行", result.primary)
        assertEquals("", result.secondary)
    }

    @Test
    fun `resolveExpandedWidgetLyrics returns single original line when bilingual is off`() {
        val result =
            resolveExpandedWidgetLyrics(
                lyrics = sampleLyrics,
                positionMs = 1_500L,
                offsetMs = 0L,
                showBilingualLyrics = false,
                translationOnly = true,
            )

        assertEquals("Line 1", result.primary)
        assertEquals("", result.secondary)
    }
}
