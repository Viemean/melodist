package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.melodist.model.Playlist
import org.melodist.model.Song

// 歌单与收藏写操作扩展（创建、删除、重命名、隐私设置、增删歌曲及收藏）

/**
 * 创建新的自建歌单。
 *
 * @param name 歌单标题名称
 * @return 包含操作结果、新建歌单 dirId 及提示信息的 [Triple]；未登录或创建失败时返回对应的错误原因
 */
suspend fun MusicApiService.createPlaylist(name: String): Triple<Boolean, Long, String> = createPlaylistInternal(name, canRetryWithRenew = true)

private suspend fun MusicApiService.createPlaylistInternal(
    name: String,
    canRetryWithRenew: Boolean,
): Triple<Boolean, Long, String> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || name.isBlank()) return@withContext Triple(false, 0L, "未登录或歌单名为空")
        ensureMusicKeySafe()
        val escaped = Json.encodeToString(name.trim())
        val comm = MusicApiService.buildAppCommJson()
        val payload =
            """
            {
              "comm": $comm,
              "createNewPlayList": {
                "module": "music.musicasset.PlaylistBaseWrite",
                "method": "AddPlaylist",
                "param": {
                  "dirName": $escaped,
                  "dirShow": 1,
                  "dirDesc": "",
                  "dirPicUrl": "",
                  "taglist": ""
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val obj = root["createNewPlayList"]?.jsonObject ?: return@withContext Triple(false, 0L, "响应为空")
            val code = obj["code"]?.jsonPrimitive?.intOrNull ?: rootCode
            if (code == 0) {
                val dataObj = obj["data"]?.jsonObject
                val resObj = dataObj?.get("result")?.jsonObject
                val dirId =
                    resObj?.get("dirId")?.jsonPrimitive?.longOrNull
                        ?: resObj?.get("tid")?.jsonPrimitive?.longOrNull
                        ?: dataObj?.get("dirId")?.jsonPrimitive?.longOrNull
                        ?: 0L
                Triple(true, dirId, "创建成功")
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "createPlaylist returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                createPlaylistInternal(name, canRetryWithRenew = false)
            } else {
                val msg =
                    obj["data"]
                        ?.jsonObject
                        ?.get("msg")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                Triple(false, 0L, if (msg.isNotBlank()) msg else "创建失败(code=$code)")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "createPlaylist failed: name=$name", e)
            Triple(false, 0L, e.message ?: "创建异常")
        }
    }

/**
 * 删除指定的自建歌单或取消收藏第三方歌单。
 *
 * @param playlist 待删除/取消收藏的歌单模型
 * @return 操作成功返回 `true`；未登录、属于“我喜欢”默认歌单或调用失败返回 `false`
 */
suspend fun MusicApiService.deletePlaylist(playlist: Playlist): Boolean = deletePlaylistInternal(playlist, canRetryWithRenew = true)

private suspend fun MusicApiService.deletePlaylistInternal(
    playlist: Playlist,
    canRetryWithRenew: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || playlist.isMyFavorite) return@withContext false
        ensureMusicKeySafe()
        val comm = MusicApiService.buildAppCommJson()
        val payload =
            if (playlist.isCreated) {
                """
                {
                  "comm": $comm,
                  "deletePlayList": {
                    "module": "music.musicasset.PlaylistBaseWrite",
                    "method": "DelPlaylist",
                    "param": { "dirId": ${playlist.dirId} }
                  }
                }
                """.trimIndent()
            } else {
                val dissId = if (playlist.tid > 0L) playlist.tid else playlist.dirId
                val uin = UserSession.profile.uin.ifBlank { "0" }
                """
                {
                  "comm": $comm,
                  "deleteFavPlayList": {
                    "module": "music.musicasset.PlaylistFavWrite",
                    "method": "CancelFavPlaylist",
                    "param": {
                      "uin": "$uin",
                      "v_playlistId": [$dissId]
                    }
                  }
                }
                """.trimIndent()
            }

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val key = if (playlist.isCreated) "deletePlayList" else "deleteFavPlayList"
            val obj = root[key]?.jsonObject
            val code = obj?.get("code")?.jsonPrimitive?.intOrNull ?: rootCode
            val dataObj = obj?.get("data")?.jsonObject
            val result = dataObj?.get("result")?.jsonPrimitive?.intOrNull ?: 0
            val dissId = if (playlist.tid > 0L) playlist.tid else playlist.dirId
            val failedList =
                dataObj?.get("v_failedPlaylistId")?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()

            if (code == 0 && result == 0 && (playlist.isCreated || dissId !in failedList)) {
                true
            } else if ((code == 1000 || code == 10000 || code == 80105 || result == 1000 || result == 10000 || result == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "deletePlaylist returned auth error code=$code, result=$result, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                deletePlaylistInternal(playlist, canRetryWithRenew = false)
            } else {
                ApiLogger.w("MusicApiPlaylist", "deletePlaylist failed: code=$code, result=$result, failedList=$failedList, resp=$respJson")
                false
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "deletePlaylist failed", e)
            false
        }
    }

/**
 * 重命名指定的自建歌单。
 *
 * @param dirId 自建歌单目录 ID
 * @param newName 新歌单名称
 * @return 包含操作结果与提示信息的 [Pair]；未登录、属于默认歌单或调用失败时返回具体原因
 */
suspend fun MusicApiService.renamePlaylist(
    dirId: Long,
    newName: String,
): Pair<Boolean, String> = renamePlaylistInternal(dirId, newName, canRetryWithRenew = true)

/**
 * 重命名指定的自建歌单。
 *
 * @param playlist 待重命名的歌单模型
 * @param newName 新歌单名称
 * @return 包含操作结果与提示信息的 [Pair]
 */
suspend fun MusicApiService.renamePlaylist(
    playlist: Playlist,
    newName: String,
): Pair<Boolean, String> = renamePlaylist(playlist.dirId, newName)

private suspend fun MusicApiService.renamePlaylistInternal(
    dirId: Long,
    newName: String,
    canRetryWithRenew: Boolean,
): Pair<Boolean, String> =
    withContext(Dispatchers.IO) {
        val trimmed = newName.trim()
        if (!UserSession.isLoggedIn || dirId <= 0L || trimmed.isBlank()) {
            return@withContext false to "未登录或歌单名为空"
        }
        if (dirId == 201L) {
            return@withContext false to "默认歌单不可重命名"
        }
        ensureMusicKeySafe()
        val escapedName = Json.encodeToString(trimmed)
        val comm = MusicApiService.buildAppCommJson()
        val payload =
            """
            {
              "comm": $comm,
              "editPlayList": {
                "module": "music.musicasset.PlaylistBaseWrite",
                "method": "EditPlaylist",
                "param": {
                  "dirId": $dirId,
                  "mask": 1,
                  "dirNewName": $escapedName
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val obj = root["editPlayList"]?.jsonObject ?: return@withContext false to "响应为空"
            val code = obj["code"]?.jsonPrimitive?.intOrNull ?: rootCode
            if (code == 0) {
                true to "重命名成功"
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "renamePlaylist returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                renamePlaylistInternal(dirId, trimmed, canRetryWithRenew = false)
            } else {
                val msg =
                    obj["data"]
                        ?.jsonObject
                        ?.get("msg")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                false to (if (msg.isNotBlank()) msg else "重命名失败(code=$code)")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "renamePlaylist failed: dirId=$dirId, newName=$trimmed", e)
            false to (e.message ?: "重命名异常")
        }
    }

/**
 * 修改自建歌单的公开/私密状态。
 *
 * @param dirId 自建歌单目录 ID
 * @param isPrivate 是否设为私密（true 为设为私密，false 为设为公开）
 * @return 包含操作结果与提示信息的 [Pair]；未登录、属于默认歌单或调用失败时返回具体原因
 */
suspend fun MusicApiService.setPlaylistPrivacy(
    dirId: Long,
    isPrivate: Boolean,
): Pair<Boolean, String> = setPlaylistPrivacyInternal(dirId, isPrivate, canRetryWithRenew = true)

/**
 * 修改自建歌单的公开/私密状态。
 *
 * @param playlist 待修改公开状态的歌单模型
 * @param isPrivate 是否设为私密（true 为设为私密，false 为设为公开）
 * @return 包含操作结果与提示信息的 [Pair]
 */
suspend fun MusicApiService.setPlaylistPrivacy(
    playlist: Playlist,
    isPrivate: Boolean,
): Pair<Boolean, String> = setPlaylistPrivacy(playlist.dirId, isPrivate)

private suspend fun MusicApiService.setPlaylistPrivacyInternal(
    dirId: Long,
    isPrivate: Boolean,
    canRetryWithRenew: Boolean,
): Pair<Boolean, String> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || dirId <= 0L) {
            return@withContext false to "未登录或歌单不存在"
        }
        if (dirId == 201L) {
            return@withContext false to "默认歌单不可修改公开状态"
        }
        ensureMusicKeySafe()
        val showVal = if (isPrivate) 2 else 1
        val comm = MusicApiService.buildAppCommJson()
        val payload =
            """
            {
              "comm": $comm,
              "editPlayList": {
                "module": "music.musicasset.PlaylistBaseWrite",
                "method": "EditPlaylist",
                "param": {
                  "dirId": $dirId,
                  "mask": 16,
                  "dirShow": $showVal
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val obj = root["editPlayList"]?.jsonObject ?: return@withContext false to "响应为空"
            val code = obj["code"]?.jsonPrimitive?.intOrNull ?: rootCode
            if (code == 0) {
                true to (if (isPrivate) "已设为私密歌单" else "已设为公开歌单")
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "setPlaylistPrivacy returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                setPlaylistPrivacyInternal(dirId, isPrivate, canRetryWithRenew = false)
            } else {
                val msg =
                    obj["data"]
                        ?.jsonObject
                        ?.get("msg")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                false to (if (msg.isNotBlank()) msg else "设置公开状态失败(code=$code)")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "setPlaylistPrivacy failed: dirId=$dirId, isPrivate=$isPrivate", e)
            false to (e.message ?: "修改公开状态异常")
        }
    }

/**
 * 收藏指定的第三方公开歌单。
 *
 * @param playlist 待收藏的歌单模型
 * @return 收藏成功返回 `true`；未登录或操作失败返回 `false`
 */
suspend fun MusicApiService.collectPlaylist(playlist: Playlist): Boolean = collectPlaylist(dissId = if (playlist.tid > 0L) playlist.tid else playlist.dirId)

/**
 * 收藏指定 DissId 的第三方公开歌单。
 *
 * @param dissId 目标歌单 DissId
 * @return 收藏成功返回 `true`；未登录或操作失败返回 `false`
 */
suspend fun MusicApiService.collectPlaylist(dissId: Long): Boolean = collectPlaylistInternal(dissId, canRetryWithRenew = true)

private suspend fun MusicApiService.collectPlaylistInternal(
    dissId: Long,
    canRetryWithRenew: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || dissId <= 0L) return@withContext false
        ensureMusicKeySafe()
        val comm = MusicApiService.buildAppCommJson()
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val payload =
            """
            {
              "comm": $comm,
              "addFavPlayList": {
                "module": "music.musicasset.PlaylistFavWrite",
                "method": "FavPlaylist",
                "param": {
                  "uin": "$uin",
                  "v_playlistId": [$dissId]
                }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val obj = root["addFavPlayList"]?.jsonObject
            val code = obj?.get("code")?.jsonPrimitive?.intOrNull ?: rootCode
            val dataObj = obj?.get("data")?.jsonObject
            val result = dataObj?.get("result")?.jsonPrimitive?.intOrNull ?: 0
            val failedList =
                dataObj?.get("v_failedPlaylistId")?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()

            if (code == 0 && result == 0 && dissId !in failedList) {
                true
            } else if ((code == 1000 || code == 10000 || code == 80105 || result == 1000 || result == 10000 || result == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "collectPlaylist returned auth error code=$code, result=$result, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                collectPlaylistInternal(dissId, canRetryWithRenew = false)
            } else {
                ApiLogger.w("MusicApiPlaylist", "collectPlaylist failed: dissId=$dissId, code=$code, result=$result, failedList=$failedList, resp=$respJson")
                false
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "collectPlaylist failed: dissId=$dissId", e)
            false
        }
    }

/**
 * 根据歌曲 MID 解析对应的数字标识 ID。
 *
 * @param songMid 歌曲 MID 字符串
 * @return 对应的歌曲数字 ID；解析失败或参数为空返回 `0L`
 */
suspend fun MusicApiService.resolveSongId(songMid: String): Long =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank()) return@withContext 0L
        ensureMusicKeySafe()
        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val payload =
            """
            {
              "comm": { "uin": "$uin", "format": "json", "ct": 19, "cv": 1, "authst": "$authst", "tmeAppID": "qqmusic" },
              "songinfo": {
                "module": "music.pf_song_detail_svr",
                "method": "get_song_detail_yqq",
                "param": { "song_mid": "$songMid" }
              }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val trackInfo =
                root["songinfo"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("track_info")
                    ?.jsonObject
            trackInfo?.get("id")?.jsonPrimitive?.longOrNull ?: 0L
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "resolveSongId failed: songMid=$songMid", e)
            0L
        }
    }

enum class AddSongResult {
    Success,
    AlreadyExists,
    Failed,
}

/**
 * 向指定自建歌单添加单首歌曲。
 *
 * @param dirId 目标歌单目录 ID
 * @param songId 歌曲数字 ID，若为 0 将根据 `songMid` 自动解析
 * @param songMid 歌曲 MID 字符串
 * @return 结果枚举 [AddSongResult]（成功、已存在或失败）
 */
suspend fun MusicApiService.addSongToPlaylist(
    dirId: Long,
    songId: Long,
    songMid: String = "",
): AddSongResult = addSongToPlaylistInternal(dirId, songId, songMid, canRetryWithRenew = true)

private suspend fun MusicApiService.addSongToPlaylistInternal(
    dirId: Long,
    songId: Long,
    songMid: String,
    canRetryWithRenew: Boolean,
): AddSongResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || dirId <= 0L) return@withContext AddSongResult.Failed
        val actualId = if (songId <= 0L && songMid.isNotBlank()) resolveSongId(songMid) else songId
        if (actualId <= 0L) return@withContext AddSongResult.Failed

        ensureMusicKeySafe()

        val comm = MusicApiService.buildAppCommJson()
        val payload =
            """
            {
              "comm": $comm,
              "addSongsToPlayList": {
                "module": "music.musicasset.PlaylistDetailWrite",
                "method": "AddSonglist",
                "param": { "dirId": $dirId, "v_songInfo": [{ "songId": $actualId, "songType": 0 }] }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val addObj = root["addSongsToPlayList"]?.jsonObject
            val code =
                addObj?.get("code")?.jsonPrimitive?.intOrNull
                    ?: addObj?.get("subcode")?.jsonPrimitive?.intOrNull
                    ?: rootCode
            if (code == 0 && addObj != null) {
                val data = addObj["data"]?.jsonObject
                val succNum = data?.get("succ_song_num")?.jsonPrimitive?.intOrNull ?: 1
                val failNum = data?.get("fail_song_num")?.jsonPrimitive?.intOrNull ?: 0
                when {
                    succNum > 0 -> AddSongResult.Success
                    failNum > 0 -> AddSongResult.AlreadyExists
                    else -> AddSongResult.Success
                }
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "addSongToPlaylist returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                addSongToPlaylistInternal(dirId, songId, songMid, canRetryWithRenew = false)
            } else {
                AddSongResult.Failed
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "addSongToPlaylist failed: dirId=$dirId", e)
            AddSongResult.Failed
        }
    }

/**
 * 向指定自建歌单批量添加多首歌曲。
 *
 * @param dirId 目标歌单目录 ID
 * @param songs 待添加的歌曲列表
 * @return 结果枚举 [AddSongResult]（成功、已存在或失败）
 */
suspend fun MusicApiService.addSongsToPlaylist(
    dirId: Long,
    songs: List<Song>,
): AddSongResult = addSongsToPlaylistInternal(dirId, songs, canRetryWithRenew = true)

private suspend fun MusicApiService.addSongsToPlaylistInternal(
    dirId: Long,
    songs: List<Song>,
    canRetryWithRenew: Boolean,
): AddSongResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || dirId <= 0L || songs.isEmpty()) return@withContext AddSongResult.Failed
        val resolvedSongInfos =
            songs.mapNotNull { s ->
                val id =
                    if (s.songId > 0L) {
                        s.songId
                    } else if (s.songMid.isNotBlank()) {
                        resolveSongId(s.songMid)
                    } else {
                        0L
                    }
                if (id > 0L) id else null
            }
        if (resolvedSongInfos.isEmpty()) return@withContext AddSongResult.Failed

        ensureMusicKeySafe()

        val comm = MusicApiService.buildAppCommJson()
        val songInfoJson = resolvedSongInfos.joinToString(separator = ",") { """{ "songId": $it, "songType": 0 }""" }
        val payload =
            """
            {
              "comm": $comm,
              "addSongsToPlayList": {
                "module": "music.musicasset.PlaylistDetailWrite",
                "method": "AddSonglist",
                "param": { "dirId": $dirId, "v_songInfo": [$songInfoJson] }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val addObj = root["addSongsToPlayList"]?.jsonObject
            val code =
                addObj?.get("code")?.jsonPrimitive?.intOrNull
                    ?: addObj?.get("subcode")?.jsonPrimitive?.intOrNull
                    ?: rootCode
            if (code == 0 && addObj != null) {
                val data = addObj["data"]?.jsonObject
                val succNum = data?.get("succ_song_num")?.jsonPrimitive?.intOrNull ?: 1
                val failNum = data?.get("fail_song_num")?.jsonPrimitive?.intOrNull ?: 0
                when {
                    succNum > 0 -> AddSongResult.Success
                    failNum > 0 -> AddSongResult.AlreadyExists
                    else -> AddSongResult.Success
                }
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "addSongsToPlaylist returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                addSongsToPlaylistInternal(dirId, songs, canRetryWithRenew = false)
            } else {
                AddSongResult.Failed
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "addSongsToPlaylist failed: dirId=$dirId", e)
            AddSongResult.Failed
        }
    }

/**
 * 从指定自建歌单中批量删除歌曲。
 *
 * @param dirId 目标歌单目录 ID
 * @param songs 待删除的歌曲列表
 * @return 操作成功返回 `true`；未登录或操作失败返回 `false`
 */
suspend fun MusicApiService.deleteSongsFromPlaylist(
    dirId: Long,
    songs: List<Song>,
): Boolean = deleteSongsFromPlaylistInternal(dirId, songs, canRetryWithRenew = true)

private suspend fun MusicApiService.deleteSongsFromPlaylistInternal(
    dirId: Long,
    songs: List<Song>,
    canRetryWithRenew: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || dirId <= 0L || songs.isEmpty()) return@withContext false
        val resolvedSongInfos =
            songs.mapNotNull { s ->
                val id =
                    if (s.songId > 0L) {
                        s.songId
                    } else if (s.songMid.isNotBlank()) {
                        resolveSongId(s.songMid)
                    } else {
                        0L
                    }
                if (id > 0L) id else null
            }
        if (resolvedSongInfos.isEmpty()) return@withContext false

        ensureMusicKeySafe()

        val comm = MusicApiService.buildAppCommJson()
        val songInfoJson = resolvedSongInfos.joinToString(separator = ",") { """{ "songId": $it, "songType": 0 }""" }
        val payload =
            """
            {
              "comm": $comm,
              "delSongsFromPlayList": {
                "module": "music.musicasset.PlaylistDetailWrite",
                "method": "DelSonglist",
                "param": { "dirId": $dirId, "v_songInfo": [$songInfoJson] }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload, customCookieHeader = "")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val delObj = root["delSongsFromPlayList"]?.jsonObject
            val code =
                delObj?.get("code")?.jsonPrimitive?.intOrNull
                    ?: delObj?.get("subcode")?.jsonPrimitive?.intOrNull
                    ?: rootCode
            if (code == 0 && delObj != null) {
                true
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "deleteSongsFromPlaylist returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                deleteSongsFromPlaylistInternal(dirId, songs, canRetryWithRenew = false)
            } else {
                false
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "deleteSongsFromPlaylist failed: dirId=$dirId", e)
            false
        }
    }

/**
 * 从指定自建歌单中删除单首歌曲。
 *
 * @param dirId 目标歌单目录 ID
 * @param songId 歌曲数字 ID，若为 0 将根据 `songMid` 自动解析
 * @param songMid 歌曲 MID 字符串
 * @return 操作成功返回 `true`；未登录或操作失败返回 `false`
 */
suspend fun MusicApiService.deleteSongFromPlaylist(
    dirId: Long,
    songId: Long,
    songMid: String = "",
): Boolean = deleteSongFromPlaylistInternal(dirId, songId, songMid, canRetryWithRenew = true)

private suspend fun MusicApiService.deleteSongFromPlaylistInternal(
    dirId: Long,
    songId: Long,
    songMid: String,
    canRetryWithRenew: Boolean,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || dirId <= 0L) return@withContext false
        val actualId = if (songId <= 0L && songMid.isNotBlank()) resolveSongId(songMid) else songId
        if (actualId <= 0L) return@withContext false

        ensureMusicKeySafe()

        val comm = MusicApiService.buildAppCommJson()
        val payload =
            """
            {
              "comm": $comm,
              "delSongsFromPlayList": {
                "module": "music.musicasset.PlaylistDetailWrite",
                "method": "DelSonglist",
                "param": { "dirId": $dirId, "v_songInfo": [{ "songId": $actualId, "songType": 0 }] }
              }
            }
            """.trimIndent()

        try {
            val respJson = postAppGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            val delObj = root["delSongsFromPlayList"]?.jsonObject
            val code =
                delObj?.get("code")?.jsonPrimitive?.intOrNull
                    ?: delObj?.get("subcode")?.jsonPrimitive?.intOrNull
                    ?: rootCode
            if (code == 0 && delObj != null) {
                true
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "deleteSongFromPlaylist returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                deleteSongFromPlaylistInternal(dirId, songId, songMid, canRetryWithRenew = false)
            } else {
                false
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "deleteSongFromPlaylist failed: dirId=$dirId, songId=$actualId", e)
            false
        }
    }

/**
 * 将指定歌曲添加至当前用户的“我喜欢”默认歌单。
 *
 * @param songId 歌曲数字 ID
 * @param songMid 歌曲 MID 字符串
 * @return 收藏成功返回 `true`；失败或未登录返回 `false`
 */
suspend fun MusicApiService.addSongToFavorite(
    songId: Long,
    songMid: String,
): Boolean = addSongToPlaylist(dirId = 201L, songId = songId, songMid = songMid) == AddSongResult.Success

/**
 * 将指定歌曲从当前用户的“我喜欢”默认歌单中取消收藏。
 *
 * @param songId 歌曲数字 ID
 * @param songMid 歌曲 MID 字符串
 * @return 取消成功返回 `true`；失败或未登录返回 `false`
 */
suspend fun MusicApiService.deleteSongFromFavorite(
    songId: Long,
    songMid: String,
): Boolean = deleteSongFromPlaylist(dirId = 201L, songId = songId, songMid = songMid)
