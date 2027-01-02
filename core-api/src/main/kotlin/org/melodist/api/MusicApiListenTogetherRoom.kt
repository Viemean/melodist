package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import org.melodist.model.ListenTogetherRoomInfo
import org.melodist.model.ListenTogetherSyncState
import org.melodist.model.Song

private const val TAG_LISTEN_TOGETHER = "MusicApiListenTogether"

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
        val songId = song.songId
        val songTitle = song.name
        val songsToSync =
            if (playlist.isNotEmpty()) {
                playlist.take(1000).ifEmpty { listOf(song) }
            } else {
                listOf(song)
            }
        val currIdx = songsToSync.indexOfFirst { it.songId == songId }.coerceAtLeast(0)

        val param =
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
            }

        val dataObj =
            executeAppCgi(
                module = "music.lightUGCRoom.LightUGCRoomSvr",
                method = "LightUGCRoomCreate",
                param = param,
                logTag = TAG_LISTEN_TOGETHER,
            ) ?: return@withContext null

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
                ApiLogger.w(TAG_LISTEN_TOGETHER, "JoinMatchStranger failed code=$code msg=$msg")
                Result.failure(IllegalStateException(msg.ifBlank { "随缘匹配失败 (code=$code)" }))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w(TAG_LISTEN_TOGETHER, "JoinMatchStranger error", e)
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
        val param =
            buildJsonObject {
                put("showID", showId)
                put("fromEncryptedUin", fromEncUin)
                put("entryType", 0)
                put("fromTag", 0)
                put("avatarValid", 0)
                put("musicWorldValid", 0)
                put("songInfos", buildJsonArray {})
            }
        executeAppCgiWithCode(
            module = "music.lightUGCRoom.LightUGCRoomSvr",
            method = "LightUGCRoomEntry",
            param = param,
            logTag = TAG_LISTEN_TOGETHER,
        ).first == 0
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
            ApiLogger.w(TAG_LISTEN_TOGETHER, "heartbeatListenTogetherRoom failed", e)
            null
        }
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
        val currentUin = UserSession.profile.uin
        val param =
            buildJsonObject {
                put("showID", showId)
                put("uinList", buildJsonArray { add(currentUin) })
                put("from", "player")
            }
        executeAppCgiWithCode(
            module = "music.lightUGCRoom.LightUGCRoomSvr",
            method = "LightUGCRoomQuit",
            param = param,
            logTag = TAG_LISTEN_TOGETHER,
        ).first == 0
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
        getSongsBySongIds(listOf(songId)).firstOrNull()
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

        val allSongs =
            chunks
                .map { chunkIds ->
                    async {
                        val param =
                            buildJsonObject {
                                put("ids", buildJsonArray { chunkIds.forEach { add(it) } })
                                put("types", buildJsonArray { chunkIds.forEach { add(0) } })
                            }
                        val dataObj =
                            executeAppCgi(
                                module = "music.trackInfo.UniformRuleCtrl",
                                method = "CgiGetTrackInfo",
                                param = param,
                                logTag = TAG_LISTEN_TOGETHER,
                            ) ?: return@async emptyList()
                        val tracks = dataObj["tracks"]?.jsonArray ?: return@async emptyList()
                        tracks.mapNotNull { MusicApiService.parseSongFromElement(it) }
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
        val param =
            buildJsonObject {
                put("showID", showId)
                put("cmd", 0)
            }
        val dataObj =
            executeAppCgi(
                module = "music.lightUGCRoom.LightUGCRoomSongSvr",
                method = "LightUGCRoomSongOper",
                param = param,
                logTag = TAG_LISTEN_TOGETHER,
            ) ?: return@withContext emptyList()
        val songList = dataObj["songList"]?.jsonArray ?: return@withContext emptyList()
        songList.mapNotNull { it.jsonObject["songID"]?.jsonPrimitive?.longOrNull }.filter { it > 0L }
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

        val param =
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
                    2, 3, 7 -> {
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
            }

        val code =
            executeAppCgiWithCode(
                module = "music.lightUGCRoom.LightUGCRoomSongSvr",
                method = "LightUGCRoomSongOper",
                param = param,
                logTag = TAG_LISTEN_TOGETHER,
            ).first
        ApiLogger.i(TAG_LISTEN_TOGETHER, "sendListenTogetherSongOper cmd=$cmd code=$code")
        code == 0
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
        val dataObj =
            executeAppCgi(
                module = "music.lightUGCRoom.LightUGCRoomSvr",
                method = "QueryLightUGCRoomState",
                param = buildJsonObject { put("showID", showId) },
                logTag = TAG_LISTEN_TOGETHER,
            ) ?: return@withContext null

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
    }
