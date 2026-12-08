package org.melodist.model

import kotlinx.serialization.Serializable

/**
 * 移动端搜索单曲条目，包含主曲目、歌词命中片段与同曲折叠版本。
 */
@Serializable
data class SongSearchItem(
    val song: Song,
    val matchedLyric: String = "",
    val otherVersions: List<Song> = emptyList(),
)

/**
 * 移动端单曲/歌词/歌手内搜索分页结果。
 */
@Serializable
data class SongSearchPageResult(
    val items: List<SongSearchItem> = emptyList(),
    val correctedQuery: String = "",
    val hasMore: Boolean = false,
)

@Serializable
enum class SmartBoxDirectType {
    SINGER,
    ALBUM,
    SONG,
    OTHER,
}

@Serializable
data class SmartBoxDirectItem(
    val type: SmartBoxDirectType,
    val id: Long = 0L,
    val mid: String = "",
    val title: String,
    val subtitle: String = "",
    val coverUrl: String = "",
    val hint: String = "",
)

@Serializable
data class SmartBoxHintItem(
    val hint: String,
    val highlightedHint: String = "",
)

@Serializable
data class SmartBoxResult(
    val directItems: List<SmartBoxDirectItem> = emptyList(),
    val hints: List<SmartBoxHintItem> = emptyList(),
) {
    val isEmpty: Boolean
        get() = directItems.isEmpty() && hints.isEmpty()
}
