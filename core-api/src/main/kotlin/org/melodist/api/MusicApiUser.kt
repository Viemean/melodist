package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/**
 * 用户画像与 VIP 权益同步扩展
 */

suspend fun MusicApiService.refreshCurrentUserProfile(): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext false
        ensureMusicKeySafe()

        var uin = UserSession.profile.uin
        var authst = UserSession.profile.musicKey
        var loginType = UserSession.loginType

        fun buildProfilePayload(
            u: String,
            a: String,
            lt: Int,
        ): String =
            """
            {
              "comm": {
                "ct": 11,
                "cv": 14090008,
                "v": 14090008,
                "chid": "10003505",
                "tmeAppID": "qqmusic",
                "tmeLoginType": $lt,
                "qq": "$u",
                "authst": "$a"
              },
              "profile": {
                "module": "music.UnifiedHomepage.UnifiedHomepageSrv",
                "method": "GetHomepageHeader",
                "param": { "uin": "$u", "IsQueryTabDetail": 1 }
              },
              "vip": {
                "module": "VipLogin.VipLoginInter",
                "method": "vip_login_base",
                "param": {}
              },
              "authCheck": {
                "module": "music.UserInfo.userInfoServer",
                "method": "GetLoginUserInfo",
                "param": {}
              },
              "freeMode": {
                "module": "music.stream.TaskFreeListen",
                "method": "GetFreeModeInfo",
                "param": {}
              },
              "freeProbe1": {
                "module": "music.pf_song_detail_svr",
                "method": "get_song_detail_yqq",
                "param": { "song_mid": "0039MnYb0qxYhV" }
              },
              "freeProbe2": {
                "module": "music.pf_song_detail_svr",
                "method": "get_song_detail_yqq",
                "param": { "song_mid": "002VyDYh2zj4ZM" }
              }
            }
            """.trimIndent()

        try {
            var respJson = postGateway(buildProfilePayload(uin, authst, loginType))
            var root = Json.parseToJsonElement(respJson).jsonObject

            var rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            var profileCode =
                root["profile"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0
            var vipCode =
                root["vip"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0
            var authCheckCode =
                root["authCheck"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0
            var vipData = root["vip"]?.jsonObject?.get("data")?.jsonObject

            val expiredCodes = setOf(1000, 2000, 104400, 104401)
            val isCodeExpired =
                rootCode in expiredCodes ||
                    profileCode in expiredCodes ||
                    vipCode in expiredCodes ||
                    authCheckCode in expiredCodes

            val idObj = vipData?.get("identity")?.jsonObject
            val isGuestVipResponse =
                (idObj?.get("level")?.jsonPrimitive?.intOrNull ?: 0) == 0 &&
                    (
                        vipData
                            ?.get("userinfo")
                            ?.jsonObject
                            ?.get("music_level")
                            ?.jsonPrimitive
                            ?.intOrNull ?: 0
                    ) == 0 &&
                    idObj
                        ?.get("overdate")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .isNullOrBlank() &&
                    idObj
                        ?.get("HugeVipEnd")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .isNullOrBlank()
            val isSilentDowngrade = UserSession.profile.isVip && isGuestVipResponse

            if (isCodeExpired || isSilentDowngrade) {
                ApiLogger.i(
                    "MusicApiUser",
                    "Detected expired credentials (vipCode=$vipCode, authCheckCode=$authCheckCode, silentDowngrade=$isSilentDowngrade), attempting auto refresh...",
                )
                if (loginApiService.forceRefreshMusicKey()) {
                    uin = UserSession.profile.uin
                    authst = UserSession.profile.musicKey
                    loginType = UserSession.loginType
                    respJson = postGateway(buildProfilePayload(uin, authst, loginType))
                    root = Json.parseToJsonElement(respJson).jsonObject
                    rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
                    profileCode =
                        root["profile"]
                            ?.jsonObject
                            ?.get("code")
                            ?.jsonPrimitive
                            ?.intOrNull ?: 0
                    vipCode =
                        root["vip"]
                            ?.jsonObject
                            ?.get("code")
                            ?.jsonPrimitive
                            ?.intOrNull ?: 0
                    authCheckCode =
                        root["authCheck"]
                            ?.jsonObject
                            ?.get("code")
                            ?.jsonPrimitive
                            ?.intOrNull ?: 0
                    vipData = root["vip"]?.jsonObject?.get("data")?.jsonObject
                }
            }

            var changed = false
            val newProfile = UserSession.profile.copy()

            // 用户基础信息
            val baseInfo =
                root["profile"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("Info")
                    ?.jsonObject
                    ?.get("BaseInfo")
                    ?.jsonObject
            if (baseInfo != null) {
                val name = baseInfo["Name"]?.jsonPrimitive?.contentOrNull
                val encUin = baseInfo["EncryptedUin"]?.jsonPrimitive?.contentOrNull
                val bigAvatar = baseInfo["BigAvatar"]?.jsonPrimitive?.contentOrNull
                val rawAvatar = baseInfo["Avatar"]?.jsonPrimitive?.contentOrNull

                val normalizedAvatar =
                    normalizeHighResAvatar(
                        avatarUrl = bigAvatar ?: rawAvatar.orEmpty(),
                        uin = uin,
                        isQqAccount = loginType != 1,
                    )

                if (!name.isNullOrBlank() && name != newProfile.nick) {
                    newProfile.nick = name
                    changed = true
                }
                if (!encUin.isNullOrBlank()) {
                    newProfile.encryptedUin = encUin
                    changed = true
                }
                if (normalizedAvatar.isNotBlank() && normalizedAvatar != newProfile.avatarUrl) {
                    newProfile.avatarUrl = normalizedAvatar
                    changed = true
                }
            }

            // VIP 与绿钻信息
            if (vipData != null) {
                val svipRoot = vipData["svip"]?.jsonPrimitive?.intOrNull ?: 0
                val identity = vipData["identity"]?.jsonObject
                if (identity != null) {
                    val vip = identity["vip"]?.jsonPrimitive?.intOrNull ?: 0
                    val hugeVip =
                        identity["HugeVip"]?.jsonPrimitive?.intOrNull
                            ?: identity["huge_vip"]?.jsonPrimitive?.intOrNull
                            ?: 0
                    val svipId = identity["svip"]?.jsonPrimitive?.intOrNull ?: 0
                    val eight = identity["eight"]?.jsonPrimitive?.intOrNull ?: 0
                    val twelve = identity["twelve"]?.jsonPrimitive?.intOrNull ?: 0
                    val superVip =
                        identity["super_vip"]?.jsonPrimitive?.intOrNull
                            ?: identity["iSuperVip"]?.jsonPrimitive?.intOrNull
                            ?: identity["svip_flag"]?.jsonPrimitive?.intOrNull
                            ?: vipData["super_vip"]?.jsonPrimitive?.intOrNull
                            ?: 0

                    val hugeEnd = identity["HugeVipEnd"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val overdate = identity["overdate"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val lmEnd = identity["LMEnd"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val eightEnd = identity["eightEnd"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val twelveEnd = identity["twelveEnd"]?.jsonPrimitive?.contentOrNull.orEmpty()

                    val isSvip =
                        hugeVip > 0 ||
                            hugeEnd.isFutureDate() ||
                            twelve > 0 ||
                            twelveEnd.isFutureDate() ||
                            superVip > 0
                    val isHuge =
                        eight > 0 ||
                            eightEnd.isFutureDate() ||
                            svipRoot > 0 ||
                            svipId > 0
                    val isGreen = vip > 0 || lmEnd.isFutureDate()
                    val isYear =
                        (identity["yearflag"]?.jsonPrimitive?.intOrNull ?: 0) > 0 ||
                            (identity["yearffb"]?.jsonPrimitive?.intOrNull ?: 0) > 0

                    val level = identity["level"]?.jsonPrimitive?.intOrNull ?: 0
                    val nextLevel = identity["nextlevel"]?.jsonPrimitive?.intOrNull ?: if (level > 0) level + 1 else 0
                    val upgradePct = identity["upgradepct"]?.jsonPrimitive?.floatOrNull ?: 0f
                    val upgradeDays = identity["upgradeday"]?.jsonPrimitive?.intOrNull ?: 0

                    val svipEnd = if (isSvip) hugeEnd.ifBlank { twelveEnd.ifBlank { if (!isHuge) overdate else "" } } else ""
                    val hugeExpire = if (isHuge) eightEnd.ifBlank { overdate } else ""
                    val greenEnd = if (isGreen && !isHuge && !isSvip) lmEnd.ifBlank { overdate } else ""

                    val cpLoverFlag = identity["CPLoverFlag"]?.jsonPrimitive?.intOrNull ?: 0
                    val cpLoverEnd = identity["CPLoverEnd"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val groupVipFlag = identity["GroupVipFlag"]?.jsonPrimitive?.intOrNull ?: 0
                    val groupVipEnd = identity["GroupVipEnd"]?.jsonPrimitive?.contentOrNull.orEmpty()

                    val isCpLover = cpLoverFlag > 0 || cpLoverEnd.isFutureDate()
                    val isGroupVip = groupVipFlag > 0 || groupVipEnd.isFutureDate()

                    val resolvedIsVip = isGreen || isHuge || isSvip || isCpLover || isGroupVip
                    val isGuestResult =
                        !resolvedIsVip &&
                            level == 0 &&
                            overdate.isBlank() &&
                            (
                                vipData["userinfo"]
                                    ?.jsonObject
                                    ?.get("music_level")
                                    ?.jsonPrimitive
                                    ?.intOrNull ?: 0
                            ) == 0

                    if (!isGuestResult || !UserSession.profile.isVip) {
                        newProfile.isVip = resolvedIsVip
                        newProfile.isHugeVip = isHuge
                        newProfile.isSvip = isSvip
                        newProfile.isYearVip = isYear
                        newProfile.isCpLover = isCpLover
                        newProfile.cpLoverExpireAt = cpLoverEnd
                        newProfile.isGroupVip = isGroupVip
                        newProfile.groupVipExpireAt = groupVipEnd
                        newProfile.vipLevel = level
                        newProfile.nextVipLevel = nextLevel
                        newProfile.vipUpgradePercent = upgradePct
                        newProfile.vipUpgradeDays = upgradeDays
                        newProfile.hugeVipExpireAt = hugeExpire
                        newProfile.svipExpireAt = svipEnd
                        newProfile.greenVipExpireAt = greenEnd
                        newProfile.vipExpireAt =
                            when {
                                isSvip && svipEnd.isNotBlank() -> svipEnd
                                isHuge && hugeExpire.isNotBlank() -> hugeExpire
                                isGreen && greenEnd.isNotBlank() -> greenEnd
                                else -> cpLoverEnd.ifBlank { groupVipEnd.ifBlank { overdate } }
                            }
                        changed = true
                    }
                }

                val userInfo = vipData["userinfo"]?.jsonObject
                if (userInfo != null) {
                    val mLevel = userInfo["music_level"]?.jsonPrimitive?.intOrNull ?: 0
                    val mScore = userInfo["score"]?.jsonPrimitive?.intOrNull ?: 0
                    if (mLevel > 0 || mScore > 0 || !UserSession.profile.isVip) {
                        newProfile.musicLevel = mLevel
                        newProfile.musicScore = mScore
                        changed = true
                    }
                }
            }

            // 探测非正式 VIP 账号是否拥有免费听 / 摇一摇免费听权益
            if (newProfile.isVip || newProfile.isHugeVip || newProfile.isSvip) {
                if (newProfile.hasFreeListen || newProfile.freeListenExpireAt.isNotEmpty()) {
                    newProfile.hasFreeListen = false
                    newProfile.freeListenExpireAt = ""
                    changed = true
                }
            } else {
                val (detectedFreeListen, detectedExpireAt) = parseFreeListenStatus(root)
                if (detectedFreeListen != newProfile.hasFreeListen || detectedExpireAt != newProfile.freeListenExpireAt) {
                    newProfile.hasFreeListen = detectedFreeListen
                    newProfile.freeListenExpireAt = detectedExpireAt
                    changed = true
                }
            }

            if (changed) {
                if (!UserSession.isLoggedIn || UserSession.profile.uin != uin) {
                    return@withContext false
                }
                UserSession.profile = newProfile
            }
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiUser", "refreshCurrentUserProfile failed", e)
            false
        }
    }

/**
 * 将 QQ 或微信头像 URL 转换为对应平台的高清规格尺寸。
 *
 * @param avatarUrl 原始头像 URL 地址
 * @param uin 账号 UIN 字符串，在头像为空时用于构造默认高清头像地址
 * @param isQqAccount 是否为 QQ 账号体系
 * @return 归一化后的高清头像 URL；无法解析且无有效 UIN 时返回空字符串
 */
fun normalizeHighResAvatar(
    avatarUrl: String,
    uin: String = "",
    isQqAccount: Boolean = true,
): String {
    var url = avatarUrl.trim().replace("http://", "https://")
    if (url.contains("t_user_default")) {
        url = ""
    }
    if (url.contains("qlogo.cn")) {
        // QQ 头像规格提升到 640x640 高清
        url = url.replace(Regex("&s=\\d+"), "&s=640")
        url = url.replace(Regex("/(40|100|140)$"), "/640")
    } else if (url.contains("thirdwx.qlogo.cn") || url.contains("/mmopen/")) {
        // 微信头像规格提升到 /0 最高清原图
        url = url.replace(Regex("/(132|96|64|46)$"), "/0")
    }

    if (isQqAccount && url.isBlank() && uin.isNotBlank() && uin.all { it.isDigit() } && uin.length in 5..11) {
        url = "https://q1.qlogo.cn/g?b=qq&nk=$uin&s=640"
    }
    return url
}

private fun String.isFutureDate(): Boolean = PlaybackCredentialsManager.parseExpireTimestamp(this)?.let { it > System.currentTimeMillis() } == true

/**
 * 解析非正式 VIP 账号的免费听 / 摇一摇免费听权益状态。
 *
 * 结合 `GetFreeModeInfo` 倒计时与常驻 VIP 标志曲的 `action.switch` bit 1（标准音质完整可播位）综合判定，
 * 返回 `(hasFreeListen, expireAtText)`。
 */
internal fun parseFreeListenStatus(
    root: JsonObject,
    nowSec: Long = System.currentTimeMillis() / 1000L,
): Pair<Boolean, String> {
    var freeModeActive = false
    var expireAtText = ""

    val fmObj = root["freeMode"]?.jsonObject
    if ((fmObj?.get("code")?.jsonPrimitive?.intOrNull ?: -1) == 0) {
        val fmData = fmObj?.get("data")?.jsonObject
        val endTs = fmData?.get("endTs")?.jsonPrimitive?.longOrNull ?: 0L
        val expireSec = fmData?.get("expire")?.jsonPrimitive?.longOrNull ?: 0L
        val remainSec =
            when {
                endTs > nowSec -> endTs - nowSec
                expireSec > 0L -> expireSec
                else -> 0L
            }
        if (remainSec > 0L) {
            freeModeActive = true
            val targetEpochSec = if (endTs > nowSec) endTs else nowSec + remainSec
            val formatter = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT)
            expireAtText = formatter.format(java.util.Date(targetEpochSec * 1000L))
        }
    }

    var validPaidProbeCount = 0
    var playablePaidProbeCount = 0
    for (probeKey in listOf("freeProbe1", "freeProbe2")) {
        val track =
            root[probeKey]
                ?.jsonObject
                ?.get("data")
                ?.jsonObject
                ?.get("track_info")
                ?.jsonObject ?: continue
        val payPlay =
            track["pay"]
                ?.jsonObject
                ?.get("pay_play")
                ?.jsonPrimitive
                ?.intOrNull ?: 0
        if (payPlay != 1) continue
        validPaidProbeCount++
        val actionSwitch =
            track["action"]
                ?.jsonObject
                ?.get("switch")
                ?.jsonPrimitive
                ?.longOrNull ?: 0L
        if (((actionSwitch ushr 1) and 1L) == 1L) {
            playablePaidProbeCount++
        }
    }

    val probeActive = validPaidProbeCount > 0 && playablePaidProbeCount == validPaidProbeCount
    val active = freeModeActive || probeActive
    return active to if (active) expireAtText else ""
}

/**
 * 将免费听截止时间格式化为剩余时长文案；无截止时间时返回「生效中」。
 */
fun formatFreeListenRemaining(
    expireAt: String,
    nowMs: Long = System.currentTimeMillis(),
): String {
    if (expireAt.isBlank()) return "生效中"
    val expireMs = PlaybackCredentialsManager.parseExpireTimestamp(expireAt) ?: return expireAt
    val remainSec = (expireMs - nowMs) / 1000L
    if (remainSec <= 0L) return "已到期"
    val days = remainSec / 86_400L
    val hours = (remainSec % 86_400L) / 3_600L
    val minutes = (remainSec % 3_600L) / 60L
    val seconds = remainSec % 60L
    return when {
        days > 0L && hours > 0L -> "剩余 $days 天 $hours 小时"
        days > 0L -> "剩余 $days 天"
        hours > 0L && minutes > 0L -> "剩余 $hours 小时 $minutes 分钟"
        hours > 0L -> "剩余 $hours 小时"
        minutes > 0L -> "剩余 $minutes 分 $seconds 秒"
        else -> "剩余 $seconds 秒"
    }
}
