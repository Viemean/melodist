package org.melodist.model

import kotlinx.serialization.Serializable

@Serializable
data class WordSpan(
    val word: String = "",
    val offsetMs: Long = 0L,
    val durationMs: Long = 0L,
)

@Serializable
data class LyricLine(
    val timestampMs: Long = 0L,
    val text: String = "",
    val transText: String = "",
    val romaText: String = "",
    val words: List<WordSpan> = emptyList(),
) {
    val hasTranslation: Boolean
        get() = transText.isNotBlank()

    val hasRomaji: Boolean
        get() = romaText.isNotBlank()

    val isWordSynced: Boolean
        get() = words.isNotEmpty()

    val isTimed: Boolean
        get() = timestampMs >= 0L
}
