package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.melodist.model.FavoriteSongsResult
import org.melodist.model.Playlist
import org.melodist.model.PlaylistDetailResult
import org.melodist.model.Song

/**
 * 歌单生命周期与资产管理扩展
 */

private val EXPIRED_AUTH_CODES = setOf(1000, 2000, 104400, 104401)

suspend fun MusicApiService.getFavoriteSongsDetail(
    page: Int = 1,
    pageSize: Int = 50,
): FavoriteSongsResult =
    withContext(Dispatchers.IO) {
        ensureMusicKeySafe()

        var uin = UserSession.profile.uin.ifBlank { "0" }
        var authst = UserSession.profile.musicKey

        fun buildFavPayload(
            u: String,
            a: String,
        ) = """
            {
              "comm": { "uin": "$u", "format": "json", "ct": 19, "cv": 1, "authst": "$a" },
              "req_fav": {
                "module": "music.musicasset.PlaylistDetailRead",
                "method": "GetUniformSongDetailInfo",
                "param": { "uin": "$u", "dirid": 201, "bPaged": true, "offset": ${(page - 1) * pageSize}, "size": $pageSize }
              }
            }
            """.trimIndent()

        try {
            var respJson = postGateway(buildFavPayload(uin, authst))
            var root = Json.parseToJsonElement(respJson).jsonObject

            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val favCode =
                root["req_fav"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0

            if (rootCode in EXPIRED_AUTH_CODES || favCode in EXPIRED_AUTH_CODES) {
                ApiLogger.i("MusicApiPlaylist", "getFavoriteSongsDetail: token expired, refreshing...")
                if (loginApiService.forceRefreshMusicKey()) {
                    uin = UserSession.profile.uin.ifBlank { "0" }
                    authst = UserSession.profile.musicKey
                    respJson = postGateway(buildFavPayload(uin, authst))
                    root = Json.parseToJsonElement(respJson).jsonObject
                }
            }

            val dataObj =
                root["req_fav"]?.jsonObject?.get("data")?.jsonObject ?: return@withContext FavoriteSongsResult(emptyList(), 0, false)

            val total =
                dataObj["total"]?.jsonPrimitive?.intOrNull
                    ?: dataObj["total_song_num"]?.jsonPrimitive?.intOrNull ?: 0
            val hasMore =
                dataObj["hasmore"]?.jsonPrimitive?.intOrNull == 1 ||
                    dataObj["hasmore"]?.jsonPrimitive?.booleanOrNull == true

            val songArray = dataObj["list"]?.jsonArray ?: return@withContext FavoriteSongsResult(emptyList(), total, false)
            val songs = songArray.mapNotNull { MusicApiService.parseSongFromElement(it) }

            val resolvedHasMore = songs.isNotEmpty() && (hasMore || (total > 0 && (page - 1) * pageSize + songs.size < total))
            FavoriteSongsResult(songs, total, resolvedHasMore)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "getFavoriteSongsDetail failed", e)
            FavoriteSongsResult(emptyList(), 0, false)
        }
    }

/**
 * 获取当前登录用户的自建歌单与收藏歌单列表。
 *
 * @param excludeMyFavorite 是否在自建歌单中过滤系统默认的“我喜欢”歌单（dirId 为 201）
 * @return 用户歌单列表；未登录或请求失败时返回空列表
 */
suspend fun MusicApiService.getPlaylists(excludeMyFavorite: Boolean = true): List<Playlist> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext emptyList()
        ensureMusicKeySafe()

        var uin = UserSession.profile.uin.ifBlank { "0" }

        fun buildPlaylistsPayload(u: String) =
            """
            {
              "comm": { "uin": "$u", "format": "json", "ct": 19, "cv": 1, "authst": "" },
              "self_playlists": { "module": "music.musicasset.PlaylistBaseRead", "method": "GetPlaylistByUin", "param": { "uin": "$u" } },
              "fav_playlists": { "module": "music.musicasset.PlaylistFavRead", "method": "GetPlaylistFavInfo", "param": { "uin": "$u" } }
            }
            """.trimIndent()

        try {
            var respJson = postGateway(buildPlaylistsPayload(uin))
            var root = Json.parseToJsonElement(respJson).jsonObject

            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val selfCode =
                root["self_playlists"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0
            val favCode =
                root["fav_playlists"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0

            if (rootCode in EXPIRED_AUTH_CODES || selfCode in EXPIRED_AUTH_CODES || favCode in EXPIRED_AUTH_CODES) {
                ApiLogger.i("MusicApiPlaylist", "getPlaylists: token expired, refreshing...")
                if (loginApiService.forceRefreshMusicKey()) {
                    uin = UserSession.profile.uin.ifBlank { "0" }
                    respJson = postGateway(buildPlaylistsPayload(uin))
                    root = Json.parseToJsonElement(respJson).jsonObject
                }
            }

            val result = mutableListOf<Playlist>()

            // 自建歌单
            val selfList =
                root["self_playlists"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("v_playlist")
                    ?.jsonArray
            if (selfList != null) {
                for (elem in selfList) {
                    val obj = elem.jsonObject
                    val dirId =
                        obj["dirid"]?.jsonPrimitive?.longOrNull
                            ?: obj["dirId"]?.jsonPrimitive?.longOrNull ?: continue
                    val name =
                        obj["title"]?.jsonPrimitive?.contentOrNull
                            ?: obj["name"]?.jsonPrimitive?.contentOrNull
                            ?: obj["dirName"]?.jsonPrimitive?.contentOrNull ?: "未命名歌单"
                    val songCount =
                        obj["songnum"]?.jsonPrimitive?.intOrNull
                            ?: obj["songNum"]?.jsonPrimitive?.intOrNull ?: 0
                    val pic =
                        obj["picUrl"]?.jsonPrimitive?.contentOrNull
                            ?: obj["logo"]?.jsonPrimitive?.contentOrNull
                            ?: obj["pic"]?.jsonPrimitive?.contentOrNull.orEmpty()

                    val tid =
                        obj["tid"]?.jsonPrimitive?.longOrNull
                            ?: obj["dissid"]?.jsonPrimitive?.longOrNull
                            ?: obj["dissId"]?.jsonPrimitive?.longOrNull ?: 0L

                    val dirShow =
                        obj["dirShow"]?.jsonPrimitive?.intOrNull
                            ?: obj["dir_show"]?.jsonPrimitive?.intOrNull ?: 1

                    val desc =
                        obj["dirDesc"]?.jsonPrimitive?.contentOrNull
                            ?: obj["desc"]?.jsonPrimitive?.contentOrNull
                            ?: obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()

                    val creator =
                        obj["creator"]
                            ?.jsonObject
                            ?.get("nick")
                            ?.jsonPrimitive
                            ?.contentOrNull
                            ?: obj["nickname"]?.jsonPrimitive?.contentOrNull
                            ?: obj["host_nick"]?.jsonPrimitive?.contentOrNull
                            ?: UserSession.profile.nick

                    val item =
                        Playlist(
                            dirId = dirId,
                            name = name,
                            songCount = songCount,
                            tid = tid,
                            isFav = false,
                            picUrl = pic,
                            description = desc,
                            dirShow = dirShow,
                            creator = creator,
                        )
                    if (excludeMyFavorite && item.isMyFavorite) {
                        continue
                    }
                    result.add(item)
                }
            }

            // 外部收藏歌单
            val favList =
                root["fav_playlists"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("v_list")
                    ?.jsonArray
            if (favList != null) {
                for (elem in favList) {
                    val obj = elem.jsonObject
                    val tid =
                        obj["tid"]?.jsonPrimitive?.longOrNull
                            ?: obj["id"]?.jsonPrimitive?.longOrNull ?: 0L
                    val dirId =
                        obj["dirid"]?.jsonPrimitive?.longOrNull
                            ?: obj["dirId"]?.jsonPrimitive?.longOrNull ?: tid
                    val name =
                        obj["title"]?.jsonPrimitive?.contentOrNull
                            ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: "收藏歌单"
                    val songCount =
                        obj["songnum"]?.jsonPrimitive?.intOrNull
                            ?: obj["songNum"]?.jsonPrimitive?.intOrNull ?: 0
                    val pic =
                        obj["logo"]?.jsonPrimitive?.contentOrNull
                            ?: obj["picUrl"]?.jsonPrimitive?.contentOrNull
                            ?: obj["pic"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val desc =
                        obj["desc"]?.jsonPrimitive?.contentOrNull
                            ?: obj["dirDesc"]?.jsonPrimitive?.contentOrNull
                            ?: obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val creator =
                        obj["creator"]
                            ?.jsonObject
                            ?.get("nick")
                            ?.jsonPrimitive
                            ?.contentOrNull
                            ?: obj["nickname"]?.jsonPrimitive?.contentOrNull
                            ?: obj["host_nick"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val playCount = obj["listennum"]?.jsonPrimitive?.longOrNull ?: 0L
                    val favCount =
                        obj["ordernum"]?.jsonPrimitive?.longOrNull
                            ?: obj["favnum"]?.jsonPrimitive?.longOrNull ?: 0L

                    val item =
                        Playlist(
                            dirId = dirId,
                            name = name,
                            songCount = songCount,
                            tid = tid,
                            isFav = true,
                            picUrl = pic,
                            description = desc,
                            creator = creator,
                            playCount = playCount,
                            favCount = favCount,
                        )
                    if (excludeMyFavorite && item.isMyFavorite) {
                        continue
                    }
                    result.add(item)
                }
            }

            result
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "getPlaylists failed", e)
            emptyList()
        }
    }

/**
 * 分页获取指定歌单内的歌曲列表。
 *
 * @param playlist 目标歌单模型
 * @param page 分页页码，从 1 起始
 * @param pageSize 每页拉取歌曲数量，默认 50
 * @return 歌单内的歌曲列表；请求失败或越界时返回空列表
 */
suspend fun MusicApiService.getPlaylistSongs(
    playlist: Playlist,
    page: Int = 1,
    pageSize: Int = 50,
): List<Song> = getPlaylistSongs(playlist.dirId, playlist.tid, playlist.isFav, page, pageSize, playlist.ownerUin)

/**
 * 分页获取指定目录或外部歌单 ID 下的歌曲列表。
 *
 * @param dirId 歌单本地/自建目录 ID
 * @param tid 收藏歌单的外部 DissId，为 0 时回退使用 `dirId`
 * @param isFav 是否为第三方收藏歌单
 * @param page 分页页码，从 1 起始
 * @param pageSize 每页拉取歌曲数量，默认 50
 * @return 歌单内的歌曲列表；请求失败时返回空列表
 */
suspend fun MusicApiService.getPlaylistSongs(
    dirId: Long,
    tid: Long = 0L,
    isFav: Boolean = false,
    page: Int = 1,
    pageSize: Int = 50,
    ownerUin: Long = 0L,
): List<Song> =
    withContext(Dispatchers.IO) {
        if (ownerUin <= 0L) {
            ensureMusicKeySafe()
        }

        val uin = if (ownerUin > 0L) ownerUin.toString() else UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey

        if (((!isFav || dirId == 201L || ownerUin > 0L) && dirId > 0L && tid <= 0L) || (!isFav && dirId > 0L)) {
            // 自建歌单、他人公开自建歌单或我喜欢
            val payload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 19, "cv": 1, "authst": "" },
                  "req_songs": {
                    "module": "music.musicasset.PlaylistDetailRead",
                    "method": "GetUniformSongDetailInfo",
                    "param": { "uin": "$uin", "dirid": $dirId, "bPaged": true, "offset": ${(page - 1) * pageSize}, "size": $pageSize }
                  }
                }
                """.trimIndent()

            try {
                val respJson = postGateway(payload)
                val root = Json.parseToJsonElement(respJson).jsonObject
                val list =
                    root["req_songs"]
                        ?.jsonObject
                        ?.get("data")
                        ?.jsonObject
                        ?.get("list")
                        ?.jsonArray ?: return@withContext emptyList()
                list.mapNotNull { MusicApiService.parseSongFromElement(it) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiPlaylist", "getPlaylistSongs (dirid) failed: dirId=$dirId, tid=$tid", e)
                emptyList()
            }
        } else {
            val dissId = if (tid > 0L) tid else dirId
            val payload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 20, "cv": 1770, "platform": "wk_v17", "authst": "$authst" },
                  "req_diss": {
                    "module": "music.srfDissInfo.aiDissInfo",
                    "method": "uniform_get_Dissinfo",
                    "param": { "disstid": $dissId, "userinfo": 1, "tag": 1, "orderlist": 1, "song_begin": ${(page - 1) * pageSize}, "song_num": $pageSize }
                  }
                }
                """.trimIndent()

            try {
                val respJson = postGateway(payload)
                val root = Json.parseToJsonElement(respJson).jsonObject
                val songList =
                    root["req_diss"]
                        ?.jsonObject
                        ?.get("data")
                        ?.jsonObject
                        ?.get("songlist")
                        ?.jsonArray ?: return@withContext emptyList()
                songList.mapNotNull { MusicApiService.parseSongFromElement(it) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiPlaylist", "getPlaylistSongs (uniform) failed: dirId=$dirId, tid=$tid", e)
                emptyList()
            }
        }
    }

/**
 * 获取歌单完整详情及元数据（包含歌曲列表、作者、标签、播放量、收藏量及简介）。
 *
 * @param dirId 歌单本地目录标识 ID
 * @param tid 歌单全局唯一 TID
 * @param isFav 是否属于收藏歌单
 * @param page 分页页码
 * @param pageSize 分页大小
 * @return 包含歌单元数据与单曲列表的 [PlaylistDetailResult]，失败或异常返回 null
 */
suspend fun MusicApiService.getPlaylistDetail(
    dirId: Long,
    tid: Long,
    isFav: Boolean = false,
    page: Int = 1,
    pageSize: Int = 100,
    ownerUin: Long = 0L,
): PlaylistDetailResult? =
    withContext(Dispatchers.IO) {
        if (ownerUin <= 0L) {
            ensureMusicKeySafe()
        }

        val uin = if (ownerUin > 0L) ownerUin.toString() else UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey

        if (!isFav && tid <= 0L) {
            val payload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 19, "cv": 1, "authst": "" },
                  "req_songs": {
                    "module": "music.musicasset.PlaylistDetailRead",
                    "method": "GetUniformSongDetailInfo",
                    "param": { "uin": "$uin", "dirid": $dirId, "bPaged": true, "offset": ${(page - 1) * pageSize}, "size": $pageSize }
                  }
                }
                """.trimIndent()
            try {
                val respJson = postGateway(payload)
                val root = Json.parseToJsonElement(respJson).jsonObject
                val reqSongs = root["req_songs"]?.jsonObject ?: return@withContext null
                val code = reqSongs["code"]?.jsonPrimitive?.intOrNull ?: -1
                if (code != 0) {
                    return@withContext null
                }
                val data = reqSongs["data"]?.jsonObject ?: return@withContext null
                val list = data["list"]?.jsonArray.orEmpty()
                val songs = list.mapNotNull { MusicApiService.parseSongFromElement(it) }
                val totalSongNum =
                    data["total_song_num"]?.jsonPrimitive?.intOrNull
                        ?: data["total"]?.jsonPrimitive?.intOrNull
                        ?: data["song_cnt"]?.jsonPrimitive?.intOrNull
                        ?: songs.size
                val dirinfo = data["dirinfo"]?.jsonObject
                val name =
                    dirinfo?.get("title")?.jsonPrimitive?.contentOrNull
                        ?: dirinfo
                            ?.get("dirname")
                            ?.jsonPrimitive
                            ?.contentOrNull
                            .orEmpty()
                val desc =
                    dirinfo
                        ?.get("desc")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val picUrl =
                    dirinfo
                        ?.get("picurl")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()

                val playlist =
                    Playlist(
                        dirId = dirId,
                        name = name,
                        songCount = totalSongNum,
                        tid = tid,
                        isFav = false,
                        picUrl = picUrl,
                        description = desc,
                        ownerUin = ownerUin,
                    )
                PlaylistDetailResult(playlist = playlist, songs = songs, totalSongNum = totalSongNum)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiPlaylist", "getPlaylistDetail (dirId) failed: dirId=$dirId", e)
                null
            }
        } else {
            val dissId = if (tid > 0L) tid else dirId
            val payload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 20, "cv": 1770, "platform": "wk_v17", "authst": "$authst" },
                  "req_diss": {
                    "module": "music.srfDissInfo.aiDissInfo",
                    "method": "uniform_get_Dissinfo",
                    "param": { "disstid": $dissId, "userinfo": 1, "tag": 1, "orderlist": 1, "song_begin": ${(page - 1) * pageSize}, "song_num": $pageSize }
                  }
                }
                """.trimIndent()

            try {
                val respJson = postGateway(payload)
                val root = Json.parseToJsonElement(respJson).jsonObject
                val reqDiss = root["req_diss"]?.jsonObject ?: return@withContext null
                val code = reqDiss["code"]?.jsonPrimitive?.intOrNull ?: -1
                if (code != 0) {
                    return@withContext null
                }
                val reqDissData = reqDiss["data"]?.jsonObject ?: return@withContext null
                val dirinfo = reqDissData.get("dirinfo")?.jsonObject
                val title =
                    dirinfo
                        ?.get("title")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val desc =
                    dirinfo
                        ?.get("desc")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val picurl =
                    dirinfo
                        ?.get("picurl")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val creator =
                    dirinfo
                        ?.get("creator")
                        ?.jsonObject
                        ?.get("nick")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?: dirinfo
                            ?.get("host_nick")
                            ?.jsonPrimitive
                            ?.contentOrNull
                            .orEmpty()
                val tags =
                    dirinfo
                        ?.get("tag")
                        ?.jsonArray
                        ?.mapNotNull {
                            it.jsonObject["name"]?.jsonPrimitive?.contentOrNull
                        }.orEmpty()
                val playCount = dirinfo?.get("listennum")?.jsonPrimitive?.longOrNull ?: 0L
                val favCount = dirinfo?.get("ordernum")?.jsonPrimitive?.longOrNull ?: 0L
                val totalSongNum =
                    reqDissData["total_song_num"]?.jsonPrimitive?.intOrNull
                        ?: dirinfo?.get("songnum")?.jsonPrimitive?.intOrNull
                        ?: 0

                val songList =
                    reqDissData["songlist"]
                        ?.jsonArray
                        ?.mapNotNull { MusicApiService.parseSongFromElement(it) }
                        .orEmpty()

                val playlist =
                    Playlist(
                        dirId = dirId,
                        name = title,
                        songCount = if (totalSongNum > 0) totalSongNum else songList.size,
                        tid = dissId,
                        isFav = isFav,
                        picUrl = picurl,
                        description = desc,
                        creator = creator,
                        tags = tags,
                        playCount = playCount,
                        favCount = favCount,
                        ownerUin = ownerUin,
                    )

                PlaylistDetailResult(
                    playlist = playlist,
                    songs = songList,
                    totalSongNum = totalSongNum,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiPlaylist", "getPlaylistDetail failed: dirId=$dirId, tid=$tid", e)
                null
            }
        }
    }

/**
 * 通过数字 QQ 号获取该用户的公开歌单列表。
 */
suspend fun MusicApiService.getUserPlaylistsByUin(uin: Long): List<Playlist> =
    withContext(Dispatchers.IO) {
        if (uin <= 0L) return@withContext emptyList()
        val commUin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": { "uin": "$commUin", "format": "json", "ct": 19, "cv": 1, "authst": "" },
              "user_playlists": {
                "module": "music.musicasset.PlaylistBaseRead",
                "method": "GetPlaylistByUin",
                "param": { "uin": "$uin" }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val arr =
                root["user_playlists"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("v_playlist")
                    ?.jsonArray ?: return@withContext emptyList()

            arr.mapNotNull { element ->
                val obj = element.jsonObject
                val dirId = obj["dirId"]?.jsonPrimitive?.longOrNull ?: 0L
                if (dirId <= 0L) return@mapNotNull null
                val rawName = obj["dirName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name =
                    when {
                        dirId == 201L && rawName.isBlank() -> "我喜欢"
                        rawName.isBlank() -> "未命名歌单"
                        else -> rawName
                    }
                val count = obj["songNum"]?.jsonPrimitive?.intOrNull ?: 0
                val tid = obj["tid"]?.jsonPrimitive?.longOrNull ?: 0L
                val picUrl = obj["picUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
                Playlist(
                    dirId = dirId,
                    name = name,
                    songCount = count,
                    tid = tid,
                    isFav = false,
                    picUrl = picUrl,
                    ownerUin = uin,
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "getUserPlaylistsByUin failed: uin=$uin", e)
            emptyList()
        }
    }

/**
 * 通过 encryptUin 获取用户公开歌单列表。
 */
suspend fun MusicApiService.getUserPlaylistsByEuin(encryptUin: String): List<Playlist> =
    withContext(Dispatchers.IO) {
        if (encryptUin.isBlank()) return@withContext emptyList()
        val escapedEuin = Json.encodeToString(encryptUin)
        val payload =
            """
            {
              "req": {
                "module": "music.UnifiedHomepage.UnifiedHomepageSrv",
                "method": "GetHomepageTabDetail",
                "param": {
                  "uin": $escapedEuin,
                  "IsQueryTabDetail": 1,
                  "TabID": "disc",
                  "PageNum": 0,
                  "PageSize": 30,
                  "Order": 0
                }
              }
            }
            """.trimIndent()
        try {
            val respJson = postAg1Gateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val reqObj = root["req"]?.jsonObject ?: return@withContext emptyList()
            if (reqObj["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext emptyList()
            val listArray =
                reqObj["data"]
                    ?.jsonObject
                    ?.get("DiscTab")
                    ?.jsonObject
                    ?.get("List")
                    ?.jsonArray ?: return@withContext emptyList()
            listArray.mapNotNull { element ->
                val item = element.jsonObject
                val dissid = item["Dissid"]?.jsonPrimitive?.longOrNull ?: 0L
                if (dissid <= 0L) return@mapNotNull null
                val title = item["Title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "歌单 $dissid"
                val pic = item["Picurl"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val subtitle = item["Subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val count =
                    Regex("""^\s*(\d+)""")
                        .find(subtitle)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toIntOrNull() ?: 0
                Playlist(
                    dirId = dissid,
                    name = title,
                    songCount = count,
                    tid = dissid,
                    isFav = true,
                    picUrl = pic,
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "getUserPlaylistsByEuin failed", e)
            emptyList()
        }
    }
