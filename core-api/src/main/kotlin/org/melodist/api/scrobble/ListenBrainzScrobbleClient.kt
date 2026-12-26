package org.melodist.api.scrobble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.api.ApiLogger
import org.melodist.model.ScrobbleSourceType
import org.melodist.model.ScrobbleTrackEvent
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * ListenBrainz API 客户端。
 *
 * 协议文档：https://listenbrainz.readthedocs.io/en/latest/users/api/core.html
 */
class ListenBrainzScrobbleClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val client: OkHttpClient = defaultHttpClient,
    private val userAgent: String = DEFAULT_USER_AGENT,
) : ScrobbleProvider {
    override val providerId: String = PROVIDER_ID
    override val displayName: String = "ListenBrainz"

    companion object {
        const val PROVIDER_ID = "listenbrainz"
        const val DEFAULT_BASE_URL = "https://api.listenbrainz.org"
        const val CONTACT_URL = "https://github.com/Viemean/melodist"
        val DEFAULT_USER_AGENT: String = buildUserAgent("")
        const val MAX_DURATION_MS_LIMIT = 2_073_600_000L
        private const val TAG = "ListenBrainzClient"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun buildUserAgent(appVersion: String): String {
            val cleanVersion = appVersion.trim().ifEmpty { "0.0.0" }
            return "Melodist/$cleanVersion ( $CONTACT_URL )"
        }

        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        internal fun buildNowPlayingPayload(event: ScrobbleTrackEvent): String =
            buildJsonObject {
                put("listen_type", "playing_now")
                put(
                    "payload",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("track_metadata", buildTrackMetadata(event))
                            },
                        )
                    },
                )
            }.toString()

        internal fun buildListensPayload(events: List<ScrobbleTrackEvent>): String {
            val listenType = if (events.size == 1) "single" else "import"
            return buildJsonObject {
                put("listen_type", listenType)
                put(
                    "payload",
                    buildJsonArray {
                        events.forEach { event ->
                            add(
                                buildJsonObject {
                                    put("listened_at", event.listenedAtEpochSec)
                                    put("track_metadata", buildTrackMetadata(event))
                                },
                            )
                        }
                    },
                )
            }.toString()
        }

        private fun buildTrackMetadata(event: ScrobbleTrackEvent): JsonObject =
            buildJsonObject {
                put("artist_name", event.artistName)
                put("track_name", event.trackName)
                if (event.releaseName.isNotBlank()) {
                    put("release_name", event.releaseName)
                }
                put(
                    "additional_info",
                    buildJsonObject {
                        put("media_player", event.client.mediaPlayer.ifBlank { "Melodist" })
                        if (event.client.submissionClient.isNotBlank()) {
                            put("submission_client", event.client.submissionClient)
                        }
                        if (event.sourceType == ScrobbleSourceType.QQ_MUSIC) {
                            put("music_service", "y.qq.com")
                        }
                        if (event.durationMs in 1L..MAX_DURATION_MS_LIMIT) {
                            put("duration_ms", event.durationMs)
                        }
                    },
                )
            }

        internal fun parseValidateTokenResponse(
            httpCode: Int,
            body: String,
        ): ScrobbleTokenValidation {
            val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            val valid =
                root
                    ?.get("valid")
                    ?.jsonPrimitive
                    ?.booleanOrNull == true
            val userName =
                root
                    ?.get("user_name")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val message =
                root
                    ?.get("message")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            if (httpCode in 200..299 && valid) {
                return ScrobbleTokenValidation(
                    valid = true,
                    userName = userName,
                    message = message.ifBlank { "Token valid" },
                )
            }
            return ScrobbleTokenValidation(
                valid = false,
                userName = "",
                message = message.ifBlank { "HTTP $httpCode" },
            )
        }
    }

    override suspend fun validateToken(token: String): ScrobbleTokenValidation =
        withContext(Dispatchers.IO) {
            val trimmed = token.trim()
            if (trimmed.isEmpty()) {
                return@withContext ScrobbleTokenValidation(valid = false, message = "Token 不能为空")
            }
            val normalizedBase = baseUrl.trimEnd('/')
            val request =
                Request
                    .Builder()
                    .url("$normalizedBase/1/validate-token")
                    .get()
                    .header("Authorization", "Token $trimmed")
                    .header("Accept", "application/json")
                    .header("User-Agent", userAgent)
                    .build()

            try {
                client.newCall(request).execute().use { response ->
                    val body = response.body.string()
                    parseValidateTokenResponse(response.code, body)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w(TAG, "validateToken failed", e)
                ScrobbleTokenValidation(
                    valid = false,
                    message = e.message ?: "网络连接失败",
                )
            }
        }

    override suspend fun submitNowPlaying(
        token: String,
        event: ScrobbleTrackEvent,
    ): ScrobbleSubmitResult {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            return ScrobbleSubmitResult(success = false, retryable = false, message = "Missing token")
        }
        return postSubmitListens(trimmed, buildNowPlayingPayload(event))
    }

    override suspend fun submitListens(
        token: String,
        events: List<ScrobbleTrackEvent>,
    ): ScrobbleSubmitResult {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            return ScrobbleSubmitResult(success = false, retryable = false, message = "Missing token")
        }
        if (events.isEmpty()) {
            return ScrobbleSubmitResult(success = true, httpCode = 200)
        }
        return postSubmitListens(trimmed, buildListensPayload(events))
    }

    private suspend fun postSubmitListens(
        token: String,
        payloadJson: String,
    ): ScrobbleSubmitResult =
        withContext(Dispatchers.IO) {
            val normalizedBase = baseUrl.trimEnd('/')
            val request =
                Request
                    .Builder()
                    .url("$normalizedBase/1/submit-listens")
                    .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Token $token")
                    .header("Accept", "application/json")
                    .header("User-Agent", userAgent)
                    .build()

            try {
                client.newCall(request).execute().use { response ->
                    val body = response.body.string()
                    val rateLimitRemaining = response.header("X-RateLimit-Remaining")?.trim()?.toIntOrNull()
                    val rateLimitResetInSec =
                        response.header("X-RateLimit-Reset-In")?.trim()?.toLongOrNull()
                            ?: response.header("Retry-After")?.trim()?.toLongOrNull()
                    if (response.isSuccessful) {
                        ScrobbleSubmitResult(
                            success = true,
                            httpCode = response.code,
                            rateLimitRemaining = rateLimitRemaining,
                            rateLimitResetInSec = rateLimitResetInSec,
                        )
                    } else {
                        val retryable = response.code == 429 || response.code >= 500
                        val errMsg =
                            runCatching {
                                Json
                                    .parseToJsonElement(body)
                                    .jsonObject["error"]
                                    ?.jsonPrimitive
                                    ?.contentOrNull
                            }.getOrNull() ?: "HTTP ${response.code}"
                        ScrobbleSubmitResult(
                            success = false,
                            retryable = retryable,
                            httpCode = response.code,
                            message = errMsg,
                            rateLimitRemaining = rateLimitRemaining,
                            rateLimitResetInSec = rateLimitResetInSec,
                        )
                    }
                }
            } catch (e: IOException) {
                ApiLogger.w(TAG, "submit-listens network error", e)
                ScrobbleSubmitResult(
                    success = false,
                    retryable = true,
                    message = e.message ?: "Network error",
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w(TAG, "submit-listens unexpected error", e)
                ScrobbleSubmitResult(
                    success = false,
                    retryable = false,
                    message = e.message ?: "Unexpected error",
                )
            }
        }
}
