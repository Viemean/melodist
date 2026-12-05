package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap

/**
 * 视觉资产扩展：单曲视觉 MID、歌手头像与专辑封面降级候选链
 */
object MusicApiVisual {
    private val visualMidCache = ConcurrentHashMap<String, String>()

    fun getArtistAvatarUrl(singerMid: String): String = getArtistAvatarCandidates(singerMid).firstOrNull().orEmpty()

    /**
     * 获取歌手头像的多清晰度与多 CDN 降级候选 URL 列表。
     *
     * @param singerMid 歌手 MID 字符串
     * @return 按清晰度与源站降序排列的候选图片 URL 列表；参数为空时返回空列表
     */
    fun getArtistAvatarCandidates(singerMid: String): List<String> {
        if (singerMid.isBlank()) return emptyList()
        return listOf(
            "https://y.gtimg.cn/music/photo_new/T001R800x800M000$singerMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T001R800x800M000$singerMid.jpg?max_age=2592000",
            "https://y.gtimg.cn/music/photo_new/T001R500x500M000$singerMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T001R500x500M000$singerMid.jpg?max_age=2592000",
        )
    }

    /**
     * 获取歌手头像的原图优先多清晰度降级候选 URL 列表（原图直出 -> 1200x1200 -> 800x800 -> 500x500）。
     * 仅用于大图全屏查看与保存，避免列表小头像下载数 MB 原图。
     *
     * @param singerMid 歌手 MID 字符串
     * @return 按原图与清晰度降序排列的候选图片 URL 列表；参数为空时返回空列表
     */
    fun getArtistRawAvatarCandidates(singerMid: String): List<String> {
        if (singerMid.isBlank()) return emptyList()
        return listOf(
            "https://y.gtimg.cn/music/photo_new/T001M000$singerMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T001M000$singerMid.jpg?max_age=2592000",
            "https://y.gtimg.cn/music/photo_new/T001R1200x1200M000$singerMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T001R1200x1200M000$singerMid.jpg?max_age=2592000",
        ) + getArtistAvatarCandidates(singerMid)
    }

    /**
     * 获取专辑封面多清晰度与多 CDN 降级候选列表 (原图直出 -> 1200x1200 -> 800x800 -> gtimg -> 500x500)
     */
    fun getAlbumCoverCandidates(albumMid: String): List<String> {
        if (albumMid.isBlank()) return emptyList()
        val rawMid = if (albumMid.contains('_')) albumMid.substringBefore('_') else albumMid
        return listOf(
            "https://y.qq.com/music/photo_new/T002R1200x1200M000$albumMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T002R800x800M000$albumMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T002R800x800M000${rawMid}_1.jpg?max_age=2592000",
            "https://y.gtimg.cn/music/photo_new/T002R800x800M000${rawMid}_2.jpg?max_age=2592000",
            "https://y.gtimg.cn/music/photo_new/T002R1200x1200M000$albumMid.jpg?max_age=2592000",
            "https://y.gtimg.cn/music/photo_new/T002R800x800M000$albumMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T002R500x500M000$albumMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T002M000$albumMid.jpg?max_age=2592000",
        )
    }

    fun getAlbumCoverUrl(albumMid: String): String = getAlbumCoverCandidates(albumMid).firstOrNull().orEmpty()

    /**
     * 获取单曲封面候选列表 (T062 前缀: 1200x1200 -> 800x800 -> gtimg -> 500x500 -> 原画)
     */
    fun getSingleCoverCandidates(visualMid: String): List<String> {
        if (visualMid.isBlank()) return emptyList()
        return listOf(
            "https://y.qq.com/music/photo_new/T062R1200x1200M000$visualMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T062R800x800M000$visualMid.jpg?max_age=2592000",
            "https://y.gtimg.cn/music/photo_new/T062R1200x1200M000$visualMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T062R500x500M000$visualMid.jpg?max_age=2592000",
            "https://y.qq.com/music/photo_new/T062M000$visualMid.jpg?max_age=2592000",
        )
    }

    fun getSingleCoverUrl(visualMid: String): String = getSingleCoverCandidates(visualMid).firstOrNull().orEmpty()

    /**
     * 将歌曲 MID 与其对应的视觉素材 MID 存入内存缓存。
     *
     * @param songMid 歌曲 MID 字符串
     * @param visualMid 视觉素材 MID 字符串
     */
    fun cacheVisualMid(
        songMid: String,
        visualMid: String,
    ) {
        visualMidCache[songMid] = visualMid
    }

    /**
     * 从内存缓存中获取指定歌曲的视觉素材 MID。
     *
     * @param songMid 歌曲 MID 字符串
     * @return 缓存中对应的视觉素材 MID；未缓存时返回 `null`
     */
    fun getCachedVisualMid(songMid: String): String? = visualMidCache[songMid]
}

/**
 * 针对无专辑封面单曲，通过歌曲详情接口解析视觉 MID (vs[1])
 */
suspend fun MusicApiService.getSongVisualMid(songMid: String): String? =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank() || songMid.startsWith("webdav_")) return@withContext null
        MusicApiVisual.getCachedVisualMid(songMid)?.let { return@withContext it }

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val payload =
            """
            {
              "comm": { "uin": "$uin", "format": "json", "ct": 19, "cv": 1, "authst": "$authst" },
              "songinfo": {
                "module": "music.pf_song_detail_svr",
                "method": "get_song_detail_yqq",
                "param": { "song_mid": "$songMid" }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val songInfo = root["songinfo"]?.jsonObject
            val data = songInfo?.get("data")?.jsonObject
            val trackInfo = data?.get("track_info")?.jsonObject
            val vsArray = trackInfo?.get("vs")?.jsonArray
            val vsList = vsArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            val visualMid =
                if (vsList.size > 1 && vsList[1].isNotBlank()) {
                    vsList[1]
                } else {
                    vsList.firstOrNull { it.isNotBlank() }
                }
            if (!visualMid.isNullOrBlank()) {
                MusicApiVisual.cacheVisualMid(songMid, visualMid)
                return@withContext visualMid
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiVisual", "fetchVisualMid failed: songMid=$songMid", e)
        }
        null
    }
