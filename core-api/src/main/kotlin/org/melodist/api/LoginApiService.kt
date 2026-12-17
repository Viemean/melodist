package org.melodist.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class LoginApiService(
    internal val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .build(),
) {
    internal val officialAppSessions = ConcurrentHashMap<String, OfficialAppLoginSession>()

    companion object {
        internal val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val refreshMutex = Mutex()
        private const val AUTO_REFRESH_FAILURE_COOLDOWN_MS = 5 * 60 * 1000L

        @Volatile
        private var lastAutoRefreshFailureMs: Long = 0L

        internal fun extractCookie(
            setCookies: List<String>,
            name: String,
        ): String? {
            val prefix = "$name="
            for (sc in setCookies) {
                if (sc.startsWith(prefix, ignoreCase = true)) {
                    return sc.substringAfter("=").substringBefore(";").trim()
                }
            }
            return null
        }

        /**
         * 将登录或续期响应中的长效刷新凭据与生命周期时间戳写入 Cookie 集合。
         */
        internal fun applyLoginMetadataCookies(
            cookies: MutableMap<String, String>,
            data: JsonObject,
            loginType: Int,
            nowSeconds: Long = System.currentTimeMillis() / 1000L,
        ) {
            data["refresh_key"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                cookies["refresh_key"] = it
            }
            val unionid =
                data["unionid"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: data["psrf_wxunionid"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: data["psrf_qqunionid"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (!unionid.isNullOrBlank()) {
                cookies["unionid"] = unionid
                if (loginType == 1) cookies["psrf_wxunionid"] = unionid
                if (loginType == 2) cookies["psrf_qqunionid"] = unionid
            }
            data["expired_at"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }?.let {
                cookies["expired_at"] = it.toString()
            }
            val createTime =
                data["musickeyCreateTime"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
                    ?: nowSeconds
            cookies["musickeyCreateTime"] = createTime.toString()

            data["keyExpiresIn"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }?.let {
                cookies["keyExpiresIn"] = it.toString()
            }
            data["needRefreshKeyIn"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }?.let {
                cookies["needRefreshKeyIn"] = it.toString()
            }
        }
    }

    /**
     * 获取 QQ 扫码登录二维码信息。
     *
     * @return 包含二维码图像数据与轮询标识的 [QrCodeInfo]
     */
    suspend fun fetchQqQrCode(): QrCodeInfo = fetchQqQrCodeImpl()

    /**
     * 轮询 QQ 扫码登录状态。
     *
     * @param qrsig 二维码轮询签名标识
     * @return 当前扫码结果 [PollResult]
     */
    suspend fun pollQqQrStatus(qrsig: String): PollResult = pollQqQrStatusImpl(qrsig)

    /**
     * 使用 OAuth 登录获得的 Cookie 交换音乐业务 `musicKey`。
     *
     * @param cookies 登录态 Cookie 可变映射表（交换成功后会同步写回）
     * @return 交换是否成功
     */
    suspend fun exchangeOAuthForMusicKey(cookies: MutableMap<String, String>): Boolean = exchangeOAuthForMusicKeyImpl(cookies)

    /**
     * 使用已有 `musicId` 与 `musicKey` 续签刷新音乐凭据。
     *
     * @param musicId 用户音乐 ID
     * @param musicKey 当前持有的音乐 Key
     * @return 续签是否成功
     */
    suspend fun refreshByExistingMusicKey(
        musicId: String,
        musicKey: String,
    ): Boolean = refreshByExistingMusicKeyImpl(musicId, musicKey)

    /**
     * 使用 QQ 登录态 Token 续签音乐凭据。
     *
     * @param openid QQ OpenID
     * @param accessToken QQ AccessToken
     * @param refreshToken QQ RefreshToken（可选）
     * @param musicId 已有音乐 ID（可选）
     * @param musicKey 已有音乐 Key（可选）
     * @return 续签是否成功
     */
    suspend fun refreshQQLoginToken(
        openid: String,
        accessToken: String,
        refreshToken: String = "",
        musicId: String = "",
        musicKey: String = "",
    ): Boolean = refreshQQLoginTokenImpl(openid, accessToken, refreshToken, musicId, musicKey)

    /**
     * 获取微信扫码登录二维码信息。
     *
     * @return 包含二维码数据与 UUID 的 [QrCodeInfo]
     */
    suspend fun fetchWeChatQrCode(): QrCodeInfo = fetchWeChatQrCodeImpl()

    /**
     * 轮询微信扫码登录状态。
     *
     * @param uuid 微信二维码会话 UUID
     * @return 当前扫码结果 [PollResult]
     */
    suspend fun pollWeChatQrStatus(uuid: String): PollResult = pollWeChatQrStatusImpl(uuid)

    /**
     * 使用微信登录态凭据续签音乐 Key。
     *
     * @param musicId 用户音乐 ID
     * @param musicKey 当前持有的音乐 Key
     * @param refreshToken 微信 RefreshToken
     * @param openid 微信 OpenID（可选）
     * @return 续签是否成功
     */
    suspend fun refreshWeChatLoginToken(
        musicId: String,
        musicKey: String,
        refreshToken: String,
        openid: String = "",
        unionid: String = "",
        refreshKey: String = "",
    ): Boolean = refreshWeChatLoginTokenImpl(musicId, musicKey, refreshToken, openid, unionid, refreshKey)

    /**
     * 获取官方 App 通道扫码登录二维码信息。
     *
     * @return 包含二维码数据与会话标识的 [QrCodeInfo]
     */
    suspend fun fetchOfficialAppQrCode(): QrCodeInfo = fetchOfficialAppQrCodeImpl()

    /**
     * 轮询官方 App 通道扫码登录状态。
     *
     * @param identifier 会话唯一标识
     * @return 当前扫码结果 [PollResult]
     */
    fun pollOfficialAppQrStatus(identifier: String): PollResult = pollOfficialAppQrStatusImpl(identifier)

    /**
     * 取消并清理官方 App 通道的扫码登录会话。
     *
     * @param identifier 会话唯一标识
     */
    fun cancelOfficialAppSession(identifier: String) {
        cancelOfficialAppSessionImpl(identifier)
    }

    /**
     * 续签官方 App 通道登录 Token。
     *
     * @param musicId 用户音乐 ID
     * @param refreshToken 刷新令牌
     * @param refreshKey 刷新密钥
     * @param musicKey 当前音乐 Key
     * @param loginType 登录类型编码
     * @param openid 关联 OpenID（可选）
     * @param accessToken 关联 AccessToken（可选）
     * @return 续签是否成功
     */
    suspend fun refreshOfficialAppToken(
        musicId: String,
        refreshToken: String,
        refreshKey: String,
        musicKey: String,
        loginType: Int,
        openid: String = "",
        accessToken: String = "",
        unionid: String = "",
        expiredAt: Long = 0L,
    ): Boolean =
        refreshOfficialAppTokenImpl(
            musicId = musicId,
            refreshToken = refreshToken,
            refreshKey = refreshKey,
            musicKey = musicKey,
            loginType = loginType,
            openid = openid,
            accessToken = accessToken,
            unionid = unionid,
            expiredAt = expiredAt,
        )

    /**
     * 刷新独立的播放凭据实例。
     *
     * @param creds 待刷新的 [PlaybackCredentials]
     * @return 刷新后的凭据；失败或不支持续签时返回 `null`
     */
    suspend fun refreshPlaybackCredentials(creds: PlaybackCredentials): PlaybackCredentials? = refreshPlaybackCredentialsImpl(creds)

    /**
     * 发送手机短信验证码。
     *
     * @param phone 手机号
     * @param countryCode 国际区号，默认 `86`
     * @return 发送结果 [PhoneAuthCodeResult]
     */
    suspend fun sendPhoneAuthCode(
        phone: String,
        countryCode: Int = 86,
    ): PhoneAuthCodeResult = sendPhoneAuthCodeImpl(phone, countryCode)

    /**
     * 使用手机短信验证码完成登录。
     *
     * @param phone 手机号
     * @param authCode 短信验证码
     * @return 登录结果 [PhoneLoginResult]
     */
    suspend fun loginWithPhoneAuthCode(
        phone: String,
        authCode: String,
    ): PhoneLoginResult = loginWithPhoneAuthCodeImpl(phone, authCode)

    /**
     * 校验当前会话中的 `qm_keyst` 凭据有效性；已失效或指定强制刷新时，加锁并发安全地执行登录凭据续签。
     *
     * @param forceRefresh 是否强制忽略现有凭证进行续签刷新
     * @return 刷新成功或现有凭据有效返回 `true`；刷新失败返回 `false`
     */
    suspend fun ensureMusicKey(forceRefresh: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            if (!forceRefresh) {
                val qmKey = UserSession.profile.cookies["qm_keyst"]
                val needsRefresh = UserSession.needsMusicKeyRefresh()
                if (!qmKey.isNullOrEmpty() && !needsRefresh) {
                    return@withContext true
                }
                if (!qmKey.isNullOrEmpty() &&
                    System.currentTimeMillis() - lastAutoRefreshFailureMs < AUTO_REFRESH_FAILURE_COOLDOWN_MS
                ) {
                    return@withContext true
                }
            }
            refreshMutex.withLock {
                if (!forceRefresh) {
                    val keyAfterLock = UserSession.profile.cookies["qm_keyst"]
                    val needsRefreshAfterLock = UserSession.needsMusicKeyRefresh()
                    if (!keyAfterLock.isNullOrEmpty() && !needsRefreshAfterLock) {
                        return@withLock true
                    }
                    if (!keyAfterLock.isNullOrEmpty() &&
                        System.currentTimeMillis() - lastAutoRefreshFailureMs < AUTO_REFRESH_FAILURE_COOLDOWN_MS
                    ) {
                        return@withLock true
                    }
                }
                val cookies = UserSession.profile.cookies.toMutableMap()
                val currentKey = UserSession.profile.musicKey.ifBlank { cookies["qm_keyst"] ?: cookies["musickey"] ?: "" }
                val currentUin = UserSession.profile.uin.ifBlank { cookies["musicid"] ?: cookies["uin"] ?: "" }
                val isWeChat = cookies["tmeLoginType"] == "1" || currentKey.startsWith("W_X_")

                val refreshKey = cookies["refresh_key"].orEmpty()
                val rawLoginType =
                    cookies["tmeLoginType"]?.toIntOrNull()?.takeIf { it in listOf(1, 2, 6) }
                        ?: if (isWeChat) 1 else 2
                val refreshToken =
                    cookies["refresh_token"]
                        ?: if (isWeChat) cookies["psrf_wxrefresh_token"] else cookies["psrf_qqrefresh_token"]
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
                val unionid =
                    cookies["unionid"]
                        ?: if (isWeChat) cookies["psrf_wxunionid"].orEmpty() else cookies["psrf_qqunionid"].orEmpty()
                val expiredAt = cookies["expired_at"]?.toLongOrNull() ?: 0L

                // 统一账户网关续签通道 (覆盖官方 App 扫码、手机验证码、微信扫码与 QQ 互联扫码)
                if ((!refreshToken.isNullOrEmpty() || refreshKey.isNotEmpty()) && currentUin.isNotEmpty()) {
                    val refreshed =
                        refreshOfficialAppToken(
                            musicId = currentUin,
                            refreshToken = refreshToken.orEmpty(),
                            refreshKey = refreshKey,
                            musicKey = currentKey,
                            loginType = rawLoginType,
                            openid = openid,
                            accessToken = accessToken,
                            unionid = unionid,
                            expiredAt = expiredAt,
                        )
                    if (refreshed) {
                        lastAutoRefreshFailureMs = 0L
                        return@withLock true
                    }
                }

                // 微信登录专有换票重试
                if (isWeChat && (!refreshToken.isNullOrEmpty() || refreshKey.isNotEmpty()) && currentUin.isNotEmpty()) {
                    val refreshed =
                        refreshWeChatLoginToken(
                            musicId = currentUin,
                            musicKey = currentKey,
                            refreshToken = refreshToken.orEmpty(),
                            openid = openid,
                            unionid = unionid,
                            refreshKey = refreshKey,
                        )
                    if (refreshed) {
                        lastAutoRefreshFailureMs = 0L
                        return@withLock true
                    }
                }

                // QQ 互联 OAuth 降级换票兜底 (非微信账号且具备 openid 与 accessToken)
                if (!isWeChat && openid.isNotEmpty() && accessToken.isNotEmpty()) {
                    val qqRefreshToken = cookies["psrf_qqrefresh_token"] ?: cookies["refresh_token"].orEmpty()
                    val refreshed =
                        refreshQQLoginToken(
                            openid = openid,
                            accessToken = accessToken,
                            refreshToken = qqRefreshToken,
                            musicId = currentUin,
                            musicKey = currentKey,
                        )
                    if (refreshed) {
                        lastAutoRefreshFailureMs = 0L
                        return@withLock true
                    }
                }

                // 使用现有 musickey 申请续期
                if (currentUin.isNotEmpty() && currentKey.isNotEmpty()) {
                    if (refreshByExistingMusicKey(currentUin, currentKey)) {
                        lastAutoRefreshFailureMs = 0L
                        return@withLock true
                    }
                }

                // 基于 p_skey 重新走 OAuth 换票
                if (!cookies["p_skey"].isNullOrEmpty() || !cookies["skey"].isNullOrEmpty()) {
                    if (exchangeOAuthForMusicKey(cookies)) {
                        lastAutoRefreshFailureMs = 0L
                        return@withLock true
                    }
                }

                if (!forceRefresh) {
                    lastAutoRefreshFailureMs = System.currentTimeMillis()
                }
                false
            }
        }

    /**
     * 强制执行一次音乐鉴权凭证 `qm_keyst` 的续期与刷新。
     *
     * @return 刷新成功返回 `true`，失败返回 `false`
     */
    suspend fun forceRefreshMusicKey(): Boolean = ensureMusicKey(forceRefresh = true)
}
