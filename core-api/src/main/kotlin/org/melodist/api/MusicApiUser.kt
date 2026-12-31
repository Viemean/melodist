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
