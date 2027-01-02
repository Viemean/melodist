package org.melodist.mobile.widget

import org.melodist.model.LyricLine
import java.util.Locale

private const val WIDGET_LYRIC_PRIMARY_BILINGUAL_SP = 17f
private const val WIDGET_LYRIC_PRIMARY_BILINGUAL_MED_SP = 14.5f
private const val WIDGET_LYRIC_PRIMARY_BILINGUAL_LONG_SP = 13f
private const val WIDGET_LYRIC_PRIMARY_SINGLE_SP = 20f
private const val WIDGET_LYRIC_PRIMARY_SINGLE_MED_SP = 17f
private const val WIDGET_LYRIC_PRIMARY_SINGLE_LONG_SP = 14.5f
private const val WIDGET_LYRIC_SECONDARY_SP = 14.5f
private const val WIDGET_LYRIC_SECONDARY_LONG_SP = 13f
private const val WIDGET_LYRIC_MEDIUM_WEIGHT = 28
private const val WIDGET_LYRIC_LONG_WEIGHT = 46
private const val WIDGET_LYRIC_SECONDARY_LONG_WEIGHT = 34
private const val WIDGET_LYRIC_ASCII_MAX = 0x7F
internal const val MILLIS_PER_SECOND = 1000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3600L

internal data class WidgetLyricDisplay(
    val primary: String,
    val secondary: String,
)

internal fun resolveExpandedWidgetLyrics(
    lyrics: List<LyricLine>,
    positionMs: Long,
    offsetMs: Long,
    showBilingualLyrics: Boolean,
    translationOnly: Boolean,
): WidgetLyricDisplay {
    val effectiveMs = (positionMs + offsetMs).coerceAtLeast(0L)
    val timedIndex =
        lyrics.indexOfLast { line ->
            line.isTimed && line.timestampMs <= effectiveMs
        }
    val activeIndex =
        if (timedIndex >= 0) timedIndex else lyrics.indexOfFirst { it.text.isNotBlank() }

    return if (activeIndex < 0) {
        WidgetLyricDisplay(primary = "", secondary = "")
    } else {
        val activeLine = lyrics[activeIndex]
        val useTransOnly = showBilingualLyrics && translationOnly

        val primary: String
        val secondary: String
        when {
            useTransOnly -> {
                primary = activeLine.transText.trim().ifBlank { activeLine.text.trim() }
                secondary = ""
            }

            showBilingualLyrics -> {
                primary = activeLine.text.trim()
                secondary = activeLine.transText.trim()
            }

            else -> {
                primary = activeLine.text.trim()
                secondary = ""
            }
        }
        WidgetLyricDisplay(primary = primary, secondary = secondary)
    }
}

internal fun resolvePrimaryLyricTextSizeSp(
    text: String,
    hasSecondary: Boolean,
): Float {
    val weight = computeLyricVisualWeight(text)
    return if (hasSecondary) {
        when {
            weight <= WIDGET_LYRIC_MEDIUM_WEIGHT -> WIDGET_LYRIC_PRIMARY_BILINGUAL_SP
            weight <= WIDGET_LYRIC_LONG_WEIGHT -> WIDGET_LYRIC_PRIMARY_BILINGUAL_MED_SP
            else -> WIDGET_LYRIC_PRIMARY_BILINGUAL_LONG_SP
        }
    } else {
        when {
            weight <= WIDGET_LYRIC_MEDIUM_WEIGHT -> WIDGET_LYRIC_PRIMARY_SINGLE_SP
            weight <= WIDGET_LYRIC_LONG_WEIGHT -> WIDGET_LYRIC_PRIMARY_SINGLE_MED_SP
            else -> WIDGET_LYRIC_PRIMARY_SINGLE_LONG_SP
        }
    }
}

internal fun resolveSecondaryLyricTextSizeSp(text: String): Float =
    if (computeLyricVisualWeight(text) > WIDGET_LYRIC_SECONDARY_LONG_WEIGHT) {
        WIDGET_LYRIC_SECONDARY_LONG_SP
    } else {
        WIDGET_LYRIC_SECONDARY_SP
    }

internal fun formatWidgetTime(timeMs: Long): String {
    val totalSeconds = (timeMs / MILLIS_PER_SECOND).coerceAtLeast(0L)
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

private fun computeLyricVisualWeight(text: String): Int {
    var total = 0
    for (ch in text) {
        total += if (ch.code <= WIDGET_LYRIC_ASCII_MAX) 1 else 2
    }
    return total
}
