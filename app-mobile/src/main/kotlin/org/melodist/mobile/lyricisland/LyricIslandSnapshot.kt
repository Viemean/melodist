package org.melodist.mobile.lyricisland

import org.melodist.model.LyricLine
import org.melodist.model.Song

internal const val SCREEN_OFF_PROGRESS_BUCKET = -1
private const val PROGRESS_BUCKET_STEP = 5
private const val PROGRESS_MAX = 100
private const val DEFAULT_CAPSULE_MAX_UNITS = 20

internal data class LyricIslandSnapshot(
    val songMid: String,
    val songName: String,
    val singer: String,
    val coverUrl: String,
    val displayLyric: String,
    val transLyric: String = "",
    val fullLyric: String,
    val progressPercent: Int,
    val progressBucket: Int,
    val isPlaying: Boolean,
) {
    val subtitle: String
        get() = if (singer.isNotBlank()) "$songName - $singer" else songName

    val dispatchKey: String
        get() = "$songMid|$displayLyric|$fullLyric|$progressBucket"
}

internal object LyricIslandHelper {
    fun buildSnapshot(
        song: Song,
        lyrics: List<LyricLine>,
        positionMs: Long,
        durationMs: Long,
        offsetMs: Long,
        isPlaying: Boolean,
        screenInteractive: Boolean,
        showBilingualLyrics: Boolean = true,
        translationOnly: Boolean = false,
    ): LyricIslandSnapshot {
        val activeLine = resolveActiveLyricLine(lyrics, positionMs, offsetMs)
        val mainText = activeLine?.text?.trim().orEmpty()
        val rawTransText = activeLine?.transText?.trim().orEmpty()
        val effectiveTrans = if (showBilingualLyrics) rawTransText else ""
        val useTransOnly = showBilingualLyrics && translationOnly && effectiveTrans.isNotBlank()
        val displayLyric =
            if (useTransOnly) {
                effectiveTrans
            } else {
                mainText.ifBlank { song.name.ifBlank { "♪" } }
            }
        val transLyric = if (useTransOnly) "" else effectiveTrans
        val fullLyric =
            when {
                useTransOnly -> effectiveTrans
                mainText.isNotBlank() && effectiveTrans.isNotBlank() -> "$mainText\n$effectiveTrans"
                else -> displayLyric
            }
        val progressPercent = computeProgressPercent(positionMs, durationMs)
        val progressBucket = computeProgressBucket(progressPercent, screenInteractive)

        return LyricIslandSnapshot(
            songMid = song.songMid,
            songName = song.name.ifBlank { "♪" },
            singer = song.singer.trim(),
            coverUrl = song.thumbnailCoverUrl,
            displayLyric = displayLyric,
            transLyric = transLyric,
            fullLyric = fullLyric,
            progressPercent = progressPercent,
            progressBucket = progressBucket,
            isPlaying = isPlaying,
        )
    }

    fun resolveActiveLyricLine(
        lyrics: List<LyricLine>,
        positionMs: Long,
        offsetMs: Long,
    ): LyricLine? {
        if (lyrics.isEmpty()) return null
        val effectivePositionMs = (positionMs + offsetMs).coerceAtLeast(0L)
        val latestTimed =
            lyrics.lastOrNull { line ->
                line.isTimed && line.timestampMs <= effectivePositionMs
            }
        return latestTimed ?: lyrics.firstOrNull { it.text.isNotBlank() }
    }

    fun computeProgressPercent(
        positionMs: Long,
        durationMs: Long,
    ): Int {
        if (durationMs <= 0L) return -1
        return ((positionMs.coerceIn(0L, durationMs) * PROGRESS_MAX) / durationMs)
            .toInt()
            .coerceIn(0, PROGRESS_MAX)
    }

    fun computeProgressBucket(
        progressPercent: Int,
        screenInteractive: Boolean,
    ): Int =
        if (!screenInteractive || progressPercent < 0) {
            SCREEN_OFF_PROGRESS_BUCKET
        } else {
            progressPercent / PROGRESS_BUCKET_STEP
        }

    fun truncateCapsuleText(
        text: String,
        maxUnits: Int = DEFAULT_CAPSULE_MAX_UNITS,
    ): String {
        val normalized = text.replace('\n', ' ').trim()
        if (normalized.isEmpty() || maxUnits <= 0) return ""
        var usedUnits = 0
        val builder = StringBuilder()
        for (ch in normalized) {
            val weight = if (ch.code <= 0x7F) 1 else 2
            if (usedUnits + weight > maxUnits) {
                break
            }
            builder.append(ch)
            usedUnits += weight
        }
        return if (builder.length < normalized.length && builder.isNotEmpty()) {
            "${builder.toString().trimEnd()}…"
        } else {
            builder.toString()
        }
    }

    fun splitCapsuleText(
        text: String,
        leftMaxUnits: Int,
        rightMaxUnits: Int,
    ): Pair<String, String> {
        val normalized = text.replace('\n', ' ').trim()
        if (normalized.isEmpty() || leftMaxUnits <= 0) return "" to ""
        val totalUnits = normalized.sumOf { if (it.code <= 0x7F) 1 else 2 }
        if (totalUnits <= leftMaxUnits) {
            return normalized to ""
        }
        val targetLeftUnits =
            if (totalUnits <= leftMaxUnits + rightMaxUnits) {
                ((totalUnits + 1) / 2).coerceAtMost(leftMaxUnits)
            } else {
                leftMaxUnits
            }
        var usedUnits = 0
        var splitIndex = 0
        while (splitIndex < normalized.length) {
            val weight = if (normalized[splitIndex].code <= 0x7F) 1 else 2
            if (usedUnits + weight > targetLeftUnits) break
            usedUnits += weight
            splitIndex++
        }
        if (splitIndex > 0 && normalized[splitIndex - 1].isLetterOrDigit() && normalized[splitIndex].isLetterOrDigit() &&
            normalized[splitIndex - 1].code <= 0x7F && normalized[splitIndex].code <= 0x7F
        ) {
            val lastSpace = normalized.lastIndexOf(' ', splitIndex - 1)
            if (lastSpace > 0) {
                splitIndex = lastSpace
            }
        }
        val left = normalized.substring(0, splitIndex).trimEnd()
        val remaining = normalized.substring(splitIndex).trimStart()
        val right = truncateCapsuleText(remaining, maxUnits = rightMaxUnits)
        return left to right
    }
}
