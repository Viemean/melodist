package org.melodist.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import java.io.IOException
import java.util.concurrent.TimeUnit

class MusicApiService(
    internal val client: OkHttpClient = defaultClient,
) {
    internal val loginApiService: LoginApiService by lazy {
        LoginApiService(
            client
                .newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .build(),
        )
    }

    companion object {
        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .build()
        }
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded".toMediaType()
        private const val API_ENDPOINT = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        private const val AG1_ENDPOINT = "https://u6.y.qq.com/cgi-bin/musics.fcg"
        const val APP_USER_AGENT = "QQMusic 14090008(android 14)"
        const val WEB_USER_AGENT = "Mozilla/5.0 (Linux; Android 14; MelodistTV) AppleWebKit/537.36"

        // action.switch 的 bit 27 置位表示曲目已下架或全端不可播放
        private const val ACTION_SWITCH_TAKEN_DOWN_BIT = 0x08000000L

        /**
         * 构建客户端 App 渠道的通用 comm 协议体
         */
        fun buildAppCommJson(): String {
            val uin = UserSession.profile.uin
            val authst = UserSession.profile.musicKey
            val loginType = UserSession.loginType
            val escapedUin = Json.encodeToString(uin)
            val escapedAuthst = Json.encodeToString(authst)
            return """{"ct":11,"cv":14090008,"v":14090008,"chid":"10003505","tmeAppID":"qqmusic","tmeLoginType":$loginType,""" +
                """"qq":$escapedUin,"authst":$escapedAuthst}"""
        }

        /**
         * 解析 Song 实体
         */
        fun parseSongFromElement(element: JsonElement): Song? {
            val rawObj =
                try {
                    element.jsonObject
                } catch (_: Exception) {
                    return null
                }
            val track = (rawObj["track"] as? JsonObject) ?: rawObj

            val songMid =
                (track["mid"] as? JsonPrimitive)?.contentOrNull
                    ?: (track["songmid"] as? JsonPrimitive)?.contentOrNull
                    ?: (track["song_mid"] as? JsonPrimitive)?.contentOrNull
                    ?: ""
            if (songMid.isBlank()) return null

            val songId =
                (track["id"] as? JsonPrimitive)?.longOrNull
                    ?: (track["songid"] as? JsonPrimitive)?.longOrNull
                    ?: (track["song_id"] as? JsonPrimitive)?.longOrNull
                    ?: 0L

            val title =
                (track["title"] as? JsonPrimitive)?.contentOrNull
                    ?: (track["name"] as? JsonPrimitive)?.contentOrNull
                    ?: (track["songname"] as? JsonPrimitive)?.contentOrNull
                    ?: "未知曲目"

            val albumObj = track["album"] as? JsonObject
            val albumName =
                (albumObj?.get("name") as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: (albumObj?.get("title") as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: (track["albumname"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: (track["album_name"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: (track["album"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: ""
            val albumMid =
                (albumObj?.get("mid") as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: (track["albummid"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: (track["album_mid"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: ""
            val albumId =
                (albumObj?.get("id") as? JsonPrimitive)?.longOrNull
                    ?: (track["albumid"] as? JsonPrimitive)?.longOrNull
                    ?: 0L

            val duration = (track["interval"] as? JsonPrimitive)?.intOrNull ?: 0

            val singerList = mutableListOf<org.melodist.model.Artist>()
            (track["singer"] as? JsonArray)?.forEach { sElem ->
                val sObj = sElem as? JsonObject ?: return@forEach
                val sName =
                    (sObj["name"] as? JsonPrimitive)?.contentOrNull
                        ?: (sObj["singer_name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val sMid =
                    (sObj["mid"] as? JsonPrimitive)?.contentOrNull
                        ?: (sObj["singer_mid"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val sId =
                    (sObj["id"] as? JsonPrimitive)?.longOrNull
                        ?: (sObj["singer_id"] as? JsonPrimitive)?.longOrNull ?: 0L
                if (sName.isNotBlank()) {
                    val avatar = if (sMid.isNotBlank()) getArtistAvatarUrl(sMid) else ""
                    singerList.add(org.melodist.model.Artist(id = sId, mid = sMid, name = sName, avatarUrl = avatar))
                }
            }

            val singers =
                if (singerList.isNotEmpty()) {
                    singerList.joinToString(" / ") { it.name }
                } else {
                    (track["singer_name"] as? JsonPrimitive)?.contentOrNull ?: "未知歌手"
                }

            val mediaMid =
                ((track["file"] as? JsonObject)?.get("media_mid") as? JsonPrimitive)?.contentOrNull
                    ?: (track["strMediaMid"] as? JsonPrimitive)?.contentOrNull
                    ?: songMid

            val vsArray = track["vs"] as? JsonArray
            val vsList = vsArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            val visualMid =
                if (vsList.size > 1 && vsList[1].isNotBlank()) {
                    vsList[1]
                } else {
                    vsList.firstOrNull { it.isNotBlank() }.orEmpty()
                }

            val albumCover = getAlbumCoverUrl(albumMid)
            val coverUrl =
                if (albumCover.isNotBlank()) {
                    albumCover
                } else if (visualMid.isNotBlank()) {
                    getSingleCoverUrl(visualMid)
                } else {
                    ""
                }

            val payObj = track["pay"] as? JsonObject
            val payPlay =
                (payObj?.get("pay_play") as? JsonPrimitive)?.intOrNull
                    ?: (payObj?.get("payplay") as? JsonPrimitive)?.intOrNull
                    ?: (track["pay_play"] as? JsonPrimitive)?.intOrNull
                    ?: (track["payplay"] as? JsonPrimitive)?.intOrNull
                    ?: 0
            val isVip = payPlay == 1
            val actionSwitch =
                ((track["action"] as? JsonObject)?.get("switch") as? JsonPrimitive)?.longOrNull
                    ?: (track["switch"] as? JsonPrimitive)?.longOrNull
                    ?: 0L
            val isUnavailable = (actionSwitch and ACTION_SWITCH_TAKEN_DOWN_BIT) != 0L
            val volumeObj = track["volume"] as? JsonObject
            val loudness =
                if (volumeObj != null) {
                    val gain = (volumeObj["gain"] as? JsonPrimitive)?.floatOrNull ?: 0f
                    val peak = (volumeObj["peak"] as? JsonPrimitive)?.floatOrNull ?: 0f
                    val lra = (volumeObj["lra"] as? JsonPrimitive)?.floatOrNull ?: 0f
                    if (gain != 0f || peak > 0f || lra > 0f) {
                        org.melodist.model.LoudnessInfo(
                            gainDb = gain,
                            peak = if (peak > 0f) peak else 1f,
                            lra = lra,
                        )
                    } else {
                        null
                    }
                } else {
                    null
                }

            val mvObj = track["mv"] as? JsonObject
            val mvVid =
                if (mvObj != null) {
                    extractOfficialMvVid(mvObj)
                } else {
                    (track["mv_vid"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                        ?: (track["vid"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                        ?: ""
                }

            return Song(
                songId = songId,
                songMid = songMid,
                name = title,
                singer = singers,
                album = albumName,
                albumMid = albumMid,
                albumId = albumId,
                durationSeconds = duration,
                currentTier = AudioQualityTier.SQ,
                coverUrl = coverUrl,
                mediaMid = mediaMid,
                singerList = singerList,
                visualMid = visualMid,
                isVip = isVip,
                isUnavailable = isUnavailable,
                loudness = loudness,
                mvVid = mvVid,
            )
        }

        fun getArtistAvatarUrl(singerMid: String): String = MusicApiVisual.getArtistAvatarUrl(singerMid)

        fun getArtistAvatarCandidates(singerMid: String): List<String> = MusicApiVisual.getArtistAvatarCandidates(singerMid)

        fun getArtistRawAvatarCandidates(singerMid: String): List<String> = MusicApiVisual.getArtistRawAvatarCandidates(singerMid)

        fun getAlbumCoverCandidates(albumMid: String): List<String> = MusicApiVisual.getAlbumCoverCandidates(albumMid)

        fun getAlbumCoverUrl(albumMid: String): String = MusicApiVisual.getAlbumCoverUrl(albumMid)

        fun getSingleCoverCandidates(visualMid: String): List<String> = MusicApiVisual.getSingleCoverCandidates(visualMid)

        fun getSingleCoverUrl(visualMid: String): String = MusicApiVisual.getSingleCoverUrl(visualMid)
    }

    /**
     * 发起带 AG-1 流量加密的安全网关 POST 请求并自动解密返回
     */
    suspend fun postAg1Gateway(jsonPayload: String): String =
        withContext(Dispatchers.IO) {
            val sign = CryptoUtils.computeZzcSign(jsonPayload)
            val encryptedBody = CryptoUtils.encryptAg1Request(jsonPayload)
            val ts = System.currentTimeMillis()
            val url = "$AG1_ENDPOINT?_=$ts&encoding=ag-1&sign=$sign"

            val body = encryptedBody.toRequestBody(FORM_MEDIA_TYPE)
            val requestBuilder =
                Request
                    .Builder()
                    .url(url)
                    .post(body)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; MelodistTV) AppleWebKit/537.36")
                    .header("Referer", "https://y.qq.com/")
                    .header("Origin", "https://y.qq.com")

            val cookieHeader = UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("AG-1 Gateway error: HTTP ${response.code}")
                }
                val responseBytes = response.body.bytes()
                CryptoUtils.decryptAg1Response(responseBytes)
            }
        }

    /**
     * 发起带通用头与 Cookie 的音乐网关 POST 请求
     */
    suspend fun postGateway(
        jsonPayload: String,
        customCookieHeader: String? = null,
    ): String =
        executeWebGatewayPost(
            endpoint = API_ENDPOINT,
            signQueryParam = "_",
            jsonPayload = jsonPayload,
            customCookieHeader = customCookieHeader,
        )

    /**
     * 发起走 `musics.fcg?sign=` 的签名网关明文 POST 请求
     */
    suspend fun postSignedGateway(
        jsonPayload: String,
        customCookieHeader: String? = null,
    ): String =
        executeWebGatewayPost(
            endpoint = AG1_ENDPOINT,
            signQueryParam = "sign",
            jsonPayload = jsonPayload,
            customCookieHeader = customCookieHeader,
        )

    private suspend fun executeWebGatewayPost(
        endpoint: String,
        signQueryParam: String,
        jsonPayload: String,
        customCookieHeader: String?,
    ): String =
        withContext(Dispatchers.IO) {
            val sign = CryptoUtils.computeZzcSign(jsonPayload)
            val url = "$endpoint?$signQueryParam=$sign"

            val body = jsonPayload.toRequestBody(JSON_MEDIA_TYPE)
            val requestBuilder =
                Request
                    .Builder()
                    .url(url)
                    .post(body)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; MelodistTV) AppleWebKit/537.36")
                    .header("Referer", "https://y.qq.com/")
                    .header("Origin", "https://y.qq.com")

            val cookieHeader = customCookieHeader ?: UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Gateway error: HTTP ${response.code}")
                }
                response.body.string()
            }
        }

    /**
     * 发起带客户端 App 头的音乐网关 POST 请求
     */
    suspend fun postAppGateway(
        jsonPayload: String,
        customCookieHeader: String? = null,
    ): String =
        withContext(Dispatchers.IO) {
            val sign = CryptoUtils.computeZzcSign(jsonPayload)
            val url = "$API_ENDPOINT?_=$sign"

            val body = jsonPayload.toRequestBody(JSON_MEDIA_TYPE)
            val requestBuilder =
                Request
                    .Builder()
                    .url(url)
                    .post(body)
                    .header("User-Agent", APP_USER_AGENT)

            val cookieHeader = customCookieHeader ?: UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("App Gateway error: HTTP ${response.code}")
                }
                response.body.string()
            }
        }

    /**
     * 发起带通用头与 Cookie 的通用 GET 请求
     */
    suspend fun getUrl(url: String): String =
        withContext(Dispatchers.IO) {
            val requestBuilder =
                Request
                    .Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; MelodistTV) AppleWebKit/537.36")
                    .header("Referer", "https://y.qq.com/")

            val cookieHeader = UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP error: ${response.code}")
                }
                response.body.string()
            }
        }

    /**
     * 安全地确保 MusicKey 有效，自动透传协程取消并记录日志
     */
    suspend fun ensureMusicKeySafe(forceRefresh: Boolean = false): Boolean =
        try {
            loginApiService.ensureMusicKey(forceRefresh)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("MusicApiService", "Failed to ensure music key", e)
            false
        }

    /**
     * 强制刷新 MusicKey 鉴权凭证
     */
    suspend fun forceRefreshMusicKeySafe(): Boolean = ensureMusicKeySafe(forceRefresh = true)

    /**
     * 检查网关响应的顶层或任一子模块错误码是否命中登录态过期码。
     */
    internal fun hasAuthExpiredCode(
        responseJson: String,
        vararg subKeys: String,
    ): Boolean {
        val root =
            try {
                Json.parseToJsonElement(responseJson).jsonObject
            } catch (_: Exception) {
                return false
            }
        val expiredCodes = AUTH_EXPIRED_CODES
        val rootCode = root["code"]?.jsonPrimitive?.intOrNull
        if (rootCode != null && rootCode in expiredCodes) return true
        for (key in subKeys) {
            val subCode =
                root[key]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull
            if (subCode != null && subCode in expiredCodes) return true
        }
        return false
    }
}

private val AUTH_EXPIRED_CODES = setOf(1000, 2000, 104400, 104401)
