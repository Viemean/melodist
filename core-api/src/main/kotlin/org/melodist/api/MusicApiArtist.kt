package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.melodist.model.Album
import org.melodist.model.Artist
import org.melodist.model.ArtistAlbumFilter
import org.melodist.model.ArtistAlbumPageResult
import org.melodist.model.ArtistDetail
import org.melodist.model.ArtistListenDetail
import org.melodist.model.ArtistListenProgress
import org.melodist.model.ArtistSongPageResult
import org.melodist.model.ArtistSongTab
import org.melodist.model.ArtistTrackVersion
import org.melodist.model.Song

/*
 * 歌手详情、单曲专辑分页、关注与听歌完成度扩展
 */

private const val UNIFIED_HOMEPAGE_SRV_MODULE = "music.UnifiedHomepage.UnifiedHomepageSrv"
private const val DEFAULT_ARTIST_SONG_TAB_ID = "song_sing"

internal data class ArtistHomepageHeaderParsed(
    val singerId: Long = 0L,
    val singerName: String = "",
    val songTabs: List<ArtistSongTab> = emptyList(),
    val albumTotal: Int = 0,
    val firstPageSongs: List<Song> = emptyList(),
    val filteredTotal: Int = 0,
)

private fun buildUnifiedHomepageComm(): JsonObject =
    if (UserSession.isLoggedIn) {
        buildSongListenComm()
    } else {
        buildJsonObject {
            put("ct", 11)
            put("cv", SONG_LISTEN_CLIENT_VERSION)
            put("v", SONG_LISTEN_CLIENT_VERSION)
            put("tmeAppID", "qqmusic")
            put("format", "json")
        }
    }

internal fun parseArtistHomepageHeader(reqObj: JsonObject?): ArtistHomepageHeaderParsed? {
    if (reqObj == null || reqObj["code"]?.jsonPrimitive?.intOrNull != 0) return null
    val data = reqObj["data"] as? JsonObject ?: return null
    val singerObj = (data["Info"] as? JsonObject)?.get("Singer") as? JsonObject
    val singerId = singerObj?.get("SingerID")?.jsonPrimitive?.longOrNull ?: 0L
    val singerName =
        singerObj
            ?.get("Name")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()

    val tabDetail = data["TabDetail"] as? JsonObject
    val songTabs = mutableListOf<ArtistSongTab>()
    var albumTotal = 0
    (tabDetail?.get("TabList") as? JsonArray)?.forEach { elem ->
        val tabObj = elem as? JsonObject ?: return@forEach
        val group = tabObj["TabGroup"]?.jsonPrimitive?.intOrNull ?: 0
        val tabId = tabObj["TabID"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val tabName = tabObj["TabName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val count = tabObj["Count"]?.jsonPrimitive?.intOrNull ?: 0
        if (group == 1 && tabId.isNotBlank() && tabName.isNotBlank() && (count > 0 || tabId == DEFAULT_ARTIST_SONG_TAB_ID || tabId == "song")) {
            songTabs.add(ArtistSongTab(tabId = tabId, name = tabName, count = count))
        } else if (group == 2 && tabId == "album" && count > 0) {
            albumTotal = count
        }
    }

    val songTab = tabDetail?.get("SongTab") as? JsonObject
    val firstPageSongs =
        (songTab?.get("List") as? JsonArray)
            ?.mapNotNull { MusicApiService.parseSongFromElement(it) }
            .orEmpty()
    val filteredTotal = songTab?.get("FilteredTotal")?.jsonPrimitive?.intOrNull ?: 0

    return ArtistHomepageHeaderParsed(
        singerId = singerId,
        singerName = singerName,
        songTabs = songTabs,
        albumTotal = albumTotal,
        firstPageSongs = firstPageSongs,
        filteredTotal = filteredTotal,
    )
}

internal fun parseArtistTrackVersions(reqObj: JsonObject?): List<ArtistTrackVersion> {
    if (reqObj == null || reqObj["code"]?.jsonPrimitive?.intOrNull != 0) return emptyList()
    val versionsArr = (reqObj["data"] as? JsonObject)?.get("versions") as? JsonArray ?: return emptyList()
    return versionsArr.mapNotNull { elem ->
        val obj = elem as? JsonObject ?: return@mapNotNull null
        val version = obj["version"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (name.isBlank()) null else ArtistTrackVersion(version = version, name = name)
    }
}

internal fun parseArtistTabSongs(reqObj: JsonObject?): ArtistSongPageResult {
    if (reqObj == null || reqObj["code"]?.jsonPrimitive?.intOrNull != 0) {
        return ArtistSongPageResult(songs = emptyList(), total = 0, hasMore = false)
    }
    val data = reqObj["data"] as? JsonObject ?: return ArtistSongPageResult(songs = emptyList(), total = 0, hasMore = false)
    val hasMore = (data["HasMore"]?.jsonPrimitive?.intOrNull ?: 0) == 1
    val songTab = data["SongTab"] as? JsonObject
    val total = songTab?.get("FilteredTotal")?.jsonPrimitive?.intOrNull ?: 0
    val songs =
        (songTab?.get("List") as? JsonArray)
            ?.mapNotNull { MusicApiService.parseSongFromElement(it) }
            ?.distinctBy { it.songMid }
            .orEmpty()
    return ArtistSongPageResult(songs = songs, total = total, hasMore = hasMore && songs.isNotEmpty())
}

internal fun parseArtistTabAlbums(reqObj: JsonObject?): ArtistAlbumPageResult {
    if (reqObj == null || reqObj["code"]?.jsonPrimitive?.intOrNull != 0) {
        return ArtistAlbumPageResult(albums = emptyList(), total = 0, hasMore = false)
    }
    val data = reqObj["data"] as? JsonObject ?: return ArtistAlbumPageResult(albums = emptyList(), total = 0, hasMore = false)
    val hasMore = (data["HasMore"]?.jsonPrimitive?.intOrNull ?: 0) == 1
    val albumTab = data["AlbumTab"] as? JsonObject
    val filterTypes =
        ((albumTab?.get("TypeList") as? JsonObject)?.get("ItemList") as? JsonArray)
            ?.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["ID"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                val title = obj["Title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (title.isBlank()) null else ArtistAlbumFilter(id = id, title = title)
            }.orEmpty()
    val albums =
        (albumTab?.get("AlbumList") as? JsonArray)
            ?.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val mid = obj["albumMid"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = obj["albumName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val singer = obj["singerName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val pubTime = obj["publishDate"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val songCount = obj["totalNum"]?.jsonPrimitive?.intOrNull ?: 0
                val id = obj["albumID"]?.jsonPrimitive?.longOrNull ?: 0L
                if (mid.isNotBlank() && name.isNotBlank()) {
                    val artistDisplay =
                        when {
                            singer.isBlank() -> pubTime
                            pubTime.isBlank() -> singer
                            else -> "$singer ($pubTime)"
                        }
                    Album(id = id, mid = mid, title = name, artist = artistDisplay, songCount = songCount)
                } else {
                    null
                }
            }?.distinctBy { it.mid }
            .orEmpty()
    return ArtistAlbumPageResult(
        albums = albums,
        total = albums.size,
        hasMore = hasMore && albums.isNotEmpty(),
        filterTypes = filterTypes,
    )
}

/**
 * 获取指定歌手的档案简介、基础信息、动态作品集 Tab、可用版本列表及精选单曲。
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
                put("comm", buildUnifiedHomepageComm())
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
                put(
                    "homepage_header",
                    buildJsonObject {
                        put("module", UNIFIED_HOMEPAGE_SRV_MODULE)
                        put("method", "GetHomepageHeader")
                        put(
                            "param",
                            buildJsonObject {
                                put("SingerMid", singerMid)
                                put("IsQueryTabDetail", 1)
                                put("TabID", "song")
                                put("Order", -1)
                            },
                        )
                    },
                )
                put(
                    "track_versions",
                    buildJsonObject {
                        put("module", UNIFIED_HOMEPAGE_SRV_MODULE)
                        put("method", "GetSingerTrackVersion")
                        put("param", buildJsonObject { put("SingerMid", singerMid) })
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
            val respJson = postSignedGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val dataObj = root["singer_detail"]?.jsonObject?.get("data")?.jsonObject
            val header = parseArtistHomepageHeader(root["homepage_header"]?.jsonObject)
            if (dataObj == null && header == null) return@withContext null

            val sInfo = dataObj?.get("singer_info")?.jsonObject
            val sName =
                sInfo
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { header?.singerName.orEmpty() }
            val sId = sInfo?.get("id")?.jsonPrimitive?.longOrNull ?: header?.singerId ?: 0L
            val brief =
                dataObj
                    ?.get("singer_brief")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()

            val legacySongs =
                dataObj
                    ?.get("songlist")
                    ?.jsonArray
                    ?.mapNotNull { MusicApiService.parseSongFromElement(it) }
                    .orEmpty()
            val songs = header?.firstPageSongs?.takeIf { it.isNotEmpty() } ?: legacySongs
            val primaryTabCount = header?.songTabs?.firstOrNull()?.count ?: 0
            val legacyTotalSongs = dataObj?.get("total_song")?.jsonPrimitive?.intOrNull ?: 0
            val totalSongs = maxOf(primaryTabCount, header?.filteredTotal ?: 0, legacyTotalSongs)
            val totalAlbums =
                maxOf(
                    header?.albumTotal ?: 0,
                    dataObj?.get("total_album")?.jsonPrimitive?.intOrNull ?: 0,
                )
            val totalMvs = dataObj?.get("total_mv")?.jsonPrimitive?.intOrNull ?: 0
            val listenProgress = parseArtistListenProgress(root["listen_progress"]?.jsonObject)
            val trackVersions = parseArtistTrackVersions(root["track_versions"]?.jsonObject)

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
                songTabs = header?.songTabs.orEmpty(),
                trackVersions = trackVersions,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtist", "getArtistDetail failed: singerMid=$singerMid", e)
            null
        }
    }

/**
 * 通过新版 UnifiedHomepageSrv 分页获取指定歌手某个歌曲/创作身份 Tab 下的歌曲列表，
 * 支持热度/时间排序与反向版本屏蔽（[excludedVersions]）。
 */
suspend fun MusicApiService.getArtistTabSongList(
    singerMid: String,
    tabId: String = DEFAULT_ARTIST_SONG_TAB_ID,
    page: Int = 1,
    pageSize: Int = 50,
    isHotOrder: Boolean = true,
    excludedVersions: List<ArtistTrackVersion> = emptyList(),
): ArtistSongPageResult =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank()) {
            return@withContext ArtistSongPageResult(songs = emptyList(), total = 0, hasMore = false)
        }
        if (UserSession.isLoggedIn) {
            ensureMusicKeySafe()
        }
        val effectiveTabId = tabId.ifBlank { DEFAULT_ARTIST_SONG_TAB_ID }
        val pageNum = (page - 1).coerceAtLeast(0)
        val order = if (isHotOrder) 1 else 0
        val payload =
            buildJsonObject {
                put("comm", buildUnifiedHomepageComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", UNIFIED_HOMEPAGE_SRV_MODULE)
                        put("method", "GetHomepageTabDetail")
                        put(
                            "param",
                            buildJsonObject {
                                put("SingerMid", singerMid)
                                put("TabID", effectiveTabId)
                                put("PageNum", pageNum)
                                put("PageSize", pageSize)
                                put("Order", order)
                                if (excludedVersions.isNotEmpty()) {
                                    put("IsFilterOn", true)
                                    put(
                                        "FilterVersions",
                                        buildJsonArray {
                                            excludedVersions.forEach { version ->
                                                add(
                                                    buildJsonObject {
                                                        put("version", version.version)
                                                        put("name", version.name)
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postSignedGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val parsed = parseArtistTabSongs(root["req"]?.jsonObject)
            if (parsed.songs.isEmpty() && parsed.total == 0 && effectiveTabId == DEFAULT_ARTIST_SONG_TAB_ID && excludedVersions.isEmpty()) {
                val (fallbackSongs, fallbackTotal) =
                    getArtistSongList(
                        singerMid = singerMid,
                        page = page,
                        pageSize = pageSize,
                        isHotOrder = isHotOrder,
                    )
                val begin = pageNum * pageSize
                return@withContext ArtistSongPageResult(
                    songs = fallbackSongs,
                    total = fallbackTotal,
                    hasMore = fallbackSongs.isNotEmpty() && begin + fallbackSongs.size < fallbackTotal,
                )
            }
            parsed
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtist", "getArtistTabSongList failed: singerMid=$singerMid, tabId=$effectiveTabId, page=$page", e)
            ArtistSongPageResult(songs = emptyList(), total = 0, hasMore = false)
        }
    }

/**
 * 通过新版 UnifiedHomepageSrv 分页获取指定歌手的专辑列表，支持服务端专辑类型筛选。
 */
suspend fun MusicApiService.getArtistTabAlbumList(
    singerMid: String,
    page: Int = 1,
    pageSize: Int = 30,
    filterType: Int = -1,
    needFilterTypes: Boolean = true,
): ArtistAlbumPageResult =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank()) {
            return@withContext ArtistAlbumPageResult(albums = emptyList(), total = 0, hasMore = false)
        }
        if (UserSession.isLoggedIn) {
            ensureMusicKeySafe()
        }
        val pageNum = (page - 1).coerceAtLeast(0)
        val payload =
            buildJsonObject {
                put("comm", buildUnifiedHomepageComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", UNIFIED_HOMEPAGE_SRV_MODULE)
                        put("method", "GetHomepageTabDetail")
                        put(
                            "param",
                            buildJsonObject {
                                put("SingerMid", singerMid)
                                put("TabID", "album")
                                put("PageNum", pageNum)
                                put("PageSize", pageSize)
                                put("Order", -1)
                                put(
                                    "AlbumExtension",
                                    buildJsonObject {
                                        put("IsNeedFilterType", if (needFilterTypes) 1 else 0)
                                        put("FilterType", filterType)
                                    },
                                )
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postSignedGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            parseArtistTabAlbums(root["req"]?.jsonObject)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtist", "getArtistTabAlbumList failed: singerMid=$singerMid, page=$page, filterType=$filterType", e)
            ArtistAlbumPageResult(albums = emptyList(), total = 0, hasMore = false)
        }
    }

/**
 * 通过 UnifiedHomepageSrv 分页获取指定歌手的 MV 列表（`TabID = "video"`）。
 */
suspend fun MusicApiService.getArtistTabMvList(
    singerMid: String,
    page: Int = 1,
    pageSize: Int = 30,
): org.melodist.model.ArtistMvPageResult =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank()) {
            return@withContext org.melodist.model.ArtistMvPageResult(mvs = emptyList(), hasMore = false)
        }
        if (UserSession.isLoggedIn) {
            ensureMusicKeySafe()
        }
        val pageNum = (page - 1).coerceAtLeast(0)
        val payload =
            buildJsonObject {
                put("comm", buildUnifiedHomepageComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", UNIFIED_HOMEPAGE_SRV_MODULE)
                        put("method", "GetHomepageTabDetail")
                        put(
                            "param",
                            buildJsonObject {
                                put("SingerMid", singerMid)
                                put("TabID", "video")
                                put("PageNum", pageNum)
                                put("PageSize", pageSize)
                                put("Order", 1)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postSignedGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            parseArtistTabMvs(root["req"]?.jsonObject)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtist", "getArtistTabMvList failed: singerMid=$singerMid, page=$page", e)
            org.melodist.model.ArtistMvPageResult(mvs = emptyList(), hasMore = false)
        }
    }

internal fun parseArtistTabMvs(reqObj: JsonObject?): org.melodist.model.ArtistMvPageResult {
    if (reqObj == null || (reqObj["code"] as? JsonPrimitive)?.intOrNull != 0) {
        return org.melodist.model.ArtistMvPageResult(mvs = emptyList(), hasMore = false)
    }
    val data = reqObj["data"] as? JsonObject ?: return org.melodist.model.ArtistMvPageResult(mvs = emptyList(), hasMore = false)
    val hasMore = ((data["HasMore"] as? JsonPrimitive)?.intOrNull ?: 0) == 1
    val videoList =
        ((data["VideoTab"] as? JsonObject)?.get("VideoList") as? JsonArray)
            ?: return org.melodist.model.ArtistMvPageResult(mvs = emptyList(), hasMore = false)

    val mvs =
        videoList.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val vid =
                obj["vid"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
                    .trim()
            if (vid.isBlank()) return@mapNotNull null
            val rawPic = obj["picurl"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val coverUrl = if (rawPic.startsWith("http://")) rawPic.replaceFirst("http://", "https://") else rawPic
            org.melodist.model.MvItem(
                vid = vid,
                mvid = obj["mvid"]?.jsonPrimitive?.longOrNull ?: 0L,
                title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = coverUrl,
                durationSeconds = obj["duration"]?.jsonPrimitive?.intOrNull ?: 0,
                playCount = obj["playcnt"]?.jsonPrimitive?.longOrNull ?: 0L,
                publishTimeSeconds = obj["pubdate"]?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }
    return org.melodist.model.ArtistMvPageResult(mvs = mvs, hasMore = hasMore && mvs.isNotEmpty())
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
suspend fun MusicApiService.getArtistSongList(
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
            ApiLogger.w("MusicApiArtist", "getArtistSongList failed: singerMid=$singerMid, page=$page", e)
            Pair(emptyList(), 0)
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
suspend fun MusicApiService.getArtistAlbumList(
    singerMid: String,
    page: Int = 1,
    pageSize: Int = 30,
): Pair<List<Album>, Int> =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank()) return@withContext Pair(emptyList(), 0)
        val result =
            getArtistTabAlbumList(
                singerMid = singerMid,
                page = page,
                pageSize = pageSize,
                filterType = -1,
                needFilterTypes = false,
            )
        if (result.albums.isNotEmpty()) {
            val begin = (page - 1).coerceAtLeast(0) * pageSize
            val estimatedTotal =
                if (result.hasMore) begin + result.albums.size + 1 else begin + result.albums.size
            return@withContext Pair(result.albums, estimatedTotal)
        }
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
            ApiLogger.w("MusicApiArtist", "getArtistAlbumList failed: singerMid=$singerMid, page=$page", e)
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
suspend fun MusicApiService.toggleArtistFollow(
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
            ApiLogger.w("MusicApiArtist", "toggleArtistFollow failed: singerMid=$singerMid, isFollow=$isFollow", e)
            false
        }
    }

/**
 * 查询当前登录用户对指定歌手的关注状态。
 *
 * @param singerMid 歌手 MID 字符串
 * @return 已关注返回 `true`；未关注、未登录或查询失败返回 `false`
 */
suspend fun MusicApiService.checkArtistFollowStatus(singerMid: String): Boolean =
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
            ApiLogger.w("MusicApiArtist", "checkArtistFollowStatus failed: singerMid=$singerMid", e)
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
suspend fun MusicApiService.getFollowedArtistList(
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
            ApiLogger.w("MusicApiArtist", "getFollowedArtistList failed: from=$from, size=$size", e)
            Pair(emptyList(), false)
        }
    }

private const val SONG_LISTEN_SRV_MODULE = "music.UnifiedHomepage.SongListenSrv"
private const val SONG_LISTEN_CLIENT_VERSION = "21000520"

private fun buildSongListenComm(): JsonObject {
    val uin = UserSession.profile.uin.ifBlank { "0" }
    val authst = UserSession.profile.musicKey
    val loginType = UserSession.loginType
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
            ApiLogger.w("MusicApiArtist", "getArtistListenProgress failed: singerMid=$singerMid", e)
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
            ApiLogger.w("MusicApiArtist", "getArtistListenDetail failed: singerMid=$singerMid", e)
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
            ApiLogger.w("MusicApiArtist", "getArtistListenSongList failed: singerMid=$singerMid, type=$type", e)
            emptyList<Song>() to false
        }
    }
