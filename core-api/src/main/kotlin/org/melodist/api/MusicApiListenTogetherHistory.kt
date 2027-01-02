package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Request
import org.melodist.model.ListenTogetherHistoryRecord
import org.melodist.model.ListenTogetherSpaceStats

private const val TAG_LISTEN_TOGETHER_HISTORY = "MusicApiListenTogether"

/**
 * 拉取当前账号历史一起听房间记录列表。
 *
 * @param reqNum 请求返回的最大记录数（默认 50 条）
 * @return 历史房间记录列表
 */
suspend fun MusicApiService.getListenTogetherHistory(reqNum: Int = 50): List<ListenTogetherHistoryRecord> =
    withContext(Dispatchers.IO) {
        val commJson = MusicApiService.buildAppCommJson()

        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_hist",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomDataRecordSvr")
                        put("method", "GetLightUGCRoomHistory")
                        put("param", buildJsonObject { put("reqNum", reqNum) })
                    },
                )
            }.toString()

        try {
            val responseStr = postSignedGateway(payload)
            parseListenTogetherHistoryResponse(responseStr)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w(TAG_LISTEN_TOGETHER_HISTORY, "getListenTogetherHistory failed", e)
            emptyList()
        }
    }

/**
 * 删除指定的一起听历史记录条目。
 *
 * @param dataId 历史记录条目唯一标识
 * @param deleteType 删除类型（1: 删除单条记录, 2: 清空全部）
 * @return 是否删除成功
 */
suspend fun MusicApiService.deleteListenTogetherHistory(
    dataId: String,
    deleteType: Int = 1,
): Boolean =
    withContext(Dispatchers.IO) {
        if (deleteType == 1 && dataId.isBlank()) return@withContext false
        val commJson = MusicApiService.buildAppCommJson()
        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_del",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomDataRecordSvr")
                        put("method", "DeleteLightUGCRoomHistory")
                        put(
                            "param",
                            buildJsonObject {
                                put("dataID", dataId)
                                put("deleteType", deleteType)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postSignedGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val code =
                root["req_del"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: -1
            if (code != 0) {
                ApiLogger.w(TAG_LISTEN_TOGETHER_HISTORY, "deleteListenTogetherHistory failed code=$code deleteType=$deleteType")
            }
            code == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w(TAG_LISTEN_TOGETHER_HISTORY, "deleteListenTogetherHistory failed: dataId=$dataId", e)
            false
        }
    }

/**
 * 同步一起听房间内的歌曲红心收藏状态。
 *
 * @param showId 房间唯一标识
 * @param songId 歌曲数字 ID
 * @param isCollect true 表示收藏，false 表示取消收藏
 * @param songType 歌曲类型（默认 0）
 * @return 服务端是否接收成功
 */
suspend fun MusicApiService.collectListenTogetherSong(
    showId: String,
    songId: Long,
    isCollect: Boolean,
    songType: Int = 0,
): Boolean =
    withContext(Dispatchers.IO) {
        if (showId.isBlank() || songId <= 0L) return@withContext false
        val param =
            buildJsonObject {
                put("showID", showId)
                put("songID", songId)
                put("songType", songType)
                put("oper", if (isCollect) 1 else 0)
            }
        executeAppCgiWithCode(
            module = "music.lightUGCRoom.LightUGCRoomSongSvr",
            method = "CollectLightUGCRoomSong",
            param = param,
            logTag = TAG_LISTEN_TOGETHER_HISTORY,
        ).first == 0
    }

/**
 * 向一起听房间发送聊天文本消息（服务端广播房间气泡并同步至双方私信会话）。
 *
 * @param showId 房间唯一标识
 * @param content 文本消息内容
 * @param songId 当前播放曲目数字 ID
 * @return 服务端是否接收成功
 */
suspend fun MusicApiService.sendListenTogetherChat(
    showId: String,
    content: String,
    songId: Long = 0L,
): Boolean =
    withContext(Dispatchers.IO) {
        val trimmed = content.trim()
        if (showId.isBlank() || trimmed.isBlank()) return@withContext false
        val param =
            buildJsonObject {
                put("showID", showId)
                put("content", trimmed)
                put("type", 0)
                put("songs", buildJsonArray {})
                put("songid", songId.coerceAtLeast(0L))
            }
        executeAppCgiWithCode(
            module = "music.lightUGCRoom.LightUGCRoomChatSvr",
            method = "SendChatMessage",
            param = param,
            logTag = TAG_LISTEN_TOGETHER_HISTORY,
        ).first == 0
    }

/**
 * 获取一起听好友空间统计数据（双方累计听歌时长、听过歌曲数、共同收藏数）。
 *
 * @param showId 房间唯一标识
 * @param targetEncUin 对方加密 UIN
 * @param selfEncUin 自身加密 UIN
 * @return 统计实体，未获取到或未登录返回 null
 */
suspend fun MusicApiService.getListenTogetherSpaceStats(
    showId: String,
    targetEncUin: String = "",
    selfEncUin: String = "",
): ListenTogetherSpaceStats? =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext null
        val uinsParam =
            when {
                selfEncUin.isNotBlank() && targetEncUin.isNotBlank() -> "$selfEncUin,$targetEncUin"
                targetEncUin.isNotBlank() -> targetEncUin
                selfEncUin.isNotBlank() -> selfEncUin
                else -> ""
            }

        val url = "https://i2.y.qq.com/n3/client/pages/close_friend_space/index.html?type=1&roomid=$showId&uins=$uinsParam"
        val requestBuilder =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", MusicApiService.WEB_USER_AGENT)

        val cookie = UserSession.getCookieHeader()
        if (cookie.isNotBlank()) {
            requestBuilder.header("Cookie", cookie)
        }

        try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val html = response.body.string()
                val prefix = "window.__ssrFirstPageData__="
                val startIndex = html.indexOf(prefix)
                if (startIndex == -1) return@withContext null
                val endIndex = html.indexOf("</script>", startIndex)
                if (endIndex == -1) return@withContext null

                val jsStatement = html.substring(startIndex + prefix.length, endIndex).trim().removeSuffix(";")
                val rawElement = Json.parseToJsonElement(jsStatement)
                val jsonContent = (rawElement as? JsonPrimitive)?.content ?: rawElement.toString()

                val rootObj = Json.parseToJsonElement(jsonContent).jsonObject
                val rsp1 = rootObj["rsp_1"]?.jsonObject ?: return@withContext null
                val req0 = rsp1["req_0"]?.jsonObject ?: return@withContext null
                val dataObj = req0["data"]?.jsonObject ?: return@withContext null
                val together = dataObj["Together"]?.jsonObject ?: return@withContext null
                val togetherData =
                    together["TogetherData"]?.jsonObject
                        ?: together["BaseData"]?.jsonObject
                        ?: return@withContext null

                val listenTimeSec = togetherData["ListenTime"]?.jsonPrimitive?.longOrNull ?: 0L
                val listenSongsCount = togetherData["ListenNum"]?.jsonPrimitive?.intOrNull ?: 0
                val favSongsCount = togetherData["FavoriteSongNum"]?.jsonPrimitive?.intOrNull ?: 0

                ListenTogetherSpaceStats(
                    listenMinutes = (listenTimeSec / 60L).coerceAtLeast(0L),
                    listenSongsCount = listenSongsCount,
                    favoriteSongsCount = favSongsCount,
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w(TAG_LISTEN_TOGETHER_HISTORY, "getListenTogetherSpaceStats failed", e)
            null
        }
    }

/**
 * 查询指定加密 UIN 用户的公开 VIP 权益状态。
 *
 * @param encUin 用户加密 UIN
 * @return 是否具有有效 VIP 权益
 */
suspend fun MusicApiService.fetchUserIsVip(encUin: String): Boolean =
    withContext(Dispatchers.IO) {
        if (encUin.isBlank()) return@withContext false
        val dataObj =
            executeAppCgi(
                module = "music.UnifiedHomepage.UnifiedHomepageSrv",
                method = "GetHomepageHeader",
                param =
                    buildJsonObject {
                        put("uin", encUin)
                        put("IsQueryTabDetail", 1)
                    },
                logTag = TAG_LISTEN_TOGETHER_HISTORY,
            ) ?: return@withContext false

        val info = dataObj["Info"]?.jsonObject ?: return@withContext false

        val isGrayIconUrl: (String) -> Boolean = { url ->
            url.contains("/d-") ||
                url.contains("gray") ||
                url.contains("grey") ||
                url.contains("unlight") ||
                url.contains("_g.") ||
                url.contains("_g_") ||
                url.contains("_off") ||
                url.contains("novip") ||
                url.contains("no_vip")
        }

        val hasVipIcon =
            info["Icons"]?.jsonArray?.any { iconEl ->
                val url =
                    iconEl.jsonObject["IconURL"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                        .lowercase()
                !isGrayIconUrl(url) &&
                    !url.contains("/audio/") &&
                    (url.contains("/vip/") || url.contains("svip") || url.contains("/pay/"))
            } == true

        val hasVipNewIcon =
            info["NewIconInfo"]?.jsonObject?.get("iconlist")?.jsonArray?.any { itemEl ->
                val obj = itemEl.jsonObject
                val helpText = obj["Helptxt"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val srcUrl =
                    obj["srcUrl"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                        .lowercase()
                srcUrl.isNotBlank() &&
                    !isGrayIconUrl(srcUrl) &&
                    !srcUrl.contains("/audio/") &&
                    !helpText.contains("开通") &&
                    !helpText.contains("听书") &&
                    (
                        helpText.contains("绿钻") ||
                            helpText.contains("VIP", ignoreCase = true) ||
                            helpText.contains("超级会员") ||
                            helpText.contains("SVIP", ignoreCase = true) ||
                            srcUrl.contains("/vip") ||
                            srcUrl.contains("svip")
                    )
            } == true

        val vipObj = info["VipInfo"]?.jsonObject
        val isVipLegacy =
            (vipObj?.get("isVip")?.jsonPrimitive?.intOrNull ?: 0) > 0 ||
                (vipObj?.get("vipType")?.jsonPrimitive?.intOrNull ?: 0) > 0

        val result = hasVipIcon || hasVipNewIcon || isVipLegacy
        ApiLogger.i(
            TAG_LISTEN_TOGETHER_HISTORY,
            "fetchUserIsVip: result=$result (icon=$hasVipIcon, newIcon=$hasVipNewIcon, legacy=$isVipLegacy)",
        )
        result
    }
