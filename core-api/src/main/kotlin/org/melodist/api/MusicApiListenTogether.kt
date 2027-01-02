package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.melodist.model.ListenTogetherHistoryRecord
import org.melodist.model.ListenTogetherMember
import org.melodist.model.ListenTogetherRoomInfo
import org.melodist.model.ListenTogetherSpaceStats
import org.melodist.model.ListenTogetherSyncState
import org.melodist.model.Song

/**
 * 创建一起听房间并返回房间信息及外部落地页链接。
 *
 * @param song 初始播放歌曲
 * @param playlist 当前待播放列表
 * @return 房间信息实体，创建失败时返回 null
 */
suspend fun MusicApiService.createListenTogetherRoom(
    song: Song,
    playlist: List<Song> = emptyList(),
    offsetMs: Long = 0L,
    playStatus: Int = 2,
    playMode: Int = 0,
    isMatchStranger: Boolean = false,
): ListenTogetherRoomInfo? =
    withContext(Dispatchers.IO) {
        val commJson = MusicApiService.buildAppCommJson()
        val songId = song.songId
        val songTitle = song.name

        val songsToSync =
            if (playlist.isNotEmpty()) {
                playlist.take(1000).ifEmpty { listOf(song) }
            } else {
                listOf(song)
            }
        val currIdx = songsToSync.indexOfFirst { it.songId == songId }.coerceAtLeast(0)

        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_create",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomSvr")
                        put("method", "LightUGCRoomCreate")
                        put(
                            "param",
                            buildJsonObject {
                                put("fromTag", 0)
                                put("playStatus", playStatus)
                                put("playMode", playMode)
                                put("songOffset", offsetMs)
                                put("seekTime", offsetMs)
                                put("sourceType", 0)
                                put("avatarValid", 0)
                                put("musicWorldValid", 0)
                                put("isAITogether", 0)
                                put("isMatchStranger", if (isMatchStranger) 1 else 0)
                                put(
                                    "songPlaying",
                                    buildJsonObject {
                                        put("songID", songId)
                                        put("songType", 0)
                                        put("songIndex", currIdx)
                                        put("title", songTitle)
                                    },
                                )
                                put(
                                    "songInfos",
                                    buildJsonArray {
                                        songsToSync.forEachIndexed { idx, s ->
                                            add(
                                                buildJsonObject {
                                                    put("songID", s.songId)
                                                    put("songType", 0)
                                                    put("songIndex", idx)
                                                    put("title", s.name)
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqCreate = root["req_create"]?.jsonObject ?: return@withContext null
            val code = reqCreate["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) {
                ApiLogger.w("MusicApiListenTogether", "LightUGCRoomCreate failed code=$code")
                return@withContext null
            }

            val dataObj = reqCreate["data"]?.jsonObject ?: return@withContext null
            val entryInfo = dataObj["entryInfo"]?.jsonObject ?: return@withContext null
            val roomInfo = entryInfo["roomInfo"]?.jsonObject ?: return@withContext null
            val showId = roomInfo["showID"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
            val creatorUin = roomInfo["createUin"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val shareUrl =
                "https://i.y.qq.com/n2/m/share/listen_together/index.html?showid=$showId&songid=$songId"

            ListenTogetherRoomInfo(
                showId = showId,
                creatorUin = creatorUin,
                shareUrl = shareUrl,
                currentSongId = songId,
                currentSongTitle = songTitle,
                usersCount = 1,
                isValid = true,
                playMode = playMode,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "createListenTogetherRoom failed", e)
            null
        }
    }

/**
 * 将已创建的随缘匹配房间提交至服务端陌生人匹配池。
 *
 * @param showId 房间唯一标识
 * @return 入池结果，失败时携带服务端错误提示
 */
suspend fun MusicApiService.joinMatchStranger(showId: String): Result<Unit> =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext Result.failure(IllegalArgumentException("房间 ID 不能为空"))
        val commJson = MusicApiService.buildAppCommJson()

        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_match",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomMatchSvr")
                        put("method", "JoinMatchStranger")
                        put(
                            "param",
                            buildJsonObject {
                                put("showID", showId)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqMatch =
                root["req_match"]?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("随缘匹配响应异常"))
            val code = reqMatch["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code == 0) {
                Result.success(Unit)
            } else {
                val msg =
                    reqMatch["data"]
                        ?.jsonObject
                        ?.get("msg")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                ApiLogger.w("MusicApiListenTogether", "JoinMatchStranger failed code=$code msg=$msg")
                Result.failure(IllegalStateException(msg.ifBlank { "随缘匹配失败 (code=$code)" }))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "JoinMatchStranger error", e)
            Result.failure(e)
        }
    }

/**
 * 加入已存在的一起听房间。
 *
 * @param showId 房间唯一标识 (例如 LUGC...)
 * @param fromEncUin 邀请者加密 UIN
 * @return 是否加入成功
 */
suspend fun MusicApiService.joinListenTogetherRoom(
    showId: String,
    fromEncUin: String = "",
): Boolean =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext false
        val commJson = MusicApiService.buildAppCommJson()

        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_join",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomSvr")
                        put("method", "LightUGCRoomEntry")
                        put(
                            "param",
                            buildJsonObject {
                                put("showID", showId)
                                put("fromEncryptedUin", fromEncUin)
                                put("entryType", 0)
                                put("fromTag", 0)
                                put("avatarValid", 0)
                                put("musicWorldValid", 0)
                                put("songInfos", buildJsonArray {})
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqJoin = root["req_join"]?.jsonObject ?: return@withContext false
            val code = reqJoin["code"]?.jsonPrimitive?.intOrNull ?: -1
            code == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "joinListenTogetherRoom failed", e)
            false
        }
    }

/**
 * 发送一起听心跳并拉取当前房间的实时播放与成员状态。
 *
 * @param showId 房间唯一标识
 * @return 实时同步状态，房间已关闭时返回 isRoomValid = false
 */
suspend fun MusicApiService.heartbeatListenTogetherRoom(showId: String): ListenTogetherSyncState? =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext null
        val commJson = MusicApiService.buildAppCommJson()

        val payload =
            """
            {
              "comm": $commJson,
              "req_hb": {
                "module": "music.lightUGCRoom.LightUGCRoomSvr",
                "method": "LightUGCRoomHeartBeat",
                "param": { "showID": "$showId" }
              }
            }
            """.trimIndent()

        try {
            val responseStr = postAppGateway(payload)
            parseHeartbeatResponse(responseStr, showId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "heartbeatListenTogetherRoom failed", e)
            null
        }
    }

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
 * 退出指定的一起听房间。
 *
 * @param showId 房间唯一标识
 * @return 是否成功请求退出
 */
suspend fun MusicApiService.quitListenTogetherRoom(showId: String): Boolean =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext false
        val commJson = MusicApiService.buildAppCommJson()
        val currentUin = UserSession.profile.uin

        val payload =
            """
            {
              "comm": $commJson,
              "req_quit": {
                "module": "music.lightUGCRoom.LightUGCRoomSvr",
                "method": "LightUGCRoomQuit",
                "param": {
                  "showID": "$showId",
                  "uinList": ["$currentUin"],
                  "from": "player"
                }
              }
            }
            """.trimIndent()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqQuit = root["req_quit"]?.jsonObject ?: return@withContext false
            val code = reqQuit["code"]?.jsonPrimitive?.intOrNull ?: -1
            code == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "quitListenTogetherRoom failed", e)
            false
        }
    }

/**
 * 通过歌曲数字 ID 检索并构建完整的 Song 实体。
 *
 * @param songId 歌曲数字 ID
 * @return 解析得到的完整 Song 实体，失败返回 null
 */
suspend fun MusicApiService.getSongBySongId(songId: Long): Song? =
    withContext(Dispatchers.IO) {
        if (songId <= 0L) return@withContext null
        val list = getSongsBySongIds(listOf(songId))
        list.firstOrNull()
    }

/**
 * 批量通过歌曲数字 ID 集合检索并构建完整的 Song 实体列表。
 *
 * @param songIds 歌曲数字 ID 集合
 * @return 解析得到的完整 Song 列表
 */
suspend fun MusicApiService.getSongsBySongIds(songIds: List<Long>): List<Song> =
    withContext(Dispatchers.IO) {
        val validIds = songIds.filter { it > 0L }
        if (validIds.isEmpty()) return@withContext emptyList()
        val distinctIds = validIds.distinct().take(1000)
        val chunks = distinctIds.chunked(100)
        val commJson = MusicApiService.buildAppCommJson()

        val allSongs =
            chunks
                .map { chunkIds ->
                    async {
                        val payload =
                            buildJsonObject {
                                put("comm", Json.parseToJsonElement(commJson))
                                put(
                                    "req_track",
                                    buildJsonObject {
                                        put("module", "music.trackInfo.UniformRuleCtrl")
                                        put("method", "CgiGetTrackInfo")
                                        put(
                                            "param",
                                            buildJsonObject {
                                                put(
                                                    "ids",
                                                    buildJsonArray {
                                                        chunkIds.forEach { add(it) }
                                                    },
                                                )
                                                put(
                                                    "types",
                                                    buildJsonArray {
                                                        chunkIds.forEach { add(0) }
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            }.toString()

                        try {
                            val responseStr = postAppGateway(payload)
                            val root = Json.parseToJsonElement(responseStr).jsonObject
                            val reqTrack = root["req_track"]?.jsonObject ?: return@async emptyList()
                            val dataObj = reqTrack["data"]?.jsonObject ?: return@async emptyList()
                            val tracks = dataObj["tracks"]?.jsonArray ?: return@async emptyList()
                            tracks.mapNotNull { MusicApiService.parseSongFromElement(it) }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            ApiLogger.w("MusicApiListenTogether", "getSongsBySongIds chunk failed", e)
                            emptyList()
                        }
                    }
                }.awaitAll()
                .flatten()

        val songMap = allSongs.associateBy { it.songId }
        validIds.mapNotNull { songMap[it] }
    }

/**
 * 初次入房拉取当前房间媒体信息与完整曲目 ID 列表 (cmd=0)。
 *
 * @param showId 房间唯一标识
 * @return 房间内的歌曲数字 ID 队列
 */
suspend fun MusicApiService.getListenTogetherSongList(showId: String): List<Long> =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext emptyList()
        val commJson = MusicApiService.buildAppCommJson()

        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_oper",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomSongSvr")
                        put("method", "LightUGCRoomSongOper")
                        put(
                            "param",
                            buildJsonObject {
                                put("showID", showId)
                                put("cmd", 0)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqOper = root["req_oper"]?.jsonObject ?: return@withContext emptyList()
            val dataObj = reqOper["data"]?.jsonObject ?: return@withContext emptyList()
            val songList = dataObj["songList"]?.jsonArray ?: return@withContext emptyList()
            songList.mapNotNull { it.jsonObject["songID"]?.jsonPrimitive?.longOrNull }.filter { it > 0L }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "getListenTogetherSongList failed", e)
            emptyList()
        }
    }

/**
 * 向上报房间歌曲播放控制操作（播放、暂停、进度跳转、切歌、切换循环模式）。
 *
 * @param showId 房间唯一标识
 * @param cmd 指令码：1 全量队列同步，2 恢复播放，3 暂停，4 切歌，6 切换播放模式，7 进度跳转
 * @param songId 目标曲目 ID
 * @param songTitle 目标曲目名称
 * @param songIndex 目标曲目在播放列表中的索引
 * @param offsetMs 当前播放进度偏移（毫秒）
 * @param playlist 同步队列曲目列表（仅在 cmd = 1 时有效）
 * @param playMode 播放循环模式（0: 列表循环, 1: 随机播放, 2: 单曲循环）
 * @param mediaVersion 当前房间媒体版本号，用于防并发覆盖
 * @return 操作是否成功被服务端接收
 */
suspend fun MusicApiService.sendListenTogetherSongOper(
    showId: String,
    cmd: Int,
    songId: Long = 0L,
    songTitle: String = "",
    songIndex: Int = 0,
    offsetMs: Long = 0L,
    playlist: List<Song> = emptyList(),
    playMode: Int = 0,
    mediaVersion: Long = 0L,
): Boolean =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext false
        val commJson = MusicApiService.buildAppCommJson()

        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_oper",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomSongSvr")
                        put("method", "LightUGCRoomSongOper")
                        put(
                            "param",
                            buildJsonObject {
                                put("showID", showId)
                                put("cmd", cmd)
                                put("playMode", playMode)
                                if (mediaVersion > 0L) {
                                    put("mediaVersion", mediaVersion)
                                }
                                put("sourceType", 0)
                                put("playlistType", 0)
                                when (cmd) {
                                    2 -> {
                                        put("seekTime", offsetMs)
                                        put("songOffset", offsetMs)
                                        if (songId > 0L) {
                                            put(
                                                "songPlaying",
                                                buildJsonObject {
                                                    put("songID", songId)
                                                    put("songType", 0)
                                                    put("songIndex", songIndex)
                                                    if (songTitle.isNotBlank()) put("title", songTitle)
                                                },
                                            )
                                        }
                                    }

                                    3 -> {
                                        put("seekTime", offsetMs)
                                        put("songOffset", offsetMs)
                                        if (songId > 0L) {
                                            put(
                                                "songPlaying",
                                                buildJsonObject {
                                                    put("songID", songId)
                                                    put("songType", 0)
                                                    put("songIndex", songIndex)
                                                    if (songTitle.isNotBlank()) put("title", songTitle)
                                                },
                                            )
                                        }
                                    }

                                    7 -> {
                                        put("seekTime", offsetMs)
                                        put("songOffset", offsetMs)
                                        if (songId > 0L) {
                                            put(
                                                "songPlaying",
                                                buildJsonObject {
                                                    put("songID", songId)
                                                    put("songType", 0)
                                                    put("songIndex", songIndex)
                                                    if (songTitle.isNotBlank()) put("title", songTitle)
                                                },
                                            )
                                        }
                                    }

                                    4 -> {
                                        put("songOffset", 0)
                                        put(
                                            "songPlaying",
                                            buildJsonObject {
                                                put("songID", songId)
                                                put("songType", 0)
                                                put("songIndex", songIndex)
                                                if (songTitle.isNotBlank()) put("title", songTitle)
                                            },
                                        )
                                    }

                                    1 -> {
                                        put("seekTime", offsetMs)
                                        put("songOffset", offsetMs)
                                        if (songId > 0L) {
                                            put(
                                                "songPlaying",
                                                buildJsonObject {
                                                    put("songID", songId)
                                                    put("songType", 0)
                                                    put("songIndex", songIndex)
                                                    if (songTitle.isNotBlank()) put("title", songTitle)
                                                },
                                            )
                                        }
                                        if (playlist.isNotEmpty()) {
                                            put(
                                                "songList",
                                                buildJsonArray {
                                                    playlist.take(1000).forEachIndexed { idx, s ->
                                                        add(
                                                            buildJsonObject {
                                                                put("songID", s.songId)
                                                                put("songType", 0)
                                                                put("songIndex", idx)
                                                                put("title", s.name)
                                                            },
                                                        )
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqOper = root["req_oper"]?.jsonObject ?: return@withContext false
            val code = reqOper["code"]?.jsonPrimitive?.intOrNull ?: -1
            ApiLogger.i("MusicApiListenTogether", "sendListenTogetherSongOper cmd=$cmd code=$code")
            code == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "sendListenTogetherSongOper failed cmd=$cmd", e)
            false
        }
    }

/**
 * 查询指定房间的当前实时静态状态与成员列表。
 *
 * @param showId 房间唯一标识
 * @return 房间详情，房间不存在或已结束返回 null
 */
suspend fun MusicApiService.getListenTogetherRoomState(showId: String): ListenTogetherRoomInfo? =
    withContext(Dispatchers.IO) {
        if (showId.isBlank()) return@withContext null
        val commJson = MusicApiService.buildAppCommJson()

        val payload =
            """
            {
              "comm": $commJson,
              "req_query": {
                "module": "music.lightUGCRoom.LightUGCRoomSvr",
                "method": "QueryLightUGCRoomState",
                "param": { "showID": "$showId" }
              }
            }
            """.trimIndent()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val reqQuery = root["req_query"]?.jsonObject ?: return@withContext null
            val code = reqQuery["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) return@withContext null

            val dataObj = reqQuery["data"]?.jsonObject ?: return@withContext null
            val roomInfo = dataObj["roomInfo"]?.jsonObject ?: return@withContext null
            val together = roomInfo["together"]?.jsonObject
            val isTogetherValid = together?.get("valid")?.jsonPrimitive?.contentOrNull == "true"
            val users = (dataObj["users"] as? JsonArray) ?: JsonArray(emptyList())

            val creatorUin = roomInfo["createUin"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val encUin = UserSession.profile.encryptedUin
            val shareUrl =
                buildString {
                    append("https://i.y.qq.com/n2/m/share/listen_together/index.html?showid=")
                    append(java.net.URLEncoder.encode(showId, "UTF-8"))
                    append("&songid=0")
                    if (encUin.isNotBlank()) {
                        append("&share_encrypt_uin=")
                        append(java.net.URLEncoder.encode(encUin, "UTF-8"))
                    }
                }
            ListenTogetherRoomInfo(
                showId = showId,
                creatorUin = creatorUin,
                shareUrl = shareUrl,
                usersCount = users.size,
                isValid = isTogetherValid,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "getListenTogetherRoomState failed", e)
            null
        }
    }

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
            ApiLogger.w("MusicApiListenTogether", "getListenTogetherHistory failed", e)
            emptyList()
        }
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
                ApiLogger.w("MusicApiListenTogether", "deleteListenTogetherHistory failed code=$code deleteType=$deleteType")
            }
            code == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "deleteListenTogetherHistory failed: dataId=$dataId", e)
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
        val commJson = MusicApiService.buildAppCommJson()
        val oper = if (isCollect) 1 else 0
        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_collect",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomSongSvr")
                        put("method", "CollectLightUGCRoomSong")
                        put(
                            "param",
                            buildJsonObject {
                                put("showID", showId)
                                put("songID", songId)
                                put("songType", songType)
                                put("oper", oper)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val code =
                root["req_collect"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: -1
            code == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "collectListenTogetherSong failed: showId=$showId, songId=$songId", e)
            false
        }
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
        val commJson = MusicApiService.buildAppCommJson()
        val payload =
            buildJsonObject {
                put("comm", Json.parseToJsonElement(commJson))
                put(
                    "req_chat",
                    buildJsonObject {
                        put("module", "music.lightUGCRoom.LightUGCRoomChatSvr")
                        put("method", "SendChatMessage")
                        put(
                            "param",
                            buildJsonObject {
                                put("showID", showId)
                                put("content", trimmed)
                                put("type", 0)
                                put("songs", buildJsonArray {})
                                put("songid", songId.coerceAtLeast(0L))
                            },
                        )
                    },
                )
            }.toString()

        try {
            val responseStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(responseStr).jsonObject
            val code =
                root["req_chat"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: -1
            if (code != 0) {
                ApiLogger.w("MusicApiListenTogether", "sendListenTogetherChat failed code=$code showId=$showId")
            }
            code == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiListenTogether", "sendListenTogetherChat failed: showId=$showId", e)
            false
        }
    }

private val DURATION_IMG_TAG_REGEX = Regex("""<img\b[^>]*>.*?</img>""", RegexOption.IGNORE_CASE)
private val DURATION_ANY_TAG_REGEX = Regex("""<[^>]+>""")

/**
 * 清理一起听心跳返回的 `durationText` 富文本标记（例如 `<weListen>...</weListen><img>...</img>`）。
 */
internal fun cleanListenTogetherDurationText(raw: String): String {
    if (raw.isBlank()) return ""
    return raw
        .replace(DURATION_IMG_TAG_REGEX, "")
        .replace(DURATION_ANY_TAG_REGEX, "")
        .trim()
}

/**
 * 从 URL 中解析一起听落地页参数。
 *
 * @param urlString 待解析的目标链接
 * @return Triple(showId, encUin, songId)
 */
private fun parseFromListenTogetherHttpUrl(urlString: String): Triple<String, String, Long> {
    val httpUrl = urlString.toHttpUrlOrNull() ?: return Triple("", "", 0L)
    val showId = httpUrl.queryParameter("showid").orEmpty()
    val encUin =
        httpUrl.queryParameter("share_encrypt_uin")?.ifBlank { null }
            ?: httpUrl.queryParameter("hosteuin").orEmpty()
    val songId = httpUrl.queryParameter("songid")?.toLongOrNull() ?: 0L
    return Triple(showId, encUin, songId)
}

/**
 * 解析并还原一起听分享文本，支持识别落地页 URL、原始房间号以及短链接重定向。
 *
 * @param rawText 用户输入的文本
 * @return Triple(showId, encUin, songId)
 */
suspend fun MusicApiService.resolveListenTogetherShareTarget(rawText: String): Triple<String, String, Long> =
    withContext(Dispatchers.IO) {
        if (rawText.isBlank()) return@withContext Triple("", "", 0L)

        val cleanText = rawText.trim()

        // 尝试从文本中提取 URL
        val urlRegex = Regex("https?://[a-zA-Z0-9\\-._~:/?#\\[\\]@!$&'*+,;=%]+")
        var matchedUrl = urlRegex.find(cleanText)?.value
        if (matchedUrl == null) {
            val domainRegex = Regex("(?:[a-zA-Z0-9-]+\\.)*y\\.qq\\.com/[a-zA-Z0-9\\-._~:/?#\\[\\]@!$&'*+,;=%]+")
            val domainMatch = domainRegex.find(cleanText)?.value
            if (domainMatch != null) {
                matchedUrl = "https://$domainMatch"
            }
        }

        if (matchedUrl != null) {
            val trimmedUrl = matchedUrl.trimEnd(',', '.', ';', ')', '，', '。')
            val initialParsed = parseFromListenTogetherHttpUrl(trimmedUrl)
            if (initialParsed.first.isNotBlank()) {
                return@withContext initialParsed
            }

            // 若直接解析未获得 showId，发起网络探测获取 302 重定向落地页
            try {
                val redirectClient =
                    client
                        .newBuilder()
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .build()

                val request =
                    Request
                        .Builder()
                        .url(trimmedUrl)
                        .header("User-Agent", MusicApiService.WEB_USER_AGENT)
                        .build()

                redirectClient.newCall(request).execute().use { response ->
                    val location = response.header("Location")
                    if (!location.isNullOrBlank()) {
                        val resolvedHttpUrl =
                            response.request.url
                                .resolve(location)
                                ?.toString() ?: location
                        val resolved = parseFromListenTogetherHttpUrl(resolvedHttpUrl)
                        if (resolved.first.isNotBlank()) {
                            return@withContext resolved
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiListenTogether", "resolve short url redirect failed", e)
            }
        }

        // 兜底正则匹配房间号 (LUGC 开头)
        val lugcMatch = Regex("LUGC[0-9a-zA-Z]+").find(cleanText)
        if (lugcMatch != null) {
            return@withContext Triple(lugcMatch.value, "", 0L)
        }

        Triple("", "", 0L)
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
            ApiLogger.w("MusicApiListenTogether", "getListenTogetherSpaceStats failed", e)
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
        val commJson = MusicApiService.buildAppCommJson()
        val payload =
            """
            {
              "comm": $commJson,
              "profile": {
                "module": "music.UnifiedHomepage.UnifiedHomepageSrv",
                "method": "GetHomepageHeader",
                "param": { "uin": "$encUin", "IsQueryTabDetail": 1 }
              }
            }
            """.trimIndent()
        try {
            val respStr = postAppGateway(payload)
            val root = Json.parseToJsonElement(respStr).jsonObject
            val info =
                root["profile"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("Info")
                    ?.jsonObject ?: return@withContext false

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
                "MusicApiListenTogether",
                "fetchUserIsVip: result=$result (icon=$hasVipIcon, newIcon=$hasVipNewIcon, legacy=$isVipLegacy)",
            )
            result
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
    }
