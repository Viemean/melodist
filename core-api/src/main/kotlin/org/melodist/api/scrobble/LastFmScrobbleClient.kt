package org.melodist.api.scrobble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.melodist.api.ApiLogger
import org.melodist.model.ScrobbleTrackEvent
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Last.fm 鉴权凭据。
 */
data class LastFmCredentials(
    val apiKey: String,
    val apiSecret: String,
    val sessionKey: String,
)

/**
 * Last.fm Web 授权临时 Token 获取结果。
 */
data class LastFmAuthTokenResult(
    val success: Boolean,
    val token: String = "",
    val authorizeUrl: String = "",
    val errorCode: Int = 0,
    val message: String = "",
)

/**
 * Last.fm 会话换取结果。
 */
data class LastFmSessionResult(
    val success: Boolean,
    val sessionKey: String = "",
    val userName: String = "",
    val pendingAuth: Boolean = false,
    val errorCode: Int = 0,
    val message: String = "",
)

/**
 * Last.fm Scrobbling 2.0 API 客户端。
 *
 * 支持 Web 授权与听歌上报（`auth.getToken`、`auth.getSession`、`track.updateNowPlaying`、`track.scrobble`）。
 */
class LastFmScrobbleClient(
    private val apiUrl: String = DEFAULT_API_URL,
    private val client: OkHttpClient = defaultHttpClient,
    private val userAgent: String = ListenBrainzScrobbleClient.DEFAULT_USER_AGENT,
) {
    companion object {
        const val PROVIDER_ID = "lastfm"
        const val DEFAULT_API_URL = "https://ws.audioscrobbler.com/2.0/"
        const val AUTH_BASE_URL = "https://www.last.fm/api/auth/"
        const val MAX_SCROBBLE_BATCH_SIZE = 50

        const val ERR_OPERATION_FAILED = 8
        const val ERR_INVALID_SESSION_KEY = 9
        const val ERR_INVALID_API_KEY = 10
        const val ERR_SERVICE_OFFLINE = 11
        const val ERR_INVALID_SIGNATURE = 13
        const val ERR_UNAUTHORIZED_TOKEN = 14
        const val ERR_TOKEN_EXPIRED = 15
        const val ERR_TEMP_UNAVAILABLE = 16
        const val ERR_SUSPENDED_API_KEY = 26
        const val ERR_RATE_LIMIT = 29

        private const val TAG = "LastFmClient"

        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        /**
         * 计算 Last.fm `api_sig`：排除 `format`/`callback`，按参数名升序拼接键值与 `apiSecret` 后取小写 MD5。
         */
        internal fun computeApiSig(
            params: Map<String, String>,
            apiSecret: String,
        ): String {
            val sb = StringBuilder()
            params
                .entries
                .asSequence()
                .filter { (key, _) -> key != "format" && key != "callback" }
                .sortedBy { it.key }
                .forEach { (key, value) ->
                    sb.append(key).append(value)
                }
            sb.append(apiSecret)
            val digest = MessageDigest.getInstance("MD5").digest(sb.toString().toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                for (b in digest) {
                    val v = b.toInt() and 0xFF
                    append(HEX_CHARS[v ushr 4])
                    append(HEX_CHARS[v and 0x0F])
                }
            }
        }

        internal fun buildAuthorizeUrl(
            apiKey: String,
            token: String,
        ): String {
            val encodedKey = URLEncoder.encode(apiKey, Charsets.UTF_8.name())
            val encodedToken = URLEncoder.encode(token, Charsets.UTF_8.name())
            return "$AUTH_BASE_URL?api_key=$encodedKey&token=$encodedToken"
        }

        /**
         * 提取主歌手名用于 Last.fm 单歌手字段（按 ` / `、`; ` 拆分，避免误拆 `AC/DC` 等无空格组合名）。
         */
        internal fun extractPrimaryArtist(artistName: String): String {
            val trimmed = artistName.trim()
            if (trimmed.isEmpty()) return ""
            val primary =
                trimmed
                    .split(" / ", "; ", "；")
                    .firstOrNull { it.isNotBlank() }
                    ?.trim()
            return primary.orEmpty().ifEmpty { trimmed }
        }

        internal fun buildNowPlayingParams(
            credentials: LastFmCredentials,
            event: ScrobbleTrackEvent,
        ): Map<String, String> =
            buildMap {
                put("method", "track.updateNowPlaying")
                put("api_key", credentials.apiKey)
                put("sk", credentials.sessionKey)
                put("artist", extractPrimaryArtist(event.artistName))
                put("track", event.trackName)
                if (event.releaseName.isNotBlank()) {
                    put("album", event.releaseName)
                }
                val durationSec = event.durationMs / 1_000L
                if (durationSec > 0L) {
                    put("duration", durationSec.toString())
                }
            }

        internal fun buildScrobbleParams(
            credentials: LastFmCredentials,
            events: List<ScrobbleTrackEvent>,
        ): Map<String, String> =
            buildMap {
                put("method", "track.scrobble")
                put("api_key", credentials.apiKey)
                put("sk", credentials.sessionKey)
                events.take(MAX_SCROBBLE_BATCH_SIZE).forEachIndexed { index, event ->
                    put("artist[$index]", extractPrimaryArtist(event.artistName))
                    put("track[$index]", event.trackName)
                    put("timestamp[$index]", event.listenedAtEpochSec.toString())
                    if (event.releaseName.isNotBlank()) {
                        put("album[$index]", event.releaseName)
                    }
                    val durationSec = event.durationMs / 1_000L
                    if (durationSec > 0L) {
                        put("duration[$index]", durationSec.toString())
                    }
                }
            }

        internal fun parseAuthTokenResponse(
            httpCode: Int,
            body: String,
            apiKey: String,
        ): LastFmAuthTokenResult {
            val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            val errorCode = root?.get("error")?.jsonPrimitive?.intOrNull ?: 0
            val errorMessage =
                root
                    ?.get("message")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            if (errorCode != 0) {
                return LastFmAuthTokenResult(
                    success = false,
                    errorCode = errorCode,
                    message = localizeError(errorCode, errorMessage),
                )
            }
            val token =
                root
                    ?.get("token")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            if (httpCode in 200..299 && token.isNotBlank()) {
                return LastFmAuthTokenResult(
                    success = true,
                    token = token,
                    authorizeUrl = buildAuthorizeUrl(apiKey, token),
                )
            }
            return LastFmAuthTokenResult(
                success = false,
                message = errorMessage.ifBlank { "HTTP $httpCode" },
            )
        }

        internal fun parseAuthSessionResponse(
            httpCode: Int,
            body: String,
        ): LastFmSessionResult {
            val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            val errorCode = root?.get("error")?.jsonPrimitive?.intOrNull ?: 0
            val errorMessage =
                root
                    ?.get("message")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            if (errorCode != 0) {
                return LastFmSessionResult(
                    success = false,
                    pendingAuth = errorCode == ERR_UNAUTHORIZED_TOKEN,
                    errorCode = errorCode,
                    message = localizeError(errorCode, errorMessage),
                )
            }
            val session = root?.get("session")?.jsonObject
            val sessionKey =
                session
                    ?.get("key")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val userName =
                session
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            if (httpCode in 200..299 && sessionKey.isNotBlank()) {
                return LastFmSessionResult(
                    success = true,
                    sessionKey = sessionKey,
                    userName = userName,
                )
            }
            return LastFmSessionResult(
                success = false,
                message = errorMessage.ifBlank { "HTTP $httpCode" },
            )
        }

        internal fun parseScrobbleResponse(
            httpCode: Int,
            body: String,
        ): ScrobbleSubmitResult {
            val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            val errorCode = root?.get("error")?.jsonPrimitive?.intOrNull ?: 0
            val errorMessage =
                root
                    ?.get("message")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            if (errorCode != 0) {
                return when (errorCode) {
                    ERR_INVALID_SESSION_KEY,
                    ERR_INVALID_API_KEY,
                    ERR_INVALID_SIGNATURE,
                    ERR_SUSPENDED_API_KEY,
                    -> {
                        ScrobbleSubmitResult(
                            success = false,
                            retryable = false,
                            httpCode = 401,
                            message = localizeError(errorCode, errorMessage),
                        )
                    }

                    ERR_RATE_LIMIT -> {
                        ScrobbleSubmitResult(
                            success = false,
                            retryable = true,
                            httpCode = 429,
                            message = localizeError(errorCode, errorMessage),
                        )
                    }

                    ERR_OPERATION_FAILED,
                    ERR_SERVICE_OFFLINE,
                    ERR_TEMP_UNAVAILABLE,
                    -> {
                        ScrobbleSubmitResult(
                            success = false,
                            retryable = true,
                            httpCode = 503,
                            message = localizeError(errorCode, errorMessage),
                        )
                    }

                    else -> {
                        ScrobbleSubmitResult(
                            success = false,
                            retryable = false,
                            httpCode = httpCode,
                            message = localizeError(errorCode, errorMessage),
                        )
                    }
                }
            }
            if (httpCode in 200..299) {
                val ignoredCount =
                    root
                        ?.get("scrobbles")
                        ?.jsonObject
                        ?.get("@attr")
                        ?.jsonObject
                        ?.get("ignored")
                        ?.jsonPrimitive
                        ?.intOrNull
                        ?: 0
                if (ignoredCount > 0) {
                    ApiLogger.w(TAG, "Last.fm scrobble ignored $ignoredCount item(s)")
                }
                return ScrobbleSubmitResult(success = true, httpCode = httpCode)
            }
            return ScrobbleSubmitResult(
                success = false,
                retryable = httpCode == 429 || httpCode >= 500,
                httpCode = httpCode,
                message = errorMessage.ifBlank { "HTTP $httpCode" },
            )
        }

        private fun localizeError(
            errorCode: Int,
            rawMessage: String,
        ): String =
            when (errorCode) {
                ERR_INVALID_SESSION_KEY -> "Last.fm 会话已失效，请重新授权"
                ERR_INVALID_API_KEY -> "API Key 无效，请检查后重试"
                ERR_INVALID_SIGNATURE -> "签名校验失败，请检查 Shared Secret 是否正确"
                ERR_UNAUTHORIZED_TOKEN -> "尚未在网页确认授权，请完成授权后重试"
                ERR_TOKEN_EXPIRED -> "授权已过期，请重新发起授权"
                ERR_SUSPENDED_API_KEY -> "该 API Key 已被 Last.fm 停用"
                ERR_RATE_LIMIT -> "触发 Last.fm 频率限制，请稍后重试"
                ERR_SERVICE_OFFLINE, ERR_TEMP_UNAVAILABLE -> "Last.fm 服务暂时不可用，请稍后重试"
                else -> rawMessage.ifBlank { "Last.fm 错误 ($errorCode)" }
            }

        private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')
    }

    /**
     * 申请 Web 授权临时 Token 及对应的浏览器授权 URL。
     */
    suspend fun requestAuthToken(
        apiKey: String,
        apiSecret: String,
    ): LastFmAuthTokenResult =
        withContext(Dispatchers.IO) {
            val cleanKey = apiKey.trim()
            val cleanSecret = apiSecret.trim()
            if (cleanKey.isEmpty() || cleanSecret.isEmpty()) {
                return@withContext LastFmAuthTokenResult(
                    success = false,
                    message = "请填写完整的 API Key 和 Shared Secret",
                )
            }
            val params =
                mapOf(
                    "method" to "auth.getToken",
                    "api_key" to cleanKey,
                )
            executeSignedGet(params, cleanSecret) { code, body ->
                parseAuthTokenResponse(code, body, cleanKey)
            } ?: LastFmAuthTokenResult(success = false, message = "网络连接失败")
        }

    /**
     * 使用用户已在网页授权的临时 Token 换取长期 Session Key。
     */
    suspend fun fetchSession(
        apiKey: String,
        apiSecret: String,
        token: String,
    ): LastFmSessionResult =
        withContext(Dispatchers.IO) {
            val cleanKey = apiKey.trim()
            val cleanSecret = apiSecret.trim()
            val cleanToken = token.trim()
            if (cleanKey.isEmpty() || cleanSecret.isEmpty() || cleanToken.isEmpty()) {
                return@withContext LastFmSessionResult(
                    success = false,
                    message = "缺少授权参数，请重新发起授权",
                )
            }
            val params =
                mapOf(
                    "method" to "auth.getSession",
                    "api_key" to cleanKey,
                    "token" to cleanToken,
                )
            executeSignedGet(params, cleanSecret) { code, body ->
                parseAuthSessionResponse(code, body)
            } ?: LastFmSessionResult(success = false, message = "网络连接失败")
        }

    /**
     * 上报正在播放状态。
     */
    suspend fun submitNowPlaying(
        credentials: LastFmCredentials,
        event: ScrobbleTrackEvent,
    ): ScrobbleSubmitResult =
        withContext(Dispatchers.IO) {
            if (!isCredentialsComplete(credentials)) {
                return@withContext ScrobbleSubmitResult(success = false, retryable = false, message = "Missing credentials")
            }
            val params = buildNowPlayingParams(credentials, event)
            postScrobbleParams(params, credentials.apiSecret)
        }

    /**
     * 批量上报达标听歌记录，单次最多 50 条。
     */
    suspend fun submitListens(
        credentials: LastFmCredentials,
        events: List<ScrobbleTrackEvent>,
    ): ScrobbleSubmitResult =
        withContext(Dispatchers.IO) {
            if (!isCredentialsComplete(credentials)) {
                return@withContext ScrobbleSubmitResult(success = false, retryable = false, message = "Missing credentials")
            }
            if (events.isEmpty()) {
                return@withContext ScrobbleSubmitResult(success = true, httpCode = 200)
            }
            val params = buildScrobbleParams(credentials, events)
            postScrobbleParams(params, credentials.apiSecret)
        }

    private fun isCredentialsComplete(credentials: LastFmCredentials): Boolean =
        credentials.apiKey.isNotBlank() &&
            credentials.apiSecret.isNotBlank() &&
            credentials.sessionKey.isNotBlank()

    private fun postScrobbleParams(
        params: Map<String, String>,
        apiSecret: String,
    ): ScrobbleSubmitResult {
        val request = buildSignedRequest(params, apiSecret)
        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body.string()
                parseScrobbleResponse(response.code, body)
            }
        } catch (e: IOException) {
            ApiLogger.w(TAG, "Last.fm request network error", e)
            ScrobbleSubmitResult(
                success = false,
                retryable = true,
                message = e.message ?: "Network error",
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w(TAG, "Last.fm request unexpected error", e)
            ScrobbleSubmitResult(
                success = false,
                retryable = false,
                message = e.message ?: "Unexpected error",
            )
        }
    }

    private inline fun <T> executeSignedGet(
        params: Map<String, String>,
        apiSecret: String,
        parser: (Int, String) -> T,
    ): T? {
        val request = buildSignedGetRequest(params, apiSecret)
        return try {
            client.newCall(request).execute().use { response ->
                parser(response.code, response.body.string())
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w(TAG, "Last.fm signed GET failed", e)
            null
        }
    }

    private fun buildSignedGetRequest(
        params: Map<String, String>,
        apiSecret: String,
    ): Request {
        val sig = computeApiSig(params, apiSecret)
        val urlBuilder = apiUrl.toHttpUrl().newBuilder()
        params.forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
        urlBuilder.addQueryParameter("api_sig", sig)
        urlBuilder.addQueryParameter("format", "json")

        return Request
            .Builder()
            .url(urlBuilder.build())
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .build()
    }

    private fun buildSignedRequest(
        params: Map<String, String>,
        apiSecret: String,
    ): Request {
        val sig = computeApiSig(params, apiSecret)
        val formBuilder = FormBody.Builder(Charsets.UTF_8)
        params.forEach { (key, value) -> formBuilder.add(key, value) }
        formBuilder.add("api_sig", sig)
        formBuilder.add("format", "json")

        return Request
            .Builder()
            .url(apiUrl)
            .post(formBuilder.build())
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .build()
    }
}
