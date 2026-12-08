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
