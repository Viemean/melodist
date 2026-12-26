package org.melodist.api.scrobble

import org.melodist.model.ScrobbleTrackEvent

/**
 * 第三方听歌记录服务 Token 校验结果。
 */
data class ScrobbleTokenValidation(
    val valid: Boolean,
    val userName: String = "",
    val message: String = "",
)

/**
 * 第三方听歌记录批量提交结果。
 */
data class ScrobbleSubmitResult(
    val success: Boolean,
    val retryable: Boolean = false,
    val httpCode: Int = 0,
    val message: String = "",
    val rateLimitRemaining: Int? = null,
    val rateLimitResetInSec: Long? = null,
)

/**
 * 第三方听歌记录服务接口。
 */
interface ScrobbleProvider {
    val providerId: String
    val displayName: String

    suspend fun validateToken(token: String): ScrobbleTokenValidation

    suspend fun submitNowPlaying(
        token: String,
        event: ScrobbleTrackEvent,
    ): ScrobbleSubmitResult

    suspend fun submitListens(
        token: String,
        events: List<ScrobbleTrackEvent>,
    ): ScrobbleSubmitResult
}
