package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.melodist.model.RecommendShelf
import org.melodist.model.Song
import java.util.Locale

/**
 * 推荐与电台雷达扩展
 */

@Serializable
data class DailyRecommendResult(
    val description: String = "",
    val songs: List<Song> = emptyList(),
)

@Serializable
data class DailyRecommendHistoryDate(
    val year: Int,
    val month: Int,
    val day: Int,
    val isSet: Boolean = false,
    val opTime: Long = 0L,
) {
    val label: String
        get() = String.format(Locale.US, "%02d-%02d", month, day)

    val fullDateLabel: String
        get() = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
}

@Serializable
data class DailyRecommendHistoryResult(
    val dates: List<DailyRecommendHistoryDate> = emptyList(),
    val songs: List<Song> = emptyList(),
)

/**
 * 获取“每日 30 首”往期回顾日期列表与指定日期的推荐歌曲。
 *
 * @param date 目标历史日期；为 `null` 时由服务端返回默认可回顾日期列表及最近一期歌曲
 * @param dirId 推荐歌单目录 ID（每日 30 首默认为 202）
 */
suspend fun MusicApiService.getDailyRecommendHistory(
    date: DailyRecommendHistoryDate? = null,
    dirId: Int = 202,
): DailyRecommendHistoryResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext DailyRecommendHistoryResult()
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = UserSession.loginType

        val paramObj =
            buildJsonObject {
                put("dirid", dirId)
                put("tid", 0L)
                if (date != null) {
                    put(
                        "spec",
                        buildJsonObject {
                            put("bSet", date.isSet)
                            put("year", date.year)
                            put("month", date.month)
                            put("day", date.day)
                        },
                    )
                }
            }

        val payload =
            buildJsonObject {
                put(
                    "comm",
                    buildJsonObject {
                        put("ct", 11)
                        put("cv", "13020508")
                        put("v", "13020508")
                        put("tmeAppID", "qqmusic")
                        put("tmeLoginType", loginType)
                        put("format", "json")
                        put("uid", uin)
                        put("qq", uin)
                        put("authst", authst)
                    },
                )
                put(
                    "req_0",
                    buildJsonObject {
                        put("module", "music.srfDissInfo.aiHistory")
                        put("method", "get_aiHistoryinfo")
                        put("param", paramObj)
                    },
                )
            }.toString()

        try {
            val respJson = postGateway(payload)
            val data =
                Json
                    .parseToJsonElement(respJson)
                    .asJsonObjectOrNull
                    ?.get("req_0")
                    .asJsonObjectOrNull
                    ?.get("data")
                    .asJsonObjectOrNull
                    ?: return@withContext DailyRecommendHistoryResult()

            val dates =
                data["items"]
                    .asJsonArrayOrNull
                    ?.mapNotNull { element ->
                        val obj = element.asJsonObjectOrNull ?: return@mapNotNull null
                        val year = obj["year"].asJsonPrimitiveOrNull?.intOrNull ?: 0
                        val month = obj["month"].asJsonPrimitiveOrNull?.intOrNull ?: 0
                        val day = obj["day"].asJsonPrimitiveOrNull?.intOrNull ?: 0
                        if (year <= 0 || month <= 0 || day <= 0) return@mapNotNull null
                        val isSet = obj["bSet"].asJsonPrimitiveOrNull?.booleanOrNull ?: false
                        val opTime = obj["optime"].asJsonPrimitiveOrNull?.longOrNull ?: 0L
                        DailyRecommendHistoryDate(
                            year = year,
                            month = month,
                            day = day,
                            isSet = isSet,
                            opTime = opTime,
                        )
                    }?.distinctBy { Triple(it.year, it.month, it.day) }
                    ?.sortedWith(
                        compareByDescending<DailyRecommendHistoryDate> { it.year }
                            .thenByDescending { it.month }
                            .thenByDescending { it.day },
                    )
                    ?: emptyList()

            val songs =
                data["songlist"]
                    .asJsonArrayOrNull
                    ?.mapNotNull { element ->
                        val obj = element.asJsonObjectOrNull ?: return@mapNotNull null
                        val track = obj["track"] ?: obj
                        MusicApiService.parseSongFromElement(track)
                    }
                    ?: emptyList()

            DailyRecommendHistoryResult(dates = dates, songs = songs)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiRecommend", "getDailyRecommendHistory failed", e)
            DailyRecommendHistoryResult()
        }
    }

/**
 * 获取当前登录用户的个性化“每日推荐”详情（包含推荐描述文案与 30 首推荐歌曲）。
 *
 * @return 每日推荐详情模型 [DailyRecommendResult]；未登录或请求失败时返回空结果
 */
suspend fun MusicApiService.getDailyRecommendDetail(): DailyRecommendResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext DailyRecommendResult()
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey

        try {
            // 阶段一：通过推荐 Feed 获取“每日30首”歌单 ID (disstid)
            val feedPayload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 20, "cv": 1770, "platform": "wk_v17", "authst": "$authst" },
                  "feed": {
                    "module": "music.recommend.RecommendFeed",
                    "method": "get_recommend_feed",
                    "param": { "direction": 0, "page": 1, "s_num": 6, "v_cache": [], "v_uniq": [] }
                  }
                }
                """.trimIndent()

            var dailyDisstid = 0L
            val feedJson = postGateway(feedPayload)
            val shelves = extractFeedShelves(feedJson)

            shelfLoop@ for (shelf in shelves) {
                val niches = shelf.asJsonObjectOrNull?.get("v_niche").asJsonArrayOrNull ?: continue
                for (niche in niches) {
                    val cards = niche.asJsonObjectOrNull?.get("v_card").asJsonArrayOrNull ?: continue
                    for (card in cards) {
                        val cardObj = card.asJsonObjectOrNull ?: continue
                        val title =
                            cardObj["title"]
                                .asJsonPrimitiveOrNull
                                ?.contentOrNull
                                .orEmpty()
                        if (title.contains("30首") || title.contains("每日30") || title == "每日30首") {
                            val miscellany = cardObj["miscellany"].asJsonObjectOrNull
                            dailyDisstid =
                                cardObj["id"].asJsonPrimitiveOrNull?.longOrNull?.takeIf { it > 0L }
                                    ?: miscellany?.get("dirid").asJsonPrimitiveOrNull?.longOrNull
                                    ?: 202L
                            if (dailyDisstid > 0L) break@shelfLoop
                        }
                    }
                }
            }

            if (dailyDisstid <= 0L) dailyDisstid = 202L

            // 阶段二：通过 uniform_get_Dissinfo 拉取推荐歌单全部歌曲与描述
            val dissPayload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 20, "cv": 1770, "platform": "wk_v17", "authst": "$authst" },
                  "req_diss": {
                    "module": "music.srfDissInfo.aiDissInfo",
                    "method": "uniform_get_Dissinfo",
                    "param": { "disstid": $dailyDisstid, "userinfo": 1, "tag": 1, "song_begin": 0, "song_num": 30 }
                  }
                }
                """.trimIndent()

            val dissJson = postGateway(dissPayload)
            val dissRoot = Json.parseToJsonElement(dissJson).asJsonObjectOrNull
            val reqDissData =
                dissRoot
                    ?.get("req_diss")
                    .asJsonObjectOrNull
                    ?.get("data")
                    .asJsonObjectOrNull
            val dirinfo = reqDissData?.get("dirinfo").asJsonObjectOrNull
            val description =
                dirinfo
                    ?.get("desc")
                    .asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()

            val songArray =
                reqDissData
                    ?.get("songlist")
                    .asJsonArrayOrNull ?: return@withContext DailyRecommendResult(description = description)

            val songs = songArray.mapNotNull { MusicApiService.parseSongFromElement(it) }
            DailyRecommendResult(description = description, songs = songs)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiRecommend", "getDailyRecommendDetail failed", e)
            DailyRecommendResult()
        }
    }

/**
 * 获取当前登录用户的个性化“每日推荐”歌曲列表。
 *
 * @return 30 首推荐歌曲列表；未登录或失败返回空列表
 */
suspend fun MusicApiService.getDailyRecommendSongs(): List<Song> = getDailyRecommendDetail().songs

@Serializable
data class MillionRecommendResult(
    val disstid: Long = 211111L,
    val title: String = "百万收藏",
    val description: String = "",
    val coverUrl: String = "",
    val totalSongNum: Int = 0,
    val songs: List<Song> = emptyList(),
)

/**
 * 获取“百万收藏”推荐歌单详情（含封面、标题、描述与歌曲列表）。
 *
 * @return 百万收藏歌单详情模型 [MillionRecommendResult]；未登录或请求失败时返回空结果
 */
suspend fun MusicApiService.getMillionRecommendDetail(): MillionRecommendResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext MillionRecommendResult()
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey

        try {
            // 阶段一：通过推荐 Feed 获取“百万收藏”歌单 ID (disstid) 与封面
            val feedPayload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 20, "cv": 1770, "platform": "wk_v17", "authst": "$authst" },
                  "feed": {
                    "module": "music.recommend.RecommendFeed",
                    "method": "get_recommend_feed",
                    "param": { "direction": 0, "page": 1, "s_num": 6, "v_cache": [], "v_uniq": [] }
                  }
                }
                """.trimIndent()

            var millionDisstid = 0L
            var cardCoverUrl = ""
            var cardTitle = "百万收藏"
            val feedJson = postGateway(feedPayload)
            val shelves = extractFeedShelves(feedJson)

            shelfLoop@ for (shelf in shelves) {
                val niches = shelf.asJsonObjectOrNull?.get("v_niche").asJsonArrayOrNull ?: continue
                for (niche in niches) {
                    val cards = niche.asJsonObjectOrNull?.get("v_card").asJsonArrayOrNull ?: continue
                    for (card in cards) {
                        val cardObj = card.asJsonObjectOrNull ?: continue
                        val title =
                            cardObj["title"]
                                .asJsonPrimitiveOrNull
                                ?.contentOrNull
                                .orEmpty()
                        if (title.contains("百万") || title == "百万收藏") {
                            millionDisstid = cardObj["id"].asJsonPrimitiveOrNull?.longOrNull ?: 211111L
                            cardCoverUrl = cardObj["cover"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                            if (title.isNotBlank()) cardTitle = title
                            break@shelfLoop
                        }
                    }
                }
            }

            if (millionDisstid <= 0L) {
                millionDisstid = 211111L
            }

            // 阶段二：通过 uniform_get_Dissinfo 拉取推荐歌单全部歌曲与描述
            val dissPayload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 20, "cv": 1770, "platform": "wk_v17", "authst": "$authst" },
                  "req_diss": {
                    "module": "music.srfDissInfo.aiDissInfo",
                    "method": "uniform_get_Dissinfo",
                    "param": { "disstid": $millionDisstid, "userinfo": 1, "tag": 1, "song_begin": 0, "song_num": 50 }
                  }
                }
                """.trimIndent()

            val dissJson = postGateway(dissPayload)
            val dissRoot = Json.parseToJsonElement(dissJson).asJsonObjectOrNull
            val reqDissData =
                dissRoot
                    ?.get("req_diss")
                    .asJsonObjectOrNull
                    ?.get("data")
                    .asJsonObjectOrNull
            val dirinfo = reqDissData?.get("dirinfo").asJsonObjectOrNull
            val description =
                dirinfo
                    ?.get("desc")
                    .asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { "每一首歌曲都超过百万收藏 · 每日更新" }
            val coverUrl =
                dirinfo
                    ?.get("picurl")
                    .asJsonPrimitiveOrNull
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: cardCoverUrl

            val totalSongNum =
                reqDissData
                    ?.get("total_song_num")
                    .asJsonPrimitiveOrNull
                    ?.intOrNull
                    ?: dirinfo?.get("songnum").asJsonPrimitiveOrNull?.intOrNull
                    ?: 50

            val songArray = reqDissData?.get("songlist").asJsonArrayOrNull
            val songs = songArray?.mapNotNull { MusicApiService.parseSongFromElement(it) }.orEmpty()

            MillionRecommendResult(
                disstid = millionDisstid,
                title = cardTitle,
                description = description,
                coverUrl = coverUrl,
                totalSongNum = if (songs.isNotEmpty()) songs.size else totalSongNum,
                songs = songs,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiRecommend", "getMillionRecommendDetail failed", e)
            MillionRecommendResult()
        }
    }

/**
 * 获取“百万收藏”推荐歌单的歌曲列表。
 *
 * @return 推荐歌曲列表；未登录或失败返回空列表
 */
suspend fun MusicApiService.getMillionRecommendSongs(): List<Song> = getMillionRecommendDetail().songs

/**
 * 获取基于用户画像、种子碰撞或冷启动分级的“猜你喜欢”个性化推荐歌曲。
 *
 * @param count 期望拉取的歌曲数量，默认 30 首
 * @param seedSongIds 推荐种子歌曲 ID 列表；若提供种子，则执行多路雷达并发碰撞；若为空则由官方云端协同过滤接管
 * @param excludeSongIds 需要从推荐结果中排除的歌曲 ID 集合（如已红心歌曲或种子本身）
 * @return 推荐歌曲列表；请求失败时返回已成功收集的部分结果或空列表
 */
private val TRAILING_BRACKET_SUFFIX_REGEX = Regex("""\s*[\(\[（【][^\)\]）】]*[\)\]）】]\s*$""")
private val TRAILING_DASH_VERSION_REGEX =
    Regex("""\s*-\s*(?:live|remix|instrumental|acoustic|cover|伴奏|纯音乐)\b.*$""", RegexOption.IGNORE_CASE)
private val COLLAPSE_WHITESPACE_REGEX = Regex("""\s+""")

private fun extractPrimarySinger(singer: String): String =
    singer
        .split('/', ',', '&', '、')
        .firstOrNull()
        ?.trim()
        .orEmpty()

/**
 * 生成同歌多版本去重键（规范化歌名 + 主歌手）。
 * 若规范化后歌名或主歌手为空，返回空字符串以跳过标题去重。
 */
internal fun normalizeTrackDedupKey(song: Song): String {
    val primarySinger = extractPrimarySinger(song.singer)
    if (primarySinger.isEmpty()) return ""
    val rawTitle = song.name.trim()
    if (rawTitle.isEmpty()) return ""

    var cleaned = rawTitle
    while (true) {
        val next =
            cleaned
                .replace(TRAILING_BRACKET_SUFFIX_REGEX, "")
                .replace(TRAILING_DASH_VERSION_REGEX, "")
                .trim()
        if (next == cleaned || next.isEmpty()) {
            cleaned = next
            break
        }
        cleaned = next
    }
    val normalizedTitle =
        cleaned
            .ifEmpty { rawTitle }
            .replace(COLLAPSE_WHITESPACE_REGEX, " ")
            .lowercase(Locale.ROOT)
    return "$normalizedTitle|${primarySinger.lowercase(Locale.ROOT)}"
}

private suspend fun MusicApiService.fetchRadioTracks(
    uin: String,
    authst: String,
    num: Int,
    scene: Int,
    seedSongIds: List<Long>,
): List<Song> =
    try {
        val payload =
            buildJsonObject {
                put(
                    "comm",
                    buildJsonObject {
                        put("uin", uin)
                        put("format", "json")
                        put("ct", 19)
                        put("cv", 1)
                        put("authst", authst)
                    },
                )
                put(
                    "radio",
                    buildJsonObject {
                        put("module", "music.radioProxy.MbTrackRadioSvr")
                        put("method", "get_radio_track")
                        put(
                            "param",
                            buildJsonObject {
                                put("id", 99)
                                put("num", num)
                                put("from", 0)
                                put("scene", scene)
                                putJsonArray("song_ids") {
                                    seedSongIds.forEach { add(it) }
                                }
                            },
                        )
                    },
                )
            }.toString()

        val respJson = postGateway(payload)
        parseRadioTracksResponse(respJson)
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        ApiLogger.w("MusicApiRecommend", "fetchRadioTracks failed: scene=$scene, seeds=$seedSongIds", e)
        emptyList()
    }

suspend fun MusicApiService.getGuessRecommendSongs(
    count: Int = 30,
    seedSongIds: List<Long> = emptyList(),
    excludeSongIds: Set<Long> = emptySet(),
): List<Song> =
    withContext(Dispatchers.IO) {
        if (UserSession.isLoggedIn) {
            ensureMusicKeySafe()
        }

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val targetCount = count.coerceIn(1, 100)

        val cleanSeeds = seedSongIds.filter { it > 0L }.distinct().take(6)

        if (cleanSeeds.isNotEmpty()) {
            val songsPerSeed = (targetCount / cleanSeeds.size + 3).coerceIn(6, 15)
            val (seedResults, nativeTracks) =
                coroutineScope {
                    val seedDeferreds =
                        cleanSeeds.map { seedId ->
                            async {
                                fetchRadioTracks(
                                    uin = uin,
                                    authst = authst,
                                    num = songsPerSeed,
                                    scene = 1,
                                    seedSongIds = listOf(seedId),
                                )
                            }
                        }
                    val nativeDeferred =
                        async {
                            fetchRadioTracks(
                                uin = uin,
                                authst = authst,
                                num = songsPerSeed,
                                scene = 0,
                                seedSongIds = emptyList(),
                            )
                        }
                    seedDeferreds.awaitAll() to nativeDeferred.await()
                }

            val combinedResults =
                if (nativeTracks.isNotEmpty()) {
                    seedResults + listOf(nativeTracks)
                } else {
                    seedResults
                }

            val interleaved =
                interleaveAndFilterRecommendations(
                    seedResults = combinedResults,
                    targetCount = targetCount,
                    excludeSongIds = excludeSongIds + cleanSeeds,
                )
            if (interleaved.isNotEmpty()) {
                return@withContext interleaved
            }
        }

        // 兜底分支：无种子或种子雷达未返回曲目时的官方原生猜你喜欢 (scene=0)
        val result = mutableListOf<Song>()
        val seenMids = mutableSetOf<String>()
        val seenTrackKeys = mutableSetOf<String>()
        val excludeIdSet = excludeSongIds + cleanSeeds

        val maxBatches = (targetCount / 15 + 1).coerceIn(1, 4)
        for (batch in 0 until maxBatches) {
            if (result.size >= targetCount) break
            val tracks =
                fetchRadioTracks(
                    uin = uin,
                    authst = authst,
                    num = 15,
                    scene = 0,
                    seedSongIds = emptyList(),
                )
            if (tracks.isEmpty()) break

            var addedInBatch = 0
            for (song in tracks) {
                if (song.songMid.isBlank() || excludeIdSet.contains(song.songId)) continue
                val trackKey = normalizeTrackDedupKey(song)
                if (trackKey.isNotEmpty() && seenTrackKeys.contains(trackKey)) continue
                if (seenMids.add(song.songMid)) {
                    if (trackKey.isNotEmpty()) seenTrackKeys.add(trackKey)
                    result.add(song)
                    addedInBatch++
                }
            }
            if (addedInBatch == 0 && batch >= 2) break
        }
        result
    }

/**
 * 将多路种子的雷达推荐结果进行轮转交织（Round-Robin Interleaving）、去重与歌手防过密打散。
 */
internal fun interleaveAndFilterRecommendations(
    seedResults: List<List<Song>>,
    targetCount: Int,
    excludeSongIds: Set<Long>,
): List<Song> {
    val result = mutableListOf<Song>()
    val seenIds = HashSet<Long>(excludeSongIds)
    val seenMids = mutableSetOf<String>()
    val seenTrackKeys = mutableSetOf<String>()
    val singerCountMap = mutableMapOf<String, Int>()

    val queues = seedResults.map { it.toMutableList() }
    var hasMore = true

    while (hasMore && result.size < targetCount) {
        hasMore = false
        for (list in queues) {
            val iterator = list.iterator()
            while (iterator.hasNext()) {
                val song = iterator.next()
                if (song.songId <= 0L && song.songMid.isBlank()) {
                    iterator.remove()
                    continue
                }
                val trackKey = normalizeTrackDedupKey(song)
                if (seenIds.contains(song.songId) ||
                    (song.songMid.isNotBlank() && seenMids.contains(song.songMid)) ||
                    (trackKey.isNotEmpty() && seenTrackKeys.contains(trackKey))
                ) {
                    iterator.remove()
                    continue
                }

                val primarySinger = extractPrimarySinger(song.singer)
                val currentCount = if (primarySinger.isNotBlank()) singerCountMap.getOrDefault(primarySinger, 0) else 0
                if (primarySinger.isNotBlank() && currentCount >= 2) {
                    continue
                }

                iterator.remove()
                if (song.songId > 0L) seenIds.add(song.songId)
                if (song.songMid.isNotBlank()) seenMids.add(song.songMid)
                if (trackKey.isNotEmpty()) seenTrackKeys.add(trackKey)
                if (primarySinger.isNotBlank()) singerCountMap[primarySinger] = currentCount + 1
                result.add(song)
                hasMore = true
                break
            }
            if (result.size >= targetCount) break
        }
    }

    if (result.size < targetCount) {
        for (list in queues) {
            for (song in list) {
                if (result.size >= targetCount) break
                if (song.songId <= 0L && song.songMid.isBlank()) continue
                val trackKey = normalizeTrackDedupKey(song)
                if (seenIds.contains(song.songId) ||
                    (song.songMid.isNotBlank() && seenMids.contains(song.songMid)) ||
                    (trackKey.isNotEmpty() && seenTrackKeys.contains(trackKey))
                ) {
                    continue
                }
                if (song.songId > 0L) seenIds.add(song.songId)
                if (song.songMid.isNotBlank()) seenMids.add(song.songMid)
                if (trackKey.isNotEmpty()) seenTrackKeys.add(trackKey)
                result.add(song)
            }
        }
    }

    return result
}

/**
 * 根据歌曲数字 ID 列表批量拉取结构化的 [Song] 元数据。
 *
 * @param songIds 歌曲数字 ID 集合列表
 * @return 解析成功的歌曲对象列表；列表为空或接口异常时返回空列表
 */
suspend fun MusicApiService.getTrackInfoBatch(songIds: List<Long>): List<Song> =
    withContext(Dispatchers.IO) {
        if (songIds.isEmpty()) return@withContext emptyList()
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val idsJson = songIds.joinToString(",", "[", "]")
        val typesJson = songIds.joinToString(",", "[", "]") { "200" }

        val payload =
            """
            {
              "comm": { "ct": 20, "cv": 1770, "uin": "$uin", "format": "json", "platform": "wk_v17" },
              "req_0": {
                "module": "music.trackInfo.UniformRuleCtrl",
                "method": "CgiGetTrackInfo",
                "param": {
                  "ids": $idsJson,
                  "types": $typesJson,
                  "source": "AiNoFree"
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).asJsonObjectOrNull
            val tracks =
                root
                    ?.get("req_0")
                    .asJsonObjectOrNull
                    ?.get("data")
                    .asJsonObjectOrNull
                    ?.get("tracks")
                    .asJsonArrayOrNull ?: return@withContext emptyList()

            tracks.mapNotNull { MusicApiService.parseSongFromElement(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiRecommend", "getTrackInfoBatch failed", e)
            emptyList()
        }
    }

/**
 * 分页拉取推荐信息流货架列表（包含歌单推荐、个性化分类与场景化卡片）。
 *
 * @param direction 刷新滑动方向（0: 初始/下拉刷新, 1: 向上加载更多）
 * @param page 分页页码，从 1 起始
 * @param sNum 期望拉取的货架条目数量，默认 6
 * @return 推荐流货架模型 [RecommendShelf] 列表；未登录或请求失败返回空列表
 */
suspend fun MusicApiService.getRecommendFeed(
    direction: Int = 0,
    page: Int = 1,
    sNum: Int = 15,
): List<RecommendShelf> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext emptyList()
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey

        val payload =
            """
            {
              "comm": { "uin": "$uin", "format": "json", "ct": 11, "cv": 20080008, "platform": "android", "authst": "$authst" },
              "feed": {
                "module": "music.recommend.RecommendFeed",
                "method": "get_recommend_feed",
                "param": { "direction": $direction, "page": $page, "v_cache": [], "v_uniq": [], "s_num": $sNum }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val shelvesArray = extractFeedShelves(respJson)
            if (shelvesArray.isEmpty()) return@withContext emptyList()

            val shelves = mutableListOf<RecommendShelf>()
            for (shelfElem in shelvesArray) {
                val shelfObj = shelfElem.asJsonObjectOrNull ?: continue
                val rawTemplate = shelfObj["title_template"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                val titleContent = shelfObj["title_content"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                val group = shelfObj["group"].asJsonPrimitiveOrNull?.intOrNull ?: 0
                val style = shelfObj["style"].asJsonPrimitiveOrNull?.intOrNull ?: 0

                val moreObj = shelfObj["more"].asJsonObjectOrNull
                val moreTitle =
                    moreObj
                        ?.get("title")
                        .asJsonPrimitiveOrNull
                        ?.contentOrNull
                        .orEmpty()
                val moreId =
                    moreObj
                        ?.get("id")
                        .asJsonPrimitiveOrNull
                        ?.contentOrNull
                        .orEmpty()

                var title = shelfObj["title"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                if (rawTemplate.isNotBlank()) {
                    title =
                        if (titleContent.isNotBlank()) {
                            rawTemplate.replace("{String}", titleContent)
                        } else {
                            rawTemplate
                        }
                }
                title = title.replace(Regex("[\\p{So}\\p{Sk}\\p{Cs}\\u2600-\\u27BF\\uFE00-\\uFE0F]"), "").trim()
                if (title.isBlank()) {
                    continue
                }

                if (rawTemplate.contains("播客") || title.contains("播客")) {
                    continue
                }

                val isTargetShelf =
                    rawTemplate.contains("喜欢") || title.contains("喜欢") ||
                        rawTemplate.contains("也在听") || title.contains("也在听") ||
                        rawTemplate.contains("红心") || title.contains("红心") ||
                        rawTemplate.contains("宝藏") || title.contains("宝藏") ||
                        rawTemplate.contains("反复") || title.contains("反复") ||
                        rawTemplate.contains("音乐收藏") || title.contains("音乐收藏") ||
                        rawTemplate.contains("一键重温") || title.contains("一键重温")
                if (!isTargetShelf) {
                    continue
                }

                val niches = shelfObj["v_niche"].asJsonArrayOrNull ?: continue
                val cardSongsFallback = mutableListOf<Song>()
                val songIds = mutableListOf<Long>()

                for (niche in niches) {
                    val cards = niche.asJsonObjectOrNull?.get("v_card").asJsonArrayOrNull ?: continue
                    for (cardElem in cards) {
                        val cardObj = cardElem.asJsonObjectOrNull ?: continue
                        val id = cardObj["id"].asJsonPrimitiveOrNull?.longOrNull ?: 0L
                        val cardTitle = cardObj["title"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                        val cardSubtitle = cardObj["subtitle"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                        val cardCover = cardObj["cover"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()

                        if (id > 0L) {
                            songIds.add(id)
                            cardSongsFallback.add(
                                Song(
                                    songId = id,
                                    name = cardTitle,
                                    singer = cardSubtitle,
                                    coverUrl = cardCover,
                                ),
                            )
                        }
                    }
                }

                if (songIds.size < 36) continue

                // 批量获取高精度 Track 元数据
                val detailedSongs =
                    try {
                        getTrackInfoBatch(songIds)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        emptyList()
                    }

                val finalSongs =
                    if (detailedSongs.isNotEmpty()) {
                        // 按原始 ID 顺序重排并补充缺失项
                        val detailedMap = detailedSongs.associateBy { it.songId }
                        songIds.mapNotNull { id ->
                            detailedMap[id] ?: cardSongsFallback.firstOrNull { it.songId == id }
                        }
                    } else {
                        cardSongsFallback
                    }

                if (finalSongs.size >= 36) {
                    shelves.add(
                        RecommendShelf(
                            title = title,
                            rawTemplate = rawTemplate,
                            titleContent = titleContent,
                            group = group,
                            style = style,
                            moreTitle = moreTitle,
                            moreId = moreId,
                            songs = finalSongs,
                        ),
                    )
                }
            }
            if (shelves.size > 1) {
                val groupedShelves =
                    shelves.groupBy { shelf ->
                        when {
                            shelf.rawTemplate.contains("红心") || shelf.title.contains("红心") -> "favorite_explore"

                            shelf.rawTemplate.contains("宝藏") || shelf.title.contains("宝藏") -> "treasure"

                            shelf.rawTemplate.contains("反复") || shelf.title.contains("反复") -> "repeat"

                            shelf.rawTemplate.contains("音乐收藏") || shelf.title.contains("音乐收藏") ||
                                shelf.rawTemplate.contains("一键重温") || shelf.title.contains("一键重温") -> "collection_review"

                            shelf.rawTemplate.contains("也在听") || shelf.title.contains("也在听") ||
                                shelf.rawTemplate.contains("听") || shelf.title.contains("听「") -> "similar_tracks"

                            shelf.rawTemplate.isNotBlank() -> shelf.rawTemplate

                            else -> shelf.title
                        }
                    }
                val candidates = groupedShelves.values.mapNotNull { it.randomOrNull() }
                if (candidates.isNotEmpty()) {
                    listOf(candidates.random())
                } else {
                    shelves.take(1)
                }
            } else {
                shelves
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiRecommend", "getRecommendFeed failed: direction=$direction, page=$page", e)
            emptyList()
        }
    }

private val similarSongsMemoryCache = java.util.concurrent.ConcurrentHashMap<Long, Pair<Long, List<Song>>>()
private const val SIMILAR_SONGS_CACHE_TTL_MS = 3 * 60 * 1000L

/**
 * 基于指定单曲获取相似歌曲推荐（带 3 分钟内存缓存）。
 *
 * @param songId 歌曲数字 ID
 * @param songMid 歌曲 MID（可选，当 songId <= 0 时用于回退解析数字 ID）
 * @return 相似推荐歌曲列表
 */
suspend fun MusicApiService.getSimilarSongs(
    songId: Long,
    songMid: String = "",
): List<Song> =
    withContext(Dispatchers.IO) {
        var targetSongId = songId
        if (targetSongId <= 0L && songMid.isNotBlank()) {
            try {
                val detailPayload =
                    """
                    {
                      "comm": { "format": "json", "ct": 20, "cv": 18030008 },
                      "songinfo": {
                        "module": "music.pf_song_detail_svr",
                        "method": "get_song_detail_yqq",
                        "param": { "song_mid": "$songMid" }
                      }
                    }
                    """.trimIndent()
                val detailResp = postGateway(detailPayload)
                val detailRoot = Json.parseToJsonElement(detailResp).asJsonObjectOrNull
                val trackObj =
                    detailRoot
                        ?.get("songinfo")
                        .asJsonObjectOrNull
                        ?.get("data")
                        .asJsonObjectOrNull
                        ?.get("track_info")
                        .asJsonObjectOrNull
                targetSongId = trackObj?.get("id").asJsonPrimitiveOrNull?.longOrNull ?: 0L
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiRecommend", "resolve songId from songMid failed: $songMid", e)
            }
        }

        if (targetSongId <= 0L) return@withContext emptyList()

        val cached = similarSongsMemoryCache[targetSongId]
        val now = System.currentTimeMillis()
        if (cached != null && (now - cached.first) < SIMILAR_SONGS_CACHE_TTL_MS && cached.second.isNotEmpty()) {
            return@withContext cached.second
        }

        if (UserSession.isLoggedIn) {
            ensureMusicKeySafe()
        }

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey

        try {
            val payload =
                """
                {
                  "comm": { "uin": "$uin", "format": "json", "ct": 20, "cv": 18030008, "authst": "$authst" },
                  "similar": {
                    "module": "music.recommend.TrackRelationServer",
                    "method": "GetSimilarSongs",
                    "param": { "songid": $targetSongId }
                  }
                }
                """.trimIndent()

            val respJson = postGateway(payload)
            val parsedSongs = parseSimilarSongsResponse(respJson)
            if (parsedSongs.isNotEmpty()) {
                similarSongsMemoryCache[targetSongId] = Pair(System.currentTimeMillis(), parsedSongs)
            }
            parsedSongs
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiRecommend", "getSimilarSongs failed: songId=$songId", e)
            emptyList()
        }
    }

internal fun extractFeedShelves(feedJson: String): List<JsonElement> {
    val feedRoot = Json.parseToJsonElement(feedJson).asJsonObjectOrNull ?: return emptyList()
    val feedObj = (feedRoot["feed"] ?: feedRoot["req_0"]).asJsonObjectOrNull ?: return emptyList()
    return feedObj["data"].asJsonObjectOrNull?.get("v_shelf").asJsonArrayOrNull ?: emptyList()
}

internal fun parseRadioTracksResponse(respJson: String): List<Song> {
    val root = Json.parseToJsonElement(respJson).asJsonObjectOrNull ?: return emptyList()
    val tracks =
        root["radio"]
            .asJsonObjectOrNull
            ?.get("data")
            .asJsonObjectOrNull
            ?.get("tracks")
            .asJsonArrayOrNull ?: return emptyList()
    return tracks.mapNotNull { MusicApiService.parseSongFromElement(it) }
}

internal fun parseSimilarSongsResponse(respJson: String): List<Song> {
    val root = Json.parseToJsonElement(respJson).asJsonObjectOrNull ?: return emptyList()
    val dataObj = root["similar"].asJsonObjectOrNull?.get("data").asJsonObjectOrNull ?: return emptyList()
    val vecSongs =
        dataObj["vecSong"].asJsonArrayOrNull
            ?: dataObj["vecSongList"].asJsonArrayOrNull
            ?: dataObj["tracks"].asJsonArrayOrNull
            ?: return emptyList()
    return vecSongs.mapNotNull { item -> MusicApiService.parseSongFromElement(item) }
}
