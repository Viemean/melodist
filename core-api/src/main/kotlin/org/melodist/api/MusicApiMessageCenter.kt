package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.*
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val TAG_MESSAGE_CENTER = "MusicApiMessageCenter"

/**
 * 获取私信与通知会话列表（含顶部快捷入口 `quick_entries`）。
 *
 * @param lastId 上一页最后一条会话 ID
 * @param lastTimeSec 上一页最后一条会话排序时间戳（秒）
 * @param size 每页数量
 * @param fansFlag 会话视角标记：1=主消息列表，2=粉丝超级私信，0=艺人超信视角
 */
suspend fun MusicApiService.getMessageSessions(
    lastId: String = "",
    lastTimeSec: Long = 0L,
    size: Int = 20,
    fansFlag: Int = 1,
): MessageSessionListPage =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("last_id", lastId)
                put("order", 1)
                put("size", size)
                put("last_time", lastTimeSec)
                put("from", 0)
                put("FansFlag", fansFlag)
                put("Ext", buildJsonObject { put("imTabAbt", "1") })
            }
        val data =
            executeAppCgi("music.privateMsg.PrivateMsgRead", "GetSessionList", param)
                ?: return@withContext MessageSessionListPage()

        val sessions =
            data["sessions"].asJsonArrayOrNull?.mapNotNull { elem ->
                parseMessageSession(elem.asJsonObjectOrNull)
            } ?: emptyList()

        val quickEntries =
            data["quick_entries"].asJsonArrayOrNull?.mapNotNull { elem ->
                val obj = elem.asJsonObjectOrNull ?: return@mapNotNull null
                val extObj = obj["ext"].asJsonObjectOrNull
                MessageQuickEntry(
                    title = obj["display_title"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    iconUrl = obj["icon_url"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    jumpUrl = obj["jump_url"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    unreadCount = obj["new_msg_cnt"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
                    type = obj["type"].asJsonPrimitiveOrNull?.intOrNull ?: -1,
                    clearRedDotValue =
                        extObj
                            ?.get("ClearRedDotValue")
                            ?.asJsonPrimitiveOrNull
                            ?.contentOrNull
                            .orEmpty(),
                )
            } ?: emptyList()

        MessageSessionListPage(
            sessions = sessions,
            quickEntries = quickEntries,
            unreadCount = data["new_msg_cnt"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
            hasMore = (data["has_more"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1,
        )
    }

/**
 * 拉取指定会话内的消息列表。
 *
 * @param sessionId 会话 ID
 * @param userId 对端用户 UIN（可选）
 * @param lastId 上一页最后一条消息 ID
 * @param size 每页数量
 */
suspend fun MusicApiService.getPrivateMessages(
    sessionId: String,
    userId: String = "",
    lastId: String = "",
    size: Int = 50,
): PrivateMessageListPage =
    withContext(Dispatchers.IO) {
        if (sessionId.isBlank() && userId.isBlank()) return@withContext PrivateMessageListPage()
        val param =
            buildJsonObject {
                put("order", 1)
                put("size", size)
                put("flag", 0)
                if (sessionId.isNotBlank()) put("session_id", sessionId)
                if (userId.isNotBlank()) put("user_id", userId)
                if (lastId.isNotBlank()) put("last_id", lastId)
            }
        val (code, data) = executeAppCgiWithCode("music.privateMsg.PrivateMsgRead", "GetMessage", param)
        if (code != 0 || data == null) {
            return@withContext PrivateMessageListPage(errorCode = code)
        }

        val messages =
            data["messages"].asJsonArrayOrNull?.mapNotNull { elem ->
                parsePrivateMessageItem(elem.asJsonObjectOrNull)
            } ?: emptyList()
        val sessionObj = data["session"]?.asJsonObjectOrNull

        PrivateMessageListPage(
            messages = messages,
            hasMore = (data["has_more"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1,
            unreadCount = data["NewMsgCnt"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
            endMsgSeq = data["end_msg_seq"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
            sessionUser = parseMessageUser(sessionObj?.get("user")?.asJsonObjectOrNull),
            sessionId =
                sessionObj
                    ?.get("session_id")
                    ?.asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty(),
            errorCode = 0,
        )
    }

/**
 * 发送私信文本消息。
 *
 * @param userId 对端用户 UIN
 * @param content 消息文本内容
 * @param sessionId 会话 ID（已有会话时建议传入）
 * @param lastId 会话最后一条消息 ID（可选）
 * @param lastMsgSeq 会话最后一条消息序列号
 * @param msgType 消息类型（默认 0 为普通文本/聊天消息）
 * @param isStarSuperMsg 是否使用明星超级私信发送接口
 */
suspend fun MusicApiService.sendPrivateMessage(
    userId: String,
    content: String,
    sessionId: String = "",
    lastId: String = "",
    lastMsgSeq: Long = 0L,
    msgType: Int = 0,
    title: String = "",
    picUrl: String = "",
    url: String = "",
    bizId: String = "",
    bizType: Int = 0,
    width: Int = 0,
    height: Int = 0,
    isStarSuperMsg: Boolean = false,
): Boolean =
    withContext(Dispatchers.IO) {
        val hasPayload = content.isNotBlank() || title.isNotBlank() || (msgType == PRIVATE_MSG_TYPE_IMAGE && url.isNotBlank())
        if (userId.isBlank() || !hasPayload) return@withContext false
        val clientKey = UUID.randomUUID().toString().replace("-", "")
        val param =
            buildJsonObject {
                put("last_msg_seq", lastMsgSeq)
                put("user_id", userId)
                put("entrance", 0)
                put("client_key", clientKey)
                put("msg_type", msgType)
                put("super_msg_flag", 0)
                if (url.isBlank() && msgType != PRIVATE_MSG_TYPE_IMAGE) {
                    put("user_input", content)
                }
                if (sessionId.isNotBlank()) put("session_id", sessionId)
                if (lastId.isNotBlank()) put("last_id", lastId)
                put(
                    "meta_data",
                    buildJsonObject {
                        put("title", title)
                        put("content", content)
                        put("pic", picUrl)
                        put("biz_id", bizId)
                        put("biz_type", bizType)
                        put("url", url)
                        put("width", width)
                        put("height", height)
                        put("Duration", 0)
                        put("Size", 0)
                    },
                )
            }
        val method = if (isStarSuperMsg) "StarSendSuperMsg" else "SendMessageAsync"
        executeAppCgi("music.privateMsg.PrivateMsgWrite", method, param) != null
    }

const val PRIVATE_MSG_TYPE_IMAGE = 3

/**
 * 上传私信图片至 QQ 音乐 COS 存储。
 *
 * @return 上传成功后的访问 URL；失败返回 `null`
 */
suspend fun MusicApiService.uploadPrivateMessageImage(
    bytes: ByteArray,
    fileName: String,
    contentType: String = "image/jpeg",
): String? =
    withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) return@withContext null
        val safeFileName =
            fileName
                .trim()
                .ifBlank { "pm_${System.currentTimeMillis()}.jpg" }
                .let { if (it.contains('.')) it else "$it.jpg" }
        val fileSha1 = sha1Hex(bytes)

        val initParam =
            buildJsonObject {
                put("BusID", "pmpic")
                put(
                    "Files",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("FileSha1", fileSha1)
                                put("FileName", safeFileName)
                                put("FileSize", bytes.size.toLong())
                            },
                        )
                    },
                )
            }
        val initData =
            executeAppCgi("music.filesys.FileSystem", "InitUpload", initParam)
        if (initData == null) {
            ApiLogger.w(TAG_MESSAGE_CENTER, "uploadImage: InitUpload returned null")
            return@withContext null
        }

        val authObj = initData["AuthInfo"].asJsonObjectOrNull
        val secretId =
            authObj
                ?.get("SecretID")
                ?.asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty()
        val secretKey =
            authObj
                ?.get("SecretKey")
                ?.asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty()
        val token =
            authObj
                ?.get("Token")
                ?.asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty()
        val nowSec = System.currentTimeMillis() / 1000L
        val startTime =
            authObj
                ?.get("StartTime")
                ?.asJsonPrimitiveOrNull
                ?.longOrNull
                ?.takeIf { it > 0L } ?: (nowSec - 60L)
        val expiredTime =
            authObj
                ?.get("ExpiredTime")
                ?.asJsonPrimitiveOrNull
                ?.longOrNull
                ?.takeIf { it > startTime } ?: (nowSec + 1800L)

        val firstFile =
            initData["Files"]
                .asJsonArrayOrNull
                ?.firstOrNull()
                ?.asJsonObjectOrNull
        if (firstFile == null) {
            ApiLogger.w(TAG_MESSAGE_CENTER, "uploadImage: InitUpload missing Files, keys=${initData.keys}")
            return@withContext null
        }
        val objectKey = firstFile["ObjectKey"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
        val buckets = firstFile["Buckets"].asJsonArrayOrNull.orEmpty().mapNotNull { it.asJsonObjectOrNull }
        if (objectKey.isBlank() || buckets.isEmpty()) {
            ApiLogger.w(
                TAG_MESSAGE_CENTER,
                "uploadImage: InitUpload invalid file entry, objectKeyBlank=${objectKey.isBlank()}, buckets=${buckets.size}, keys=${firstFile.keys}",
            )
            return@withContext null
        }

        var uploadedBucketName = ""
        var uploadedRegion = ""
        var uploadResult = -1

        val instantBucket =
            buckets.firstOrNull { (it["UploadStatus"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1 }
        if (instantBucket != null) {
            val bObj = instantBucket["Bucket"].asJsonObjectOrNull
            uploadedBucketName =
                bObj
                    ?.get("Name")
                    ?.asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
            uploadedRegion =
                bObj
                    ?.get("Region")
                    ?.asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
            if (uploadedBucketName.isNotBlank() && uploadedRegion.isNotBlank()) {
                uploadResult = 1
            }
        }

        if (uploadResult < 0) {
            if (secretId.isBlank() || secretKey.isBlank()) {
                ApiLogger.w(TAG_MESSAGE_CENTER, "uploadImage: missing AuthInfo credentials, authKeys=${authObj?.keys}")
                return@withContext null
            }
            val keyTime = "$startTime;$expiredTime"
            val normalizedKey = objectKey.trimStart('/')
            val canonicalUri = "/$normalizedKey"

            for (entry in buckets) {
                val bObj = entry["Bucket"].asJsonObjectOrNull ?: continue
                val bucketName = bObj["Name"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                val region = bObj["Region"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                if (bucketName.isBlank() || region.isBlank()) continue

                val host = "$bucketName.cos.$region.myqcloud.com"
                val authorization =
                    buildCosV5Authorization(
                        secretId = secretId,
                        secretKey = secretKey,
                        keyTime = keyTime,
                        method = "put",
                        canonicalUri = canonicalUri,
                        host = host,
                        securityToken = token,
                    )
                val url = "https://$host/$normalizedKey"
                val reqBuilder =
                    Request
                        .Builder()
                        .url(url)
                        .put(bytes.toRequestBody(contentType.toMediaType()))
                        .header("Host", host)
                        .header("Authorization", authorization)
                if (token.isNotBlank()) {
                    reqBuilder.header("x-cos-security-token", token)
                }

                val ok =
                    try {
                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                ApiLogger.w(TAG_MESSAGE_CENTER, "COS PUT failed: code=${resp.code}, host=$host")
                            }
                            resp.isSuccessful
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        ApiLogger.w(TAG_MESSAGE_CENTER, "COS PUT error: host=$host", e)
                        false
                    }

                if (ok) {
                    uploadedBucketName = bucketName
                    uploadedRegion = region
                    uploadResult = 0
                    break
                }
            }
        }

        if (uploadResult < 0 || uploadedBucketName.isBlank() || uploadedRegion.isBlank()) {
            return@withContext null
        }

        val finishParam =
            buildJsonObject {
                put("BusID", "pmpic")
                put(
                    "Results",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put(
                                    "Storage",
                                    buildJsonObject {
                                        put(
                                            "Bucket",
                                            buildJsonObject {
                                                put("Name", uploadedBucketName)
                                                put("Region", uploadedRegion)
                                            },
                                        )
                                        put("ObjectKey", objectKey)
                                    },
                                )
                                put("UploadResult", uploadResult)
                            },
                        )
                    },
                )
            }
        val finishData =
            executeAppCgi("music.filesys.FileSystem", "FinishUpload", finishParam)
        if (finishData == null) {
            ApiLogger.w(TAG_MESSAGE_CENTER, "uploadImage: FinishUpload returned null (uploadResult=$uploadResult)")
            return@withContext null
        }

        val firstObj =
            finishData["Objects"]
                .asJsonArrayOrNull
                ?.firstOrNull()
                ?.asJsonObjectOrNull
        if (firstObj == null) {
            ApiLogger.w(TAG_MESSAGE_CENTER, "uploadImage: FinishUpload missing Objects, keys=${finishData.keys}")
            return@withContext null
        }
        val urlObj = firstObj["Url"].asJsonObjectOrNull ?: firstObj
        val finalUrl =
            urlObj["CDNURL"].asJsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: urlObj["URL"].asJsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: urlObj["PresignedURL"].asJsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
        if (finalUrl == null) {
            ApiLogger.w(TAG_MESSAGE_CENTER, "uploadImage: FinishUpload object has no URL, keys=${urlObj.keys}")
        }
        finalUrl
    }

/**
 * 上传并发送私信图片消息。
 *
 * @return 上传并发送成功返回图片 URL，失败返回 `null`
 */
suspend fun MusicApiService.sendPrivateImageMessage(
    userId: String,
    bytes: ByteArray,
    fileName: String,
    contentType: String = "image/jpeg",
    width: Int = 0,
    height: Int = 0,
    sessionId: String = "",
    lastId: String = "",
    lastMsgSeq: Long = 0L,
    isStarSuperMsg: Boolean = false,
): String? =
    withContext(Dispatchers.IO) {
        if (userId.isBlank() || bytes.isEmpty()) return@withContext null
        val cosUrl = uploadPrivateMessageImage(bytes, fileName, contentType) ?: return@withContext null
        val sent =
            sendPrivateMessage(
                userId = userId,
                content = "",
                sessionId = sessionId,
                lastId = lastId,
                lastMsgSeq = lastMsgSeq,
                msgType = PRIVATE_MSG_TYPE_IMAGE,
                picUrl = "",
                url = cosUrl,
                width = width,
                height = height,
                isStarSuperMsg = isStarSuperMsg,
            )
        if (sent) cosUrl else null
    }

private fun buildCosV5Authorization(
    secretId: String,
    secretKey: String,
    keyTime: String,
    method: String,
    canonicalUri: String,
    host: String,
    securityToken: String,
): String {
    val signKey = hmacSha1Hex(secretKey, keyTime)
    val headers =
        buildList {
            add("host" to cosUrlEncode(host))
            if (securityToken.isNotBlank()) {
                add("x-cos-security-token" to cosUrlEncode(securityToken))
            }
        }.sortedBy { it.first }
    val headerList = headers.joinToString(";") { it.first }
    val httpHeaders = headers.joinToString("&") { "${it.first}=${it.second}" }
    val httpString = "${method.lowercase()}\n$canonicalUri\n\n$httpHeaders\n"
    val stringToSign = "sha1\n$keyTime\n${sha1Hex(httpString.toByteArray(Charsets.UTF_8))}\n"
    val signature = hmacSha1Hex(signKey, stringToSign)
    return "q-sign-algorithm=sha1" +
        "&q-ak=$secretId" +
        "&q-sign-time=$keyTime" +
        "&q-key-time=$keyTime" +
        "&q-header-list=$headerList" +
        "&q-url-param-list=" +
        "&q-signature=$signature"
}

private fun cosUrlEncode(value: String): String =
    URLEncoder
        .encode(value, "UTF-8")
        .replace("+", "%20")
        .replace("*", "%2A")
        .replace("%7E", "~")

private fun sha1Hex(data: ByteArray): String =
    MessageDigest
        .getInstance("SHA-1")
        .digest(data)
        .joinToString("") { "%02x".format(it) }

private fun hmacSha1Hex(
    key: String,
    data: String,
): String {
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA1"))
    return mac
        .doFinal(data.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

/**
 * 一键已读全部私信与通知消息。
 */
suspend fun MusicApiService.markAllMessagesRead(
    cmdFlag: Int = 0,
    encryptUin: String = UserSession.profile.encryptedUin,
): Boolean =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("CmdFlag", cmdFlag)
                put("EncryptUin", encryptUin)
            }
        executeAppCgi("music.privateMsg.PrivateMsgWrite", "SetAllMsgMardRead", param) != null
    }

/**
 * 清除消息中心快捷入口或会话红点。
 */
suspend fun MusicApiService.clearMessageRedDot(value: String): Boolean =
    withContext(Dispatchers.IO) {
        if (value.isBlank()) return@withContext false
        val param = buildJsonObject { put("Value", value) }
        executeAppCgi("music.privateMsg.PrivateMsgWrite", "ClearRedDot", param) != null
    }

/**
 * 删除私信或官方号会话（`music.privateMsg.PrivateMsgWrite.DeleteSession`）。
 */
suspend fun MusicApiService.deleteMessageSession(
    sessionId: String,
    superMsgFlag: Int = 0,
): Boolean =
    withContext(Dispatchers.IO) {
        if (sessionId.isBlank()) return@withContext false
        val param =
            buildJsonObject {
                put("session_id", sessionId)
                put("super_msg_flag", superMsgFlag)
            }
        executeAppCgi("music.privateMsg.PrivateMsgWrite", "DeleteSession", param) != null
    }

/**
 * 删除单条通知或评论回复消息（`MusicMessageCenter.MusicMessageCenterWriteServer.DelMessage`）。
 */
suspend fun MusicApiService.deleteNoticeMessage(
    id: String,
    serviceType: Int,
    uin: String = UserSession.profile.uin,
): Boolean =
    withContext(Dispatchers.IO) {
        if (id.isBlank() || uin.isBlank()) return@withContext false
        val param =
            buildJsonObject {
                put("id", id)
                put("uin", uin)
                put("service_type", serviceType)
            }
        executeAppCgi("MusicMessageCenter.MusicMessageCenterWriteServer", "DelMessage", param) != null
    }

/**
 * 获取官方通知 / 活动 / 评论回复列表（`music.musicMessageCenter.musicMessageCenterRead.GetMessage`）。
 *
 * 注意：该接口服务端要求 `pageSize >= 15`（传过小值可能返回 `code=10000`）。
 */
suspend fun MusicApiService.getMessageCenterNotices(
    tab: OfficialNoticeTab,
    pageNum: Int = 1,
    pageSize: Int = 15,
    lastId: String = "",
    lastSeq: String = "",
    legacyOffset: Int = 0,
): NoticeMessagePage =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("tab_id", tab.tabId)
                put("page_size", pageSize)
                put("page_num", pageNum)
                put("last_id", lastId)
                put("last_seq", lastSeq)
                put("legacy_offset", legacyOffset)
            }
        val data =
            executeAppCgi("music.musicMessageCenter.musicMessageCenterRead", "GetMessage", param)
                ?: return@withContext NoticeMessagePage()

        val items =
            data["messages"].asJsonArrayOrNull?.mapNotNull { elem ->
                parseMessageCenterNoticeItem(elem.asJsonObjectOrNull)
            } ?: emptyList()

        NoticeMessagePage(
            items = items,
            hasMore = (data["has_more"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1,
            nextLegacyOffset = data["next_legacy_offset"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
            hint = data["hint"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
            newNum = data["new_num"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        )
    }

/**
 * 获取收到的赞通知列表（`music.msgcenter.MsgCenterRead.GetPraiseMsg`）。
 */
suspend fun MusicApiService.getPraiseNotices(
    lastMsgId: String = "",
    lastSeq: String = "",
    legacyOffset: Int = 0,
    pageSize: Int = 15,
): NoticeMessagePage =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("LastMsgId", lastMsgId)
                put("LastSeq", lastSeq)
                put("LegacyOffset", legacyOffset)
                put("UseLegacyUgc", 0)
                put("PageSize", pageSize)
            }
        fetchMsgCenterReadList("GetPraiseMsg", param)
    }

/**
 * 获取收到的收藏通知列表（`music.msgcenter.MsgCenterRead.GetCollectMsg`）。
 */
suspend fun MusicApiService.getCollectNotices(
    lastMsgId: String = "",
    lastSeq: String = "",
    pageSize: Int = 15,
): NoticeMessagePage =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("LastMsgId", lastMsgId)
                put("LastSeq", lastSeq)
                put("PageSize", pageSize)
            }
        fetchMsgCenterReadList("GetCollectMsg", param)
    }

/**
 * 获取 @我的消息列表（`music.msgcenter.MsgCenterRead.GetAtMeMsg`）。
 */
suspend fun MusicApiService.getAtMeNotices(
    lastMsgId: String = "",
    lastSeq: String = "",
    pageSize: Int = 15,
): NoticeMessagePage =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("LastMsgId", lastMsgId)
                put("LastSeq", lastSeq)
                put("PageSize", pageSize)
            }
        fetchMsgCenterReadList("GetAtMeMsg", param)
    }

/**
 * 获取关注歌手的新歌动态列表（`music.musicNotify.UserFollowMusicFeed.get_music_feed`）。
 */
suspend fun MusicApiService.getNewSongFeed(lastId: String = ""): NewSongFeedPage =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("feed_type", 1)
                put("direction", if (lastId.isBlank()) 0 else 1)
                put("query_music_collection", if (lastId.isBlank()) 1 else 0)
                put("last_id", lastId)
            }
        val data =
            executeAppCgi("music.musicNotify.UserFollowMusicFeed", "get_music_feed", param)
                ?: return@withContext NewSongFeedPage()

        val items =
            data["v_feed"].asJsonArrayOrNull?.mapNotNull { elem ->
                parseNewSongFeedItem(elem.asJsonObjectOrNull)
            } ?: emptyList()

        NewSongFeedPage(
            items = items,
            hasMore = (data["more"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1,
            lastId = data["last_id"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        )
    }

/**
 * 获取好友列表（`music.homepage.Friendship.GetFriendList`）。
 */
suspend fun MusicApiService.getFriendList(
    page: Int = 0,
    pageSize: Int = 30,
): MessageRelationPage =
    withContext(Dispatchers.IO) {
        val param =
            buildJsonObject {
                put("Page", page)
                put("PageSize", pageSize)
            }
        val (code, data) = executeAppCgiWithCode("music.homepage.Friendship", "GetFriendList", param)
        if (code != 0 || data == null) {
            return@withContext MessageRelationPage(errorCode = code)
        }

        val users =
            data["Friends"].asJsonArrayOrNull?.mapNotNull { elem ->
                val obj = elem.asJsonObjectOrNull ?: return@mapNotNull null
                val encUin = obj["EncryptUin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                if (encUin.isBlank()) return@mapNotNull null
                MessageRelationUser(
                    encryptUin = encUin,
                    nick = obj["UserName"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    avatarUrl =
                        obj["AvatarUrl"]
                            .asJsonPrimitiveOrNull
                            ?.contentOrNull
                            .orEmpty()
                            .replace("http://", "https://"),
                    isFollow = (obj["IsFollow"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1,
                )
            } ?: emptyList()

        val hasMore =
            data["HasMore"].asJsonPrimitiveOrNull?.let { prim ->
                prim.booleanOrNull ?: ((prim.intOrNull ?: 0) == 1)
            } ?: false

        MessageRelationPage(
            users = users,
            hasMore = hasMore,
            total = users.size,
        )
    }

/**
 * 获取粉丝列表（`music.concern.RelationList.GetFansList`）。
 */
suspend fun MusicApiService.getFansList(
    hostUin: String = UserSession.profile.encryptedUin,
    from: Int = 0,
    size: Int = 30,
): MessageRelationPage = fetchRelationList(method = "GetFansList", hostUin = hostUin, from = from, size = size)

/**
 * 获取关注的用户列表（`music.concern.RelationList.GetFollowUserList`）。
 */
suspend fun MusicApiService.getFollowUserList(
    hostUin: String = UserSession.profile.encryptedUin,
    from: Int = 0,
    size: Int = 30,
): MessageRelationPage = fetchRelationList(method = "GetFollowUserList", hostUin = hostUin, from = from, size = size)

private suspend fun MusicApiService.fetchRelationList(
    method: String,
    hostUin: String,
    from: Int,
    size: Int,
): MessageRelationPage =
    withContext(Dispatchers.IO) {
        if (hostUin.isBlank()) return@withContext MessageRelationPage()
        val param =
            buildJsonObject {
                put("HostUin", hostUin)
                put("From", from)
                put("Size", size)
            }
        val data =
            executeAppCgi("music.concern.RelationList", method, param)
                ?: return@withContext MessageRelationPage()

        val users =
            data["List"].asJsonArrayOrNull?.mapNotNull { elem ->
                val obj = elem.asJsonObjectOrNull ?: return@mapNotNull null
                val encUin = obj["EncUin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty()
                if (encUin.isBlank()) return@mapNotNull null
                MessageRelationUser(
                    encryptUin = encUin,
                    nick = obj["Name"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    avatarUrl =
                        obj["AvatarUrl"]
                            .asJsonPrimitiveOrNull
                            ?.contentOrNull
                            .orEmpty()
                            .replace("http://", "https://"),
                    isFollow =
                        obj["IsFollow"].asJsonPrimitiveOrNull?.let { prim ->
                            prim.booleanOrNull ?: ((prim.intOrNull ?: 0) == 1)
                        } ?: false,
                )
            } ?: emptyList()

        val hasMore =
            data["HasMore"].asJsonPrimitiveOrNull?.let { prim ->
                prim.booleanOrNull ?: ((prim.intOrNull ?: 0) == 1)
            } ?: false
        val total = data["Total"].asJsonPrimitiveOrNull?.intOrNull ?: users.size

        MessageRelationPage(
            users = users,
            hasMore = hasMore,
            total = total,
        )
    }

private suspend fun MusicApiService.fetchMsgCenterReadList(
    method: String,
    param: JsonObject,
): NoticeMessagePage {
    val data = executeAppCgi("music.msgcenter.MsgCenterRead", method, param) ?: return NoticeMessagePage()
    val items =
        data["Msgs"].asJsonArrayOrNull?.mapNotNull { elem ->
            parseLegacyMsgCenterItem(elem.asJsonObjectOrNull)
        } ?: emptyList()

    return NoticeMessagePage(
        items = items,
        hasMore = (data["HasMore"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1,
        nextLegacyOffset = data["NextLegacyOffset"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        hint = data["Hint"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
    )
}

private suspend fun MusicApiService.executeAppCgi(
    module: String,
    method: String,
    param: JsonObject,
): JsonObject? = executeAppCgiWithCode(module, method, param).second

private suspend fun MusicApiService.executeAppCgiWithCode(
    module: String,
    method: String,
    param: JsonObject,
): Pair<Int, JsonObject?> {
    val commJson = Json.parseToJsonElement(MusicApiService.buildAppCommJson()).jsonObject
    val payload =
        buildJsonObject {
            put("comm", commJson)
            put(
                "req",
                buildJsonObject {
                    put("module", module)
                    put("method", method)
                    put("param", param)
                },
            )
        }.toString()

    return try {
        val responseStr = postAppGateway(payload)
        val root = Json.parseToJsonElement(responseStr).asJsonObjectOrNull ?: return -1 to null
        val reqObj = root["req"].asJsonObjectOrNull ?: return -1 to null
        val code = reqObj["code"].asJsonPrimitiveOrNull?.intOrNull ?: -1
        if (code != 0) {
            ApiLogger.w(TAG_MESSAGE_CENTER, "$module.$method returned code=$code")
            return code to null
        }
        0 to reqObj["data"].asJsonObjectOrNull
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        ApiLogger.w(TAG_MESSAGE_CENTER, "$module.$method failed", e)
        -1 to null
    }
}

private fun parseMessageUser(obj: JsonObject?): MessageUser? {
    if (obj == null) return null
    return MessageUser(
        uin = obj["uin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        encryptUin = obj["encrypt_uin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        nick = obj["nick"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        avatarUrl = obj["avatar"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        identity =
            obj["identity"].asJsonPrimitiveOrNull?.intOrNull
                ?: obj["userinfo_identity"].asJsonPrimitiveOrNull?.intOrNull
                ?: -1,
        identityPicUrl = obj["identity_pic"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        userType =
            obj["type"].asJsonPrimitiveOrNull?.intOrNull
                ?: obj["userinfo_type"].asJsonPrimitiveOrNull?.intOrNull
                ?: -1,
        isConcern = obj["is_concern"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
    )
}

private fun parsePrivateMessageItem(obj: JsonObject?): PrivateMessageItem? {
    if (obj == null) return null
    val metaObj = obj["meta_data"].asJsonObjectOrNull
    val metaData =
        metaObj?.let {
            PrivateMessageMetaData(
                title = it["title"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                content = it["content"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                picUrl = it["pic"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                bizId = it["biz_id"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                bizType = it["biz_type"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
                url = it["url"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                width = it["width"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
                height = it["height"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
                duration = it["Duration"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
                size = it["Size"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
            )
        }
    return PrivateMessageItem(
        id = obj["id"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        msgType = obj["msg_type"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        showType = obj["show_type"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        timeSec = obj["time"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
        tips = obj["tips"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        sequence = obj["sequence"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
        fromUser = parseMessageUser(obj["from_user"].asJsonObjectOrNull),
        metaData = metaData,
    )
}

private fun parseMessageSession(obj: JsonObject?): MessageSession? {
    if (obj == null) return null
    return MessageSession(
        sessionId = obj["session_id"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        user = parseMessageUser(obj["user"].asJsonObjectOrNull),
        latestMessage = parsePrivateMessageItem(obj["new_msg"].asJsonObjectOrNull),
        unreadCount = obj["new_msg_cnt"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        sortTimeSec = obj["sort_time"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
        jumpUrl = obj["url"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        from = obj["from"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        smStarVirtualUin = obj["SmStarVirtaulUin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
    )
}

private fun parseMessageCenterNoticeItem(obj: JsonObject?): NoticeMessageItem? {
    if (obj == null) return null
    val bizObj = obj["biz_info"].asJsonObjectOrNull
    val userObj = obj["user_info"].asJsonObjectOrNull
    return NoticeMessageItem(
        id = obj["id"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        seq = obj["seq"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        timeSec = obj["time"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
        type = obj["type"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        showType = obj["show_type"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        serviceType = obj["service_type"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        title = obj["title"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        text =
            obj["text"]
                .asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty()
                .replace("\\n", "\n"),
        picUrl = obj["pic"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        linkUrl = obj["link"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        detailPageUrl = obj["detail_page_url"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        user =
            userObj?.let {
                MessageUser(
                    uin = it["uin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    encryptUin = it["encrypt_uin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    nick = it["nick"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    avatarUrl =
                        it["pic"]
                            .asJsonPrimitiveOrNull
                            ?.contentOrNull
                            .orEmpty()
                            .ifBlank { it["avatar"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty() },
                )
            },
        bizType = bizObj?.get("biz_type")?.asJsonPrimitiveOrNull?.intOrNull ?: 0,
        bizId =
            bizObj
                ?.get("biz_id")
                ?.asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty(),
        repliedContent =
            obj["text_middle"]
                .asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty()
                .replace("\\n", "\n"),
        unreadCount = obj["new_msg_cnt"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
    )
}

private fun parseLegacyMsgCenterItem(obj: JsonObject?): NoticeMessageItem? {
    if (obj == null) return null
    val bizObj = obj["BizInfo"].asJsonObjectOrNull
    val fromObj = obj["FromUser"].asJsonObjectOrNull
    val repliedFirst = obj["RepliedCMs"].asJsonArrayOrNull?.firstOrNull()?.asJsonObjectOrNull
    return NoticeMessageItem(
        id = obj["MsgId"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        seq = obj["Seq"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        timeSec = obj["Time"].asJsonPrimitiveOrNull?.contentOrNull?.toLongOrNull() ?: 0L,
        serviceType = obj["ServiceType"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        title = obj["Title"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        text =
            obj["Txt"]
                .asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty()
                .replace("\\n", "\n"),
        picUrl = obj["Pic"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        linkUrl = obj["Link"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        user =
            fromObj?.let {
                MessageUser(
                    uin = it["Uin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    encryptUin = it["EncryptUin"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    nick = it["Nick"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                    avatarUrl = it["Avatar"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
                )
            },
        bizType = bizObj?.get("BizType")?.asJsonPrimitiveOrNull?.intOrNull ?: 0,
        bizId =
            bizObj
                ?.get("BizId")
                ?.asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty(),
        repliedContent =
            repliedFirst
                ?.get("Content")
                ?.asJsonPrimitiveOrNull
                ?.contentOrNull
                .orEmpty()
                .replace("\\n", "\n"),
    )
}

private fun parseNewSongFeedItem(obj: JsonObject?): NewSongFeedItem? {
    if (obj == null) return null
    var albumId = 0L
    var albumMid = ""
    var albumTitle = ""
    var albumCoverUrl = ""
    var trackCount = 0
    var singerId = 0L
    var singerMid = ""
    var singerName = ""
    var singerAvatarUrl = ""

    obj["v_cell"].asJsonArrayOrNull?.forEach { cellElem ->
        val cell = cellElem.asJsonObjectOrNull ?: return@forEach
        cell["album"].asJsonObjectOrNull?.let { album ->
            albumId = album["id"].asJsonPrimitiveOrNull?.longOrNull ?: albumId
            albumCoverUrl =
                album["cover"]
                    .asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { albumCoverUrl }
            val rawMid =
                album["mid"]
                    .asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { extractAlbumMidFromCoverUrl(albumCoverUrl) }
            albumMid = rawMid.ifBlank { albumMid }
            albumTitle =
                album["title"]
                    .asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { albumTitle }
            trackCount = album["track_cnt"].asJsonPrimitiveOrNull?.intOrNull ?: trackCount
        }
        cell["singer"].asJsonObjectOrNull?.let { singer ->
            val firstItem = singer["v_item"].asJsonArrayOrNull?.firstOrNull()?.asJsonObjectOrNull
            singerId = firstItem?.get("id")?.asJsonPrimitiveOrNull?.longOrNull ?: singerId
            singerMid =
                firstItem
                    ?.get("mid")
                    ?.asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { singerMid }
            singerName =
                firstItem
                    ?.get("name")
                    ?.asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { singer["title"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty() }
            singerAvatarUrl =
                firstItem
                    ?.get("avatar")
                    ?.asJsonPrimitiveOrNull
                    ?.contentOrNull
                    .orEmpty()
                    .ifBlank { singerAvatarUrl }
        }
    }

    return NewSongFeedItem(
        id = obj["id"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
        type = obj["type"].asJsonPrimitiveOrNull?.intOrNull ?: 0,
        timeSec = obj["time"].asJsonPrimitiveOrNull?.longOrNull ?: 0L,
        scheme = obj["scheme"].asJsonPrimitiveOrNull?.contentOrNull.orEmpty(),
        albumId = albumId,
        albumMid = albumMid,
        albumTitle = albumTitle,
        albumCoverUrl = albumCoverUrl,
        trackCount = trackCount,
        singerId = singerId,
        singerMid = singerMid,
        singerName = singerName,
        singerAvatarUrl = singerAvatarUrl,
        isNew = (obj["NewFlag"].asJsonPrimitiveOrNull?.intOrNull ?: 0) == 1,
    )
}

private val ALBUM_MID_FROM_COVER_REGEX = Regex("T002R[^/]*M000([A-Za-z0-9]+)")

private fun extractAlbumMidFromCoverUrl(coverUrl: String): String =
    ALBUM_MID_FROM_COVER_REGEX
        .find(coverUrl)
        ?.groupValues
        ?.getOrNull(1)
        .orEmpty()
