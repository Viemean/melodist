package org.melodist.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

enum class PlaybackVipTier(
    val level: Int,
    val displayName: String,
) {
    NONE(0, "普通用户"),
    FREE_LISTEN(1, "免费听"),
    GREEN(2, "绿钻 / VIP"),
    SVIP(3, "超级会员"),
    ;

    val isFormalVip: Boolean
        get() = this >= GREEN

    val canPlayVipFull: Boolean
        get() = this >= FREE_LISTEN
}

@Serializable
data class PlaybackCredentials(
    val uin: String = "",
    val musicKey: String = "",
    val cookies: Map<String, String> = emptyMap(),
    val isVip: Boolean = false,
    val isHugeVip: Boolean = false,
    val isSvip: Boolean = false,
    val vipExpireAt: String = "",
    val expireTimestamp: Long = 0L,
    val nick: String = "",
    val updateTime: Long = System.currentTimeMillis(),
    val isRevoked: Boolean = false,
    val allowRefresh: Boolean = false,
) {
    val vipTier: PlaybackVipTier
        get() =
            when {
                isSvip -> PlaybackVipTier.SVIP
                isHugeVip || isVip -> PlaybackVipTier.GREEN
                else -> PlaybackVipTier.NONE
            }
}

val UserProfile.vipTier: PlaybackVipTier
    get() =
        when {
            isSvip -> PlaybackVipTier.SVIP
            isHugeVip || isVip -> PlaybackVipTier.GREEN
            hasFreeListen -> PlaybackVipTier.FREE_LISTEN
            else -> PlaybackVipTier.NONE
        }

object PlaybackCredentialsManager {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val _credentialsFlow = MutableStateFlow<PlaybackCredentials?>(null)
    val credentialsFlow: StateFlow<PlaybackCredentials?> = _credentialsFlow.asStateFlow()

    private val _effectiveVipTierFlow = MutableStateFlow(getEffectiveVipTier())
    val effectiveVipTierFlow: StateFlow<PlaybackVipTier> = _effectiveVipTierFlow.asStateFlow()

    init {
        scope.launch {
            UserSession.profileFlow.collect {
                updateEffectiveVipTier()
            }
        }
    }

    private fun updateEffectiveVipTier() {
        _effectiveVipTierFlow.value = getEffectiveVipTier()
    }

    val currentCredentials: PlaybackCredentials?
        get() = _credentialsFlow.value

    val hasCustomCredentials: Boolean
        get() = _credentialsFlow.value != null

    /**
     * 设置并激活独立播放凭据，同时刷新有效会员等级流。
     *
     * @param creds 独立播放凭据；传入 `null` 等价于清除
     */
    fun setCredentials(creds: PlaybackCredentials?) {
        _credentialsFlow.value = creds
        updateEffectiveVipTier()
    }

    /**
     * 清除当前独立播放凭据，回退至主账号会话。
     */
    fun clearCredentials() {
        _credentialsFlow.value = null
        updateEffectiveVipTier()
    }

    // 鉴权 Cookie 精简白名单
    private val ESSENTIAL_COOKIE_KEYS =
        setOf(
            "qm_keyst",
            "qqmusic_key",
            "pskey",
            "p_skey",
            "skey",
            "uin",
            "musicid",
            "wxuin",
            "wxopenid",
            "pt2gguin",
        )

    // 允许续签时的长效与会话凭证白名单
    private val REFRESH_COOKIE_KEYS =
        setOf(
            "refresh_token",
            "refresh_key",
            "psrf_qqopenid",
            "psrf_qqaccess_token",
            "psrf_qqunionid",
            "openid",
            "access_token",
            "tmeLoginType",
        )

    private fun activeValidCredentials(): PlaybackCredentials? = _credentialsFlow.value?.takeUnless { isCredentialInvalid(it) }

    /**
     * 获取当前生效的播放鉴权 UIN 标识。
     *
     * @return 优先返回有效自定义凭证中的 UIN；不存在或已失效时返回用户登录会话 UIN，未登录返回 `"0"`
     */
    fun getActiveUin(): String {
        val customUin = activeValidCredentials()?.uin
        return if (!customUin.isNullOrBlank()) customUin else UserSession.profile.uin.ifBlank { "0" }
    }

    /**
     * 获取当前生效的播放鉴权密钥 (musicKey)。
     *
     * @return 优先返回有效自定义凭证中的 musicKey；不存在或已失效时回退使用用户当前会话密钥
     */
    fun getActiveAuthst(): String {
        val customKey = activeValidCredentials()?.musicKey
        return if (!customKey.isNullOrBlank()) customKey else UserSession.profile.musicKey
    }

    /**
     * 获取当前生效的用于播放请求的 HTTP Cookie 头格式字符串。
     *
     * @return 优先组装有效自定义凭证 Cookie；不存在或已失效时回退使用当前登录会话 Cookie 头
     */
    fun getActiveCookieHeader(): String {
        val custom = activeValidCredentials()
        return if (custom != null && custom.cookies.isNotEmpty()) {
            custom.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        } else {
            UserSession.getCookieHeader()
        }
    }

    /**
     * 将秒级时间戳、毫秒级时间戳或日期字符串格式解析为毫秒级 Unix 时间戳。
     *
     * @param dateStr 时间字符串（如 `"1712345678"`, `"2026-10-09"`, `"2026-10-09 23:59:59"`）
     * @return 毫秒级时间戳；解析失败或为空时返回 `null`
     */
    fun parseExpireTimestamp(dateStr: String): Long? {
        if (dateStr.isBlank()) return null
        dateStr.toLongOrNull()?.let {
            return if (it < 10000000000L) it * 1000L else it
        }
        return try {
            val trimmed = dateStr.trim()
            when (trimmed.length) {
                10 -> {
                    java.time.LocalDate
                        .parse(trimmed)
                        .atTime(23, 59, 59)
                        .atZone(java.time.ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli()
                }

                16 -> {
                    val formatter =
                        java.time.format.DateTimeFormatter
                            .ofPattern("yyyy-MM-dd HH:mm")
                    java.time.LocalDateTime
                        .parse(trimmed, formatter)
                        .atZone(java.time.ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli()
                }

                else -> {
                    val formatter =
                        java.time.format.DateTimeFormatter
                            .ofPattern("yyyy-MM-dd HH:mm:ss")
                    java.time.LocalDateTime
                        .parse(trimmed, formatter)
                        .atZone(java.time.ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 判断指定播放凭据是否已过有效期限。
     *
     * @param creds 待校验的播放凭据
     * @return 已过期返回 `true`，否则返回 `false`
     */
    fun isCredentialExpired(creds: PlaybackCredentials): Boolean {
        val now = System.currentTimeMillis()
        if (creds.expireTimestamp > 0L) {
            return creds.expireTimestamp < now
        }
        val parsed = parseExpireTimestamp(creds.vipExpireAt)
        if (parsed != null) {
            return parsed < now
        }
        return false
    }

    fun isCredentialRevoked(creds: PlaybackCredentials? = currentCredentials): Boolean = creds?.isRevoked == true

    /**
     * 校验指定凭据是否已失效（已撤销或已过期）。
     *
     * @param creds 待校验凭据，缺省时校验当前激活凭据
     * @return 凭据失效返回 `true`；凭据为空或有效返回 `false`
     */
    fun isCredentialInvalid(creds: PlaybackCredentials? = currentCredentials): Boolean {
        if (creds == null) return false
        return creds.isRevoked || isCredentialExpired(creds)
    }

    /**
     * 判断当前独立播放凭据是否支持网关自动续签。
     */
    fun canRefreshCredentials(creds: PlaybackCredentials? = currentCredentials): Boolean {
        val c = creds ?: return false
        val hasOfficialToken = !c.cookies["refresh_token"].isNullOrBlank()
        val hasQqToken =
            (!c.cookies["psrf_qqopenid"].isNullOrBlank() || !c.cookies["openid"].isNullOrBlank()) &&
                (!c.cookies["psrf_qqaccess_token"].isNullOrBlank() || !c.cookies["access_token"].isNullOrBlank())
        return c.allowRefresh || hasOfficialToken || hasQqToken
    }

    /**
     * 将当前激活的播放凭据标记为已被服务端吊销/撤回。
     */
    fun markCredentialsRevoked() {
        val current = _credentialsFlow.value ?: return
        if (!current.isRevoked) {
            setCredentials(current.copy(isRevoked = true))
        }
    }

    /**
     * 获取当前实际生效的 VIP 等级权限。
     *
     * @return 优先返回有效自定义凭证的 VIP 等级；无自定义凭据或已失效时回退到用户自身 VIP 等级
     */
    fun getEffectiveVipTier(): PlaybackVipTier {
        val custom = currentCredentials
        if (custom != null) {
            if (!isCredentialExpired(custom) && !custom.isRevoked) {
                return custom.vipTier
            }
        }
        return UserSession.profile.vipTier
    }

    @Serializable
    private data class CompactCredentialsPayload(
        val u: String = "",
        val k: String = "",
        val c: Map<String, String> = emptyMap(),
        val v: Boolean = false,
        val n: String = "",
        val t: Long = 0L,
        val hv: Boolean = false,
        val sv: Boolean = false,
        val exp: String = "",
        val et: Long = 0L,
        val ar: Boolean = false,
    )

    private val jsonHelper = org.melodist.model.MelodistJson.default

    private const val MAGIC_HEADER: Byte = 0x4D // 'M'
    private const val VERSION: Byte = 0x01
    private const val FLAG_PASSWORD_PROTECTED: Byte = 0x01
    private const val FLAG_DEFAULT_PROTECTED: Byte = 0x00

    private val DEFAULT_KEY_SALT =
        byteArrayOf(
            0x59,
            0x75,
            0x7A,
            0x75,
            0x6B,
            0x69,
            0x4D,
            0x65,
            0x6C,
            0x6F,
            0x64,
            0x69,
            0x73,
            0x74,
            0x54,
            0x56,
        )

    private const val DEFAULT_PASSPHRASE = "melodist-playback-token-vault-v1"

    /**
     * 导出播放凭证为 URL-safe Base64 紧凑文本
     */
    fun exportToken(
        profile: UserProfile,
        password: String? = null,
        allowRefresh: Boolean = false,
    ): String {
        val cleanCookies =
            profile.cookies.filterKeys {
                it in ESSENTIAL_COOKIE_KEYS || (allowRefresh && it in REFRESH_COOKIE_KEYS)
            }
        val expStr = profile.vipExpireAt.ifBlank { profile.svipExpireAt.ifBlank { profile.hugeVipExpireAt } }
        val expTs = parseExpireTimestamp(expStr) ?: 0L
        val payload =
            CompactCredentialsPayload(
                u = profile.uin,
                k = profile.musicKey,
                c = cleanCookies,
                v = profile.isVip,
                n = profile.nick,
                t = System.currentTimeMillis(),
                hv = profile.isHugeVip,
                sv = profile.isSvip,
                exp = expStr,
                et = expTs,
                ar = allowRefresh,
            )
        val jsonStr = jsonHelper.encodeToString(payload)
        val rawBytes = jsonStr.toByteArray(Charsets.UTF_8)
        val compressed = compressDeflate(rawBytes)

        val hasPassword = !password.isNullOrBlank()
        val random = SecureRandom()
        val salt =
            if (hasPassword) {
                ByteArray(16).also { random.nextBytes(it) }
            } else {
                DEFAULT_KEY_SALT
            }

        val secretKey = deriveKey(if (hasPassword) password else DEFAULT_PASSPHRASE, salt)
        val iv = ByteArray(12).also { random.nextBytes(it) }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(compressed)

        val outSize = 1 + 1 + 1 + (if (hasPassword) 16 else 0) + 12 + encrypted.size
        val bb = ByteBuffer.allocate(outSize)
        bb.put(MAGIC_HEADER)
        bb.put(VERSION)
        bb.put(if (hasPassword) FLAG_PASSWORD_PROTECTED else FLAG_DEFAULT_PROTECTED)
        if (hasPassword) {
            bb.put(salt)
        }
        bb.put(iv)
        bb.put(encrypted)

        return Base64.getUrlEncoder().withoutPadding().encodeToString(bb.array())
    }

    /**
     * 判断凭证是否被密码加密
     */
    fun isTokenPasswordProtected(tokenText: String): Boolean {
        val bytes = decodeTokenBytes(tokenText)
        if (bytes.size < 3 || bytes[0] != MAGIC_HEADER) {
            throw IllegalArgumentException("无效的播放凭证格式")
        }
        return bytes[2] == FLAG_PASSWORD_PROTECTED
    }

    sealed interface ImportValidationResult {
        data class Success(
            val credentials: PlaybackCredentials,
        ) : ImportValidationResult

        data class Expired(
            val credentials: PlaybackCredentials,
            val expireAt: String,
        ) : ImportValidationResult

        data class NonVip(
            val credentials: PlaybackCredentials,
        ) : ImportValidationResult

        data class DowngradeWarning(
            val credentials: PlaybackCredentials,
            val currentTier: PlaybackVipTier,
            val importedTier: PlaybackVipTier,
        ) : ImportValidationResult
    }

    /**
     * 仅解析凭证并执行门禁校验，不直接写入生效
     */
    fun inspectToken(
        tokenText: String,
        password: String? = null,
    ): ImportValidationResult {
        val creds = parseTokenPayload(tokenText, password)
        if (isCredentialExpired(creds)) {
            return ImportValidationResult.Expired(creds, creds.vipExpireAt)
        }
        if (creds.vipTier == PlaybackVipTier.NONE) {
            return ImportValidationResult.NonVip(creds)
        }
        val currentAccountTier = UserSession.profile.vipTier
        if (creds.vipTier.level < currentAccountTier.level) {
            return ImportValidationResult.DowngradeWarning(
                credentials = creds,
                currentTier = currentAccountTier,
                importedTier = creds.vipTier,
            )
        }
        return ImportValidationResult.Success(creds)
    }

    private fun parseTokenPayload(
        tokenText: String,
        password: String? = null,
    ): PlaybackCredentials {
        val bytes = decodeTokenBytes(tokenText)
        require(bytes.size >= 3 && bytes[0] == MAGIC_HEADER) { "无效的播放凭证格式" }
        val isProtected = bytes[2] == FLAG_PASSWORD_PROTECTED
        val minSize = 3 + (if (isProtected) 16 else 0) + 12 + 16
        require(bytes.size >= minSize) { "无效的播放凭证格式" }
        val bb = ByteBuffer.wrap(bytes)
        bb.get()
        bb.get()
        bb.get()

        val salt =
            if (isProtected) {
                require(!password.isNullOrBlank()) { "此播放凭据受密码保护，请输入解密密码" }
                ByteArray(16).also { bb.get(it) }
            } else {
                DEFAULT_KEY_SALT
            }

        val iv = ByteArray(12).also { bb.get(it) }
        val encrypted = ByteArray(bb.remaining()).also { bb.get(it) }

        val secretKey = deriveKey(if (isProtected) password!! else DEFAULT_PASSPHRASE, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        val compressed =
            try {
                cipher.doFinal(encrypted)
            } catch (_: Exception) {
                throw IllegalArgumentException("解密失败，密码错误或凭据已损坏")
            }

        val jsonBytes = decompressDeflate(compressed)
        val jsonStr = String(jsonBytes, Charsets.UTF_8)
        val compact = jsonHelper.decodeFromString<CompactCredentialsPayload>(jsonStr)

        require(compact.u.isNotBlank() || compact.k.isNotBlank() || compact.c.isNotEmpty()) {
            "凭据中未包含有效的账号信息"
        }

        return PlaybackCredentials(
            uin = compact.u,
            musicKey = compact.k,
            cookies = compact.c,
            isVip = compact.v,
            isHugeVip = compact.hv,
            isSvip = compact.sv,
            vipExpireAt = compact.exp,
            expireTimestamp = compact.et,
            nick = compact.n,
            updateTime = if (compact.t > 0L) compact.t else System.currentTimeMillis(),
            allowRefresh = compact.ar,
        )
    }

    /**
     * 导入并解析播放凭据
     */
    fun importToken(
        tokenText: String,
        password: String? = null,
    ): PlaybackCredentials {
        val creds = parseTokenPayload(tokenText, password)
        setCredentials(creds)
        return creds
    }

    private fun decodeTokenBytes(tokenText: String): ByteArray {
        val clean = tokenText.trim()
        return try {
            Base64.getUrlDecoder().decode(clean)
        } catch (_: Exception) {
            Base64.getDecoder().decode(clean)
        }
    }

    private fun deriveKey(
        passphrase: String,
        salt: ByteArray,
    ): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, 1000, 256)
        val secretKeyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(secretKeyBytes, "AES")
    }

    private fun compressDeflate(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        return try {
            deflater.setInput(input)
            deflater.finish()
            val baos = ByteArrayOutputStream(input.size)
            val buffer = ByteArray(512)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                baos.write(buffer, 0, count)
            }
            baos.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun decompressDeflate(input: ByteArray): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(input)
            val baos = ByteArrayOutputStream(input.size * 2)
            val buffer = ByteArray(512)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0) {
                    if (inflater.needsDictionary()) {
                        throw IllegalArgumentException("凭据数据已损坏")
                    }
                    if (inflater.needsInput()) break
                }
                baos.write(buffer, 0, count)
            }
            baos.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /**
     * 将当前独立播放凭据序列化为 JSON 字符串。
     *
     * @return 序列化后的 JSON；未设置独立凭据时返回 `null`
     */
    fun toJson(): String? = _credentialsFlow.value?.let { jsonHelper.encodeToString(it) }

    /**
     * 从 JSON 字符串反序列化并恢复独立播放凭据；格式无效或为空时自动清空。
     *
     * @param jsonStr 凭据 JSON 文本
     */
    fun fromJson(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) {
            clearCredentials()
            return
        }
        try {
            setCredentials(jsonHelper.decodeFromString<PlaybackCredentials>(jsonStr))
        } catch (_: Exception) {
            clearCredentials()
        }
    }
}
