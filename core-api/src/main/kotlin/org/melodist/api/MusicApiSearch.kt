package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.melodist.model.Album
import org.melodist.model.Artist
import org.melodist.model.Playlist
import org.melodist.model.SmartBoxDirectItem
import org.melodist.model.SmartBoxDirectType
import org.melodist.model.SmartBoxHintItem
import org.melodist.model.SmartBoxResult
import org.melodist.model.Song
import org.melodist.model.SongSearchItem
import org.melodist.model.SongSearchPageResult
import org.melodist.model.UserSummary

/*
 * 搜索领域扩展：基于 DoSearchForQQMusicMobile 的单曲、歌词、歌手内、专辑、歌单、歌手与用户检索
 */

private const val SEARCH_MODULE = "music.search.SearchCgiService"
private const val SEARCH_METHOD_MOBILE = "DoSearchForQQMusicMobile"
private const val SEARCH_METHOD_DESKTOP = "DoSearchForQQMusicDesktop"
private val HIGHLIGHT_TAG_REGEX = Regex("""</?em>""", RegexOption.IGNORE_CASE)

private fun stripSearchHighlight(raw: String): String =
    if (raw.contains('<')) {
        raw.replace(HIGHLIGHT_TAG_REGEX, "")
    } else {
        raw
    }

private suspend fun MusicApiService.executeMobileSearch(param: JsonObject): JsonObject? {
    val payload =
        buildJsonObject {
            put(
                SEARCH_MODULE,
                buildJsonObject {
                    put("module", SEARCH_MODULE)
                    put("method", SEARCH_METHOD_MOBILE)
                    put("param", param)
                },
            )
        }.toString()
    val respJson = postAg1Gateway(payload)
    val root = Json.parseToJsonElement(respJson).jsonObject
    val svc = root[SEARCH_MODULE]?.jsonObject ?: return null
    if ((svc["code"]?.jsonPrimitive?.intOrNull ?: -1) != 0) return null
    return svc["data"]?.jsonObject
}

/**
 * 解析 `DoSearchForQQMusicMobile` 单曲/歌词/歌手内搜索响应（含纠错词与同曲多版本折叠）。
 */
internal fun parseMobileSongSearchData(
    data: JsonObject?,
    pageSize: Int,
): SongSearchPageResult {
    if (data == null) return SongSearchPageResult()
    val meta = data["meta"]?.jsonObject
    val body = data["body"]?.jsonObject ?: return SongSearchPageResult()
    val nextPage = meta?.get("nextpage")?.jsonPrimitive?.intOrNull
    val songList =
        (body["item_song"] as? JsonArray)
            ?: body["song"]?.jsonObject?.get("list")?.jsonArray
            ?: return SongSearchPageResult()

    val correctedQuery =
        (body["qc"] as? JsonArray)
            ?.firstOrNull()
            ?.let { it as? JsonObject }
            ?.get("word")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull
            ?.let(::stripSearchHighlight)
            ?.trim()
            .orEmpty()

    val items =
        songList.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val mainSong = MusicApiService.parseSongFromElement(obj) ?: return@mapNotNull null
            val matchedLyric =
                obj["lyric"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.let(::stripSearchHighlight)
                    ?.trim()
                    .orEmpty()
            val otherVersions =
                (obj["grp"] as? JsonArray)
                    ?.mapNotNull { grpEl -> MusicApiService.parseSongFromElement(grpEl) }
                    ?.filter { it.songMid != mainSong.songMid }
                    .orEmpty()
            SongSearchItem(
                song = mainSong,
                matchedLyric = matchedLyric,
                otherVersions = otherVersions,
            )
        }

    val hasMore =
        when {
            items.isEmpty() -> false
            nextPage != null -> nextPage != -1
            else -> items.size >= pageSize
        }

    return SongSearchPageResult(
        items = items,
        correctedQuery = correctedQuery,
        hasMore = hasMore,
    )
}

private suspend fun MusicApiService.executeDesktopSongSearch(
    query: String,
    page: Int,
    pageSize: Int,
    disableCorrection: Boolean = false,
): SongSearchPageResult {
    val payload =
        buildJsonObject {
            put(
                SEARCH_MODULE,
                buildJsonObject {
                    put("module", SEARCH_MODULE)
                    put("method", SEARCH_METHOD_DESKTOP)
                    put(
                        "param",
                        buildJsonObject {
                            put("query", query)
                            put("page_num", page)
                            put("num_per_page", pageSize)
                            put("search_type", 0)
                            put("grp", 1)
                            put("highlight", 0)
                            put("nqc_flag", if (disableCorrection) 1 else 0)
                        },
                    )
                },
            )
        }.toString()
    val respJson = postAg1Gateway(payload)
    val root = Json.parseToJsonElement(respJson).jsonObject
    val svc = root[SEARCH_MODULE] as? JsonObject ?: return SongSearchPageResult()
    if (((svc["code"] as? JsonPrimitive)?.intOrNull ?: -1) != 0) return SongSearchPageResult()
    return parseMobileSongSearchData(svc["data"] as? JsonObject, pageSize)
}

/**
 * 搜索单曲并保留拼写纠错词与同曲多版本折叠信息 (search_type: 0)
 */
suspend fun MusicApiService.searchSongsDetailed(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
    disableCorrection: Boolean = false,
): SongSearchPageResult =
    withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext SongSearchPageResult()
        val param =
            buildJsonObject {
                put("query", query)
                put("page_num", page)
                put("num_per_page", pageSize)
                put("search_type", 0)
                put("grp", 1)
                put("highlight", 0)
                put("nqc_flag", if (disableCorrection) 1 else 0)
            }
        var mobileResult: SongSearchPageResult? = null
        var mobileSucceeded = false
        try {
            val data = executeMobileSearch(param)
            if (data != null) {
                mobileSucceeded = true
                mobileResult = parseMobileSongSearchData(data, pageSize)
                if (mobileResult.items.isNotEmpty() || page > 1 || disableCorrection || mobileResult.correctedQuery.isNotBlank()) {
                    return@withContext mobileResult
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiSearch", "searchSongsDetailed mobile failed, falling back to desktop", e)
        }
        try {
            val desktop = executeDesktopSongSearch(query, page, pageSize, disableCorrection)
            if (desktop.items.isNotEmpty() || !mobileSucceeded) desktop else (mobileResult ?: desktop)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiSearch", "searchSongsDetailed desktop fallback failed", e)
            mobileResult ?: SongSearchPageResult()
        }
    }

/**
 * 搜索单曲 (search_type: 0)
 */
suspend fun MusicApiService.search(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): List<Song> = searchSongsDetailed(query = query, page = page, pageSize = pageSize).items.map { it.song }

/**
 * 按歌词搜索单曲 (search_type: 7)
 */
suspend fun MusicApiService.searchLyrics(
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): SongSearchPageResult =
    withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext SongSearchPageResult()
        val param =
            buildJsonObject {
                put("query", query)
                put("page_num", page)
                put("num_per_page", pageSize)
                put("search_type", 7)
                put("grp", 1)
                put("highlight", 0)
                put("nqc_flag", 0)
            }
        try {
            val data = executeMobileSearch(param)
            parseMobileSongSearchData(data, pageSize)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiSearch", "searchLyrics failed", e)
            SongSearchPageResult()
        }
    }

/**
 * 在指定歌手曲库内搜索单曲 (search_type: 0 + singer_id)
 */
suspend fun MusicApiService.searchArtistSongs(
    singerId: Long,
    query: String,
    page: Int = 1,
    pageSize: Int = 30,
): SongSearchPageResult =
    withContext(Dispatchers.IO) {
        if (singerId <= 0L || query.isBlank()) return@withContext SongSearchPageResult()
        val param =
            buildJsonObject {
                put("query", query)
                put("singer_id", singerId)
                put("page_num", page)
                put("num_per_page", pageSize)
                put("search_type", 0)
                put("grp", 1)
                put("highlight", 0)
                put("custom_flags", buildJsonObject { put("need_audiotrack", 0) })
            }
        try {
            val data = executeMobileSearch(param)
            parseMobileSongSearchData(data, pageSize)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiSearch", "searchArtistSongs failed: singerId=$singerId", e)
            SongSearchPageResult()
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
        val param =
            buildJsonObject {
                put("query", query)
                put("page_num", page)
                put("num_per_page", pageSize)
                put("search_type", 2)
                put("highlight", 0)
            }

        try {
            val body = executeMobileSearch(param)?.get("body")?.jsonObject ?: return@withContext emptyList()
            val albumList =
                (body["item_album"] as? JsonArray)
                    ?: body["album"]?.jsonObject?.get("list")?.jsonArray
                    ?: return@withContext emptyList()

            albumList.mapNotNull { element ->
                try {
                    val obj = element.jsonObject
                    val id =
                        obj["id"]?.jsonPrimitive?.longOrNull
                            ?: obj["albumID"]?.jsonPrimitive?.longOrNull
                            ?: 0L
                    val mid =
                        obj["albummid"]?.jsonPrimitive?.contentOrNull
                            ?: obj["albumMID"]?.jsonPrimitive?.contentOrNull
                            ?: ""
                    if (mid.isBlank()) return@mapNotNull null
                    val title =
                        (
                            obj["name"]?.jsonPrimitive?.contentOrNull
                                ?: obj["albumName"]?.jsonPrimitive?.contentOrNull
                                ?: ""
                        ).let(::stripSearchHighlight)
                    val artist =
                        (
                            obj["singer"]?.jsonPrimitive?.contentOrNull
                                ?: obj["singerName"]?.jsonPrimitive?.contentOrNull
                                ?: obj["singer_list"]
                                    ?.jsonArray
                                    ?.firstOrNull()
                                    ?.jsonObject
                                    ?.get("name")
                                    ?.jsonPrimitive
                                    ?.contentOrNull
                                ?: ""
                        ).let(::stripSearchHighlight)
                    val pic =
                        obj["pic"]?.jsonPrimitive?.contentOrNull
                            ?: obj["albumPic"]?.jsonPrimitive?.contentOrNull
                            ?: ""
                    val songCount =
                        obj["song_num"]?.jsonPrimitive?.intOrNull
                            ?: obj["song_count"]?.jsonPrimitive?.intOrNull
                            ?: 0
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
            ApiLogger.w("MusicApiSearch", "searchAlbums failed", e)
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
        val param =
            buildJsonObject {
                put("query", query)
                put("page_num", page)
                put("num_per_page", pageSize)
                put("search_type", 3)
                put("highlight", 0)
            }

        try {
            val body = executeMobileSearch(param)?.get("body")?.jsonObject ?: return@withContext emptyList()
            val songlistArray =
                (body["item_songlist"] as? JsonArray)
                    ?: body["songlist"]?.jsonObject?.get("list")?.jsonArray
                    ?: return@withContext emptyList()

            songlistArray.mapNotNull { element ->
                try {
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val dissid = (obj["dissid"] as? JsonPrimitive)?.contentOrNull ?: ""
                    val dissIdLong = dissid.toLongOrNull() ?: 0L
                    if (dissIdLong <= 0L) return@mapNotNull null
                    val name = (obj["dissname"]?.jsonPrimitive?.contentOrNull ?: "").let(::stripSearchHighlight)
                    val pic =
                        obj["logo"]?.jsonPrimitive?.contentOrNull
                            ?: obj["imgurl"]?.jsonPrimitive?.contentOrNull
                            ?: ""
                    val songCount =
                        obj["songnum"]?.jsonPrimitive?.intOrNull
                            ?: obj["song_count"]?.jsonPrimitive?.intOrNull
                            ?: 0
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
            ApiLogger.w("MusicApiSearch", "searchPlaylists failed", e)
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
        val param =
            buildJsonObject {
                put("query", query)
                put("page_num", page)
                put("num_per_page", pageSize)
                put("search_type", 1)
                put("highlight", 0)
            }

        try {
            val body = (executeMobileSearch(param)?.get("body") as? JsonObject) ?: return@withContext emptyList()
            val singerList =
                (body["singer"] as? JsonArray)
                    ?: ((body["singer"] as? JsonObject)?.get("list") as? JsonArray)
                    ?: return@withContext emptyList()

            singerList.mapNotNull { element ->
                try {
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val mid = obj["singerMID"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (mid.isBlank()) return@mapNotNull null
                    val id = obj["singerID"]?.jsonPrimitive?.longOrNull ?: 0L
                    val name = (obj["singerName"]?.jsonPrimitive?.contentOrNull ?: "").let(::stripSearchHighlight)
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
            ApiLogger.w("MusicApiSearch", "searchArtists failed", e)
            emptyList()
        }
    }

/**
 * 获取搜索输入实时联想建议与直达卡 (SmartBox)
 */
suspend fun MusicApiService.getSmartBoxResult(query: String): SmartBoxResult =
    withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext SmartBoxResult()
        val escapedQuery = Json.encodeToString(trimmed)
        val payload =
            """
            {
              "comm": {
                "ct": 11,
                "cv": "13020508",
                "v": "13020508",
                "tmeAppID": "qqmusic",
                "format": "json"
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
            val data =
                Json
                    .parseToJsonElement(respJson)
                    .jsonObject["req_0"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?: return@withContext SmartBoxResult()

            val directItems =
                data["vec_direct_items"]
                    ?.jsonArray
                    ?.mapNotNull { element -> parseSmartBoxDirectItem(element as? JsonObject ?: return@mapNotNull null) }
                    ?.take(3)
                    ?: emptyList()

            val seenHints = mutableSetOf<String>()
            val hints =
                data["items"]
                    ?.jsonArray
                    ?.mapNotNull { element ->
                        val obj = element as? JsonObject ?: return@mapNotNull null
                        val hint =
                            obj["hint"]
                                ?.jsonPrimitive
                                ?.contentOrNull
                                ?.trim()
                                .orEmpty()
                        if (hint.isBlank() || !seenHints.add(hint)) return@mapNotNull null
                        val highlight =
                            obj["hint_hilight"]
                                ?.jsonPrimitive
                                ?.contentOrNull
                                ?.trim()
                                .orEmpty()
                        SmartBoxHintItem(hint = hint, highlightedHint = highlight)
                    }?.take(10)
                    ?: emptyList()

            SmartBoxResult(directItems = directItems, hints = hints)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            SmartBoxResult()
        }
    }

private fun parseSmartBoxDirectItem(obj: JsonObject): SmartBoxDirectItem? {
    val restype =
        obj["restype"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?.lowercase()
            .orEmpty()
    val directTypeCode = obj["direct_type"]?.jsonPrimitive?.intOrNull ?: 0
    val type =
        when {
            restype == "singer" || directTypeCode == 3 -> SmartBoxDirectType.SINGER
            restype == "album" || directTypeCode == 2 -> SmartBoxDirectType.ALBUM
            restype == "song" || directTypeCode == 1 -> SmartBoxDirectType.SONG
            else -> SmartBoxDirectType.OTHER
        }
    val customInfo = obj["custom_info"] as? JsonObject
    val rawTitle =
        customInfo
            ?.get("one_line_desc")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: obj["title"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.removePrefix("歌手:")
                ?.removePrefix("歌手：")
                ?.removePrefix("专辑:")
                ?.removePrefix("专辑：")
                ?.removePrefix("单曲:")
                ?.removePrefix("单曲：")
                ?.trim()
                .orEmpty()
    val hint =
        obj["hint"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            .orEmpty()
    val title = rawTitle.ifBlank { hint }
    if (title.isBlank()) return null

    val mid =
        customInfo
            ?.get("mid")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: customInfo
                ?.get("songmid")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
            ?: customInfo
                ?.get("albummid")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
            ?: ""
    val id = obj["direct_id"]?.jsonPrimitive?.longOrNull ?: 0L
    val coverUrl =
        (
            obj["cover_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["pic_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: ""
        ).replace("http://", "https://")
    val subtitle =
        obj["desc"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            .orEmpty()

    return SmartBoxDirectItem(
        type = type,
        id = id,
        mid = mid,
        title = title,
        subtitle = subtitle,
        coverUrl = coverUrl,
        hint = hint.ifBlank { title },
    )
}

/**
 * 获取搜索输入实时联想建议列表 (SmartBox)
 */
suspend fun MusicApiService.getSearchSuggestions(query: String): List<String> = getSmartBoxResult(query).hints.map { it.hint }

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
        val param =
            buildJsonObject {
                put("query", query)
                put("page_num", page)
                put("num_per_page", pageSize)
                put("search_type", 8)
                put("highlight", 0)
            }

        try {
            val body = (executeMobileSearch(param)?.get("body") as? JsonObject) ?: return@withContext emptyList()
            val userList =
                (body["item_user"] as? JsonArray)
                    ?: ((body["user"] as? JsonObject)?.get("list") as? JsonArray)
                    ?: return@withContext emptyList()

            userList.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val name = (obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()).let(::stripSearchHighlight)
                val encryptUin = obj["encrypt_uin"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val uin = obj["uin"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (name.isBlank() || (encryptUin.isBlank() && uin.isBlank())) {
                    return@mapNotNull null
                }
                val avatarUrl =
                    obj["pic"]?.jsonPrimitive?.contentOrNull
                        ?: obj["docid_pic"]?.jsonPrimitive?.contentOrNull
                        ?: obj["headurl"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                val identify =
                    obj["identify_title"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                        ?: obj["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty()
                UserSummary(
                    name = name,
                    encryptUin = encryptUin,
                    uin = uin,
                    avatarUrl = avatarUrl,
                    fansNum = obj["fans_num"]?.jsonPrimitive?.intOrNull ?: 0,
                    playlistCount = obj["diss_num"]?.jsonPrimitive?.intOrNull ?: 0,
                    isMyself = obj["is_myself"]?.jsonPrimitive?.booleanOrNull ?: false,
                    identify = identify,
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiSearch", "searchUsers failed", e)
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
