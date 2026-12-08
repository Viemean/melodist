package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.Playlist
import org.melodist.model.Song
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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
            val key = if (playlist.isCreated) "deletePlayList" else "deleteFavPlayList"
            val obj = root[key] as? JsonObject
            val code = obj?.get("code")?.jsonPrimitive?.intOrNull ?: -1
            val dataObj = obj?.get("data") as? JsonObject
            val result = dataObj?.get("result")?.jsonPrimitive?.intOrNull ?: 0
            val dissId = if (playlist.tid > 0L) playlist.tid else playlist.dirId
            val failedList =
                (dataObj?.get("v_failedPlaylistId") as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()

            if (obj != null && code == 0 && result == 0 && (playlist.isCreated || dissId !in failedList)) {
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
 * 编辑自建歌单信息（支持按需组合修改名称、简介与封面图片 URL）。
 *
 * @param dirId 自建歌单目录 ID
 * @param newName 新歌单名称（null 表示不修改）
 * @param newDesc 新歌单简介（null 表示不修改）
 * @param newPicUrl 新歌单封面 URL（null 表示不修改）
 * @return 包含操作结果与提示信息的 [Pair]
 */
suspend fun MusicApiService.editPlaylist(
    dirId: Long,
    newName: String? = null,
    newDesc: String? = null,
    newPicUrl: String? = null,
): Pair<Boolean, String> =
    editPlaylistInternal(
        dirId = dirId,
        newName = newName,
        newDesc = newDesc,
        newPicUrl = newPicUrl,
        canRetryWithRenew = true,
    )

/**
 * 编辑自建歌单信息（支持按需组合修改名称、简介与封面图片 URL）。
 */
suspend fun MusicApiService.editPlaylist(
    playlist: Playlist,
    newName: String? = null,
    newDesc: String? = null,
    newPicUrl: String? = null,
): Pair<Boolean, String> = editPlaylist(playlist.dirId, newName = newName, newDesc = newDesc, newPicUrl = newPicUrl)

private suspend fun MusicApiService.editPlaylistInternal(
    dirId: Long,
    newName: String?,
    newDesc: String?,
    newPicUrl: String?,
    canRetryWithRenew: Boolean,
): Pair<Boolean, String> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn || dirId <= 0L) {
            return@withContext false to "未登录或歌单不存在"
        }
        if (dirId == 201L) {
            return@withContext false to "默认歌单不可编辑"
        }
        val trimmedName = newName?.trim()
        if (trimmedName != null && trimmedName.isBlank()) {
            return@withContext false to "歌单名称不能为空"
        }
        val trimmedPicUrl = newPicUrl?.trim()?.takeIf { it.isNotBlank() }

        var mask = 0L
        val fields = mutableListOf<String>()
        if (trimmedName != null) {
            mask = mask or 1L
            fields.add(""""dirNewName": ${Json.encodeToString(trimmedName)}""")
        }
        if (newDesc != null) {
            mask = mask or 2L
            fields.add(""""dirNewDesc": ${Json.encodeToString(newDesc.trim())}""")
        }
        if (trimmedPicUrl != null) {
            mask = mask or 4L
            fields.add(""""dirNewPicUrl": ${Json.encodeToString(trimmedPicUrl)}""")
        }
        if (mask == 0L) {
            return@withContext false to "未检测到修改内容"
        }

        ensureMusicKeySafe()
        val comm = MusicApiService.buildAppCommJson()
        val fieldsJson = fields.joinToString(",\n                  ")
        val payload =
            """
            {
              "comm": $comm,
              "editPlayList": {
                "module": "music.musicasset.PlaylistBaseWrite",
                "method": "EditPlaylist",
                "param": {
                  "dirId": $dirId,
                  "mask": $mask,
                  $fieldsJson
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
                true to "歌单信息已更新"
            } else if ((code == 1000 || code == 10000 || code == 80105) && canRetryWithRenew) {
                ApiLogger.i("MusicApiPlaylist", "editPlaylist returned auth error $code, refreshing music key")
                ensureMusicKeySafe(forceRefresh = true)
                editPlaylistInternal(dirId, newName, newDesc, newPicUrl, canRetryWithRenew = false)
            } else {
                val msg =
                    obj["data"]
                        ?.jsonObject
                        ?.get("msg")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                false to (if (msg.isNotBlank()) msg else "更新失败(code=$code)")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "editPlaylist failed: dirId=$dirId, mask=$mask", e)
            false to (e.message ?: "更新歌单异常")
        }
    }

/**
 * 上传歌单封面图片至官方文件存储并返回 CDN 图片地址。
 *
 * 链路：`music.filesys.FileSystem/InitUpload` -> 腾讯云 COS V5 PUT -> `music.filesys.FileSystem/FinishUpload`。
 */
suspend fun MusicApiService.uploadPlaylistCover(
    imageBytes: ByteArray,
    fileName: String = "cover.jpg",
): Result<String> = uploadPlaylistCoverInternal(imageBytes, fileName, canRetryWithRenew = true)

private suspend fun MusicApiService.uploadPlaylistCoverInternal(
    imageBytes: ByteArray,
    fileName: String,
    canRetryWithRenew: Boolean,
): Result<String> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext Result.failure(IllegalStateException("未登录"))
        if (imageBytes.isEmpty()) return@withContext Result.failure(IllegalArgumentException("图片内容为空"))
        ensureMusicKeySafe()

        val safeName = if (fileName.contains('.')) fileName else "$fileName.jpg"
        val fileSha1 = sha1Hex(imageBytes)
        val comm = MusicApiService.buildAppCommJson()
        val initPayload =
            """
            {
              "comm": $comm,
              "init": {
                "module": "music.filesys.FileSystem",
                "method": "InitUpload",
                "param": {
                  "BusID": "songlist",
                  "Files": [
                    {
                      "FileSha1": "$fileSha1",
                      "FileName": ${Json.encodeToString(safeName)},
                      "FileSize": ${imageBytes.size}
                    }
                  ]
                }
              }
            }
            """.trimIndent()

        try {
            val initRespJson = postAppGateway(initPayload, customCookieHeader = "")
            val initRoot = Json.parseToJsonElement(initRespJson).jsonObject
            val initObj =
                initRoot["init"]?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("InitUpload 响应为空"))
            val initCode = initObj["code"]?.jsonPrimitive?.intOrNull ?: -1
            if ((initCode == 1000 || initCode == 10000 || initCode == 80105) && canRetryWithRenew) {
                ensureMusicKeySafe(forceRefresh = true)
                return@withContext uploadPlaylistCoverInternal(imageBytes, safeName, canRetryWithRenew = false)
            }
            if (initCode != 0) {
                return@withContext Result.failure(IllegalStateException("获取上传凭证失败(code=$initCode)"))
            }

            val initData =
                initObj["data"]?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("上传凭证数据为空"))
            val authInfo =
                initData["AuthInfo"]?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("缺少 COS 鉴权信息"))
            val secretId = authInfo["SecretID"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val secretKey = authInfo["SecretKey"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val sessionToken = authInfo["Token"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val startTime = authInfo["StartTime"]?.jsonPrimitive?.longOrNull ?: (System.currentTimeMillis() / 1000L)
            val expiredTime = authInfo["ExpiredTime"]?.jsonPrimitive?.longOrNull ?: (startTime + 1800L)

            val fileInfo =
                initData["Files"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("缺少上传目标文件信息"))
            val objectKey =
                fileInfo["ObjectKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@withContext Result.failure(IllegalStateException("ObjectKey 为空"))
            val bucketEntry =
                fileInfo["Buckets"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("缺少目标 Bucket 信息"))
            val uploadStatus = bucketEntry["UploadStatus"]?.jsonPrimitive?.intOrNull ?: 0
            val bucketObj =
                bucketEntry["Bucket"]?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("Bucket 配置为空"))
            val bucketName = bucketObj["Name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val bucketRegion = bucketObj["Region"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (bucketName.isBlank() || bucketRegion.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Bucket 名称或地域无效"))
            }

            // UploadStatus == 1 表示云端已存在同 SHA1 文件（秒传），可跳过 PUT
            if (uploadStatus != 1) {
                if (secretId.isBlank() || secretKey.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("COS 临时密钥为空"))
                }
                val host = "$bucketName.cos.$bucketRegion.myqcloud.com"
                val encodedSegments =
                    objectKey
                        .trimStart('/')
                        .split('/')
                        .joinToString("/") { seg ->
                            java.net.URLEncoder
                                .encode(seg, "UTF-8")
                                .replace("+", "%20")
                        }
                val uriPath = "/$encodedSegments"
                val authorization =
                    buildCosV5Authorization(
                        httpMethod = "put",
                        uriPath = uriPath,
                        host = host,
                        secretId = secretId,
                        secretKey = secretKey,
                        startTime = startTime,
                        expiredTime = expiredTime,
                    )
                val mimeType =
                    when (safeName.substringAfterLast('.', "").lowercase()) {
                        "png" -> "image/png"
                        "webp" -> "image/webp"
                        else -> "image/jpeg"
                    }
                val putReq =
                    Request
                        .Builder()
                        .url("https://$host$uriPath")
                        .put(imageBytes.toRequestBody(mimeType.toMediaType()))
                        .header("Host", host)
                        .header("Authorization", authorization)
                        .apply {
                            if (sessionToken.isNotBlank()) {
                                header("x-cos-security-token", sessionToken)
                            }
                        }.build()

                client.newCall(putReq).execute().use { putResp ->
                    if (!putResp.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("封面上传 COS 失败(HTTP ${putResp.code})"))
                    }
                }
            }

            val finishPayload =
                """
                {
                  "comm": $comm,
                  "finish": {
                    "module": "music.filesys.FileSystem",
                    "method": "FinishUpload",
                    "param": {
                      "BusID": "songlist",
                      "Results": [
                        {
                          "Storage": {
                            "Bucket": {
                              "Name": ${Json.encodeToString(bucketName)},
                              "Region": ${Json.encodeToString(bucketRegion)}
                            },
                            "ObjectKey": ${Json.encodeToString(objectKey)}
                          },
                          "UploadResult": 1
                        }
                      ]
                    }
                  }
                }
                """.trimIndent()
            val finishRespJson = postAppGateway(finishPayload, customCookieHeader = "")
            val finishRoot = Json.parseToJsonElement(finishRespJson).jsonObject
            val finishObj =
                finishRoot["finish"]?.jsonObject
                    ?: return@withContext Result.failure(IllegalStateException("FinishUpload 响应为空"))
            val finishCode = finishObj["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (finishCode != 0) {
                return@withContext Result.failure(IllegalStateException("确认上传失败(code=$finishCode)"))
            }
            val urlObj =
                finishObj["data"]
                    ?.jsonObject
                    ?.get("Objects")
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("Url")
                    ?.jsonObject
            val finalUrl =
                urlObj
                    ?.get("CDNURL")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: urlObj
                        ?.get("URL")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                    ?: return@withContext Result.failure(IllegalStateException("未返回封面 URL"))
            Result.success(finalUrl)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlaylist", "uploadPlaylistCover failed", e)
            Result.failure(e)
        }
    }

internal fun buildCosV5Authorization(
    httpMethod: String,
    uriPath: String,
    host: String,
    secretId: String,
    secretKey: String,
    startTime: Long,
    expiredTime: Long,
): String {
    val keyTime = "$startTime;$expiredTime"
    val signKey = hmacSha1Hex(secretKey, keyTime)
    val normalizedPath = if (uriPath.startsWith("/")) uriPath else "/$uriPath"
    val httpString = "${httpMethod.lowercase()}\n$normalizedPath\n\nhost=${host.lowercase()}\n"
    val sha1HttpString = sha1Hex(httpString.toByteArray(Charsets.UTF_8))
    val stringToSign = "sha1\n$keyTime\n$sha1HttpString\n"
    val signature = hmacSha1Hex(signKey, stringToSign)
    return "q-sign-algorithm=sha1" +
        "&q-ak=$secretId" +
        "&q-sign-time=$keyTime" +
        "&q-key-time=$keyTime" +
        "&q-header-list=host" +
        "&q-url-param-list=" +
        "&q-signature=$signature"
}

private fun sha1Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-1").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }
}

private fun hmacSha1Hex(
    key: String,
    data: String,
): String {
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA1"))
    return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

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
            val obj = root["addFavPlayList"] as? JsonObject
            val code = obj?.get("code")?.jsonPrimitive?.intOrNull ?: -1
            val dataObj = obj?.get("data") as? JsonObject
            val result = dataObj?.get("result")?.jsonPrimitive?.intOrNull ?: 0
            val failedList =
                (dataObj?.get("v_failedPlaylistId") as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()

            if (obj != null && code == 0 && result == 0 && dissId !in failedList) {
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
suspend fun MusicApiService.removeSongFromFavorite(
    songId: Long,
    songMid: String,
): Boolean = deleteSongFromPlaylist(dirId = 201L, songId = songId, songMid = songMid)
