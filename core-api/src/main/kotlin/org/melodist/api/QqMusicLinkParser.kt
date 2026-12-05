package org.melodist.api

/**
 * 解析搜索框中的 QQ 音乐分享链接（歌单 / 单曲 / 短链）或纯数字 ID（QQ 号 / 歌单 ID）。
 */
object QqMusicLinkParser {
    sealed interface ParsedInput {
        data class PlaylistLink(
            val playlistId: Long,
        ) : ParsedInput

        data class SongMidLink(
            val songMid: String,
        ) : ParsedInput

        data class SongIdLink(
            val songId: Long,
        ) : ParsedInput

        data class AlbumMidLink(
            val albumMid: String,
        ) : ParsedInput

        data class ArtistMidLink(
            val artistMid: String,
        ) : ParsedInput

        data class ShortShareLink(
            val url: String,
        ) : ParsedInput

        data class ListenTogether(
            val rawText: String,
        ) : ParsedInput

        data class NumericId(
            val id: Long,
        ) : ParsedInput
    }

    private val shortLinkRegex = Regex("""https?://c6\.y\.qq\.com/base/fcgi-bin/u\S*""", RegexOption.IGNORE_CASE)
    private val listenTogetherParamRegex = Regex("""(?:[?&#]|^)showid=[A-Za-z0-9]+""", RegexOption.IGNORE_CASE)
    private val listenTogetherRoomRegex = Regex("""\bLUGC[0-9A-Za-z]+\b""")
    private val playlistIdRegex =
        Regex(
            """(?:/(?:playlist|taoge)/|taoge\.html\?(?:[^#]*&)?id=|(?:[?&#]|^)disstid=)(\d+)""",
            RegexOption.IGNORE_CASE,
        )
    private val songDetailMidRegex = Regex("""/songDetail/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val songMidParamRegex = Regex("""(?:[?&#]|^)songmid=([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val songIdParamRegex = Regex("""(?:[?&#]|^)songid=(\d+)""", RegexOption.IGNORE_CASE)
    private val albumMidRegex = Regex("""(?:/albumDetail/|(?:[?&#]|^)albummid=)([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val artistMidRegex = Regex("""(?:/singer/|(?:[?&#]|^)singermid=)([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)

    fun parse(raw: String?): ParsedInput? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null

        shortLinkRegex.find(text)?.let {
            return ParsedInput.ShortShareLink(it.value)
        }

        if (listenTogetherParamRegex.containsMatchIn(text) || listenTogetherRoomRegex.containsMatchIn(text)) {
            return ParsedInput.ListenTogether(text)
        }

        playlistIdRegex.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }?.let {
            return ParsedInput.PlaylistLink(it)
        }

        val songMid =
            songDetailMidRegex.find(text)?.groupValues?.getOrNull(1)
                ?: songMidParamRegex.find(text)?.groupValues?.getOrNull(1)
        if (!songMid.isNullOrBlank()) {
            return ParsedInput.SongMidLink(songMid)
        }

        songIdParamRegex.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }?.let {
            return ParsedInput.SongIdLink(it)
        }

        albumMidRegex.find(text)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let {
            return ParsedInput.AlbumMidLink(it)
        }

        artistMidRegex.find(text)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let {
            return ParsedInput.ArtistMidLink(it)
        }

        if (text.all { it.isDigit() }) {
            text.toLongOrNull()?.takeIf { it > 0L }?.let {
                return ParsedInput.NumericId(it)
            }
        }

        return null
    }
}
