package org.melodist.mobile.ui.navigation

import android.content.Context
import android.net.Uri
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.melodist.api.MusicApiService
import org.melodist.api.QqMusicLinkParser
import org.melodist.api.getPlaylistDetail
import org.melodist.api.getSongDetail
import org.melodist.api.resolveShortShareLink
import org.melodist.model.NoticeMessageItem
import org.melodist.model.Playlist
import org.melodist.playback.ListenTogetherManager
import org.melodist.playback.PlaybackManager

data class QqMusicLinkCallbacks(
    val onOpenPlaylist: (Playlist) -> Unit = {},
    val onOpenAlbum: (albumMid: String, albumName: String) -> Unit = { _, _ -> },
    val onOpenArtist: (artistMid: String, artistName: String) -> Unit = { _, _ -> },
    val onOpenPlayer: () -> Unit = {},
)

object QqMusicLinkNavigator {
    private val HTTP_URL_REGEX = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val ALBUM_MID_FROM_COVER_REGEX = Regex("""T002R[^/]*M000([A-Za-z0-9]+)""")

    fun extractAlbumMidFromCover(url: String?): String =
        url
            ?.let { ALBUM_MID_FROM_COVER_REGEX.find(it)?.groupValues?.getOrNull(1) }
            .orEmpty()

    fun isRecognizedShareLink(text: String?): Boolean {
        val parsed = QqMusicLinkParser.parse(text) ?: return false
        return parsed !is QqMusicLinkParser.ParsedInput.NumericId
    }

    fun extractActionableTarget(vararg candidates: String?): String? {
        val unwrapped = candidates.mapNotNull { unwrapQqMusicScheme(it) }
        unwrapped.forEach { raw ->
            if (isRecognizedShareLink(raw)) {
                return raw.trim()
            }
        }
        unwrapped.forEach { raw ->
            val url = HTTP_URL_REGEX.find(raw)?.value
            if (!url.isNullOrBlank()) {
                return url
            }
        }
        return null
    }

    /**
     * 解包 `qqmusic://qq.com/ui/openUrl?p={"url":"https://..."}` 类私有 Scheme，提取内嵌真实链接。
     */
    private fun unwrapQqMusicScheme(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("qqmusic://", ignoreCase = true)) return trimmed
        val payload =
            runCatching { Uri.parse(trimmed).getQueryParameter("p") }.getOrNull().orEmpty()
        if (payload.isNotBlank()) {
            val innerUrl =
                runCatching {
                    Json
                        .parseToJsonElement(payload)
                        .jsonObject["url"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                }.getOrNull()
            if (!innerUrl.isNullOrBlank()) {
                return innerUrl.trim()
            }
        }
        return trimmed
    }

    fun resolveActionLabel(
        rawTarget: String?,
        bizType: Int = 0,
        bizId: String = "",
        picUrl: String = "",
    ): String? {
        when (QqMusicLinkParser.parse(rawTarget)) {
            is QqMusicLinkParser.ParsedInput.PlaylistLink -> {
                return "查看歌单"
            }

            is QqMusicLinkParser.ParsedInput.SongMidLink,
            is QqMusicLinkParser.ParsedInput.SongIdLink,
            -> {
                return "播放歌曲"
            }

            is QqMusicLinkParser.ParsedInput.AlbumMidLink -> {
                return "查看专辑"
            }

            is QqMusicLinkParser.ParsedInput.ArtistMidLink -> {
                return "查看歌手"
            }

            is QqMusicLinkParser.ParsedInput.ListenTogether -> {
                return "加入一起听"
            }

            is QqMusicLinkParser.ParsedInput.ShortShareLink -> {
                return "打开分享"
            }

            else -> {}
        }
        when (bizType) {
            2 -> if (extractAlbumMidFromCover(picUrl).isNotBlank()) return "查看专辑"
            1 -> if (bizId.toLongOrNull()?.let { it > 0L } == true) return "播放歌曲"
            3 -> if (bizId.toLongOrNull()?.let { it > 0L } == true) return "查看歌单"
        }
        val httpUrl = rawTarget?.let { HTTP_URL_REGEX.find(it)?.value }
        return if (!httpUrl.isNullOrBlank()) "查看详情" else null
    }

    fun resolveNoticeActionLabel(item: NoticeMessageItem): String? {
        val target = extractActionableTarget(item.linkUrl, item.detailPageUrl, item.text)
        return resolveActionLabel(
            rawTarget = target,
            bizType = item.bizType,
            bizId = item.bizId,
            picUrl = item.picUrl,
        )
    }

    suspend fun openNotice(
        item: NoticeMessageItem,
        context: Context,
        apiService: MusicApiService,
        callbacks: QqMusicLinkCallbacks,
        fallbackToBrowser: ((String) -> Unit)? = null,
    ): Boolean {
        val target = extractActionableTarget(item.linkUrl, item.detailPageUrl, item.text)
        return openLink(
            rawInput = target,
            context = context,
            apiService = apiService,
            callbacks = callbacks,
            bizType = item.bizType,
            bizId = item.bizId,
            picUrl = item.picUrl,
            fallbackToBrowser = fallbackToBrowser,
        )
    }

    suspend fun openLink(
        rawInput: String?,
        context: Context,
        apiService: MusicApiService,
        callbacks: QqMusicLinkCallbacks,
        bizType: Int = 0,
        bizId: String = "",
        picUrl: String = "",
        fallbackToBrowser: ((String) -> Unit)? = null,
    ): Boolean {
        val initialParsed = QqMusicLinkParser.parse(rawInput)
        val resolvedInput =
            if (initialParsed is QqMusicLinkParser.ParsedInput.ShortShareLink) {
                val expandedUrl = withContext(Dispatchers.IO) { apiService.resolveShortShareLink(initialParsed.url) }
                QqMusicLinkParser.parse(expandedUrl)
            } else {
                initialParsed
            }

        when (resolvedInput) {
            is QqMusicLinkParser.ParsedInput.PlaylistLink -> {
                openPlaylistById(resolvedInput.playlistId, apiService, callbacks)
                return true
            }

            is QqMusicLinkParser.ParsedInput.SongMidLink -> {
                val song = withContext(Dispatchers.IO) { apiService.getSongDetail(songMid = resolvedInput.songMid) }
                if (song != null) {
                    PlaybackManager.playSong(song)
                    callbacks.onOpenPlayer()
                } else {
                    Toast.makeText(context, "未找到该歌曲", Toast.LENGTH_SHORT).show()
                }
                return true
            }

            is QqMusicLinkParser.ParsedInput.SongIdLink -> {
                val song = withContext(Dispatchers.IO) { apiService.getSongDetail(songId = resolvedInput.songId) }
                if (song != null) {
                    PlaybackManager.playSong(song)
                    callbacks.onOpenPlayer()
                } else {
                    Toast.makeText(context, "未找到该歌曲", Toast.LENGTH_SHORT).show()
                }
                return true
            }

            is QqMusicLinkParser.ParsedInput.AlbumMidLink -> {
                callbacks.onOpenAlbum(resolvedInput.albumMid, "专辑详情")
                return true
            }

            is QqMusicLinkParser.ParsedInput.ArtistMidLink -> {
                callbacks.onOpenArtist(resolvedInput.artistMid, "歌手详情")
                return true
            }

            is QqMusicLinkParser.ParsedInput.ListenTogether -> {
                val (showId, encUin, songId) = ListenTogetherManager.resolveRoomTarget(resolvedInput.rawText)
                if (showId.isBlank()) {
                    Toast.makeText(context, "未识别到有效的一起听链接或房间号", Toast.LENGTH_SHORT).show()
                } else if (ListenTogetherManager.isSelfCreatedRoom(showId, encUin)) {
                    Toast.makeText(context, "请不要输入自己创建的房间", Toast.LENGTH_SHORT).show()
                } else {
                    ListenTogetherManager
                        .joinRoom(showId, encUin, songId)
                        .onSuccess {
                            Toast.makeText(context, "成功加入一起听", Toast.LENGTH_SHORT).show()
                        }.onFailure {
                            Toast.makeText(context, "加入失败: ${it.message}", Toast.LENGTH_SHORT).show()
                        }
                }
                return true
            }

            else -> {}
        }

        // 兜底识别评论/卡片中的业务资源（专辑 / 歌曲 / 歌单）
        when (bizType) {
            2 -> {
                val albumMid = extractAlbumMidFromCover(picUrl)
                if (albumMid.isNotBlank()) {
                    callbacks.onOpenAlbum(albumMid, "专辑详情")
                    return true
                }
            }

            1 -> {
                val songId = bizId.toLongOrNull()?.takeIf { it > 0L }
                if (songId != null) {
                    val song = withContext(Dispatchers.IO) { apiService.getSongDetail(songId = songId) }
                    if (song != null) {
                        PlaybackManager.playSong(song)
                        callbacks.onOpenPlayer()
                        return true
                    }
                }
            }

            3 -> {
                val playlistId = bizId.toLongOrNull()?.takeIf { it > 0L }
                if (playlistId != null) {
                    openPlaylistById(playlistId, apiService, callbacks)
                    return true
                }
            }
        }

        val httpUrl = rawInput?.let { HTTP_URL_REGEX.find(it)?.value }
        if (!httpUrl.isNullOrBlank() && fallbackToBrowser != null) {
            fallbackToBrowser(httpUrl)
            return true
        }
        return false
    }

    private suspend fun openPlaylistById(
        playlistId: Long,
        apiService: MusicApiService,
        callbacks: QqMusicLinkCallbacks,
    ) {
        val detail =
            withContext(Dispatchers.IO) {
                apiService.getPlaylistDetail(
                    dirId = 0L,
                    tid = playlistId,
                    isFav = true,
                    page = 1,
                    pageSize = 1,
                )
            }
        val targetPlaylist =
            detail?.playlist
                ?: Playlist(
                    dirId = playlistId,
                    name = "歌单 $playlistId",
                    songCount = 0,
                    tid = playlistId,
                    isFav = true,
                )
        callbacks.onOpenPlaylist(targetPlaylist)
    }
}
