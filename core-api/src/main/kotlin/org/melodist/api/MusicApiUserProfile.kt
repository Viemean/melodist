package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.text.BreakIterator
import java.util.Base64

const val USER_GENDER_UNKNOWN = 0
const val USER_GENDER_MALE = 1
const val USER_GENDER_FEMALE = 2

const val USER_NICKNAME_MAX_LENGTH = 15
const val USER_NICKNAME_MAX_DIGITS = 6

const val ALTER_USER_INFO_CODE_AUDITING = 70005
const val ALTER_USER_INFO_CODE_CERTIFIED = 70006

private const val MASK_NICK = 1
private const val MASK_LOGO = 2
private const val MASK_GENDER = 4
private const val MASK_BIRTHDAY = 8

/**
 * 当前登录用户的可编辑个人资料与服务端限制状态。
 */
data class EditableUserProfile(
    val nick: String = "",
    val avatarUrl: String = "",
    val auditingAvatarUrl: String = "",
    val hasAuditingAvatar: Boolean = false,
    val gender: Int = USER_GENDER_UNKNOWN,
    val birthday: Int = 0,
    val canAlterBirthday: Boolean = true,
    val birthdayHint: String = "",
    val isCertified: Boolean = false,
    val certifiedHintMsg: String = "",
    val certifiedHintUrl: String = "",
)

/**
 * 头像上传接口响应。
 */
data class UploadAvatarResult(
    val success: Boolean,
    val url: String = "",
    val code: Int = -1,
    val message: String = "",
)

/**
 * 个人资料修改接口响应。
 */
data class AlterUserInfoResult(
    val code: Int,
    val message: String = "",
    val hintUrl: String = "",
) {
    val isSuccess: Boolean get() = code == 0
    val isAuditing: Boolean get() = code == ALTER_USER_INFO_CODE_AUDITING
    val isCertifiedRestricted: Boolean get() = code == ALTER_USER_INFO_CODE_CERTIFIED
}

/**
 * 昵称本地校验结果。
 */
data class NicknameValidationResult(
    val graphemeCount: Int,
    val digitCount: Int,
    val errorMessage: String? = null,
) {
    val isValid: Boolean get() = errorMessage == null
}

/**
 * 按字素簇统计字符数并校验昵称是否符合 QQ 音乐客户端规则。
 */
fun validateUserNickname(nick: String): NicknameValidationResult {
    val graphemeCount = countUserNicknameGraphemes(nick)
    val digitCount = nick.count { it in '0'..'9' }
    val error =
        when {
            graphemeCount == 0 -> "昵称不能为空"
            graphemeCount > USER_NICKNAME_MAX_LENGTH -> "昵称字数超过限制"
            digitCount > USER_NICKNAME_MAX_DIGITS -> "昵称中含过多数字，请更换昵称"
            else -> null
        }
    return NicknameValidationResult(
        graphemeCount = graphemeCount,
        digitCount = digitCount,
        errorMessage = error,
    )
}

internal fun countUserNicknameGraphemes(text: String): Int {
    if (text.isEmpty()) return 0
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    var count = 0
    while (iterator.next() != BreakIterator.DONE) {
        count++
    }
    return count
}

/**
 * 查询当前账号的可编辑个人资料及头像审核状态。
 */
suspend fun MusicApiService.fetchEditableUserProfile(): EditableUserProfile? =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext null
        ensureMusicKeySafe()

        fun buildPayload(
            uin: String,
            authst: String,
            loginType: Int,
        ): String =
            buildJsonObject {
                put("comm", buildProfileComm(uin, authst, loginType))
                put(
                    "userInfo",
                    buildJsonObject {
                        put("module", "music.UserInfo.userInfoServer")
                        put("method", "GetUserInfo")
                        put("param", buildJsonObject { put("mask", 7) })
                    },
                )
                put(
                    "auditing",
                    buildJsonObject {
                        put("module", "music.UserInfo.userInfoServer")
                        put("method", "GetAuditingInfo")
                        put("param", buildJsonObject { put("mask", MASK_LOGO) })
                    },
                )
            }.toString()

        try {
            val root = postProfileCgiWithRetry(::buildPayload) ?: return@withContext null
            parseEditableUserProfile(root)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiLogger.e("MusicApiUserProfile", "fetchEditableUserProfile failed", e)
            null
        }
    }

/**
 * 上传 JPEG 头像字节数组并返回服务端头像地址。
 */
suspend fun MusicApiService.uploadUserAvatar(jpegBytes: ByteArray): UploadAvatarResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) {
            return@withContext UploadAvatarResult(success = false, message = "未登录")
        }
        if (jpegBytes.isEmpty()) {
            return@withContext UploadAvatarResult(success = false, message = "图片内容为空")
        }
        ensureMusicKeySafe()
        val base64Img = Base64.getEncoder().encodeToString(jpegBytes)

        fun buildPayload(
            uin: String,
            authst: String,
            loginType: Int,
        ): String =
            buildJsonObject {
                put("comm", buildProfileComm(uin, authst, loginType))
                put(
                    "upload",
                    buildJsonObject {
                        put("module", "music.profile.Avatar")
                        put("method", "Upload")
                        put(
                            "param",
                            buildJsonObject {
                                put("img", base64Img)
                                put("bussiness", "avatar")
                            },
                        )
                    },
                )
            }.toString()

        try {
            val root =
                postProfileCgiWithRetry(::buildPayload)
                    ?: return@withContext UploadAvatarResult(success = false, message = "网络错误，请稍后重试")
            parseUploadAvatarResult(root)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiLogger.e("MusicApiUserProfile", "uploadUserAvatar failed", e)
            UploadAvatarResult(success = false, message = "上传失败，请稍后重试")
        }
    }

/**
 * 修改当前账号昵称，成功后同步更新内存会话。
 */
suspend fun MusicApiService.alterUserNickname(nick: String): AlterUserInfoResult {
    val validation = validateUserNickname(nick)
    if (!validation.isValid) {
        return AlterUserInfoResult(code = -1, message = validation.errorMessage.orEmpty())
    }
    val result =
        alterUserInfoInternal(
            mask = MASK_NICK,
            info = buildJsonObject { put("nick", nick) },
        )
    if (result.isSuccess) {
        UserSession.profile = UserSession.profile.copy(nick = nick)
    }
    return result
}

/**
 * 修改当前账号头像地址，成功后同步更新内存会话。
 */
suspend fun MusicApiService.alterUserAvatar(avatarUrl: String): AlterUserInfoResult {
    if (avatarUrl.isBlank()) {
        return AlterUserInfoResult(code = -1, message = "头像地址为空")
    }
    val result =
        alterUserInfoInternal(
            mask = MASK_LOGO,
            info = buildJsonObject { put("logo", avatarUrl) },
        )
    if (result.isSuccess) {
        UserSession.profile = UserSession.profile.copy(avatarUrl = avatarUrl)
    }
    return result
}

/**
 * 修改当前账号性别，仅支持 [USER_GENDER_MALE] 与 [USER_GENDER_FEMALE]。
 */
suspend fun MusicApiService.alterUserGender(gender: Int): AlterUserInfoResult {
    if (gender != USER_GENDER_MALE && gender != USER_GENDER_FEMALE) {
        return AlterUserInfoResult(code = -1, message = "请选择有效的性别")
    }
    return alterUserInfoInternal(
        mask = MASK_GENDER,
        info = buildJsonObject { put("gender", gender) },
    )
}

/**
 * 修改当前账号生日，格式为 `yyyyMMdd` 整数。
 */
suspend fun MusicApiService.alterUserBirthday(birthdayYyyyMmDd: Int): AlterUserInfoResult {
    if (birthdayYyyyMmDd < 19000101 || birthdayYyyyMmDd > 21001231) {
        return AlterUserInfoResult(code = -1, message = "请选择有效的生日日期")
    }
    return alterUserInfoInternal(
        mask = MASK_BIRTHDAY,
        info = buildJsonObject { put("birthday", birthdayYyyyMmDd) },
    )
}

private suspend fun MusicApiService.alterUserInfoInternal(
    mask: Int,
    info: JsonObject,
): AlterUserInfoResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) {
            return@withContext AlterUserInfoResult(code = -1, message = "未登录")
        }
        ensureMusicKeySafe()

        fun buildPayload(
            uin: String,
            authst: String,
            loginType: Int,
        ): String =
            buildJsonObject {
                put("comm", buildProfileComm(uin, authst, loginType))
                put(
                    "alter",
                    buildJsonObject {
                        put("module", "music.UserInfo.userInfoServer")
                        put("method", "AlterUserInfo")
                        put(
                            "param",
                            buildJsonObject {
                                put("mask", mask)
                                put("info", info)
                            },
                        )
                    },
                )
            }.toString()

        try {
            val root =
                postProfileCgiWithRetry(::buildPayload)
                    ?: return@withContext AlterUserInfoResult(code = -1, message = "网络错误，请稍后重试")
            parseAlterUserInfoResult(root)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiLogger.e("MusicApiUserProfile", "alterUserInfo failed (mask=$mask)", e)
            AlterUserInfoResult(code = -1, message = "修改失败，请稍后重试")
        }
    }

private suspend fun MusicApiService.postProfileCgiWithRetry(buildPayload: (String, String, Int) -> String): JsonObject? {
    var respJson = postGateway(buildPayload(UserSession.profile.uin, UserSession.profile.musicKey, UserSession.loginType))
    var root = Json.parseToJsonElement(respJson).jsonObject
    if (isProfileCgiAuthExpired(root) && loginApiService.forceRefreshMusicKey()) {
        respJson = postGateway(buildPayload(UserSession.profile.uin, UserSession.profile.musicKey, UserSession.loginType))
        root = Json.parseToJsonElement(respJson).jsonObject
    }
    return root
}

private fun isProfileCgiAuthExpired(root: JsonObject): Boolean {
    val authExpiredCodes = setOf(1000, 2000, 104401)
    val rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
    if (rootCode in authExpiredCodes) return true
    for ((key, value) in root) {
        if (key == "code" || key == "ts" || key == "start_ts") continue
        val subCode = (value as? JsonObject)?.get("code")?.jsonPrimitive?.intOrNull ?: 0
        if (subCode in authExpiredCodes) return true
    }
    return false
}

private fun buildProfileComm(
    uin: String,
    authst: String,
    loginType: Int,
): JsonObject =
    buildJsonObject {
        put("ct", 11)
        put("cv", 14090008)
        put("v", 14090008)
        put("chid", "10003505")
        put("tmeAppID", "qqmusic")
        put("tmeLoginType", loginType)
        put("qq", uin)
        put("authst", authst)
    }

internal fun parseEditableUserProfile(root: JsonObject): EditableUserProfile? {
    val userInfoNode = root["userInfo"]?.jsonObject ?: return null
    if ((userInfoNode["code"]?.jsonPrimitive?.intOrNull ?: -1) != 0) return null
    val data = userInfoNode["data"]?.jsonObject ?: return null
    val info = data["info"]?.jsonObject ?: return null
    val birthdayEx = info["birthdayEx"]?.jsonObject

    val auditingLogo =
        root["auditing"]
            ?.jsonObject
            ?.takeIf { (it["code"]?.jsonPrimitive?.intOrNull ?: -1) == 0 }
            ?.get("data")
            ?.jsonObject
            ?.get("info")
            ?.jsonObject
            ?.get("logo")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()

    val hasUnuditLogo = (info["hasUnuditLogo"]?.jsonPrimitive?.intOrNull ?: 0) > 0
    val identify = data["identify"]?.jsonPrimitive?.intOrNull ?: 0
    val notAlterable = info["notAlterable"]?.jsonPrimitive?.intOrNull ?: 0
    val birthdayDate =
        birthdayEx
            ?.get("date")
            ?.jsonPrimitive
            ?.intOrNull
            ?.takeIf { it > 0 }
            ?: info["birthday"]?.jsonPrimitive?.intOrNull
            ?: 0

    return EditableUserProfile(
        nick = info["nick"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        avatarUrl = info["logo"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        auditingAvatarUrl = auditingLogo,
        hasAuditingAvatar = hasUnuditLogo || auditingLogo.isNotBlank(),
        gender = info["gender"]?.jsonPrimitive?.intOrNull ?: USER_GENDER_UNKNOWN,
        birthday = birthdayDate,
        canAlterBirthday = (birthdayEx?.get("canAlter")?.jsonPrimitive?.intOrNull ?: 1) != 0,
        birthdayHint =
            birthdayEx
                ?.get("hint")
                ?.jsonPrimitive
                ?.contentOrNull
                .orEmpty(),
        isCertified = identify != 0 || notAlterable != 0,
        certifiedHintMsg = data["identifyHintMsg"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        certifiedHintUrl = data["identifyHintURL"]?.jsonPrimitive?.contentOrNull.orEmpty(),
    )
}

internal fun parseUploadAvatarResult(root: JsonObject): UploadAvatarResult {
    val node =
        root["upload"]?.jsonObject
            ?: return UploadAvatarResult(success = false, message = "上传响应异常")
    val code = node["code"]?.jsonPrimitive?.intOrNull ?: -1
    val data = node["data"]?.jsonObject
    val url =
        data
            ?.get("url")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
    val msg =
        data
            ?.get("msg")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
    return if (code == 0 && url.isNotBlank()) {
        UploadAvatarResult(success = true, url = url, code = 0)
    } else {
        UploadAvatarResult(
            success = false,
            code = code,
            message = msg.ifBlank { "上传失败" },
        )
    }
}

internal fun parseAlterUserInfoResult(root: JsonObject): AlterUserInfoResult {
    val node =
        root["alter"]?.jsonObject
            ?: return AlterUserInfoResult(code = -1, message = "修改响应异常")
    val code = node["code"]?.jsonPrimitive?.intOrNull ?: -1
    val data = node["data"]?.jsonObject
    val hintMsg =
        data
            ?.get("hintMsg")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
    val errMsg =
        data
            ?.get("errMsg")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
    val hintUrl =
        data
            ?.get("hintURL")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
    return AlterUserInfoResult(
        code = code,
        message = hintMsg.ifBlank { if (code == 0) "" else errMsg },
        hintUrl = hintUrl,
    )
}
