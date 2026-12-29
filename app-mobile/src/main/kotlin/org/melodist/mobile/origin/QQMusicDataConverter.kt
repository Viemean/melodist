package org.melodist.mobile.origin

import android.content.Context
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import org.melodist.data.AppSettingsManager
import org.melodist.data.LocalMusicManager
import org.melodist.data.WebDavManager
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.playback.PlaybackLoopMode
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * QQ 音乐开放协议与内部数据模型的适配转换器。
 */
object QQMusicDataConverter {
    const val PLAY_STATUS_STOPPED = 6
    const val PLAY_STATUS_STARTED = 4
    const val PLAY_STATUS_PAUSED = 5

    const val EVENT_PLAY_STATE_CHANGED = "API_EVENT_PLAY_STATE_CHANGED"
    const val EVENT_PLAY_SONG_CHANGED = "API_EVENT_PLAY_SONG_CHANGED"
    const val EVENT_PLAY_MODE_CHANGED = "API_EVENT_PLAY_MODE_CHANGED"
    const val EVENT_FAVORITE_STATE_CHANGED = "API_EVENT_SONG_FAVORITE_STATE_CHANGED"
    const val EVENT_PLAY_LIST_CHANGED = "API_EVENT_PLAY_LIST_CHANGED"

    private class CachedSongEntry(
        val song: Song,
        val json: String,
    )

    private class CachedLrcEntry(
        val lyrics: List<LyricLine>,
        val showBilingual: Boolean,
        val translationOnly: Boolean,
        val lrc: String,
    )

    @Volatile
    private var cachedSongEntry: CachedSongEntry? = null

    @Volatile
    private var cachedLrcEntry: CachedLrcEntry? = null

    private const val LABEL_CACHE_MAX_SIZE = 500
    private val songLabelCache = ConcurrentHashMap<Long, List<Int>>()

    /**
     * 从内存缓存查询歌曲的情绪风格标签 ID 列表。
     */
    fun getCachedSongLabels(songId: Long): List<Int>? = if (songId > 0L) songLabelCache[songId] else null

    /**
     * 写入歌曲情绪风格标签缓存。
     */
    fun cacheSongLabels(labels: Map<Long, List<Int>>) {
        if (labels.isEmpty()) return
        if (songLabelCache.size + labels.size > LABEL_CACHE_MAX_SIZE) {
            songLabelCache.clear()
        }
        songLabelCache.putAll(labels)
        val cachedSongId = cachedSongEntry?.song?.songId
        if (cachedSongId != null && labels.containsKey(cachedSongId)) {
            cachedSongEntry = null
        }
    }

    /**
     * 解析歌曲唯一标识字符串。
     */
    fun resolveSongId(song: Song): String =
        when {
            song.songId > 0L -> song.songId.toString()
            song.songMid.isNotBlank() -> song.songMid
            else -> (song.localFilePath ?: song.name).hashCode().toString()
        }

    /**
     * 将播放循环模式转换为协议数值。
     */
    fun convertLoopModeToQQMode(loopMode: PlaybackLoopMode): Int =
        when (loopMode) {
            PlaybackLoopMode.ListRepeat -> 0
            PlaybackLoopMode.SingleRepeat -> 1
            PlaybackLoopMode.Shuffle -> 2
        }

    /**
     * 将协议数值转换为播放循环模式。
     */
    fun convertQQModeToLoopMode(mode: Int): PlaybackLoopMode? =
        when (mode) {
            0 -> PlaybackLoopMode.ListRepeat
            1 -> PlaybackLoopMode.SingleRepeat
            2 -> PlaybackLoopMode.Shuffle
            else -> null
        }

    /**
     * 解析音频封面真实 URI。
     */
    fun resolveCoverUri(
        context: Context,
        song: Song,
    ): String {
        var rawUrl = song.coverUrl

        if (rawUrl.isBlank()) {
            val localPath = song.localFilePath
            if (!localPath.isNullOrBlank()) {
                rawUrl = LocalMusicManager.resolveCoverUrl(localPath, "")
            } else if (song.songMid.startsWith("webdav_")) {
                val server = WebDavManager.getActiveServer()
                val relativeHref = song.mediaMid.ifBlank { song.localFilePath ?: "" }
                if (server != null && relativeHref.isNotBlank()) {
                    rawUrl = WebDavManager.getSongCoverPath(server.id, relativeHref).orEmpty()
                }
            }
        }

        if (rawUrl.isBlank()) return ""

        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            return rawUrl
        }

        val cleanUrl = rawUrl.substringBefore('?')
        val rawPath = cleanUrl.removePrefix("file://")
        val decodedPath = Uri.decode(rawPath)
        val file = File(decodedPath)
        if (file.exists() && file.isFile && file.length() > 0L) {
            return OriginCoverProvider.buildContentUri(context.packageName, file).toString()
        }

        return ""
    }

    /**
     * 将歌曲模型构建为协议 JSONObject。
     */
    fun buildSongJsonObject(
        context: Context,
        song: Song,
    ): JSONObject {
        val primaryArtist = song.singerList.firstOrNull()
        val singerObj =
            JSONObject().apply {
                put("id", primaryArtist?.id ?: 0L)
                put("mid", primaryArtist?.mid?.ifBlank { "0" } ?: "0")
                put("title", song.singer)
            }
        val resolvedCover = resolveCoverUri(context, song)
        val albumObj =
            JSONObject().apply {
                put("id", 0L)
                put("mid", song.albumMid.ifBlank { "0" })
                put("title", song.album)
                put("coverUri", resolvedCover)
            }
        return JSONObject().apply {
            put("id", resolveSongId(song))
            put("mid", song.songMid)
            put("title", song.name)
            put("type", 0)
            put("coverUri", resolvedCover)
            put("singer", singerObj)
            put("album", albumObj)
            val labels = getCachedSongLabels(song.songId)
            if (!labels.isNullOrEmpty()) {
                put("labelIdList", JSONArray(labels))
            }
        }
    }

    /**
     * 将歌曲模型构建为协议 JSON 字符串。
     */
    fun buildSongJson(
        context: Context,
        song: Song?,
    ): String {
        if (song == null) return "{}"
        val cached = cachedSongEntry
        if (cached != null && cached.song === song && cached.json.isNotBlank() && cached.json != "{}") {
            return cached.json
        }
        val json = buildSongJsonObject(context, song).toString()
        cachedSongEntry = CachedSongEntry(song = song, json = json)
        return json
    }

    /**
     * 将逐行歌词列表格式化为标准 LRC 文本。
     */
    fun formatLyricsToLrc(lyrics: List<LyricLine>): String {
        if (lyrics.isEmpty() || lyrics.none { it.isTimed }) return ""
        val settings = AppSettingsManager.settings.value
        val showBilingual = settings.showBilingualLyrics
        val translationOnly = showBilingual && settings.islandLyricTransOnly
        val cached = cachedLrcEntry
        if (
            cached != null &&
            cached.lyrics === lyrics &&
            cached.showBilingual == showBilingual &&
            cached.translationOnly == translationOnly
        ) {
            return cached.lrc
        }

        val sb = StringBuilder(lyrics.size * 48)
        for (line in lyrics) {
            val ms = line.timestampMs
            val min = ms / 60000
            val sec = (ms % 60000) / 1000
            val hundredths = (ms % 1000) / 10
            val text =
                when {
                    translationOnly && line.hasTranslation -> line.transText
                    showBilingual && line.hasTranslation -> "${line.text}^${line.transText}"
                    else -> line.text
                }
            sb.append('[')
            if (min < 10) sb.append('0')
            sb.append(min).append(':')
            if (sec < 10) sb.append('0')
            sb.append(sec).append('.')
            if (hundredths < 10) sb.append('0')
            sb.append(hundredths).append(']')
            sb.append(text).append('\n')
        }
        val formatted = sb.toString()
        cachedLrcEntry =
            CachedLrcEntry(
                lyrics = lyrics,
                showBilingual = showBilingual,
                translationOnly = translationOnly,
                lrc = formatted,
            )
        return formatted
    }

    /**
     * 构建播放状态 Bundle。
     */
    fun buildPlayStateBundle(
        state: Int,
        positionMs: Long,
    ): Bundle {
        val posInt = positionMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        return Bundle().apply {
            putInt("code", 0)
            putInt("data", state)
            putInt("playState", state)
            putLong("time", positionMs)
            putInt("timeInt", posInt)
            putLong("currTime", positionMs)
            putInt("currTimeInt", posInt)
            putLong("position", positionMs)
            putInt("positionInt", posInt)
        }
    }

    /**
     * 构建歌单分类信息 JSON 对象。
     */
    fun buildFolderJson(
        id: String,
        title: String,
        subTitle: String,
        type: Int,
        picUrl: String = "",
        isSongFolder: Boolean = true,
    ): JSONObject =
        JSONObject().apply {
            put("id", id)
            put("mainTitle", title)
            put("subTitle", subTitle)
            put("picUrl", picUrl)
            put("type", type)
            put("isSongFolder", isSongFolder)
        }
}
