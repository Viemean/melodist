package org.melodist.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.Request
import org.melodist.model.CommentPage
import org.melodist.model.CommentTarget
import org.melodist.model.ReplyCommentPage
import org.melodist.model.SongComment
import java.io.IOException

/**
 * 通用评论区 API（支持歌曲、专辑、歌单）。
 */
suspend fun MusicApiService.getComments(
    target: CommentTarget,
    pageNum: Int = 0,
    pageSize: Int = 25,
    lastCommentSeqNo: String = "",
): CommentPage? =
    withContext(Dispatchers.IO) {
        val actualId = target.bizId
        if (actualId <= 0L) return@withContext null

        val page = pageNum.coerceAtLeast(0)
        val size = pageSize.coerceIn(1, 50)

        // 优先使用支持图片富媒体与属地的现代网关接口
        val modernResult = fetchModernComments(actualId, page, size, lastCommentSeqNo, bizType = target.bizType)
        if (modernResult != null) return@withContext modernResult

        // 降级使用传统全局 H5 评论接口 (仅单曲支持)
        if (target.bizType == 1) {
            fetchLegacyComments(actualId, page, size)
        } else {
            null
        }
    }

/**
 * 歌曲评论区 API 扩展
 */
suspend fun MusicApiService.getSongComments(
    songId: Long = 0L,
    songMid: String = "",
    pageNum: Int = 0,
    pageSize: Int = 25,
    lastCommentSeqNo: String = "",
): CommentPage? =
    withContext(Dispatchers.IO) {
        val actualId =
            if (songId > 0L) {
                songId
            } else if (songMid.isNotBlank()) {
                resolveSongId(songMid)
            } else {
                0L
            }
        if (actualId <= 0L) return@withContext null

        getComments(
            target = CommentTarget.Song(org.melodist.model.Song(songId = actualId, songMid = songMid, name = "", singer = "")),
            pageNum = pageNum,
            pageSize = pageSize,
            lastCommentSeqNo = lastCommentSeqNo,
        )
    }

/**
 * 获取指定主评论下的楼中楼回复列表。
 *
 * @param rootCommentId 主评论 ID (CmId)
 * @param pageNum 页码，从 0 开始
 * @param pageSize 每页条数
 * @param lastCommentSeqNo 游标序号
 * @param rankType 排序类型，1 为时间/默认排序
 */
suspend fun MusicApiService.getReplyComments(
    rootCommentId: String,
    pageNum: Int = 0,
    pageSize: Int = 10,
    lastCommentSeqNo: String = "",
    rankType: Int = 1,
): ReplyCommentPage? =
    withContext(Dispatchers.IO) {
        if (rootCommentId.isBlank()) return@withContext null
        val page = pageNum.coerceAtLeast(0)
        val size = pageSize.coerceIn(1, 50)

        val payload =
            """
            {
                "comm": {
                    "cv": 4747474,
                    "ct": 24,
                    "format": "json",
                    "inCharset": "utf-8",
                    "outCharset": "utf-8",
                    "notice": 0,
                    "platform": "yqq.json",
                    "needNewCode": 1,
                    "uin": 0
                },
                "req": {
                    "module": "music.globalComment.CommentRead",
                    "method": "GetReplyCommentList",
                    "param": {
                        "RootCmId": "$rootCommentId",
                        "LastCommentSeqNo": "$lastCommentSeqNo",
                        "PageSize": $size,
                        "LastRankScore": "",
                        "RankType": $rankType,
                        "PicEnable": 1,
                        "PageNum": $page
                    }
                }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(payload)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val reqObj = root["req"]?.jsonObject ?: return@withContext null
            val code = reqObj["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) return@withContext null

            val dataObj = reqObj["data"]?.jsonObject ?: return@withContext null
            val commentListObj = dataObj["CommentList"]?.jsonObject
            val total = commentListObj?.get("Total")?.jsonPrimitive?.intOrNull ?: 0
            val comments = mutableListOf<SongComment>()
            commentListObj?.get("Comments")?.jsonArray?.forEach { elem ->
                parseModernCommentElement(elem, isHot = false)?.let { comments.add(it) }
            }
            val hasMore = (commentListObj?.get("HasMore")?.jsonPrimitive?.intOrNull == 1) && comments.isNotEmpty()
            val lastSeqNo =
                comments.lastOrNull { it.seqNo.isNotBlank() }?.seqNo
                    ?: commentListObj
                        ?.get("Comments")
                        ?.jsonArray
                        ?.lastOrNull()
                        ?.jsonObject
                        ?.get("SeqNo")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()

            ReplyCommentPage(
                totalCount = total,
                comments = comments,
                hasMore = hasMore,
                lastSeqNo = lastSeqNo,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
    }

private suspend fun MusicApiService.fetchModernComments(
    bizId: Long,
    page: Int,
    size: Int,
    lastCommentSeqNo: String = "",
    bizType: Int = 1,
): CommentPage? {
    val payload =
        """
        {
            "comm": {
                "cv": 4747474,
                "ct": 24,
                "format": "json",
                "inCharset": "utf-8",
                "outCharset": "utf-8",
                "notice": 0,
                "platform": "yqq.json",
                "needNewCode": 1,
                "uin": 0
            },
            "req": {
                "module": "music.globalComment.CommentRead",
                "method": "GetNewCommentList",
                "param": {
                    "BizType": $bizType,
                    "BizId": "$bizId",
                    "LastCommentSeqNo": "$lastCommentSeqNo",
                    "PageSize": $size,
                    "PageNum": $page,
                    "FromCommentId": "",
                    "WithHot": ${if (page == 0) 1 else 0},
                    "PicEnable": 1
                }
            }
        }
        """.trimIndent()

    return try {
        val respJson = postGateway(payload)
        val root = Json.parseToJsonElement(respJson).jsonObject
        val reqObj = root["req"]?.jsonObject ?: return null
        val code = reqObj["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) return null

        val dataObj = reqObj["data"]?.jsonObject ?: return null
        val totalCount =
            dataObj["TotalCmNum"]?.jsonPrimitive?.intOrNull
                ?: dataObj["CommentList"]
                    ?.jsonObject
                    ?.get("Total")
                    ?.jsonPrimitive
                    ?.intOrNull
                ?: 0

        val hotList = mutableListOf<SongComment>()
        if (page == 0) {
            val seenHotIds = mutableSetOf<String>()
            listOf("CommentList3", "CommentList2").forEach { key ->
                dataObj[key]?.jsonObject?.get("Comments")?.jsonArray?.forEach { elem ->
                    parseModernCommentElement(elem, isHot = true)?.let { comment ->
                        if (seenHotIds.add(comment.commentId)) {
                            hotList.add(comment)
                        }
                    }
                }
            }
        }

        val normalList = mutableListOf<SongComment>()
        val commentListObj = dataObj["CommentList"]?.jsonObject
        commentListObj?.get("Comments")?.jsonArray?.forEach { elem ->
            parseModernCommentElement(elem, isHot = false)?.let { normalList.add(it) }
        }

        val serverHasMore = commentListObj?.get("HasMore")?.jsonPrimitive?.intOrNull == 1
        val hasMore = serverHasMore && normalList.isNotEmpty()
        val lastSeqNo =
            normalList.lastOrNull { it.seqNo.isNotBlank() }?.seqNo
                ?: commentListObj
                    ?.get("Comments")
                    ?.jsonArray
                    ?.lastOrNull()
                    ?.jsonObject
                    ?.get("SeqNo")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()

        CommentPage(
            totalCount = totalCount,
            hotComments = hotList,
            comments = normalList,
            hasMore = hasMore,
            lastSeqNo = lastSeqNo,
        )
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        null
    }
}

private suspend fun MusicApiService.fetchLegacyComments(
    songId: Long,
    page: Int,
    size: Int,
): CommentPage? {
    val url =
        "https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg?biztype=1&topid=$songId&cmd=8&pagenum=$page&pagesize=$size"

    return try {
        val respJson = getUrl(url)
        val root = Json.parseToJsonElement(respJson).jsonObject
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) return null

        val commentObj = root["comment"]?.jsonObject
        val hotCommentObj = root["hot_comment"]?.jsonObject

        val totalCount =
            commentObj?.get("commenttotal")?.jsonPrimitive?.intOrNull
                ?: root["commenttotal"]?.jsonPrimitive?.intOrNull ?: 0
        val moreComment = root["morecomment"]?.jsonPrimitive?.intOrNull ?: 0

        val hotList = mutableListOf<SongComment>()
        hotCommentObj?.get("commentlist")?.jsonArray?.forEach { elem ->
            parseCommentElement(elem, isHot = true)?.let { hotList.add(it) }
        }

        val normalList = mutableListOf<SongComment>()
        commentObj?.get("commentlist")?.jsonArray?.forEach { elem ->
            parseCommentElement(elem, isHot = false)?.let { normalList.add(it) }
        }

        val hasMore = moreComment == 1 && normalList.size >= size

        CommentPage(
            totalCount = totalCount,
            hotComments = hotList,
            comments = normalList,
            hasMore = hasMore,
        )
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        null
    }
}

/**
 * 解析现代版评论 JSON 节点并转换为 [SongComment] 模型。
 *
 * @param element 评论 JSON 节点
 * @param isHot 是否标记为热评
 * @return 构造成功的 [SongComment] 实例；当节点格式非法或正文为空时返回 `null`
 */
internal fun parseModernCommentElement(
    element: JsonElement,
    isHot: Boolean,
): SongComment? {
    val obj =
        try {
            element.jsonObject
        } catch (_: Exception) {
            return null
        }
    val seqNo = obj["SeqNo"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rawCmId = obj["CmId"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val commentId = rawCmId.ifBlank { seqNo }
    val nick =
        obj["Nick"]
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
            .removePrefix("@")
    val avatarUrl = obj["Avatar"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rawContent = obj["Content"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val content = decodeHtmlEntities(rawContent)
    if (content.isBlank()) return null

    val timeSec = obj["PubTime"]?.jsonPrimitive?.longOrNull ?: 0L
    val praiseNum = obj["PraiseNum"]?.jsonPrimitive?.intOrNull ?: 0
    val replyCnt =
        obj["ReplyCnt"]?.jsonPrimitive?.intOrNull
            ?: obj["SubCommentNum"]?.jsonPrimitive?.intOrNull
            ?: obj["SubCommentTotal"]?.jsonPrimitive?.intOrNull
            ?: obj["SubComments"]?.jsonArray?.size
            ?: 0
    val isPraised =
        obj["IsPraise"]?.jsonPrimitive?.intOrNull == 1 ||
            obj["is_praised"]?.jsonPrimitive?.intOrNull == 1 ||
            obj["IsPraised"]?.jsonPrimitive?.intOrNull == 1 ||
            obj["PraiseStatus"]?.jsonPrimitive?.intOrNull == 1
    val picUrl = obj["Pic"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val picSize = obj["PicSize"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val location = obj["Location"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val isSelf =
        obj["IsSelf"]?.jsonPrimitive?.intOrNull == 1 ||
            obj["is_self"]?.jsonPrimitive?.intOrNull == 1

    return SongComment(
        commentId = commentId,
        nick = nick.ifBlank { "匿名用户" },
        avatarUrl = avatarUrl,
        content = content,
        timeSec = timeSec,
        praiseNum = praiseNum,
        isHot = isHot,
        picUrl = picUrl,
        picSize = picSize,
        location = location,
        seqNo = seqNo,
        isPraised = isPraised,
        isSelf = isSelf,
        replyCnt = replyCnt,
    )
}

/**
 * 将评论文本中的常用 HTML 转义字符解码为纯文本字符。
 *
 * @param text 包含 HTML 实体的原始字符串
 * @return 解码并去除两端首尾空白后的文本字符串
 */
internal fun decodeHtmlEntities(text: String): String {
    if (text.isBlank()) return ""
    return text
        .replace("&nbsp;", " ")
        .replace("&#13;", "\n")
        .replace("&#10;", "\n")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .trim()
}

/**
 * 解析传统版评论 JSON 节点并转换为 [SongComment] 模型。
 *
 * @param element 评论 JSON 节点
 * @param isHot 是否标记为热评
 * @return 构造成功的 [SongComment] 实例；当节点格式非法或正文为空时返回 `null`
 */
internal fun parseCommentElement(
    element: JsonElement,
    isHot: Boolean,
): SongComment? {
    val obj =
        try {
            element.jsonObject
        } catch (_: Exception) {
            return null
        }
    val commentId =
        obj["commentid"]?.jsonPrimitive?.contentOrNull
            ?: obj["rootcommentid"]?.jsonPrimitive?.contentOrNull ?: ""
    val nick =
        obj["nick"]?.jsonPrimitive?.contentOrNull
            ?: obj["rootcommentnick"]
                ?.jsonPrimitive
                ?.contentOrNull
                .orEmpty()
                .removePrefix("@")
    val avatarUrl = obj["avatarurl"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val content =
        obj["rootcommentcontent"]?.jsonPrimitive?.contentOrNull
            ?: obj["commentcontent"]?.jsonPrimitive?.contentOrNull
            ?: obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (content.isBlank()) return null

    val timeSec = obj["time"]?.jsonPrimitive?.longOrNull ?: 0L
    val praiseNum = obj["praisenum"]?.jsonPrimitive?.intOrNull ?: 0
    val replyCnt =
        obj["middlecommentcontent"]?.jsonArray?.size
            ?: obj["subcommenttotal"]?.jsonPrimitive?.intOrNull
            ?: 0
    val isPraised =
        obj["ispraise"]?.jsonPrimitive?.intOrNull == 1 ||
            obj["is_praised"]?.jsonPrimitive?.intOrNull == 1
    val isSelf =
        obj["enable_delete"]?.jsonPrimitive?.intOrNull == 1 ||
            obj["root_enable_delete"]?.jsonPrimitive?.intOrNull == 1

    return SongComment(
        commentId = commentId,
        nick = nick.ifBlank { "匿名用户" },
        avatarUrl = avatarUrl,
        content = content,
        timeSec = timeSec,
        praiseNum = praiseNum,
        isHot = isHot,
        isPraised = isPraised,
        isSelf = isSelf,
        replyCnt = replyCnt,
    )
}

internal data class CommentCountInfo(
    val count: Int,
    val countVer: String = "",
    val countView: String = "",
)

/**
 * 评论数全局内存缓存（会话级缓存，加速长按菜单与详情页即时展示）。
 */
object CommentCountCache {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, CommentCountInfo>()

    fun get(key: String): Int? = cache[key]?.count

    fun get(target: CommentTarget): Int? {
        val bizId = target.bizId
        if (bizId <= 0L) return null
        return get("${target.bizType}_$bizId")
    }

    internal fun getInfo(key: String): CommentCountInfo? = cache[key]

    fun put(
        key: String,
        count: Int,
    ) {
        if (key.isNotBlank() && count >= 0) {
            val prev = cache[key]
            cache[key] = CommentCountInfo(count = count, countVer = prev?.countVer.orEmpty(), countView = prev?.countView.orEmpty())
        }
    }

    internal fun putInfo(
        key: String,
        info: CommentCountInfo,
    ) {
        if (key.isNotBlank() && info.count >= 0) {
            cache[key] = info
        }
    }

    fun clear() {
        cache.clear()
    }
}

object SongCommentCountCache {
    fun get(songId: Long): Int? = CommentCountCache.get("1_$songId")

    fun put(
        songId: Long,
        count: Int,
    ) {
        CommentCountCache.put("1_$songId", count)
    }

    fun clear() {
        CommentCountCache.clear()
    }
}

internal fun buildGetCmCountPayload(
    bizType: Int,
    bizId: Long,
    cachedInfo: CommentCountInfo? = null,
): String {
    val requestObj =
        buildJsonObject {
            put("biz_id", bizId.toString())
            put("biz_type", bizType)
            if (bizType == 1) {
                put("biz_sub_type", 2)
            }
            if (cachedInfo != null && cachedInfo.countVer.isNotBlank()) {
                put("count", cachedInfo.count)
                put("count_ver", cachedInfo.countVer)
            }
        }
    return buildJsonObject {
        putJsonObject("comm") {
            put("cv", 4747474)
            put("ct", 24)
            put("format", "json")
            put("platform", "yqq.json")
            put("uin", 0)
        }
        putJsonObject("req") {
            put("module", "music.globalComment.CommentCountSrv")
            put("method", "GetCmCount")
            putJsonObject("param") {
                put("request", requestObj)
            }
        }
    }.toString()
}

/**
 * 轻量获取目标的评论总数（仅拉取统计数值，不携带任何评论列表内容）。
 *
 * @param target 评论目标（歌曲/专辑/歌单）
 * @param forceRefresh 是否强制忽略缓存拉取远端
 * @return 评论总数，若失败或不存在则返回 null
 */
suspend fun MusicApiService.getCommentCount(
    target: CommentTarget,
    forceRefresh: Boolean = false,
): Int? =
    withContext(Dispatchers.IO) {
        val bizId = target.bizId
        if (bizId <= 0L) return@withContext null
        val cacheKey = "${target.bizType}_$bizId"
        val cachedInfo = CommentCountCache.getInfo(cacheKey)
        if (!forceRefresh && cachedInfo != null) {
            return@withContext cachedInfo.count
        }

        // 优先使用新版 CommentCountSrv / GetCmCount
        try {
            val modernPayload =
                buildGetCmCountPayload(
                    bizType = target.bizType,
                    bizId = bizId,
                    cachedInfo = if (forceRefresh) cachedInfo else null,
                )
            val respJson = postGateway(modernPayload)
            val info = parseCmCountResponse(respJson)
            if (info != null) {
                CommentCountCache.putInfo(cacheKey, info)
                return@withContext info.count
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("MusicApiComment", "GetCmCount failed for target=$target, fallback to GetCommentCount", e)
        }

        // 降级回旧版 CommentRead / GetCommentCount
        val legacyPayload =
            """
            {
                "comm": {
                    "cv": 4747474,
                    "ct": 24,
                    "format": "json",
                    "platform": "yqq.json",
                    "uin": 0
                },
                "req": {
                    "module": "music.globalComment.CommentRead",
                    "method": "GetCommentCount",
                    "param": {
                        "request_list": [
                            {
                                "biz_type": ${target.bizType},
                                "biz_id": "$bizId"
                            }
                        ]
                    }
                }
            }
            """.trimIndent()

        try {
            val respJson = postGateway(legacyPayload)
            val count = parseCommentCountResponse(respJson)
            if (count != null) {
                CommentCountCache.put(cacheKey, count)
            }
            count
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("MusicApiComment", "getCommentCount failed for target=$target", e)
            null
        }
    }

/**
 * 轻量获取单曲的评论总数（仅拉取统计数值，不携带任何评论列表内容）。
 *
 * @param songId 歌曲数字 ID
 * @param forceRefresh 是否强制忽略缓存拉取远端
 * @return 评论总数，若失败或不存在则返回 null
 */
suspend fun MusicApiService.getSongCommentCount(
    songId: Long,
    forceRefresh: Boolean = false,
): Int? =
    getCommentCount(
        target = CommentTarget.Song(org.melodist.model.Song(songId = songId, name = "", singer = "")),
        forceRefresh = forceRefresh,
    )

/**
 * 解析新版 CommentCountSrv / GetCmCount 响应 JSON。
 */
internal fun parseCmCountResponse(responseStr: String): CommentCountInfo? {
    return try {
        val root = Json.parseToJsonElement(responseStr) as? JsonObject ?: return null
        val reqObj = root["req"] as? JsonObject ?: return null
        val code = reqObj["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) return null

        val dataObj = reqObj["data"] as? JsonObject ?: return null
        val responseObj = dataObj["response"] as? JsonObject ?: return null
        val count = responseObj["count"]?.jsonPrimitive?.intOrNull ?: return null
        val countVer = responseObj["count_ver"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val countView = responseObj["count_view"]?.jsonPrimitive?.contentOrNull.orEmpty()
        CommentCountInfo(count = count, countVer = countVer, countView = countView)
    } catch (_: Exception) {
        null
    }
}

/**
 * 解析旧版评论计数网关响应 JSON。
 */
internal fun parseCommentCountResponse(responseStr: String): Int? {
    return try {
        val root = Json.parseToJsonElement(responseStr) as? JsonObject ?: return null
        val reqObj = root["req"] as? JsonObject ?: return null
        val code = reqObj["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) return null

        val dataObj = reqObj["data"] as? JsonObject ?: return null
        val responseList = dataObj["response_list"] as? JsonArray
        val firstItem = responseList?.firstOrNull() as? JsonObject
        firstItem?.get("count")?.jsonPrimitive?.intOrNull
    } catch (_: Exception) {
        null
    }
}

/**
 * 发送评论或回复已有评论。
 *
 * @param target 评论目标（歌曲/专辑/歌单）
 * @param content 评论文本内容
 * @param replyCommentId 若为回复评论则传入目标评论 ID，若发表主评论则为 null
 * @return 成功返回新生成的评论 ID，失败返回异常 Result
 */
suspend fun MusicApiService.sendComment(
    target: CommentTarget,
    content: String,
    replyCommentId: String? = null,
): Result<String> =
    withContext(Dispatchers.IO) {
        if (target.id.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid target id: ${target.id}"))
        }
        val trimmed = content.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("评论内容不能为空"))
        }

        val uin = getEffectiveUin()
        val numericUin = uin.toLongOrNull() ?: 0L
        val musicKey = UserSession.profile.musicKey
        val gTk = CryptoUtils.computeGTk(musicKey)

        // 尝试现代网关请求 AddComment
        val commObj =
            buildJsonObject {
                put("ct", 24)
                put("cv", 4747474)
                put("platform", "yqq.json")
                put("chid", "0")
                if (numericUin > 0L) {
                    put("uin", numericUin)
                }
                put("g_tk", gTk)
                put("g_tk_new_20200303", gTk)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("notice", 0)
                put("need_new_code", 1)
                put("needNewCode", 1)
                if (musicKey.isNotBlank()) {
                    put("authst", musicKey)
                }
            }

        val paramObj =
            buildJsonObject {
                put("Content", trimmed)
                put("BizType", target.bizType)
                put("BizId", target.id)
                put("BizSubType", 2)
                if (!replyCommentId.isNullOrBlank()) {
                    put("RepliedCmId", replyCommentId)
                }
            }

        val reqObj =
            buildJsonObject {
                put("module", "music.globalComment.CommentWriteServer")
                put("method", "AddComment")
                put("param", paramObj)
            }

        val payload =
            buildJsonObject {
                put("comm", commObj)
                put("req_0", reqObj)
            }.toString()

        var lastErrorMsg = "发布失败"

        try {
            ApiLogger.i("MusicApiComment", "sendComment -> postGateway target=${target.bizType}:${target.id} reply=$replyCommentId")
            val respJson = postGateway(payload)
            ApiLogger.i("MusicApiComment", "sendComment <- respJson: $respJson")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val targetReq = root["req_0"]?.jsonObject ?: root["req"]?.jsonObject
            if (targetReq != null) {
                val code = targetReq["code"]?.jsonPrimitive?.intOrNull ?: -1
                if (code == 0) {
                    val dataObj = targetReq["data"]?.jsonObject
                    val addedCmId =
                        dataObj?.get("AddedCmId")?.jsonPrimitive?.contentOrNull
                            ?: dataObj?.get("CmId")?.jsonPrimitive?.contentOrNull
                            ?: System.currentTimeMillis().toString()
                    return@withContext Result.success(addedCmId)
                }
                lastErrorMsg =
                    targetReq["msg"]?.jsonPrimitive?.contentOrNull
                        ?: targetReq["subcode"]?.jsonPrimitive?.contentOrNull
                        ?: "发布失败 (code: $code)"
                ApiLogger.w("MusicApiComment", "sendComment gateway failed: code=$code, msg=$lastErrorMsg, fallback to H5 CGI")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("MusicApiComment", "sendComment gateway exception: ${e.message}, fallback to H5 CGI")
            lastErrorMsg = e.message ?: "网络异常"
        }

        // 降级尝试全局 H5 评论写入 CGI (fcg_global_comment_h5.fcg)
        try {
            val cmd = if (!replyCommentId.isNullOrBlank()) 2 else 1
            val formBodyBuilder =
                FormBody
                    .Builder()
                    .add("g_tk", gTk.toString())
                    .add("loginUin", uin)
                    .add("hostUin", "0")
                    .add("format", "json")
                    .add("inCharset", "utf8")
                    .add("outCharset", "utf-8")
                    .add("notice", "0")
                    .add("platform", "yqq.json")
                    .add("needNewCode", "0")
                    .add("cid", "205360772")
                    .add("reqtype", "2")
                    .add("biztype", target.bizType.toString())
                    .add("topid", target.id)
                    .add("cmd", cmd.toString())
                    .add("content", trimmed)

            if (!replyCommentId.isNullOrBlank()) {
                formBodyBuilder.add("commentid", replyCommentId)
            }

            val requestBuilder =
                Request
                    .Builder()
                    .url("https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg")
                    .post(formBodyBuilder.build())
                    .header("User-Agent", MusicApiService.WEB_USER_AGENT)
                    .header("Referer", "https://y.qq.com/")
                    .header("Origin", "https://y.qq.com")

            val cookieHeader = UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            val h5Resp =
                client.newCall(requestBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("H5 CGI HTTP ${response.code}")
                    }
                    response.body.string()
                }
            ApiLogger.i("MusicApiComment", "sendComment H5 CGI resp: $h5Resp")

            val h5Root = Json.parseToJsonElement(h5Resp).jsonObject
            val h5Code = h5Root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (h5Code == 0) {
                val newId =
                    h5Root["newcommentid"]?.jsonPrimitive?.contentOrNull
                        ?: h5Root["commentid"]?.jsonPrimitive?.contentOrNull
                        ?: System.currentTimeMillis().toString()
                return@withContext Result.success(newId)
            }
            val h5Msg = h5Root["msg"]?.jsonPrimitive?.contentOrNull ?: "发布失败 (code: $h5Code)"
            Result.failure(IllegalStateException(h5Msg))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.e("MusicApiComment", "sendComment H5 CGI failed", e)
            Result.failure(IllegalStateException(lastErrorMsg))
        }
    }

/**
 * 发送歌曲评论或回复已有评论。
 *
 * @param songId 歌曲数字 ID
 * @param content 评论文本内容
 * @param replyCommentId 若为回复评论则传入目标评论 ID，若发表主评论则为 null
 * @return 成功返回新生成的评论 ID，失败返回异常 Result
 */
suspend fun MusicApiService.sendSongComment(
    songId: Long,
    content: String,
    replyCommentId: String? = null,
): Result<String> =
    sendComment(
        target =
            CommentTarget.Song(
                org.melodist.model.Song(
                    songId = songId,
                    name = "",
                    singer = "",
                    songMid = "",
                ),
            ),
        content = content,
        replyCommentId = replyCommentId,
    )

/**
 * 点赞或取消点赞评论。
 *
 * @param target 评论目标（歌曲/专辑/歌单）
 * @param commentId 目标评论 ID
 * @param isPraise true 为点赞，false 为取消点赞
 * @return 成功返回 Result.success(Unit)，失败返回异常 Result
 */
suspend fun MusicApiService.praiseComment(
    target: CommentTarget,
    commentId: String,
    isPraise: Boolean,
): Result<Unit> =
    withContext(Dispatchers.IO) {
        if (target.id.isBlank() || commentId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("参数错误"))
        }

        val uin = getEffectiveUin()
        val musicKey = UserSession.profile.musicKey
        val gTk = CryptoUtils.computeGTk(musicKey)
        val cmd = if (isPraise) 1 else 2

        val url =
            "https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_praise_h5.fcg?" +
                "g_tk=$gTk&loginUin=$uin&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8" +
                "&notice=0&platform=yqq.json&needNewCode=0&cid=205360774&cmd=$cmd&reqtype=2&biztype=${target.bizType}" +
                "&topid=${target.id}&commentid=$commentId"

        try {
            ApiLogger.i("MusicApiComment", "praiseComment bizType=${target.bizType} target=${target.id} commentId=$commentId cmd=$cmd")
            val respJson = getUrl(url)
            ApiLogger.i("MusicApiComment", "praiseComment resp: $respJson")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code == 0) {
                Result.success(Unit)
            } else {
                val msg = root["msg"]?.jsonPrimitive?.contentOrNull ?: "操作失败 (code: $code)"
                Result.failure(IllegalStateException(msg))
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.e("MusicApiComment", "praiseComment failed", e)
            Result.failure(e)
        }
    }

/**
 * 点赞或取消点赞评论（向下兼容重载）。
 *
 * @param songId 歌曲数字 ID
 * @param commentId 目标评论 ID
 * @param isPraise true 为点赞，false 为取消点赞
 * @return 成功返回 Result.success(Unit)，失败返回异常 Result
 */
suspend fun MusicApiService.praiseSongComment(
    songId: Long,
    commentId: String,
    isPraise: Boolean,
): Result<Unit> =
    praiseComment(
        target =
            CommentTarget.Song(
                org.melodist.model.Song(
                    songId = songId,
                    name = "",
                    singer = "",
                    songMid = "",
                ),
            ),
        commentId = commentId,
        isPraise = isPraise,
    )

/**
 * 删除评论。
 *
 * @param target 评论目标（歌曲/专辑/歌单）
 * @param commentId 待删除的评论 ID
 * @return 成功返回 Result.success(Unit)，失败返回异常 Result
 */
suspend fun MusicApiService.deleteComment(
    target: CommentTarget,
    commentId: String,
): Result<Unit> =
    withContext(Dispatchers.IO) {
        if (commentId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("评论ID不能为空"))
        }

        val uin = getEffectiveUin()
        val musicKey = UserSession.profile.musicKey
        val gTk = CryptoUtils.computeGTk(musicKey)
        val numericUin = uin.toLongOrNull() ?: 0L

        // 优先调用现代 RPC 网关接口 (music.globalComment.CommentWriteServer -> DelComment)
        val commObj =
            buildJsonObject {
                put("cv", 4747474)
                put("ct", 24)
                if (numericUin > 0L) {
                    put("uin", numericUin)
                }
                put("g_tk", gTk)
                put("g_tk_new_20200303", gTk)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("notice", 0)
                put("need_new_code", 1)
                put("needNewCode", 1)
                if (musicKey.isNotBlank()) {
                    put("authst", musicKey)
                }
            }

        val paramObj =
            buildJsonObject {
                put("CommentId", commentId)
                if (target.id.isNotBlank()) {
                    put("BizType", target.bizType)
                    put("BizId", target.id)
                }
            }

        val reqObj =
            buildJsonObject {
                put("module", "music.globalComment.CommentWriteServer")
                put("method", "DelComment")
                put("param", paramObj)
            }

        val payload =
            buildJsonObject {
                put("comm", commObj)
                put("req_0", reqObj)
            }.toString()

        var lastErrorMsg = "删除失败"

        try {
            ApiLogger.i("MusicApiComment", "deleteComment -> postGateway commentId=$commentId target=${target.bizType}:${target.id}")
            val respJson = postGateway(payload)
            ApiLogger.i("MusicApiComment", "deleteComment <- respJson: $respJson")
            val root = Json.parseToJsonElement(respJson).jsonObject
            val targetReq = root["req_0"]?.jsonObject ?: root["req"]?.jsonObject
            if (targetReq != null) {
                val code = targetReq["code"]?.jsonPrimitive?.intOrNull ?: -1
                val subCode =
                    targetReq["subcode"]?.jsonPrimitive?.intOrNull
                        ?: targetReq["data"]
                            ?.jsonObject
                            ?.get("SubCode")
                            ?.jsonPrimitive
                            ?.intOrNull
                        ?: 0
                if (code == 0 && subCode == 0) {
                    return@withContext Result.success(Unit)
                }
                lastErrorMsg =
                    targetReq["msg"]?.jsonPrimitive?.contentOrNull
                        ?: "删除失败 (code: $code, subCode: $subCode)"
                ApiLogger.w("MusicApiComment", "deleteComment gateway failed: code=$code, subCode=$subCode, msg=$lastErrorMsg, fallback to H5 CGI")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("MusicApiComment", "deleteComment gateway exception: ${e.message}, fallback to H5 CGI")
            lastErrorMsg = e.message ?: "网络异常"
        }

        // 降级尝试全局 H5 评论 CGI (fcg_global_comment_h5.fcg, cmd=3)
        try {
            val formBodyBuilder =
                FormBody
                    .Builder()
                    .add("g_tk", gTk.toString())
                    .add("loginUin", uin)
                    .add("hostUin", "0")
                    .add("format", "json")
                    .add("inCharset", "utf8")
                    .add("outCharset", "utf-8")
                    .add("notice", "0")
                    .add("platform", "yqq.json")
                    .add("needNewCode", "0")
                    .add("cid", "205360772")
                    .add("reqtype", "2")
                    .add("biztype", target.bizType.toString())
                    .add("topid", target.id)
                    .add("cmd", "3")
                    .add("commentid", commentId)

            val requestBuilder =
                Request
                    .Builder()
                    .url("https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg")
                    .post(formBodyBuilder.build())
                    .header("User-Agent", MusicApiService.WEB_USER_AGENT)
                    .header("Referer", "https://y.qq.com/")
                    .header("Origin", "https://y.qq.com")

            val cookieHeader = UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            val h5Resp =
                client.newCall(requestBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("H5 CGI HTTP ${response.code}")
                    }
                    response.body.string()
                }
            ApiLogger.i("MusicApiComment", "deleteComment H5 CGI resp: $h5Resp")

            val h5Root = Json.parseToJsonElement(h5Resp).jsonObject
            val h5Code = h5Root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (h5Code == 0) {
                return@withContext Result.success(Unit)
            }
            val h5Msg = h5Root["msg"]?.jsonPrimitive?.contentOrNull ?: "删除失败 (code: $h5Code)"
            Result.failure(IllegalStateException(h5Msg))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.e("MusicApiComment", "deleteComment H5 CGI failed", e)
            Result.failure(IllegalStateException(lastErrorMsg))
        }
    }

/**
 * 删除评论（向下兼容重载）。
 *
 * @param songId 歌曲数字 ID
 * @param commentId 待删除的评论 ID
 * @return 成功返回 Result.success(Unit)，失败返回异常 Result
 */
suspend fun MusicApiService.deleteSongComment(
    songId: Long,
    commentId: String,
): Result<Unit> =
    deleteComment(
        target =
            CommentTarget.Song(
                org.melodist.model.Song(
                    songId = songId,
                    name = "",
                    singer = "",
                    songMid = "",
                ),
            ),
        commentId = commentId,
    )
