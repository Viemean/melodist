package org.melodist.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.melodist.model.ListenTogetherHistoryRecord
import org.melodist.model.ListenTogetherMember
import org.melodist.model.ListenTogetherSyncState

/**
 * 解析心跳响应数据，并识别房间有效性。
 */
internal fun parseHeartbeatResponse(
    responseStr: String,
    showId: String,
): ListenTogetherSyncState? {
    val root = Json.parseToJsonElement(responseStr).jsonObject
    val reqHb = root["req_hb"]?.jsonObject ?: return null
    val code = reqHb["code"]?.jsonPrimitive?.intOrNull ?: -1
    // 1000: 房间已关闭/不存在（双人模式下一方退出时服务端销毁房间的返回码）
    // 11000 / 11001: 房间已失效/未开启
    if (code == 1000 || code == 11000 || code == 11001 || code == 10004) {
        ApiLogger.i("MusicApiListenTogether", "Heartbeat returned code=$code, room closed: showId=$showId")
        return ListenTogetherSyncState(
            showId = showId,
            isRoomValid = false,
        )
    }
    if (code != 0) {
        ApiLogger.w("MusicApiListenTogether", "Heartbeat received unexpected code=$code for showId=$showId")
        return null
    }

    val dataObj = reqHb["data"]?.jsonObject ?: return null
    val songInfo = dataObj["songInfo"]?.jsonObject
    val playingSong = songInfo?.get("playingSongInfo")?.jsonObject
    val currentSongId = playingSong?.get("songID")?.jsonPrimitive?.longOrNull ?: 0L
    val songTitle =
        playingSong
            ?.get("title")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
    val playStatus = songInfo?.get("playStatus")?.jsonPrimitive?.intOrNull ?: 0
    val songOffsetMs = songInfo?.get("songOffset")?.jsonPrimitive?.longOrNull ?: 0L
    val songPlayVersion = songInfo?.get("songPlayVersion")?.jsonPrimitive?.longOrNull ?: 0L
    val mediaVersion =
        songInfo?.get("mediaVersion")?.jsonPrimitive?.longOrNull
            ?: dataObj["mediaVersion"]?.jsonPrimitive?.longOrNull
            ?: 0L
    val playMode = dataObj["playMode"]?.jsonPrimitive?.intOrNull ?: 0
    val rawDurationText = dataObj["durationText"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val durationText = cleanListenTogetherDurationText(rawDurationText)
    val usersArray = dataObj["users"]?.jsonArray
    val usersCount = usersArray?.size ?: 1
    val userEncUins = mutableListOf<String>()
    val members = mutableListOf<ListenTogetherMember>()
    val userVipMap = mutableMapOf<String, Boolean>()
    usersArray?.forEach { userEl ->
        val userObj = userEl as? JsonObject ?: return@forEach
        val enc = userObj["encryptUin"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val nick = userObj["nick"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val headUrl = userObj["headUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (enc.isNotBlank()) {
            userEncUins.add(enc)
            members.add(
                ListenTogetherMember(
                    encryptUin = enc,
                    nick = nick,
                    headUrl = headUrl,
                ),
            )
            val hasVipField =
                userObj.containsKey("isVip") ||
                    userObj.containsKey("is_vip") ||
                    userObj.containsKey("vip") ||
                    userObj.containsKey("vipType") ||
                    userObj.containsKey("vip_type")
            if (hasVipField) {
                val isVip =
                    (userObj["isVip"]?.jsonPrimitive?.intOrNull ?: userObj["is_vip"]?.jsonPrimitive?.intOrNull ?: 0) > 0 ||
                        (userObj["vip"]?.jsonPrimitive?.intOrNull ?: 0) > 0 ||
                        (userObj["vipType"]?.jsonPrimitive?.intOrNull ?: userObj["vip_type"]?.jsonPrimitive?.intOrNull ?: 0) > 0
                userVipMap[enc] = isVip
            }
        }
    }

    return ListenTogetherSyncState(
        showId = showId,
        currentSongId = currentSongId,
        songTitle = songTitle,
        playStatus = playStatus,
        songOffsetMs = songOffsetMs,
        songPlayVersion = songPlayVersion,
        mediaVersion = mediaVersion,
        playMode = playMode,
        durationText = durationText,
        usersCount = usersCount,
        isRoomValid = true,
        userEncUins = userEncUins,
        userVipMap = userVipMap,
        members = members,
    )
}

/**
 * 解析一起听历史房间记录响应。
 */
internal fun parseListenTogetherHistoryResponse(responseStr: String): List<ListenTogetherHistoryRecord> {
    val root = Json.parseToJsonElement(responseStr).jsonObject
    val reqHist = root["req_hist"]?.jsonObject ?: return emptyList()
    val code = reqHist["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return emptyList()

    val dataObj = reqHist["data"]?.jsonObject ?: return emptyList()
    val historyList =
        (dataObj["list"] as? JsonArray)
            ?: (dataObj["historyList"] as? JsonArray)
            ?: (dataObj["records"] as? JsonArray)
            ?: (dataObj["roomList"] as? JsonArray)
            ?: return emptyList()

    return historyList.mapNotNull { itemElement ->
        try {
            val itemObj = itemElement.jsonObject
            val dataId = itemObj["dataID"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val showId = itemObj["showID"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (dataId.isBlank() && showId.isBlank()) return@mapNotNull null

            val startTime = itemObj["startTime"]?.jsonPrimitive?.longOrNull ?: 0L
            val subText = itemObj["subText"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val inviteText = itemObj["inviteText"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val userObj = itemObj["user"]?.jsonObject
            val friendEncUin =
                userObj?.get("encUin")?.jsonPrimitive?.contentOrNull
                    ?: userObj?.get("encryptUin")?.jsonPrimitive?.contentOrNull
                    ?: ""
            val friendNick =
                userObj?.get("nickname")?.jsonPrimitive?.contentOrNull
                    ?: userObj?.get("nick")?.jsonPrimitive?.contentOrNull
                    ?: ""
            val friendAvatar =
                userObj?.get("avatar")?.jsonPrimitive?.contentOrNull
                    ?: userObj?.get("headUrl")?.jsonPrimitive?.contentOrNull
                    ?: ""
            val friendOnline = userObj?.get("online")?.jsonPrimitive?.booleanOrNull ?: false

            ListenTogetherHistoryRecord(
                dataId = dataId,
                showId = showId,
                startTime = startTime,
                subText = subText,
                inviteText = inviteText,
                friendEncUin = friendEncUin,
                friendNick = friendNick,
                friendAvatar = friendAvatar,
                friendOnline = friendOnline,
            )
        } catch (_: Exception) {
            null
        }
    }
}
