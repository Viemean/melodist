package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.melodist.model.Album
import org.melodist.model.Artist
import org.melodist.model.Playlist
import org.melodist.model.Song
import org.melodist.model.UserSummary

/*
 * 搜索领域扩展：单曲、专辑、歌单检索
 */

/**
 * 搜索单曲 (search_type: 0)
 */
suspend fun MusicApiService.search(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): List<Song> =
    withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val escapedQuery = Json.encodeToString(query)
        val payload =
            """
            {
              "music.search.SearchCgiService": {
                "module": "music.search.SearchCgiService",
                "method": "DoSearchForQQMusicDesktop",
                "param": {
                  "query": $escapedQuery,
                  "page_num": $page,
                  "num_per_page": $pageSize,
                  "search_type": 0
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAg1Gateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val svc = root["music.search.SearchCgiService"]?.jsonObject
            val data = svc?.get("data")?.jsonObject
            val body = data?.get("body")?.jsonObject
            val songObj = body?.get("song")?.jsonObject
            val songList = songObj?.get("list")?.jsonArray ?: return@withContext emptyList()

            songList.mapNotNull { MusicApiService.parseSongFromElement(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiService", "search failed", e)
            emptyList()
        }
    }

/**
 * 搜索专辑 (search_type: 2)
 */
suspend fun MusicApiService.searchAlbums(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): List<Album> =
    withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val escapedQuery = Json.encodeToString(query)
        val payload =
            """
            {
              "music.search.SearchCgiService": {
                "module": "music.search.SearchCgiService",
                "method": "DoSearchForQQMusicDesktop",
                "param": {
                  "query": $escapedQuery,
                  "page_num": $page,
                  "num_per_page": $pageSize,
                  "search_type": 2
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAg1Gateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val svc = root["music.search.SearchCgiService"]?.jsonObject
            val data = svc?.get("data")?.jsonObject
            val body = data?.get("body")?.jsonObject
            val albumObj = body?.get("album")?.jsonObject
            val albumList = albumObj?.get("list")?.jsonArray ?: return@withContext emptyList()

            albumList.mapNotNull { element ->
                try {
                    val obj = element.jsonObject
                    val id = obj["albumID"]?.jsonPrimitive?.longOrNull ?: 0L
                    val mid = obj["albumMID"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (mid.isBlank()) return@mapNotNull null
                    val title = obj["albumName"]?.jsonPrimitive?.contentOrNull ?: ""
                    val artist =
                        obj["singerName"]?.jsonPrimitive?.contentOrNull
                            ?: obj["singer_list"]
                                ?.jsonArray
                                ?.firstOrNull()
                                ?.jsonObject
                                ?.get("name")
                                ?.jsonPrimitive
                                ?.contentOrNull
                            ?: ""
                    val pic = obj["albumPic"]?.jsonPrimitive?.contentOrNull ?: ""
                    val songCount = obj["song_count"]?.jsonPrimitive?.intOrNull ?: 0
                    Album(
                        id = id,
                        mid = mid,
                        title = title,
                        artist = artist,
                        songCount = songCount,
                        coverUrl = pic,
                    )
                } catch (_: Exception) {
                    null
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiService", "searchAlbums failed", e)
            emptyList()
        }
    }

/**
 * 搜索歌单 (search_type: 3)
 */
suspend fun MusicApiService.searchPlaylists(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): List<Playlist> =
    withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val escapedQuery = Json.encodeToString(query)
        val payload =
            """
            {
              "music.search.SearchCgiService": {
                "module": "music.search.SearchCgiService",
                "method": "DoSearchForQQMusicDesktop",
                "param": {
                  "query": $escapedQuery,
                  "page_num": $page,
                  "num_per_page": $pageSize,
                  "search_type": 3
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAg1Gateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val svc = root["music.search.SearchCgiService"]?.jsonObject
            val data = svc?.get("data")?.jsonObject
            val body = data?.get("body")?.jsonObject
            val songlistObj = body?.get("songlist")?.jsonObject
            val songlistArray = songlistObj?.get("list")?.jsonArray ?: return@withContext emptyList()

            songlistArray.mapNotNull { element ->
                try {
                    val obj = element.jsonObject
                    val dissid = obj["dissid"]?.jsonPrimitive?.contentOrNull ?: ""
                    val dissIdLong = dissid.toLongOrNull() ?: 0L
                    if (dissIdLong <= 0L && dissid.isBlank()) return@mapNotNull null
                    val name = obj["dissname"]?.jsonPrimitive?.contentOrNull ?: ""
                    val pic = obj["imgurl"]?.jsonPrimitive?.contentOrNull ?: ""
                    val songCount = obj["song_count"]?.jsonPrimitive?.intOrNull ?: 0
                    Playlist(
                        dirId = dissIdLong,
                        name = name,
                        songCount = songCount,
                        tid = dissIdLong,
                        isFav = true,
                        picUrl = pic,
                    )
                } catch (_: Exception) {
                    null
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiService", "searchAlbums failed", e)
            emptyList()
        }
    }

/**
 * 搜索歌手 (search_type: 1)
 */
suspend fun MusicApiService.searchArtists(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): List<Artist> =
    withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val escapedQuery = Json.encodeToString(query)
        val payload =
            """
            {
              "music.search.SearchCgiService": {
                "module": "music.search.SearchCgiService",
                "method": "DoSearchForQQMusicDesktop",
                "param": {
                  "query": $escapedQuery,
                  "page_num": $page,
                  "num_per_page": $pageSize,
                  "search_type": 1
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAg1Gateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val svc = root["music.search.SearchCgiService"]?.jsonObject
            val data = svc?.get("data")?.jsonObject
            val body = data?.get("body")?.jsonObject
            val singerObj = body?.get("singer")?.jsonObject
            val singerList = singerObj?.get("list")?.jsonArray ?: return@withContext emptyList()

            singerList.mapNotNull { element ->
                try {
                    val obj = element.jsonObject
                    val mid = obj["singerMID"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (mid.isBlank()) return@mapNotNull null
                    val id = obj["singerID"]?.jsonPrimitive?.longOrNull ?: 0L
                    val name = obj["singerName"]?.jsonPrimitive?.contentOrNull ?: ""
                    val pic = obj["singerPic"]?.jsonPrimitive?.contentOrNull ?: ""
                    val songNum = obj["songNum"]?.jsonPrimitive?.intOrNull ?: 0
                    val albumNum = obj["albumNum"]?.jsonPrimitive?.intOrNull ?: 0
                    Artist(
                        id = id,
                        mid = mid,
                        name = name,
                        avatarUrl = pic,
                        songCount = songNum,
                        albumCount = albumNum,
                    )
                } catch (_: Exception) {
                    null
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiService", "searchAlbums failed", e)
            emptyList()
        }
    }

/**
 * 获取搜索输入实时联想建议列表 (SmartBox)
 */
suspend fun MusicApiService.getSearchSuggestions(query: String): List<String> =
    withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val escapedQuery = Json.encodeToString(trimmed)
        val payload =
            """
            {
              "comm": {
                "ct": 24,
                "cv": 0
              },
              "req_0": {
                "module": "music.smartboxCgi.SmartBoxCgi",
                "method": "GetSmartBoxResult",
                "param": {
                  "search_id": "${System.currentTimeMillis()}",
                  "query": $escapedQuery,
                  "num_per_page": 0,
                  "page_idx": 0
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val items =
                root["req_0"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("items")
                    ?.jsonArray
                    ?: return@withContext emptyList()

            items
                .mapNotNull { element ->
                    (element as? JsonObject)
                        ?.get("hint")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                }.distinct()
                .take(10)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

/**
 * 搜索用户 (search_type: 8)
 */
suspend fun MusicApiService.searchUsers(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): List<UserSummary> =
    withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val escapedQuery = Json.encodeToString(query)
        val payload =
            """
            {
              "music.search.SearchCgiService": {
                "module": "music.search.SearchCgiService",
                "method": "DoSearchForQQMusicDesktop",
                "param": {
                  "query": $escapedQuery,
                  "page_num": $page,
                  "num_per_page": $pageSize,
                  "search_type": 8
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAg1Gateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val userList =
                root["music.search.SearchCgiService"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("body")
                    ?.jsonObject
                    ?.get("user")
                    ?.jsonObject
                    ?.get("list")
                    ?.jsonArray ?: return@withContext emptyList()

            userList.mapNotNull { element ->
                val obj = element.jsonObject
                val name = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val encryptUin = obj["encrypt_uin"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val uin = obj["uin"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (name.isBlank() || (encryptUin.isBlank() && uin.isBlank())) {
                    return@mapNotNull null
                }
                val avatarUrl =
                    obj["docid_pic"]?.jsonPrimitive?.contentOrNull
                        ?: obj["headurl"]?.jsonPrimitive?.contentOrNull
                        ?: obj["pic"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                UserSummary(
                    name = name,
                    encryptUin = encryptUin,
                    uin = uin,
                    avatarUrl = avatarUrl,
                    fansNum = obj["fans_num"]?.jsonPrimitive?.intOrNull ?: 0,
                    playlistCount = obj["diss_num"]?.jsonPrimitive?.intOrNull ?: 0,
                    isMyself = obj["is_myself"]?.jsonPrimitive?.booleanOrNull ?: false,
                    identify = obj["identify_title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

/**
 * 通过 songMid 或 songId 获取单曲详情（用于音乐分享链接直达播放）。
 */
suspend fun MusicApiService.getSongDetail(
    songMid: String = "",
    songId: Long = 0L,
): Song? =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank() && songId <= 0L) return@withContext null
        val paramJson =
            if (songMid.isNotBlank()) {
                """{"song_mid": ${Json.encodeToString(songMid)}}"""
            } else {
                """{"song_id": $songId}"""
            }
        val payload =
            """
            {
              "comm": { "ct": 24, "cv": 0 },
              "songinfo": {
                "module": "music.pf_song_detail_svr",
                "method": "get_song_detail_yqq",
                "param": $paramJson
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val data = root["songinfo"]?.jsonObject?.get("data")?.jsonObject ?: return@withContext null
            val trackInfo = data["track_info"]?.jsonObject ?: return@withContext null
            MusicApiService.parseSongFromElement(trackInfo)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

/**
 * 展开 `c6.y.qq.com` 分享短链并返回重定向目标 URL。
 */
suspend fun MusicApiService.resolveShortShareLink(shortUrl: String): String? =
    withContext(Dispatchers.IO) {
        if (shortUrl.isBlank()) return@withContext null
        try {
            val noRedirectClient =
                client
                    .newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build()
            val req =
                okhttp3.Request
                    .Builder()
                    .url(shortUrl)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 16; Melodist) AppleWebKit/537.36")
                    .get()
                    .build()
            noRedirectClient.newCall(req).execute().use { resp ->
                resp.header("Location")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }
