package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.melodist.model.SongCreditPerson
import org.melodist.model.SongCredits
import java.util.concurrent.ConcurrentHashMap

private val songCreditsCache = ConcurrentHashMap<String, SongCredits>()
private const val SONG_CREDITS_CACHE_MAX_SIZE = 120

/**
 * 获取单曲核心演职员表与基础音乐信息（作词、作曲、编曲、制作人、流派、语种、唱片公司）。
 */
suspend fun MusicApiService.getSongCredits(
    songMid: String,
    songType: Int = 0,
): SongCredits? =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank()) return@withContext null
        songCreditsCache[songMid]?.let { return@withContext it }

        val payload =
            buildJsonObject {
                put(
                    "comm",
                    buildJsonObject {
                        put("ct", 11)
                        put("cv", "13020508")
                    },
                )
                put(
                    "req_0",
                    buildJsonObject {
                        put("module", "music.musichallSong.SongInfoServer")
                        put("method", "UniformSongDetailPage")
                        put(
                            "param",
                            buildJsonObject {
                                put("song_mid", songMid)
                                put("song_type", songType)
                                put("need_song_basic", 1)
                                put("need_song_authors", 1)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postGateway(payload)
            val credits = parseSongCreditsResponse(respJson) ?: return@withContext null
            if (!credits.isEmpty) {
                if (songCreditsCache.size >= SONG_CREDITS_CACHE_MAX_SIZE) {
                    songCreditsCache.clear()
                }
                songCreditsCache[songMid] = credits
            }
            credits
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiSongDetail", "getSongCredits failed for mid=$songMid: ${e.message}")
            null
        }
    }

internal fun parseSongCreditsResponse(respJson: String): SongCredits? {
    val root = Json.parseToJsonElement(respJson).jsonObject
    val req0 = root["req_0"]?.jsonObject ?: return null
    val code = req0["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return null

    val data = req0["data"]?.jsonObject ?: return null
    val basic = data["basic"] as? JsonObject
    val team = data["team"] as? JsonObject

    fun parseAuthors(key: String): List<SongCreditPerson> {
        val arr = team?.get(key) as? JsonArray ?: return emptyList()
        return arr
            .mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val name =
                    obj["name"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.trim()
                        .orEmpty()
                if (name.isBlank()) return@mapNotNull null
                SongCreditPerson(
                    name = name,
                    mid = obj["mid"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }.distinctBy { it.mid.ifBlank { it.name } }
    }

    fun parseBasicContent(key: String): String {
        val item = basic?.get(key) as? JsonObject ?: return ""
        return item["content"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            .orEmpty()
    }

    return SongCredits(
        lyricists = parseAuthors("word_author"),
        composers = parseAuthors("music_author"),
        arrangers = parseAuthors("arranger"),
        producers = parseAuthors("producer"),
        genre = parseBasicContent("genre"),
        language = parseBasicContent("language"),
        companyName = parseBasicContent("company_name"),
    )
}

/**
 * 批量获取歌曲情绪风格分类标签 ID 列表。
 */
suspend fun MusicApiService.getSongLabelIds(songIds: List<Long>): Map<Long, List<Int>> =
    withContext(Dispatchers.IO) {
        val validIds = songIds.filter { it > 0L }.distinct()
        if (validIds.isEmpty()) return@withContext emptyMap()

        val payload =
            buildJsonObject {
                put(
                    "comm",
                    buildJsonObject {
                        put("ct", 11)
                        put("cv", "13020508")
                    },
                )
                put(
                    "req_0",
                    buildJsonObject {
                        put("module", "quku.RulesContent.MediaRules")
                        put("method", "GetMediaRules")
                        put(
                            "param",
                            buildJsonObject {
                                put("bid", 31)
                                put("mediaType", 0)
                                put(
                                    "mediaIdList",
                                    buildJsonArray {
                                        validIds.forEach { add(it) }
                                    },
                                )
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postGateway(payload)
            parseSongLabelIdsResponse(respJson)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiSongDetail", "getSongLabelIds failed: ${e.message}")
            emptyMap()
        }
    }

internal fun parseSongLabelIdsResponse(respJson: String): Map<Long, List<Int>> {
    val root = Json.parseToJsonElement(respJson).jsonObject
    val req0 = root["req_0"]?.jsonObject ?: return emptyMap()
    if ((req0["code"]?.jsonPrimitive?.intOrNull ?: -1) != 0) return emptyMap()

    val data = req0["data"]?.jsonObject ?: return emptyMap()
    if ((data["retCode"]?.jsonPrimitive?.intOrNull ?: -1) != 0) return emptyMap()

    val resultData = data["resultData"] as? JsonArray ?: return emptyMap()
    val result = LinkedHashMap<Long, List<Int>>(resultData.size)
    for (elem in resultData) {
        val obj = elem as? JsonObject ?: continue
        val mediaId = obj["mediaId"]?.jsonPrimitive?.longOrNull ?: continue
        if (mediaId <= 0L) continue
        val ruleIds =
            (obj["ruleIdList"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.intOrNull }
                .orEmpty()
        result[mediaId] = ruleIds
    }
    return result
}
