package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.melodist.model.Album
import org.melodist.model.Artist
import org.melodist.model.ArtistDetail
import org.melodist.model.ArtistListenDetail
import org.melodist.model.ArtistListenProgress
import org.melodist.model.ArtistMedalInfo
import org.melodist.model.ArtistMedalStat
import org.melodist.model.ArtistMedalSummary
import org.melodist.model.Song

/**
 * 歌手与专辑资产管理扩展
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
            ApiLogger.w("MusicApiArtistAlbum", "getFavoriteAlbums failed", e)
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
            ApiLogger.w("MusicApiArtistAlbum", "getAlbumSongs failed: albumMid=$albumMid", e)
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
            val songList =
                songListObj?.get("songList")?.jsonArray?.mapNotNull {
                    val sInfo = it.jsonObject["songInfo"] ?: it
                    MusicApiService.parseSongFromElement(sInfo)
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
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getAlbumDetail failed: albumMid=$albumMid", e)
            null
        }
    }

/**
 * 获取指定歌手的档案简介、基础信息及精选单曲。
 *
 * @param singerMid 歌手 MID 字符串
 * @return 歌手详情模型 [ArtistDetail]；当参数为空或接口请求失败时返回 `null`
 */
suspend fun MusicApiService.getArtistDetail(singerMid: String): ArtistDetail? =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank()) return@withContext null
        val includeListenProgress = UserSession.isLoggedIn
        if (includeListenProgress) {
            ensureMusicKeySafe()
        }
        val payload =
            buildJsonObject {
                put(
                    "comm",
                    if (includeListenProgress) {
                        buildSongListenComm()
                    } else {
                        buildJsonObject {
                            put("ct", 24)
                            put("cv", 0)
                        }
                    },
                )
                put(
                    "singer_detail",
                    buildJsonObject {
                        put("module", "music.web_singer_info_svr")
                        put("method", "get_singer_detail_info")
                        put(
                            "param",
                            buildJsonObject {
                                put("singermid", singerMid)
                                put("sort", 5)
                                put("sin", 0)
                                put("num", 30)
                            },
                        )
                    },
                )
                if (includeListenProgress) {
                    put(
                        "listen_progress",
                        buildJsonObject {
                            put("module", SONG_LISTEN_SRV_MODULE)
                            put("method", "GetListenProgress")
                            put("param", buildJsonObject { put("SingerMid", singerMid) })
                        },
                    )
                }
            }.toString()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val dataObj = root["singer_detail"]?.jsonObject?.get("data")?.jsonObject ?: return@withContext null

            val sInfo = dataObj["singer_info"]?.jsonObject
            val sName =
                sInfo
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val sId = sInfo?.get("id")?.jsonPrimitive?.longOrNull ?: 0L
            val brief = dataObj["singer_brief"]?.jsonPrimitive?.contentOrNull.orEmpty()

            val slArray = dataObj["songlist"]?.jsonArray
            val songs = slArray?.mapNotNull { MusicApiService.parseSongFromElement(it) } ?: emptyList()
            val totalSongs = dataObj["total_song"]?.jsonPrimitive?.intOrNull ?: 0
            val totalAlbums = dataObj["total_album"]?.jsonPrimitive?.intOrNull ?: 0
            val totalMvs = dataObj["total_mv"]?.jsonPrimitive?.intOrNull ?: 0
            val listenProgress = parseArtistListenProgress(root["listen_progress"]?.jsonObject)

            ArtistDetail(
                mid = singerMid,
                id = sId,
                name = sName,
                brief = brief,
                songs = songs,
                totalSongs = totalSongs,
                totalAlbums = totalAlbums,
                totalMvs = totalMvs,
                listenProgress = listenProgress,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getArtistDetail failed: singerMid=$singerMid", e)
            null
        }
    }

/**
 * 分页获取指定歌手的发布歌曲列表。
 *
 * @param singerMid 歌手 MID 字符串
 * @param page 分页页码，从 1 起始
 * @param pageSize 每页抓取歌曲数，默认 50
 * @param isHotOrder 是否按热度降序排序，传 `false` 表示按发布时间降序
 * @return 包含当前页歌曲列表与歌手歌曲总数的 [Pair]；请求失败返回空列表与总数 0
 */
suspend fun MusicApiService.getSingerSongList(
    singerMid: String,
    page: Int = 1,
    pageSize: Int = 50,
    isHotOrder: Boolean = true,
): Pair<List<Song>, Int> =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank()) return@withContext Pair(emptyList(), 0)
        val sort = if (isHotOrder) 5 else 2
        val begin = (page - 1) * pageSize
        val payload =
            """
            {
              "comm": { "ct": 24, "cv": 0 },
              "singer_detail": {
                "module": "music.web_singer_info_svr",
                "method": "get_singer_detail_info",
                "param": { "singermid": "$singerMid", "sort": $sort, "sin": $begin, "num": $pageSize }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val dataObj =
                root["singer_detail"]?.jsonObject?.get("data")?.jsonObject
                    ?: return@withContext Pair(emptyList(), 0)

            val total = dataObj["total_song"]?.jsonPrimitive?.intOrNull ?: 0
            val slArray = dataObj["songlist"]?.jsonArray ?: return@withContext Pair(emptyList(), total)
            val songs = slArray.mapNotNull { MusicApiService.parseSongFromElement(it) }

            Pair(songs, total)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getSingerSongList failed: singerMid=$singerMid, page=$page", e)
            Pair(emptyList(), 0)
        }
    }

/**
 * 将指定专辑添加至当前登录用户的收藏夹。
 *
 * @param albumMid 专辑 MID 字符串
 * @return 操作成功返回 `true`；未登录、参数为空或网关调用失败返回 `false`
 */
suspend fun MusicApiService.addAlbumToFavorite(albumMid: String): Boolean = addAlbumToFavoriteInternal(albumMid, canRetryWithRenew = true)

private suspend fun MusicApiService.addAlbumToFavoriteInternal(
    albumMid: String,
    canRetryWithRenew: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || albumMid.isBlank()) return@withContext false
        ensureMusicKeySafe()
        val comm = MusicApiService.buildAppCommJson()
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": $comm,
              "fav_album": {
                "module": "music.musicasset.AlbumFavWrite",
                "method": "FavAlbum",
                "param": { "uin": "$uin", "v_albumMid": ["$albumMid"] }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val obj = root["fav_album"]?.jsonObject
            val code = obj?.get("code")?.jsonPrimitive?.intOrNull ?: rootCode
            if (code == 0) {
                true
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiArtistAlbum", "addAlbumToFavorite returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                addAlbumToFavoriteInternal(albumMid, canRetryWithRenew = false)
            } else {
                false
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "addAlbumToFavorite failed: albumMid=$albumMid", e)
            false
        }
    }

/**
 * 将指定专辑从当前登录用户的收藏夹中取消收藏。
 *
 * @param albumMid 专辑 MID 字符串
 * @return 操作成功返回 `true`；未登录、参数为空或网关调用失败返回 `false`
 */
suspend fun MusicApiService.removeAlbumFromFavorite(albumMid: String): Boolean = removeAlbumFromFavoriteInternal(albumMid, canRetryWithRenew = true)

private suspend fun MusicApiService.removeAlbumFromFavoriteInternal(
    albumMid: String,
    canRetryWithRenew: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || albumMid.isBlank()) return@withContext false
        ensureMusicKeySafe()
        val comm = MusicApiService.buildAppCommJson()
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": $comm,
              "cancel_album": {
                "module": "music.musicasset.AlbumFavWrite",
                "method": "CancelFavAlbum",
                "param": { "uin": "$uin", "v_albumMid": ["$albumMid"] }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val obj = root["cancel_album"]?.jsonObject
            val code = obj?.get("code")?.jsonPrimitive?.intOrNull ?: rootCode
            if (code == 0) {
                true
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiArtistAlbum", "removeAlbumFromFavorite returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                removeAlbumFromFavoriteInternal(albumMid, canRetryWithRenew = false)
            } else {
                false
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "removeAlbumFromFavorite failed: albumMid=$albumMid", e)
            false
        }
    }

/**
 * 分页获取指定歌手的发布专辑列表。
 *
 * @param singerMid 歌手 MID 字符串
 * @param page 分页页码，从 1 起始
 * @param pageSize 每页专辑条数，默认 30
 * @return 包含当前页专辑列表与总专辑数的 [Pair]；请求失败或参数为空返回空列表与总数 0
 */
suspend fun MusicApiService.getSingerAlbumList(
    singerMid: String,
    page: Int = 1,
    pageSize: Int = 30,
): Pair<List<Album>, Int> =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank()) return@withContext Pair(emptyList(), 0)
        val begin = (page - 1) * pageSize
        val url = "https://c.y.qq.com/v8/fcg-bin/fcg_v8_singer_album.fcg?singermid=$singerMid&order=time&begin=$begin&num=$pageSize&songstatus=1&format=json"
        try {
            val json = getUrl(url)
            val root = Json.parseToJsonElement(json).jsonObject
            val dataObj = root["data"]?.jsonObject ?: return@withContext Pair(emptyList(), 0)
            val total = dataObj["total"]?.jsonPrimitive?.intOrNull ?: 0
            val listArr = dataObj["list"]?.jsonArray ?: return@withContext Pair(emptyList(), total)
            val albums =
                listArr.mapNotNull { item ->
                    val obj = item.jsonObject
                    val mid = obj["albumMID"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val name = obj["albumName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val singer = obj["singerName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val pubTime = obj["pubTime"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val songCount =
                        obj["latest_song"]
                            ?.jsonObject
                            ?.get("song_count")
                            ?.jsonPrimitive
                            ?.intOrNull ?: 0
                    val id = obj["albumID"]?.jsonPrimitive?.longOrNull ?: 0L
                    if (mid.isNotBlank() && name.isNotBlank()) {
                        val artistDisplay =
                            if (singer.isBlank()) {
                                pubTime
                            } else if (pubTime.isBlank()) {
                                singer
                            } else {
                                "$singer ($pubTime)"
                            }
                        Album(id, mid, name, artistDisplay, songCount)
                    } else {
                        null
                    }
                }
            Pair(albums, total)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getSingerAlbumList failed: singerMid=$singerMid, page=$page", e)
            Pair(emptyList(), 0)
        }
    }

/**
 * 关注或取消关注指定歌手。
 *
 * @param singerMid 歌手 MID 字符串
 * @param isFollow 为 `true` 表示关注，`false` 表示取消关注
 * @return 操作成功返回 `true`；未登录、参数为空或网关调用失败返回 `false`
 */
suspend fun MusicApiService.toggleSingerFollow(
    singerMid: String,
    isFollow: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || singerMid.isBlank()) return@withContext false
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val operType = if (isFollow) 0 else 1
        val subKey = if (isFollow) "focus_singer" else "cancel_singer"
        val payload =
            """
            {
              "comm": { "ct": 20, "cv": 1770, "uin": "$uin", "tmeAppID": "qqmusic" },
              "$subKey": {
                "module": "Concern.ConcernSystemServer",
                "method": "cgi_concern_user_v2",
                "param": {
                  "opertype": $operType,
                  "source": 0,
                  "userinfo": {
                    "usertype": 1,
                    "userid": "$singerMid"
                  },
                  "encrypt_singerid": 1
                }
              }
            }
            """.trimIndent()
        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val targetObj = root[subKey]?.jsonObject ?: return@withContext false
            val outerCode = targetObj["code"]?.jsonPrimitive?.intOrNull ?: -1
            val innerCode =
                targetObj["data"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: -1
            outerCode == 0 && innerCode == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "toggleSingerFollow failed: singerMid=$singerMid, isFollow=$isFollow", e)
            false
        }
    }

/**
 * 查询当前登录用户对指定歌手的关注状态。
 *
 * @param singerMid 歌手 MID 字符串
 * @return 已关注返回 `true`；未关注、未登录或查询失败返回 `false`
 */
suspend fun MusicApiService.checkSingerFollowStatus(singerMid: String): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || singerMid.isBlank()) return@withContext false
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": { "ct": 20, "cv": 1770, "uin": "$uin", "tmeAppID": "qqmusic" },
              "concern_status": {
                "module": "Concern.ConcernSystemServer",
                "method": "cgi_qry_concern_status",
                "param": {
                  "vec_userinfo": [
                    { "usertype": 1, "userid": "$singerMid" }
                  ],
                  "opertype": 5,
                  "encrypt_singerid": 1
                }
              }
            }
            """.trimIndent()
        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val dataObj = root["concern_status"]?.jsonObject?.get("data")?.jsonObject ?: return@withContext false
            val mapSingerStatus = dataObj["map_singer_status"]?.jsonObject ?: return@withContext false
            val status = mapSingerStatus[singerMid]?.jsonPrimitive?.intOrNull ?: 0
            status == 1
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "checkSingerFollowStatus failed: singerMid=$singerMid", e)
            false
        }
    }

/**
 * 分页获取当前登录用户已关注的歌手列表。
 *
 * @param from 起始偏移量，从 0 开始
 * @param size 单次拉取数量，默认 30
 * @return 包含歌手列表及是否还有更多数据的 [Pair]；未登录或请求失败返回空列表与 `false`
 */
suspend fun MusicApiService.getFollowedSingerList(
    from: Int = 0,
    size: Int = 30,
): Pair<List<Artist>, Boolean> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext Pair(emptyList(), false)
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": { "ct": 20, "cv": 1770, "uin": "$uin", "tmeAppID": "qqmusic" },
              "follow_singers": {
                "module": "music.concern.RelationList",
                "method": "GetFollowSingerList",
                "param": {
                  "From": $from,
                  "Size": $size
                }
              }
            }
            """.trimIndent()
        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val dataObj =
                root["follow_singers"]?.jsonObject?.get("data")?.jsonObject
                    ?: return@withContext Pair(emptyList(), false)
            val hasMore = dataObj["HasMore"]?.jsonPrimitive?.booleanOrNull ?: false
            val listArr = dataObj["List"]?.jsonArray ?: return@withContext Pair(emptyList(), hasMore)
            val artists =
                listArr.mapNotNull { item ->
                    val obj = item.jsonObject
                    val mid = obj["MID"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val name = obj["Name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val avatar = obj["AvatarUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val singerId =
                        obj["OtherInfo"]
                            ?.jsonObject
                            ?.get("SingerID")
                            ?.jsonPrimitive
                            ?.longOrNull ?: 0L
                    if (mid.isNotBlank() && name.isNotBlank()) {
                        Artist(
                            id = singerId,
                            mid = mid,
                            name = name,
                            avatarUrl = avatar,
                        )
                    } else {
                        null
                    }
                }
            Pair(artists, hasMore)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getFollowedSingerList failed: from=$from, size=$size", e)
            Pair(emptyList(), false)
        }
    }

/**
 * 获取指定歌手的乐迷勋章详情（需要先解析歌手主页的 `medal_id`，再查询勋章状态与乐迷值）。
 */
suspend fun MusicApiService.getArtistMedalInfo(singerMid: String): ArtistMedalInfo? =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank() || !UserSession.isLoggedIn) return@withContext null
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2

        try {
            val headerPayload =
                """
                {
                  "comm": {
                    "ct": 11,
                    "cv": "13020508",
                    "v": "13020508",
                    "tmeAppID": "qqmusic",
                    "tmeLoginType": $loginType,
                    "format": "json",
                    "uid": "$uin",
                    "qq": "$uin",
                    "authst": "$authst"
                  },
                  "header": {
                    "module": "music.UnifiedHomepage.UnifiedHomepageSrv",
                    "method": "GetHomepageHeader",
                    "param": { "SingerMid": "$singerMid" }
                  }
                }
                """.trimIndent()
            val headerResp = postGateway(headerPayload)
            val medalId =
                Regex("""medal_id=(\d+)""")
                    .find(headerResp)
                    ?.groupValues
                    ?.getOrNull(1)
                    .orEmpty()
            if (medalId.isBlank()) return@withContext null
            getArtistMedalInfoByMedalId(medalId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getArtistMedalInfo failed: singerMid=$singerMid", e)
            null
        }
    }

/**
 * 通过 `medalId` 获取歌手乐迷勋章详情（包含 `singerMid`、等级、乐迷值及榜单信息）。
 */
suspend fun MusicApiService.getArtistMedalInfoByMedalId(medalId: String): ArtistMedalInfo? =
    withContext(Dispatchers.IO) {
        if (medalId.isBlank() || !UserSession.isLoggedIn) return@withContext null
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2

        try {
            val medalPayload =
                """
                {
                  "comm": {
                    "ct": 11,
                    "cv": "13020508",
                    "v": "13020508",
                    "tmeAppID": "qqmusic",
                    "tmeLoginType": $loginType,
                    "format": "json",
                    "uid": "$uin",
                    "qq": "$uin",
                    "authst": "$authst"
                  },
                  "fans": {
                    "module": "music.medalHall.MedalHallHomepageSrv",
                    "method": "GetFansMedalPageHeader",
                    "param": { "MedalID": "$medalId", "EncUin": "" }
                  },
                  "rank": {
                    "module": "music.medalHall.MedalRankListSrv",
                    "method": "GetRankModule",
                    "param": { "MedalID": "$medalId", "FirstPageSize": 1, "From": 1 }
                  }
                }
                """.trimIndent()
            val medalResp = postGateway(medalPayload)
            val medalRoot = Json.parseToJsonElement(medalResp).jsonObject
            val fansObj = medalRoot["fans"]?.jsonObject ?: return@withContext null
            if (fansObj["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext null
            val fansData = fansObj["data"]?.jsonObject ?: return@withContext null
            val basic = fansData["Basic"]?.jsonObject ?: return@withContext null
            val prop = basic["Proportion"]?.jsonObject
            val btnState =
                basic["BtnList"]
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("State")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0
            val accTitle =
                basic["AccWindow"]
                    ?.jsonObject
                    ?.get("Title")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val sectionAlias =
                basic["Section"]
                    ?.jsonObject
                    ?.get("Alias")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val extend = fansData["Extend"]?.jsonObject
            var followDate = ""
            val stats =
                extend
                    ?.get("CardList")
                    ?.jsonArray
                    ?.mapNotNull { element ->
                        val card = element.jsonObject
                        val cardType = card["CardType"]?.jsonPrimitive?.intOrNull ?: 0
                        val title = card["Title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val detail = card["Detail"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val desc = card["Desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (cardType == 1) {
                            detail.toLongOrNull()?.takeIf { it > 0L }?.let { days ->
                                followDate =
                                    java.time.LocalDate
                                        .now()
                                        .minusDays(days)
                                        .toString()
                            }
                        }
                        if (cardType == 5 || title.isBlank() || detail.isBlank()) {
                            null
                        } else {
                            ArtistMedalStat(title = title, value = "$detail$desc")
                        }
                    }.orEmpty()
            val honors =
                extend
                    ?.get("HonorList")
                    ?.jsonArray
                    ?.mapNotNull { element ->
                        val honor = element.jsonObject
                        val pre = honor["Pre"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val title = honor["Title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val desc = honor["Desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val text = "$pre$title $desc".trim()
                        text.takeIf { it.isNotBlank() }
                    }.orEmpty()

            val rankData = medalRoot["rank"]?.jsonObject?.get("data")?.jsonObject
            val rankTabs =
                rankData
                    ?.get("GroupList")
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("Tabs")
                    ?.jsonArray

            suspend fun resolveRankTab(tabType: Int): Pair<String, String> {
                val tabObj =
                    rankTabs
                        ?.firstOrNull { it.jsonObject["Type"]?.jsonPrimitive?.intOrNull == tabType }
                        ?.jsonObject ?: return "" to ""
                val title = tabObj["Name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (title.isBlank()) return "" to ""

                val isFirstShow = tabObj["FirstShow"]?.jsonPrimitive?.booleanOrNull == true
                val fixedInfo =
                    if (isFirstShow) {
                        rankData["FirstTabDetail"]
                            ?.jsonObject
                            ?.get("FixedInfo")
                            ?.jsonObject
                    } else {
                        val tabPayload =
                            """
                            {
                              "comm": {
                                "ct": 11,
                                "cv": "13020508",
                                "v": "13020508",
                                "tmeAppID": "qqmusic",
                                "tmeLoginType": $loginType,
                                "format": "json",
                                "uid": "$uin",
                                "qq": "$uin",
                                "authst": "$authst"
                              },
                              "tab": {
                                "module": "music.medalHall.MedalRankListSrv",
                                "method": "GetRankTabDetail",
                                "param": { "MedalID": "$medalId", "TabID": $tabType, "FirstPageSize": 1, "From": 1 }
                              }
                            }
                            """.trimIndent()
                        val tabResp = postGateway(tabPayload)
                        Json
                            .parseToJsonElement(tabResp)
                            .jsonObject["tab"]
                            ?.jsonObject
                            ?.get("data")
                            ?.jsonObject
                            ?.get("Detail")
                            ?.jsonObject
                            ?.get("FixedInfo")
                            ?.jsonObject
                    }
                val pos =
                    fixedInfo
                        ?.get("Position")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val descList =
                    fixedInfo
                        ?.get("DescList")
                        ?.jsonArray
                        ?.mapNotNull {
                            it.jsonObject["Desc"]
                                ?.jsonPrimitive
                                ?.contentOrNull
                                ?.takeIf { d -> d.isNotBlank() }
                        }.orEmpty()
                val posText = if (pos.isNotBlank() && pos != "-") "第${pos}名" else "暂未上榜"
                return title to (listOf(posText) + descList).joinToString(" · ")
            }

            val (countyRankTitle, countyRankText) = resolveRankTab(6)
            val (cityRankTitle, cityRankText) = resolveRankTab(2)

            ArtistMedalInfo(
                medalId = medalId,
                singerMid = basic["SingerMid"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                name = basic["Name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                picUrl = basic["PicURL"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                level = basic["Level"]?.jsonPrimitive?.intOrNull ?: 0,
                sectionAlias = sectionAlias,
                proportionText =
                    prop
                        ?.get("Text")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty(),
                currentValue = prop?.get("Current")?.jsonPrimitive?.intOrNull ?: 0,
                upperLimit = prop?.get("UpperLimit")?.jsonPrimitive?.intOrNull ?: 0,
                btnState = btnState,
                accTitle = accTitle,
                stats = stats,
                honors = honors,
                countyRankTitle = countyRankTitle,
                countyRankText = countyRankText,
                cityRankTitle = cityRankTitle,
                cityRankText = cityRankText,
                followDate = followDate,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getArtistMedalInfoByMedalId failed: medalId=$medalId", e)
            null
        }
    }

/**
 * 获取当前账号已拥有的全部歌手乐迷勋章列表（`TabID = 2`）。
 */
suspend fun MusicApiService.getAllArtistMedals(): List<ArtistMedalSummary> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext emptyList()
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2
        val payload =
            """
            {
              "comm": {
                "ct": 11,
                "cv": "13020508",
                "v": "13020508",
                "tmeAppID": "qqmusic",
                "tmeLoginType": $loginType,
                "format": "json",
                "uid": "$uin",
                "qq": "$uin",
                "authst": "$authst"
              },
              "tab2": {
                "module": "music.medalHall.MedalHallHomepageSrv",
                "method": "GetHomepageTabDetail",
                "param": { "EncUin": "", "TabID": 2 }
              }
            }
            """.trimIndent()
        try {
            val resp = postGateway(payload)
            val modules =
                Json
                    .parseToJsonElement(resp)
                    .jsonObject["tab2"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("TabInfo")
                    ?.jsonObject
                    ?.get("ModuleList")
                    ?.jsonArray ?: return@withContext emptyList()
            modules
                .flatMap { mod ->
                    mod.jsonObject["MedalList"]?.jsonArray ?: emptyList()
                }.mapNotNull { el ->
                    val obj = el.jsonObject
                    val medalId = obj["MedalID"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val level = obj["Level"]?.jsonPrimitive?.intOrNull ?: 0
                    val name = obj["Name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val picUrl = obj["PicURL"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (medalId.isBlank() || level <= 0 || name.isBlank()) {
                        null
                    } else {
                        ArtistMedalSummary(
                            medalId = medalId,
                            name = name,
                            picUrl = picUrl,
                            level = level,
                        )
                    }
                }.sortedByDescending { it.level }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getAllArtistMedals failed", e)
            emptyList()
        }
    }

/**
 * 领取指定 `medalId` 的乐迷勋章。
 */
suspend fun MusicApiService.receiveArtistMedal(medalId: String): Boolean =
    withContext(Dispatchers.IO) {
        if (medalId.isBlank() || !UserSession.isLoggedIn) return@withContext false
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2
        val payload =
            """
            {
              "comm": {
                "ct": 11,
                "cv": "13020508",
                "v": "13020508",
                "tmeAppID": "qqmusic",
                "tmeLoginType": $loginType,
                "format": "json",
                "uid": "$uin",
                "qq": "$uin",
                "authst": "$authst"
              },
              "receive": {
                "module": "music.medalHall.MedalReceiveSrv",
                "method": "ReceiveMedal",
                "param": { "MedalID": "$medalId" }
              }
            }
            """.trimIndent()
        try {
            val resp = postGateway(payload)
            val receiveObj = Json.parseToJsonElement(resp).jsonObject["receive"]?.jsonObject
            receiveObj?.get("code")?.jsonPrimitive?.intOrNull == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "receiveArtistMedal failed: medalId=$medalId", e)
            false
        }
    }

private const val SONG_LISTEN_SRV_MODULE = "music.UnifiedHomepage.SongListenSrv"
private const val SONG_LISTEN_CLIENT_VERSION = "21000520"

private fun buildSongListenComm(): JsonObject {
    val uin = UserSession.profile.uin.ifBlank { "0" }
    val authst = UserSession.profile.musicKey
    val loginType = if (authst.startsWith("W_X")) 1 else 2
    return buildJsonObject {
        put("ct", 11)
        put("cv", SONG_LISTEN_CLIENT_VERSION)
        put("v", SONG_LISTEN_CLIENT_VERSION)
        put("tmeAppID", "qqmusic")
        put("tmeLoginType", loginType)
        put("format", "json")
        put("uid", uin)
        put("uin", uin)
        put("qq", uin)
        put("authst", authst)
    }
}

private fun parseArtistListenProgress(reqObj: JsonObject?): ArtistListenProgress? {
    if (reqObj == null || reqObj["code"]?.jsonPrimitive?.intOrNull != 0) return null
    val data = reqObj["data"]?.jsonObject ?: return null
    val progressObj = data["ListenProgress"]?.jsonObject
    val listenedCnt = progressObj?.get("ListenedCnt")?.jsonPrimitive?.intOrNull ?: 0
    val totalCnt = progressObj?.get("TotalCnt")?.jsonPrimitive?.intOrNull ?: 0
    val percent = data["Percent"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (totalCnt <= 0 && percent.isBlank()) return null
    return ArtistListenProgress(
        listenedCount = listenedCnt,
        totalCount = totalCnt,
        percentText = percent,
    )
}

/**
 * 获取当前登录用户在指定歌手下的听歌完成度摘要（已听首数、总首数与百分比）。
 */
suspend fun MusicApiService.getArtistListenProgress(singerMid: String): ArtistListenProgress? =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank() || !UserSession.isLoggedIn) return@withContext null
        ensureMusicKeySafe()
        val payload =
            buildJsonObject {
                put("comm", buildSongListenComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", SONG_LISTEN_SRV_MODULE)
                        put("method", "GetListenProgress")
                        put("param", buildJsonObject { put("SingerMid", singerMid) })
                    },
                )
            }.toString()
        try {
            val resp = postGateway(payload)
            parseArtistListenProgress(Json.parseToJsonElement(resp).jsonObject["req"]?.jsonObject)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getArtistListenProgress failed: singerMid=$singerMid", e)
            null
        }
    }

/**
 * 获取当前登录用户在指定歌手下的听歌完成度详情（进度、累计时长及未听/已听歌曲列表）。
 */
suspend fun MusicApiService.getArtistListenDetail(singerMid: String): ArtistListenDetail? =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank() || !UserSession.isLoggedIn) return@withContext null
        ensureMusicKeySafe()
        val payload =
            buildJsonObject {
                put("comm", buildSongListenComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", SONG_LISTEN_SRV_MODULE)
                        put("method", "GetListenDetail")
                        put("param", buildJsonObject { put("SingerMid", singerMid) })
                    },
                )
            }.toString()
        try {
            val resp = postGateway(payload)
            val reqObj = Json.parseToJsonElement(resp).jsonObject["req"]?.jsonObject ?: return@withContext null
            if (reqObj["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext null
            val data = reqObj["data"]?.jsonObject ?: return@withContext null
            val progressObj = data["Progress"]?.jsonObject
            val listenedCnt = progressObj?.get("ListenedCnt")?.jsonPrimitive?.intOrNull ?: 0
            val totalCnt = progressObj?.get("TotalCnt")?.jsonPrimitive?.intOrNull ?: 0
            val percent = data["Percent"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val totalListenTime = data["TotalListenTime"]?.jsonPrimitive?.contentOrNull.orEmpty()

            var unlistenedSongs = emptyList<Song>()
            var hasMoreUnlistened = false
            var listenedSongs = emptyList<Song>()
            var hasMoreListened = false

            data["ListenLists"]?.jsonArray?.forEach { elem ->
                val listObj = elem.jsonObject
                val type = listObj["Type"]?.jsonPrimitive?.intOrNull ?: 0
                val hasMore = (listObj["HasMore"]?.jsonPrimitive?.intOrNull ?: 0) == 1
                val songs =
                    listObj["List"]
                        ?.jsonArray
                        ?.mapNotNull { MusicApiService.parseSongFromElement(it) }
                        .orEmpty()
                when (type) {
                    1 -> {
                        unlistenedSongs = songs
                        hasMoreUnlistened = hasMore
                    }

                    2 -> {
                        listenedSongs = songs
                        hasMoreListened = hasMore
                    }
                }
            }

            ArtistListenDetail(
                listenedCount = listenedCnt,
                totalCount = totalCnt,
                percentText = percent,
                totalListenTime = totalListenTime,
                unlistenedSongs = unlistenedSongs,
                hasMoreUnlistened = hasMoreUnlistened,
                listenedSongs = listenedSongs,
                hasMoreListened = hasMoreListened,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getArtistListenDetail failed: singerMid=$singerMid", e)
            null
        }
    }

/**
 * 分页获取指定歌手听歌完成度下的未听（`type = 1`）或已听（`type = 2`）歌曲列表。
 */
suspend fun MusicApiService.getArtistListenSongList(
    singerMid: String,
    type: Int,
    offset: Int,
    pageSize: Int = 20,
): Pair<List<Song>, Boolean> =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank() || !UserSession.isLoggedIn) return@withContext emptyList<Song>() to false
        ensureMusicKeySafe()
        val payload =
            buildJsonObject {
                put("comm", buildSongListenComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", SONG_LISTEN_SRV_MODULE)
                        put("method", "GetListenSongList")
                        put(
                            "param",
                            buildJsonObject {
                                put("SingerMid", singerMid)
                                put("Type", type)
                                put("PageSize", pageSize)
                                put("Offset", offset)
                            },
                        )
                    },
                )
            }.toString()
        try {
            val resp = postGateway(payload)
            val reqObj = Json.parseToJsonElement(resp).jsonObject["req"]?.jsonObject ?: return@withContext emptyList<Song>() to false
            if (reqObj["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext emptyList<Song>() to false
            val listenList = reqObj["data"]?.jsonObject?.get("ListenList")?.jsonObject ?: return@withContext emptyList<Song>() to false
            val hasMore = (listenList["HasMore"]?.jsonPrimitive?.intOrNull ?: 0) == 1
            val songs =
                listenList["List"]
                    ?.jsonArray
                    ?.mapNotNull { MusicApiService.parseSongFromElement(it) }
                    .orEmpty()
            songs to hasMore
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistAlbum", "getArtistListenSongList failed: singerMid=$singerMid, type=$type", e)
            emptyList<Song>() to false
        }
    }
