package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * 向 QQ 音乐网关请求官方 App 扫码登录二维码及唯一会话 ID。
 *
 * @return 包含二维码二进制数据及 qrcodeID 的 [QrCodeInfo]
 * @throws IOException 当网关响应异常或未能解析二维码图像 Base64 时抛出
 */
internal suspend fun LoginApiService.fetchOfficialAppQrCodeImpl(): QrCodeInfo =
    withContext(Dispatchers.IO) {
        val payload =
            """
            {"comm":{"ct":11,"cv":14090008},"req_0":{"module":"music.login.LoginServer","method":"CreateQRCode","param":{"tmeAppID":"qqmusic","ct":11,"cv":14090008}}}
            """.trimIndent()

        val request =
            Request
                .Builder()
                .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                .header("User-Agent", "QQMusic 14090008(android 14)")
                .build()

        client.newCall(request).execute().use { resp ->
            val json = resp.body.string()
            val jsonElement = Json.parseToJsonElement(json).jsonObject
            val data =
                jsonElement["req_0"]?.jsonObject?.get("data")?.jsonObject
                    ?: throw IOException("官方扫码响应异常")

            val dataUrl = data["qrcode"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val identifier = data["qrcodeID"]?.jsonPrimitive?.contentOrNull.orEmpty()

            val comma = dataUrl.indexOf(',')
            if (comma < 0 || identifier.isEmpty()) throw IOException("官方登录二维码不完整")

            val bytes =
                java.util.Base64
                    .getDecoder()
                    .decode(dataUrl.substring(comma + 1))

            cancelOfficialAppSession(identifier)
            val session =
                OfficialAppLoginSession(
                    qrcodeId = identifier,
                    client = client,
                    onExchange = { uin, qid, token ->
                        exchangeOfficialAppLogin(uin, qid, token)
                    },
                )
            officialAppSessions[identifier] = session
            session.start()

            QrCodeInfo(bytes, identifier, "image/png")
        }
    }

/**
 * 轮询获取官方 App 扫码后台会话当前的登录授权状态。
 *
 * @param identifier 官方扫码会话 qrcodeID
 * @return 包含扫码授权状态的 [PollResult]；会话已失效时返回错误状态
 */
internal fun LoginApiService.pollOfficialAppQrStatusImpl(identifier: String): PollResult {
    val session = officialAppSessions[identifier] ?: return PollResult(QrStatus.Error, "会话已失效")
    val current = session.resultRef.get()
    if (current.status == QrStatus.Success ||
        current.status == QrStatus.Expired ||
        current.status == QrStatus.Canceled ||
        current.status == QrStatus.Error
    ) {
        officialAppSessions.remove(identifier)
        session.close()
    }
    return current
}

/**
 * 取消并主动释放指定的官方 App 扫码长轮询后台会话。
 *
 * @param identifier 目标会话 qrcodeID
 */
internal fun LoginApiService.cancelOfficialAppSessionImpl(identifier: String) {
    officialAppSessions.remove(identifier)?.close()
}

private suspend fun LoginApiService.exchangeOfficialAppLogin(
    uin: String,
    qrcodeId: String,
    token: String,
): Boolean =
    withContext(Dispatchers.IO) {
        val numericUin = uin.trimStart('o').toLongOrNull() ?: 0L
        val payload =
            """
            {"comm":{"ct":11,"cv":14090008,"v":14090008,"chid":"10003505","tmeAppID":"qqmusic","tmeLoginType":6},"req_0":{"module":"music.login.LoginServer","method":"Login","param":{"musicid":$numericUin,"qrCodeID":"$qrcodeId","token":"$token"}}}
            """.trimIndent()

        val request =
            Request
                .Builder()
                .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                .header("User-Agent", "QQMusic 14090008(android 14)")
                .build()

        try {
            client.newCall(request).execute().use { resp ->
                val json = resp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val req0 = jsonElement["req_0"]?.jsonObject ?: return@withContext false
                if (req0["code"]?.jsonPrimitive?.intOrNull != 0) {
                    ApiLogger.e("LoginApiService", "exchangeOfficialAppLogin rejected: $json")
                    return@withContext false
                }

                val data = req0["data"]?.jsonObject ?: return@withContext false
                val musicId =
                    data["str_musicid"]?.jsonPrimitive?.contentOrNull
                        ?: data["musicid"]?.jsonPrimitive?.contentOrNull
                        ?: uin
                val musicKey = data["musickey"]?.jsonPrimitive?.contentOrNull ?: token
                val nick = data["nick"]?.jsonPrimitive?.contentOrNull ?: "QQ音乐用户_$musicId"
                val rawLoginType = data["loginType"]?.jsonPrimitive?.intOrNull ?: 6

                val cookies =
                    mutableMapOf(
                        "tmeLoginType" to rawLoginType.toString(),
                        "qqmusic_uin" to musicId,
                        "qqmusic_key" to musicKey,
                        "qm_keyst" to musicKey,
                        "musickey" to musicKey,
                        "uin" to musicId,
                        "musicid" to musicId,
                    )
                data["refresh_token"]?.jsonPrimitive?.contentOrNull?.let { cookies["refresh_token"] = it }
                data["openid"]?.jsonPrimitive?.contentOrNull?.let { cookies["openid"] = it }
                data["access_token"]?.jsonPrimitive?.contentOrNull?.let { cookies["access_token"] = it }
                data["encryptUin"]?.jsonPrimitive?.contentOrNull?.let { cookies["euin"] = it }
                LoginApiService.applyLoginMetadataCookies(cookies, data, rawLoginType)

                val rawAvatar =
                    data["headimgurl"]?.jsonPrimitive?.contentOrNull
                        ?: data["avatar"]?.jsonPrimitive?.contentOrNull
                        ?: data["pic"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                val avatar = if (rawAvatar.isNotBlank()) normalizeHighResAvatar(rawAvatar, isQqAccount = rawLoginType != 1) else ""

                UserSession.update(
                    uin = musicId,
                    nick = nick,
                    musicKey = musicKey,
                    cookies = cookies.toMap(),
                    avatarUrl = avatar,
                )
                try {
                    MusicApiService(client).refreshCurrentUserProfile()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ApiLogger.w("LoginApiService", "Failed to refresh user profile after official app login", e)
                }
                true
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.e("LoginApiService", "exchangeOfficialAppLogin exception", e)
            false
        }
    }

/**
 * 使用官方 App 扫码登录下发的 refresh_token 与 refresh_key 刷新 musickey 鉴权凭证。
 *
 * @param musicId 用户识别标识（musicid 或 uin）
 * @param refreshToken 官方登录下发的长效刷新令牌
 * @param refreshKey 官方登录下发的刷新密钥
 * @param musicKey 当前生效的旧 musickey
 * @param loginType 账号登录体系类型
 * @param openid 关联 openid 标识
 * @param accessToken 关联 access_token
 * @return 刷新并写入新凭证成功返回 `true`，失败返回 `false`
 */
internal suspend fun LoginApiService.refreshOfficialAppTokenImpl(
    musicId: String,
    refreshToken: String,
    refreshKey: String = "",
    musicKey: String = "",
    loginType: Int = 2,
    openid: String = "",
    accessToken: String = "",
    unionid: String = "",
    expiredAt: Long = 0L,
): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val numericUin = musicId.trimStart('o').toLongOrNull() ?: 0L
            val actualLoginType = if (loginType in listOf(1, 2, 6)) loginType else 2
            val paramObj =
                buildJsonObject {
                    put("musicid", numericUin)
                    if (musicId.isNotEmpty()) put("str_musicid", musicId)
                    put("refresh_token", refreshToken)
                    if (refreshKey.isNotEmpty()) put("refresh_key", refreshKey)
                    if (musicKey.isNotEmpty()) put("musickey", musicKey)
                    if (openid.isNotEmpty()) put("openid", openid)
                    if (accessToken.isNotEmpty()) put("access_token", accessToken)
                    if (unionid.isNotEmpty()) put("unionid", unionid)
                    if (expiredAt > 0L) put("expired_in", expiredAt)
                    put("loginMode", 2)
                }
            val commObj =
                buildJsonObject {
                    put("ct", 11)
                    put("cv", 14090008)
                    put("v", 14090008)
                    put("chid", "10003505")
                    put("tmeAppID", "qqmusic")
                    put("tmeLoginType", actualLoginType)
                }
            val payload =
                buildJsonObject {
                    put("comm", commObj)
                    put(
                        "req_0",
                        buildJsonObject {
                            put("module", "music.login.LoginServer")
                            put("method", "Login")
                            put("param", paramObj)
                        },
                    )
                }.toString()

            val request =
                Request
                    .Builder()
                    .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                    .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                    .header("User-Agent", "QQMusic 14090008(android 14)")
                    .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val json = resp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val req0 = jsonElement["req_0"]?.jsonObject ?: return@withContext false
                if (req0["code"]?.jsonPrimitive?.intOrNull != 0) {
                    ApiLogger.w("LoginApiService", "refreshOfficialAppToken rejected: $json")
                    return@withContext false
                }

                val data = req0["data"]?.jsonObject ?: return@withContext false
                val newMusicKey = data["musickey"]?.jsonPrimitive?.contentOrNull ?: return@withContext false
                if (newMusicKey.isEmpty()) return@withContext false

                val cookies = UserSession.profile.cookies.toMutableMap()
                cookies["musickey"] = newMusicKey
                cookies["qm_keyst"] = newMusicKey
                cookies["qqmusic_key"] = newMusicKey
                val newRefreshToken =
                    data["refresh_token"]?.jsonPrimitive?.contentOrNull
                        ?: (if (actualLoginType == 1) data["psrf_wxrefresh_token"]?.jsonPrimitive?.contentOrNull else null)
                        ?: refreshToken
                if (newRefreshToken.isNotEmpty()) {
                    cookies["refresh_token"] = newRefreshToken
                    if (actualLoginType == 1) cookies["psrf_wxrefresh_token"] = newRefreshToken
                    if (actualLoginType == 2) cookies["psrf_qqrefresh_token"] = newRefreshToken
                }
                data["openid"]?.jsonPrimitive?.contentOrNull?.let {
                    cookies["openid"] = it
                    if (actualLoginType == 1) cookies["psrf_wxopenid"] = it
                    if (actualLoginType == 2) cookies["psrf_qqopenid"] = it
                }
                data["access_token"]?.jsonPrimitive?.contentOrNull?.let {
                    cookies["access_token"] = it
                    if (actualLoginType == 1) cookies["psrf_wx_access_token"] = it
                    if (actualLoginType == 2) cookies["psrf_qqaccess_token"] = it
                }
                LoginApiService.applyLoginMetadataCookies(cookies, data, actualLoginType)

                if (!UserSession.isLoggedIn || UserSession.profile.uin != musicId) {
                    return@withContext false
                }
                UserSession.update(
                    uin = UserSession.profile.uin,
                    nick = UserSession.profile.nick,
                    musicKey = newMusicKey,
                    cookies = cookies.toMap(),
                    avatarUrl = UserSession.profile.avatarUrl,
                    isVip = UserSession.profile.isVip,
                )
                true
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("LoginApiService", "refreshOfficialAppToken exception", e)
            false
        }
    }

/**
 * 为独立的 PlaybackCredentials 凭据执行网关续签。
 *
 * @param creds 待续签的播放凭据
 * @return 续签成功后的新凭据，失败时返回 null
 */
suspend fun LoginApiService.refreshPlaybackCredentialsImpl(creds: PlaybackCredentials): PlaybackCredentials? =
    withContext(Dispatchers.IO) {
        LoginApiService.playbackCredsRefreshMutex.withLock {
            val latest = PlaybackCredentialsManager.currentCredentials
            if (latest != null &&
                latest.uin == creds.uin &&
                latest.musicKey != creds.musicKey &&
                !PlaybackCredentialsManager.isCredentialInvalid(latest)
            ) {
                return@withLock latest
            }
            val targetCreds = latest?.takeIf { it.uin == creds.uin } ?: creds
            val cookies = targetCreds.cookies
            val musicId = targetCreds.uin.ifBlank { cookies["musicid"] ?: cookies["uin"] ?: "" }
            val currentMusicKey = targetCreds.musicKey.ifBlank { cookies["musickey"] ?: cookies["qm_keyst"] ?: "" }
            val isWeChat = cookies["tmeLoginType"] == "1" || currentMusicKey.startsWith("W_X_")

            val refreshToken =
                cookies["refresh_token"]
                    ?: if (isWeChat) cookies["psrf_wxrefresh_token"] else cookies["psrf_qqrefresh_token"]

            var refreshed: PlaybackCredentials? = null
            if (!refreshToken.isNullOrEmpty() && musicId.isNotBlank()) {
                refreshed = refreshOfficialPlaybackCredentials(targetCreds, musicId, refreshToken)
            }

            if (refreshed == null) {
                val openid = if (!isWeChat) cookies["psrf_qqopenid"] ?: cookies["openid"] else null
                val accessToken = if (!isWeChat) cookies["psrf_qqaccess_token"] ?: cookies["access_token"] else null
                val qqRefreshToken = if (!isWeChat) cookies["psrf_qqrefresh_token"] ?: cookies["refresh_token"] else null

                if (!openid.isNullOrEmpty() && !accessToken.isNullOrEmpty()) {
                    refreshed = refreshQQPlaybackCredentials(targetCreds, openid, accessToken, qqRefreshToken.orEmpty())
                }
            }

            if (refreshed == null && musicId.isNotBlank() && currentMusicKey.isNotBlank()) {
                refreshed = refreshByExistingMusicPlaybackCredentials(targetCreds, musicId, currentMusicKey)
            }

            if (refreshed != null && PlaybackCredentialsManager.currentCredentials?.uin == targetCreds.uin) {
                PlaybackCredentialsManager.setCredentials(refreshed)
            }
            refreshed
        }
    }

internal suspend fun LoginApiService.refreshOfficialPlaybackCredentials(
    creds: PlaybackCredentials,
    musicId: String,
    refreshToken: String,
): PlaybackCredentials? =
    withContext(Dispatchers.IO) {
        val cookies = creds.cookies
        try {
            val numericUin = musicId.trimStart('o').toLongOrNull() ?: 0L
            val refreshKey = cookies["refresh_key"].orEmpty()
            val currentMusicKey = creds.musicKey.ifBlank { cookies["musickey"] ?: cookies["qm_keyst"] ?: "" }
            val isWeChat = cookies["tmeLoginType"] == "1" || currentMusicKey.startsWith("W_X_")
            val openid =
                if (isWeChat) {
                    cookies["openid"] ?: cookies["psrf_wxopenid"].orEmpty()
                } else {
                    cookies["psrf_qqopenid"] ?: cookies["openid"].orEmpty()
                }
            val accessToken =
                if (isWeChat) {
                    cookies["access_token"] ?: cookies["psrf_wx_access_token"].orEmpty()
                } else {
                    cookies["psrf_qqaccess_token"] ?: cookies["access_token"].orEmpty()
                }
            val loginType = cookies["tmeLoginType"]?.toIntOrNull() ?: if (isWeChat) 1 else 2
            val actualLoginType =
                if (loginType in listOf(1, 2)) {
                    loginType
                } else if (isWeChat) {
                    1
                } else {
                    2
                }

            val paramObj =
                buildJsonObject {
                    put("musicid", numericUin)
                    if (musicId.isNotEmpty()) put("str_musicid", musicId)
                    put("refresh_token", refreshToken)
                    if (refreshKey.isNotEmpty()) put("refresh_key", refreshKey)
                    if (currentMusicKey.isNotEmpty()) put("musickey", currentMusicKey)
                    if (openid.isNotEmpty()) put("openid", openid)
                    if (accessToken.isNotEmpty()) put("access_token", accessToken)
                    put("loginMode", 2)
                }
            val commObj =
                buildJsonObject {
                    put("ct", 11)
                    put("cv", 14090008)
                    put("v", 14090008)
                    put("chid", "10003505")
                    put("tmeAppID", "qqmusic")
                    put("tmeLoginType", actualLoginType)
                }
            val payload =
                buildJsonObject {
                    put("comm", commObj)
                    put(
                        "req_0",
                        buildJsonObject {
                            put("module", "music.login.LoginServer")
                            put("method", "Login")
                            put("param", paramObj)
                        },
                    )
                }.toString()

            val request =
                Request
                    .Builder()
                    .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                    .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                    .header("User-Agent", "QQMusic 14090008(android 14)")
                    .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = resp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val req0 = jsonElement["req_0"]?.jsonObject ?: return@withContext null
                if (req0["code"]?.jsonPrimitive?.intOrNull != 0) {
                    ApiLogger.w("LoginApiService", "refreshOfficialPlaybackCredentials rejected: $json")
                    return@withContext null
                }
                val data = req0["data"]?.jsonObject ?: return@withContext null
                val newMusicKey = data["musickey"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
                if (newMusicKey.isEmpty()) return@withContext null

                val updatedCookies = cookies.toMutableMap()
                updatedCookies["musickey"] = newMusicKey
                updatedCookies["qm_keyst"] = newMusicKey
                updatedCookies["qqmusic_key"] = newMusicKey
                val newRefreshToken =
                    data["refresh_token"]?.jsonPrimitive?.contentOrNull
                        ?: (if (isWeChat) data["psrf_wxrefresh_token"]?.jsonPrimitive?.contentOrNull else null)
                        ?: refreshToken
                if (newRefreshToken.isNotEmpty()) {
                    updatedCookies["refresh_token"] = newRefreshToken
                    if (isWeChat) updatedCookies["psrf_wxrefresh_token"] = newRefreshToken
                    if (!isWeChat) updatedCookies["psrf_qqrefresh_token"] = newRefreshToken
                }
                data["refresh_key"]?.jsonPrimitive?.contentOrNull?.let { updatedCookies["refresh_key"] = it }
                data["openid"]?.jsonPrimitive?.contentOrNull?.let {
                    updatedCookies["openid"] = it
                    if (isWeChat) updatedCookies["psrf_wxopenid"] = it
                    if (!isWeChat) updatedCookies["psrf_qqopenid"] = it
                }
                data["access_token"]?.jsonPrimitive?.contentOrNull?.let {
                    updatedCookies["access_token"] = it
                    if (isWeChat) updatedCookies["psrf_wx_access_token"] = it
                    if (!isWeChat) updatedCookies["psrf_qqaccess_token"] = it
                }

                creds.copy(
                    musicKey = newMusicKey,
                    cookies = updatedCookies.toMap(),
                    updateTime = System.currentTimeMillis(),
                    isRevoked = false,
                )
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("LoginApiService", "refreshOfficialPlaybackCredentials exception", e)
            null
        }
    }

internal class OfficialAppLoginSession(
    val qrcodeId: String,
    private val client: OkHttpClient,
    private val onExchange: suspend (String, String, String) -> Boolean,
) {
    companion object {
        private const val MAX_RECONNECT_ATTEMPTS = 5
    }

    val resultRef = AtomicReference(PollResult(QrStatus.Waiting, "等待手机 QQ 音乐扫码..."))

    private val stateLock = Any()

    @Volatile
    private var webSocket: WebSocket? = null
    private val isClosed = AtomicBoolean(false)
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var pingJob: Job? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var lastServerReference: String? = null

    @Volatile
    private var reconnectAttempts: Int = 0

    private fun isActiveSocket(ws: WebSocket): Boolean =
        synchronized(stateLock) {
            !isClosed.get() && webSocket === ws
        }

    fun start() {
        connect(null)
    }

    private fun startPingLoop(activeSocket: WebSocket) {
        pingJob?.cancel()
        pingJob =
            sessionScope.launch {
                while (isActive && isActiveSocket(activeSocket)) {
                    delay(25_000L)
                    if (isActiveSocket(activeSocket)) {
                        activeSocket.send(MqttProtocol.buildPingReqPacket().toByteString())
                    }
                }
            }
    }

    private fun scheduleReconnect() {
        val attempt =
            synchronized(stateLock) {
                if (isClosed.get()) return
                reconnectAttempts++
            }
        if (attempt >= MAX_RECONNECT_ATTEMPTS) {
            ApiLogger.w("LoginApiService", "OfficialApp WebSocket reconnect limit reached ($MAX_RECONNECT_ATTEMPTS), closing session")
            resultRef.set(PollResult(QrStatus.Error, "连接已断开，请刷新二维码"))
            close()
            return
        }
        val delayMs =
            when (attempt) {
                0 -> 150L
                1 -> 800L
                2 -> 2000L
                else -> 4000L
            }
        reconnectJob?.cancel()
        reconnectJob =
            sessionScope.launch {
                delay(delayMs)
                if (!isClosed.get()) {
                    connect(lastServerReference)
                }
            }
    }

    private fun connect(serverReference: String?) {
        val path = if (serverReference.isNullOrBlank()) "" else "/$serverReference"
        val request =
            Request
                .Builder()
                .url("wss://mu.y.qq.com:443/ws/handshake$path")
                .header("Sec-WebSocket-Protocol", "mqtt")
                .header("Origin", "https://y.qq.com")
                .header("Referer", "https://y.qq.com/")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36",
                ).build()

        val listener =
            object : WebSocketListener() {
                override fun onOpen(
                    webSocket: WebSocket,
                    response: Response,
                ) {
                    if (!isActiveSocket(webSocket)) return
                    val clientId = "${System.currentTimeMillis()}${Random.nextInt(1000, 9999)}"
                    val connectPacket =
                        MqttProtocol.buildConnectPacket(
                            clientId = clientId,
                            authMethod = "pass",
                            userProperties =
                                listOf(
                                    "tmeAppID" to "qqmusic",
                                    "business" to "management",
                                    "hashTag" to qrcodeId,
                                    "clientTag" to "management.user",
                                    "userID" to qrcodeId,
                                ),
                        )
                    webSocket.send(connectPacket.toByteString())
                }

                override fun onMessage(
                    webSocket: WebSocket,
                    bytes: ByteString,
                ) {
                    if (!isActiveSocket(webSocket)) return
                    val msg =
                        try {
                            MqttProtocol.parsePacket(bytes.toByteArray())
                        } catch (e: Exception) {
                            ApiLogger.w("LoginApiService", "OfficialApp MQTT packet parse failed", e)
                            null
                        } ?: return
                    when {
                        msg.serverReference != null -> {
                            ApiLogger.i("LoginApiService", "OfficialApp MQTT redirect -> ${msg.serverReference}")
                            connect(msg.serverReference)
                        }

                        msg.type == 0x20.toByte() -> {
                            if (msg.reasonCode != 0) {
                                ApiLogger.w("LoginApiService", "OfficialApp MQTT CONNACK rejected: reason=${msg.reasonCode}")
                                scheduleReconnect()
                                return
                            }
                            reconnectAttempts = 0
                            startPingLoop(webSocket)
                            val subPacket =
                                MqttProtocol.buildSubscribePacket(
                                    packetId = 1,
                                    topic = "management.qrcode_login/$qrcodeId",
                                    userProperties =
                                        listOf(
                                            "authorization" to "tmelogin",
                                            "pubsub" to "unicast",
                                        ),
                                )
                            webSocket.send(subPacket.toByteString())
                        }

                        msg.type == (0x90).toByte() -> {
                            resultRef.set(PollResult(QrStatus.Waiting, "请使用手机 QQ 音乐扫码"))
                        }

                        msg.type == (0xE0).toByte() -> {
                            ApiLogger.w("LoginApiService", "OfficialApp MQTT DISCONNECT: reason=${msg.reasonCode}")
                            scheduleReconnect()
                        }

                        msg.payload != null -> {
                            msg.packetId?.let { pid ->
                                webSocket.send(MqttProtocol.buildPubAckPacket(pid).toByteString())
                            }
                            handleEvent(msg.userProperties["type"].orEmpty(), msg.payload)
                        }
                    }
                }

                override fun onClosed(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String,
                ) {
                    if (isActiveSocket(webSocket) && reason != "redirect" && reason != "reconnect") {
                        ApiLogger.w("LoginApiService", "OfficialApp WebSocket closed unexpectedly: code=$code reason=$reason")
                        scheduleReconnect()
                    }
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?,
                ) {
                    if (isActiveSocket(webSocket)) {
                        ApiLogger.w("LoginApiService", "OfficialApp WebSocket failure, scheduling reconnect", t)
                        scheduleReconnect()
                    }
                }
            }

        var oldSocket: WebSocket? = null
        synchronized(stateLock) {
            if (isClosed.get()) return
            lastServerReference = serverReference
            oldSocket = webSocket
            webSocket = client.newWebSocket(request, listener)
        }
        oldSocket?.close(1000, "reconnect")
    }

    private fun handleEvent(
        type: String,
        payload: ByteArray,
    ) {
        val payloadStr = String(payload, Charsets.UTF_8)
        ApiLogger.i("LoginApiService", "OfficialApp handleEvent: type=$type, payloadLen=${payloadStr.length}")
        when (type) {
            "scanned" -> {
                resultRef.set(PollResult(QrStatus.Confirming, "已扫码，请在手机端确认授权"))
            }

            "cookies" -> {
                try {
                    val json = Json.parseToJsonElement(payloadStr).jsonObject
                    val cookiesObj = json["cookies"]?.jsonObject ?: json
                    val uin =
                        extractCookieField(cookiesObj, "qqmusic_uin")
                            .ifBlank { extractCookieField(cookiesObj, "uin") }
                            .ifBlank { extractCookieField(cookiesObj, "musicid") }
                    val key =
                        extractCookieField(cookiesObj, "qqmusic_key")
                            .ifBlank { extractCookieField(cookiesObj, "qm_keyst") }
                            .ifBlank { extractCookieField(cookiesObj, "musickey") }

                    if (uin.isNotEmpty() && key.isNotEmpty()) {
                        sessionScope.launch {
                            val success = onExchange(uin, qrcodeId, key)
                            ApiLogger.i("LoginApiService", "OfficialApp onExchange result=$success")
                            if (success) {
                                resultRef.set(PollResult(QrStatus.Success, "登录成功"))
                            } else {
                                resultRef.set(PollResult(QrStatus.Error, "凭据换取失败"))
                            }
                            close()
                        }
                    } else {
                        ApiLogger.w("LoginApiService", "OfficialApp cookies event missing uin/key: keys=${cookiesObj.keys}")
                        resultRef.set(PollResult(QrStatus.Error, "登录数据不完整"))
                        close()
                    }
                } catch (e: Exception) {
                    ApiLogger.w("LoginApiService", "OfficialApp parse cookies failed", e)
                    resultRef.set(PollResult(QrStatus.Error, "解析登录数据失败: ${e.message}"))
                    close()
                }
            }

            "canceled" -> {
                resultRef.set(PollResult(QrStatus.Canceled, "用户取消授权"))
                close()
            }

            "timeout" -> {
                resultRef.set(PollResult(QrStatus.Expired, "二维码已过期，点击刷新"))
                close()
            }

            "loginFailed" -> {
                resultRef.set(PollResult(QrStatus.Error, "授权失败"))
                close()
            }
        }
    }

    private fun extractCookieField(
        obj: kotlinx.serialization.json.JsonObject,
        field: String,
    ): String =
        obj[field]
            ?.let {
                if (it is kotlinx.serialization.json.JsonObject) {
                    it["value"]?.jsonPrimitive?.contentOrNull
                } else {
                    it.jsonPrimitive.contentOrNull
                }
            }.orEmpty()

    fun close() {
        val socketToClose: WebSocket?
        synchronized(stateLock) {
            if (!isClosed.compareAndSet(false, true)) return
            socketToClose = webSocket
            webSocket = null
        }
        pingJob?.cancel()
        reconnectJob?.cancel()
        sessionScope.cancel()
        try {
            socketToClose?.close(1000, "close")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("QrStatus", "Operation failed", e)
        }
    }
}
