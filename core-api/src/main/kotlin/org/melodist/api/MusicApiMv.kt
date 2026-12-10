package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import org.melodist.model.MvDetail
import org.melodist.model.MvFileType
import org.melodist.model.MvStreamOption
import org.melodist.model.MvUrlsResult

private const val MV_URL_PROXY_MODULE = "music.stream.MvUrlProxy"
private const val MV_URL_PROXY_METHOD = "GetMvUrls"
private const val MV_VIDEO_DATA_MODULE = "music.video.VideoData"
private const val MV_VIDEO_INFO_BATCH_METHOD = "get_video_info_batch"

private val MV_DETAIL_REQUIRED_FIELDS =
    listOf(
        "vid",
        "cover_pic",
        "duration",
        "name",
        "desc",
        "playcnt",
        "pubdate",
        "singers",
        "width",
        "height",
    )

/**
 * 获取指定 MV 的多清晰度直链列表（`music.stream.MvUrlProxy / GetMvUrls`）。
 */
suspend fun MusicApiService.getMvUrls(
    vid: String,
    preferHevc: Boolean = false,
    supportDolbyVision: Boolean = false,
): MvUrlsResult? =
    withContext(Dispatchers.IO) {
        if (vid.isBlank()) return@withContext null
        if (UserSession.isLoggedIn) {
            ensureMusicKeySafe()
        }
        val payload =
            buildJsonObject {
                put("comm", buildMvGatewayComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", MV_URL_PROXY_MODULE)
                        put("method", MV_URL_PROXY_METHOD)
                        put(
                            "param",
                            buildJsonObject {
                                put("vids", buildJsonArray { add(vid) })
                                put("request_type", 10003)
                                put("videoformat", 1)
                                put("format", if (preferHevc) 265 else 264)
                                put("guid", "melodist_mv_guid")
                                put("maxFiletype", if (supportDolbyVision) MvFileType.DOLBY_VISION else MvFileType.EXC_HIGH)
                                put("dolby", if (supportDolbyVision) 1 else 0)
                                put("caps", if (supportDolbyVision) 7 else 1)
                                put("testCdn", 0)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            parseMvUrlsResponse(vid, root["req"]?.jsonObject, allowDolbyVision = supportDolbyVision)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiMv", "getMvUrls failed: vid=$vid", e)
            null
        }
    }

/**
 * 获取指定 MV 的元数据详情（`music.video.VideoData / get_video_info_batch`）。
 */
suspend fun MusicApiService.getMvDetail(vid: String): MvDetail? =
    withContext(Dispatchers.IO) {
        if (vid.isBlank()) return@withContext null
        val payload =
            buildJsonObject {
                put("comm", buildMvGatewayComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", MV_VIDEO_DATA_MODULE)
                        put("method", MV_VIDEO_INFO_BATCH_METHOD)
                        put(
                            "param",
                            buildJsonObject {
                                put("vidlist", buildJsonArray { add(vid) })
                                put(
                                    "required",
                                    buildJsonArray {
                                        MV_DETAIL_REQUIRED_FIELDS.forEach { add(it) }
                                    },
                                )
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            parseMvDetailResponse(vid, root["req"]?.jsonObject)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiMv", "getMvDetail failed: vid=$vid", e)
            null
        }
    }

/**
 * 按 songMid 兜底查询歌曲关联的 MV vid（用于未携带 mvVid 的缓存曲目）。
 */
suspend fun MusicApiService.resolveSongMvVid(songMid: String): String =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank()) return@withContext ""
        val payload =
            buildJsonObject {
                put("comm", buildMvGatewayComm())
                put(
                    "req",
                    buildJsonObject {
                        put("module", "music.pf_song_detail_svr")
                        put("method", "get_song_detail_yqq")
                        put(
                            "param",
                            buildJsonObject {
                                put("song_mid", songMid)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val trackInfo =
                root["req"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("track_info")
                    ?.jsonObject
            extractOfficialMvVid(trackInfo?.get("mv") as? JsonObject)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiMv", "resolveSongMvVid failed: songMid=$songMid", e)
            ""
        }
    }

internal fun isPlayableMvUrl(url: String): Boolean {
    if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
        return false
    }
    val afterScheme = url.substringAfter("://", "")
    val slashIdx = afterScheme.indexOf('/')
    if (slashIdx <= 0) return false
    val pathPart = afterScheme.substring(slashIdx + 1).substringBefore('?').substringBefore('#')
    return pathPart.isNotBlank()
}

internal fun extractOfficialMvVid(mvObj: JsonObject?): String {
    if (mvObj == null) return ""
    val vid = (mvObj["vid"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    if (vid.isBlank()) return ""
    val vt = (mvObj["vt"] as? JsonPrimitive)?.intOrNull ?: 0
    if (vt != 0) return ""
    val mvId = (mvObj["id"] as? JsonPrimitive)?.longOrNull
    if (mvId != null && mvId <= 0L) return ""
    return vid
}

internal fun parseMvUrlsResponse(
    vid: String,
    reqObj: JsonObject?,
    allowDolbyVision: Boolean = true,
): MvUrlsResult? {
    if (reqObj == null) return null
    val code = reqObj["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return null
    val vidObj = ((reqObj["data"] as? JsonObject)?.get(vid) as? JsonObject) ?: return null
    val mp4Array = (vidObj["mp4"] as? JsonArray) ?: return MvUrlsResult(vid = vid)

    var requiresAuthForHigherQuality = false
    val streamsByType = linkedMapOf<Int, MvStreamOption>()

    for (elem in mp4Array) {
        val item = elem as? JsonObject ?: continue
        val itemCode = item["code"]?.jsonPrimitive?.intOrNull ?: -1
        val fileType = item["filetype"]?.jsonPrimitive?.intOrNull ?: 0
        if (!allowDolbyVision && fileType == MvFileType.DOLBY_VISION) continue
        if (itemCode == 1000 && fileType >= MvFileType.P1080) {
            requiresAuthForHigherQuality = true
            continue
        }
        if (itemCode != 0 || fileType <= 0) continue

        val urls = linkedSetOf<String>()
        (item["freeflow_url"] as? JsonArray)?.forEach { urlElem ->
            val candidate =
                (urlElem as? JsonPrimitive)
                    ?.contentOrNull
                    .orEmpty()
                    .trim()
            if (isPlayableMvUrl(candidate)) urls.add(candidate)
        }
        (item["url"] as? JsonArray)?.forEach { urlElem ->
            val candidate =
                (urlElem as? JsonPrimitive)
                    ?.contentOrNull
                    .orEmpty()
                    .trim()
            if (isPlayableMvUrl(candidate)) urls.add(candidate)
        }
        if (urls.isEmpty()) continue

        streamsByType[fileType] =
            MvStreamOption(
                fileType = fileType,
                label = MvFileType.labelOf(fileType),
                urls = urls.toList(),
                fileSize = item["fileSize"]?.jsonPrimitive?.longOrNull ?: 0L,
                expireSeconds = item["expire"]?.jsonPrimitive?.longOrNull ?: 0L,
                format = item["format"]?.jsonPrimitive?.intOrNull ?: 264,
            )
    }

    val sortedStreams = streamsByType.values.sortedByDescending { it.fileType }
    return MvUrlsResult(
        vid = vid,
        streams = sortedStreams,
        requiresAuthForHigherQuality = requiresAuthForHigherQuality,
    )
}

internal fun parseMvDetailResponse(
    vid: String,
    reqObj: JsonObject?,
): MvDetail? {
    if (reqObj == null) return null
    val code = reqObj["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return null
    val item = reqObj["data"]?.jsonObject?.get(vid)?.jsonObject ?: return null

    val singers =
        item["singers"]
            ?.jsonArray
            ?.mapNotNull { sElem ->
                (sElem as? JsonObject)
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
            }?.joinToString(" / ")
            .orEmpty()

    val rawCover = item["cover_pic"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val coverUrl = if (rawCover.startsWith("http://")) rawCover.replaceFirst("http://", "https://") else rawCover

    return MvDetail(
        vid = item["vid"]?.jsonPrimitive?.contentOrNull?.ifBlank { vid } ?: vid,
        title = item["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        singer = singers,
        desc = item["desc"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        coverUrl = coverUrl,
        durationSeconds = item["duration"]?.jsonPrimitive?.intOrNull ?: 0,
        playCount = item["playcnt"]?.jsonPrimitive?.longOrNull ?: 0L,
        publishTimeSeconds = item["pubdate"]?.jsonPrimitive?.longOrNull ?: 0L,
        width = item["width"]?.jsonPrimitive?.intOrNull ?: 0,
        height = item["height"]?.jsonPrimitive?.intOrNull ?: 0,
    )
}

private fun buildMvGatewayComm(): JsonObject =
    if (UserSession.isLoggedIn) {
        val profile = UserSession.profile
        val uin = profile.uin.ifBlank { "0" }
        val authst = profile.musicKey
        val loginType = UserSession.loginType
        buildJsonObject {
            put("ct", 11)
            put("cv", "21000520")
            put("v", "21000520")
            put("tmeAppID", "qqmusic")
            put("tmeLoginType", loginType)
            put("format", "json")
            put("uid", uin)
            put("uin", uin)
            put("qq", uin)
            if (authst.isNotBlank()) {
                put("authst", authst)
            }
        }
    } else {
        buildJsonObject {
            put("cv", 4747474)
            put("ct", 24)
            put("format", "json")
            put("platform", "yqq.json")
            put("uin", 0)
        }
    }
