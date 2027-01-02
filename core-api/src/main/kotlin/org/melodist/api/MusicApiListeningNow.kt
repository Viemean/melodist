package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.melodist.model.ListeningBulletMessage
import org.melodist.model.ListeningNowDetailPage
import org.melodist.model.ListeningNowUser

/**
 * 查询单曲「当前在听」在线人数与听众列表（分页）。
 *
 * 未登录时直接返回 null，避免无效网络请求。
 */
suspend fun MusicApiService.getListeningNowDetail(
    songId: Long,
    songType: Int = 0,
    lastEncUin: String = "",
    minListenTime: Long = 0L,
): ListeningNowDetailPage? =
    withContext(Dispatchers.IO) {
        if (songId <= 0L || !UserSession.isLoggedIn) return@withContext null
        val commJson = MusicApiService.buildAppCommJson()
        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_detail",
                    buildJsonObject {
                        put("module", "music.listening.ListeningSvr")
                        put("method", "QueryListeningDetail")
                        put(
                            "param",
                            buildJsonObject {
                                put("lastEncUin", lastEncUin)
                                put("minListenTime", minListenTime)
                                put("songType", songType)
                                put("songID", songId)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            parseListeningNowDetailResponse(responseStr)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListeningNow", "getListeningNowDetail failed songId=$songId", e)
            null
        }
    }

/**
 * 拉取单曲「当前在听」公屏历史与最新文字消息。
 *
 * 未登录时直接返回空列表。
 */
suspend fun MusicApiService.getListeningBullets(songId: Long): List<ListeningBulletMessage> =
    withContext(Dispatchers.IO) {
        if (songId <= 0L || !UserSession.isLoggedIn) return@withContext emptyList()
        val commJson = MusicApiService.buildAppCommJson()
        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_bullet",
                    buildJsonObject {
                        put("module", "music.listening.ListeningBulletSvr")
                        put("method", "GetListeningBulletInfo")
                        put(
                            "param",
                            buildJsonObject {
                                put("songID", songId)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val selfEncUin = UserSession.profile.encryptedUin
            parseListeningBulletsResponse(responseStr, selfEncUin)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListeningNow", "getListeningBullets failed songId=$songId", e)
            emptyList()
        }
    }

/**
 * 向单曲「当前在听」公屏发送一条文字消息。
 */
suspend fun MusicApiService.sendListeningBullet(
    songId: Long,
    content: String,
): Result<Unit> =
    withContext(Dispatchers.IO) {
        val trimmed = content.trim()
        if (songId <= 0L) return@withContext Result.failure(IllegalArgumentException("歌曲 ID 无效"))
        if (trimmed.isEmpty()) return@withContext Result.failure(IllegalArgumentException("消息不能为空"))
        if (!UserSession.isLoggedIn) return@withContext Result.failure(IllegalStateException("请先登录"))

        val commJson = MusicApiService.buildAppCommJson()
        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_send",
                    buildJsonObject {
                        put("module", "music.listening.ListeningBulletSvr")
                        put("method", "SendListeningBullet")
                        put(
                            "param",
                            buildJsonObject {
                                put("songID", songId)
                                put("content", trimmed)
                                put("bubbleID", 0)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqSend =
                root["req_send"]?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("发送响应异常"))
            val code = reqSend["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code == 0) {
                Result.success(Unit)
            } else {
                val msg =
                    reqSend["data"]
                        ?.jsonObject
                        ?.get("msg")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                Result.failure(
                    IllegalStateException(
                        when {
                            msg.isNotBlank() -> msg
                            code == 1000 -> "登录状态已失效，请重新登录"
                            code == 60005 -> "发送过于频繁，请稍后再试"
                            else -> "发送失败 (code=$code)"
                        },
                    ),
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListeningNow", "sendListeningBullet failed songId=$songId", e)
            Result.failure(e)
        }
    }

internal fun parseListeningNowDetailResponse(responseStr: String): ListeningNowDetailPage? {
    val root = Json.parseToJsonElement(responseStr).jsonObject
    val reqDetail = root["req_detail"]?.jsonObject ?: return null
    val code = reqDetail["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return null
    val dataObj = reqDetail["data"]?.jsonObject ?: return null

    val cnt = dataObj["cnt"]?.jsonPrimitive?.intOrNull ?: 0
    val hasMore = (dataObj["hasMore"]?.jsonPrimitive?.intOrNull ?: 0) != 0
    val minListenTime = dataObj["minListenTime"]?.jsonPrimitive?.longOrNull ?: 0L
    val infos = dataObj["infos"]?.jsonArray.orEmpty()
    val users =
        infos.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val userObj = obj["user"]?.jsonObject ?: return@mapNotNull null
            val encUin = userObj["eUin"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val nick = userObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val avatar = normalizeListeningAvatar(userObj["avatar"]?.jsonPrimitive?.contentOrNull.orEmpty())
            val listenTime = obj["listenTime"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (encUin.isBlank() && nick.isBlank()) return@mapNotNull null
            ListeningNowUser(
                encUin = encUin,
                nick = nick.ifBlank { "听众" },
                avatarUrl = avatar,
                listenTimeText = listenTime.ifBlank { "在听" },
            )
        }
    val lastEncUin = users.lastOrNull()?.encUin.orEmpty()
    return ListeningNowDetailPage(
        totalCount = cnt.coerceAtLeast(users.size),
        users = users,
        hasMore = hasMore && lastEncUin.isNotBlank(),
        nextMinListenTime = minListenTime,
        lastEncUin = lastEncUin,
    )
}

internal fun parseListeningBulletsResponse(
    responseStr: String,
    selfEncUin: String = "",
): List<ListeningBulletMessage> {
    val root = Json.parseToJsonElement(responseStr).jsonObject
    val reqBullet = root["req_bullet"]?.jsonObject ?: return emptyList()
    val code = reqBullet["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return emptyList()
    val dataObj = reqBullet["data"]?.jsonObject ?: return emptyList()
    val bullets = dataObj["bullets"]?.jsonArray.orEmpty()

    return bullets
        .mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val content =
                obj["content"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    .orEmpty()
            if (content.isEmpty()) return@mapNotNull null
            val bulletId = obj["bulletID"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val timeSec = obj["timeST"]?.jsonPrimitive?.longOrNull ?: 0L
            val type = obj["type"]?.jsonPrimitive?.intOrNull ?: 0
            val userObj = obj["user"]?.jsonObject
            val encUin =
                userObj
                    ?.get("eUin")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val nick =
                userObj
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val avatar =
                normalizeListeningAvatar(
                    userObj
                        ?.get("avatar")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty(),
                )
            ListeningBulletMessage(
                bulletId = bulletId.ifBlank { "${encUin}_${timeSec}_${content.hashCode()}" },
                content = content,
                timeSec = timeSec,
                type = type,
                encUin = encUin,
                nick = nick.ifBlank { "听众" },
                avatarUrl = avatar,
                isSelf = selfEncUin.isNotBlank() && encUin == selfEncUin,
            )
        }.sortedByDescending { it.timeSec }
}

private fun normalizeListeningAvatar(raw: String): String =
    when {
        raw.startsWith("http://") -> "https://" + raw.removePrefix("http://")
        raw.startsWith("//") -> "https:$raw"
        else -> raw
    }
