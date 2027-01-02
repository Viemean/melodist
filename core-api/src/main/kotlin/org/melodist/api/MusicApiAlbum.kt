package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.melodist.model.Album
import org.melodist.model.Song

/*
 * 专辑资产与详情查询扩展
 */

suspend fun MusicApiService.getFavoriteAlbums(): List<Album> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext emptyList()
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": { "uin": "$uin", "format": "json", "ct": 19, "cv": 1, "authst": "" },
              "fav_albums": {
                "module": "music.musicasset.AlbumFavRead",
                "method": "GetAlbumFavInfo",
                "param": { "uin": "$uin" }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val listArr =
                root["fav_albums"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("v_list")
                    ?.jsonArray ?: return@withContext emptyList()

            val albums = mutableListOf<Album>()
            for (item in listArr) {
                val obj = item.jsonObject
                val id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L
                val mid = obj["mid"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val songCount = obj["songnum"]?.jsonPrimitive?.intOrNull ?: 0
                val logo = obj["logo"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val pubTime = obj["pubtime"]?.jsonPrimitive?.longOrNull ?: 0L

                val singerArr = obj["v_singer"]?.jsonArray
                val artists =
                    singerArr
                        ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
                        ?.joinToString(" / ") ?: "群星"

                if (mid.isNotBlank() && name.isNotBlank()) {
                    val cover = MusicApiService.getAlbumCoverUrl(mid).ifBlank { logo }
                    albums.add(Album(id, mid, name, artists, songCount, cover, pubTime))
                }
            }
            albums
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiAlbum", "getFavoriteAlbums failed", e)
            emptyList()
        }
    }

/**
 * 获取指定专辑包含的全部歌曲列表。
 *
 * @param albumMid 专辑 MID 字符串
 * @return 专辑内歌曲列表；当参数为空或网关请求失败时返回空列表
 */
suspend fun MusicApiService.getAlbumSongs(albumMid: String): List<Song> =
    withContext(Dispatchers.IO) {
        if (albumMid.isBlank()) return@withContext emptyList()
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": { "uin": "$uin", "format": "json", "ct": 19, "cv": 1, "authst": "" },
              "album_songs": {
                "module": "music.musichallAlbum.AlbumSongList",
                "method": "GetAlbumSongList",
                "param": { "albumMid": "$albumMid", "begin": 0, "num": -1, "order": 2 }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val songList =
                root["album_songs"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("songList")
                    ?.jsonArray ?: return@withContext emptyList()

            songList.mapNotNull {
                val sInfo = it.jsonObject["songInfo"] ?: it
                MusicApiService.parseSongFromElement(sInfo)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiAlbum", "getAlbumSongs failed: albumMid=$albumMid", e)
            emptyList()
        }
    }

/**
 * 获取指定专辑的元数据详情及歌曲清单。
 *
 * @param albumMid 专辑 MID 字符串
 * @return 专辑详情对象 [AlbumDetail]；当参数为空或接口响应异常时返回 `null`
 */
suspend fun MusicApiService.getAlbumDetail(albumMid: String): org.melodist.model.AlbumDetail? =
    withContext(Dispatchers.IO) {
        if (albumMid.isBlank()) return@withContext null
        val payload =
            """
            {
              "comm": {
                "ct": 20,
                "cv": 1770,
                "platform": "wk_v17",
                "format": "json"
              },
              "albumInfo": {
                "module": "music.musichallAlbum.AlbumInfoServer",
                "method": "GetAlbumDetail",
                "param": { "albumMid": "$albumMid" }
              },
              "songList": {
                "module": "music.musichallAlbum.AlbumSongList",
                "method": "GetAlbumSongList",
                "param": { "albumMid": "$albumMid", "begin": 0, "num": 1000, "order": 2 }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val albumInfoObj = root["albumInfo"]?.jsonObject?.get("data")?.jsonObject
            val basicInfo = albumInfoObj?.get("basicInfo")?.jsonObject
            val companyObj = albumInfoObj?.get("company")?.jsonObject
            val singerObj = albumInfoObj?.get("singer")?.jsonObject

            val songListObj = root["songList"]?.jsonObject?.get("data")?.jsonObject
            val cdNameMap =
                buildMap<Int, String> {
                    val rawCdMap = songListObj?.get("cdNameMap") as? JsonObject
                    rawCdMap?.forEach { (key, value) ->
                        val discIndex = key.toIntOrNull() ?: return@forEach
                        val discName =
                            value.jsonPrimitive.contentOrNull
                                ?.trim()
                                .orEmpty()
                        if (discName.isNotBlank()) {
                            put(discIndex, discName)
                        }
                    }
                }
            val songDiscIndexMap = mutableMapOf<String, Int>()
            val themeSongMids = mutableSetOf<String>()
            val songList =
                songListObj?.get("songList")?.jsonArray?.mapNotNull { item ->
                    val itemObj = item.jsonObject
                    val sInfo = itemObj["songInfo"] ?: item
                    val song = MusicApiService.parseSongFromElement(sInfo) ?: return@mapNotNull null
                    if (song.songMid.isNotBlank()) {
                        val isTheme = itemObj["isThemeSong"]?.jsonPrimitive?.intOrNull == 1
                        if (isTheme) {
                            themeSongMids.add(song.songMid)
                        }
                        val discIndex = (sInfo as? JsonObject)?.get("index_cd")?.jsonPrimitive?.intOrNull
                        if (discIndex != null && discIndex >= 0) {
                            songDiscIndexMap[song.songMid] = discIndex
                        }
                    }
                    song
                } ?: emptyList()

            val firstSong = songList.firstOrNull()
            val rawName =
                basicInfo
                    ?.get("albumName")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val name = rawName.ifBlank { firstSong?.album.orEmpty().ifBlank { "专辑曲目" } }
            val artist = firstSong?.singer.orEmpty()
            val publishDate =
                basicInfo
                    ?.get("publishDate")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val company =
                companyObj
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val desc =
                basicInfo
                    ?.get("desc")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val rawLanguage =
                basicInfo
                    ?.get("language")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val language =
                rawLanguage.ifBlank {
                    basicInfo
                        ?.get("lan")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                }
            val albumType =
                basicInfo
                    ?.get("albumType")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()

            val parsedSingers =
                singerObj?.get("singerList")?.jsonArray?.mapNotNull { item ->
                    val s = item.jsonObject
                    val sName = s["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val transName = s["transName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (sName.isBlank()) {
                        null
                    } else if (
                        transName.isNotBlank() &&
                        !sName.contains(transName, ignoreCase = true) &&
                        !sName.contains('(') &&
                        !sName.contains('（')
                    ) {
                        "$sName ($transName)"
                    } else {
                        sName
                    }
                } ?: emptyList()

            val singerList =
                if (parsedSingers.isNotEmpty()) {
                    parsedSingers
                } else if (artist.isNotBlank()) {
                    artist.split('/', '&', ',').map { it.trim() }.filter { it.isNotBlank() }
                } else {
                    emptyList()
                }

            val albumId =
                basicInfo?.get("albumId")?.jsonPrimitive?.longOrNull
                    ?: basicInfo?.get("albumID")?.jsonPrimitive?.longOrNull
                    ?: basicInfo?.get("id")?.jsonPrimitive?.longOrNull
                    ?: albumInfoObj?.get("id")?.jsonPrimitive?.longOrNull
                    ?: songList.firstOrNull()?.albumId
                    ?: 0L

            org.melodist.model.AlbumDetail(
                mid = albumMid,
                name = name,
                artist = artist,
                publishDate = publishDate,
                company = company,
                description = desc,
                songs = songList,
                language = language,
                albumType = albumType,
                singerList = singerList,
                id = albumId,
                cdNameMap = cdNameMap,
                songDiscIndexMap = songDiscIndexMap,
                themeSongMids = themeSongMids,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiAlbum", "getAlbumDetail failed: albumMid=$albumMid", e)
            null
        }
    }

/**
 * 将指定专辑添加至当前登录用户的收藏夹。
 *
 * @param albumMid 专辑 MID 字符串
 * @return 操作成功返回 `true`；未登录、参数为空或网关调用失败返回 `false`
 */
suspend fun MusicApiService.addAlbumToFavorite(albumMid: String): Boolean = executeAlbumFavMutation(albumMid = albumMid, isAdd = true)

/**
 * 将指定专辑从当前登录用户的收藏夹中取消收藏。
 *
 * @param albumMid 专辑 MID 字符串
 * @return 操作成功返回 `true`；未登录、参数为空或网关调用失败返回 `false`
 */
suspend fun MusicApiService.removeAlbumFromFavorite(albumMid: String): Boolean = executeAlbumFavMutation(albumMid = albumMid, isAdd = false)

private suspend fun MusicApiService.executeAlbumFavMutation(
    albumMid: String,
    isAdd: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || albumMid.isBlank()) return@withContext false
        ensureMusicKeySafe()
        val method = if (isAdd) "FavAlbum" else "CancelFavAlbum"
        val actionName = if (isAdd) "addAlbumToFavorite" else "removeAlbumFromFavorite"
        val resultCode =
            executeWithAuthRenew(
                tag = "MusicApiAlbum",
                actionName = actionName,
                isAuthExpired = { isMutationAuthExpiredCode(it) },
            ) {
                val uin = UserSession.profile.uin.ifBlank { "0" }
                val param =
                    buildJsonObject {
                        put("uin", uin)
                        putJsonArray("v_albumMid") { add(albumMid) }
                    }
                executeAppCgiWithCode(
                    module = "music.musicasset.AlbumFavWrite",
                    method = method,
                    param = param,
                    logTag = "MusicApiAlbum",
                    customCookieHeader = "",
                ).first
            }
        resultCode == 0
    }
