package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

sealed interface PhoneAuthCodeResult {
    data object Sent : PhoneAuthCodeResult

    data class NeedCaptcha(
        val securityUrl: String,
    ) : PhoneAuthCodeResult

    data object FrequencyLimit : PhoneAuthCodeResult

    data class Error(
        val code: Int,
        val message: String,
    ) : PhoneAuthCodeResult
}

sealed interface PhoneLoginResult {
    data object Success : PhoneLoginResult

    data class Error(
        val code: Int,
        val message: String,
    ) : PhoneLoginResult
}

private const val PHONE_LOGIN_UA = "QQMusic 14090008(android 14)"
private val PHONE_NUMBER_REGEX = Regex("^1[3-9]\\d{9}$")

internal suspend fun LoginApiService.sendPhoneAuthCodeImpl(
    phone: String,
    countryCode: Int = 86,
): PhoneAuthCodeResult =
    withContext(Dispatchers.IO) {
        val trimmedPhone = phone.trim()
        if (!PHONE_NUMBER_REGEX.matches(trimmedPhone)) {
            return@withContext PhoneAuthCodeResult.Error(-1, "请输入有效的 11 位手机号")
        }

        val payload =
            buildJsonObject {
                put(
                    "comm",
                    buildJsonObject {
                        put("ct", 11)
                        put("cv", 14090008)
                        put("v", 14090008)
                        put("chid", "10003505")
                        put("tmeAppID", "qqmusic")
                        put("tmeLoginMethod", 3)
                    },
                )
                put(
                    "req_0",
                    buildJsonObject {
                        put("module", "music.login.LoginServer")
                        put("method", "SendPhoneAuthCode")
                        put(
                            "param",
                            buildJsonObject {
                                put("tmeAppid", "qqmusic")
                                put("areaCode", countryCode.toString())
                                put("phoneNo", trimmedPhone)
                            },
                        )
                    },
                )
            }.toString()

        val request =
            Request
                .Builder()
                .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                .header("User-Agent", PHONE_LOGIN_UA)
                .build()

        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext PhoneAuthCodeResult.Error(resp.code, "网络请求失败 (${resp.code})")
                }
                val json = resp.body.string()
                val req0 = Json.parseToJsonElement(json).jsonObject["req_0"]?.jsonObject
                val code = req0?.get("code")?.jsonPrimitive?.intOrNull ?: -1
                val data = req0?.get("data")?.jsonObject
                when (code) {
                    0 -> {
                        PhoneAuthCodeResult.Sent
                    }

                    20276 -> {
                        val securityUrl =
                            data
                                ?.get("securityURL")
                                ?.jsonPrimitive
                                ?.contentOrNull
                                .orEmpty()
                        PhoneAuthCodeResult.NeedCaptcha(securityUrl)
                    }

                    100001 -> {
                        PhoneAuthCodeResult.FrequencyLimit
                    }

                    else -> {
                        val tip =
                            data
                                ?.get("errTip")
                                ?.jsonPrimitive
                                ?.contentOrNull
                                ?.takeIf { it.isNotBlank() }
                                ?: data
                                    ?.get("errMsg")
                                    ?.jsonPrimitive
                                    ?.contentOrNull
                                    ?.takeIf { it.isNotBlank() }
                                ?: "发送验证码失败 ($code)"
                        ApiLogger.w("LoginApiService", "sendPhoneAuthCode failed: code=$code, msg=$tip")
                        PhoneAuthCodeResult.Error(code, tip)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiLogger.e("LoginApiService", "sendPhoneAuthCode exception", e)
            PhoneAuthCodeResult.Error(-1, e.message ?: "网络异常")
        }
    }

internal suspend fun LoginApiService.loginWithPhoneAuthCodeImpl(
    phone: String,
    authCode: String,
): PhoneLoginResult =
    withContext(Dispatchers.IO) {
        val trimmedPhone = phone.trim()
        val trimmedCode = authCode.trim()
        if (!PHONE_NUMBER_REGEX.matches(trimmedPhone)) {
            return@withContext PhoneLoginResult.Error(-1, "请输入有效的 11 位手机号")
        }
        if (trimmedCode.isEmpty()) {
            return@withContext PhoneLoginResult.Error(-1, "请输入验证码")
        }

        val payload =
            buildJsonObject {
                put(
                    "comm",
                    buildJsonObject {
                        put("ct", 11)
                        put("cv", 14090008)
                        put("v", 14090008)
                        put("chid", "10003505")
                        put("tmeAppID", "qqmusic")
                        put("tmeLoginMethod", 3)
                        put("tmeLoginType", 0)
                    },
                )
                put(
                    "req_0",
                    buildJsonObject {
                        put("module", "music.login.LoginServer")
                        put("method", "Login")
                        put(
                            "param",
                            buildJsonObject {
                                put("code", trimmedCode)
                                put("loginMode", 1)
                                put("phoneNo", trimmedPhone)
                            },
                        )
                    },
                )
            }.toString()

        val request =
            Request
                .Builder()
                .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                .header("User-Agent", PHONE_LOGIN_UA)
                .build()

        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext PhoneLoginResult.Error(resp.code, "网络请求失败 (${resp.code})")
                }
                val json = resp.body.string()
                val req0 =
                    Json.parseToJsonElement(json).jsonObject["req_0"]?.jsonObject
                        ?: return@withContext PhoneLoginResult.Error(-1, "登录响应格式异常")
                val code = req0["code"]?.jsonPrimitive?.intOrNull ?: -1
                val data = req0["data"]?.jsonObject
                if (code != 0 || data == null) {
                    val message = mapPhoneLoginErrorMessage(code, data)
                    ApiLogger.w("LoginApiService", "loginWithPhoneAuthCode rejected: code=$code, msg=$message")
                    return@withContext PhoneLoginResult.Error(code, message)
                }

                val musicId =
                    data["str_musicid"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: data["musicid"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: return@withContext PhoneLoginResult.Error(-1, "未返回有效账号标识")
                val musicKey =
                    data["musickey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: return@withContext PhoneLoginResult.Error(-1, "未返回有效登录凭证")
                val rawLoginType = data["loginType"]?.jsonPrimitive?.intOrNull ?: 2

                val currentAccount =
                    data["otherAccounts"]
                        ?.jsonArray
                        ?.firstOrNull { elem ->
                            elem.jsonObject["isCurrLoginAccount"]?.jsonPrimitive?.intOrNull == 1
                        }?.jsonObject
                        ?: data["otherAccounts"]?.jsonArray?.firstOrNull()?.jsonObject

                val nick =
                    data["nick"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: currentAccount
                            ?.get("nick")
                            ?.jsonPrimitive
                            ?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                        ?: "QQ音乐用户_$musicId"

                val rawAvatar =
                    data["headimgurl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: data["logo"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: data["pic"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: currentAccount
                            ?.get("logo")
                            ?.jsonPrimitive
                            ?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                        ?: ""
                val avatar =
                    if (rawAvatar.isNotBlank()) {
                        normalizeHighResAvatar(rawAvatar, isQqAccount = rawLoginType != 1)
                    } else {
                        ""
                    }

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
                data["refresh_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                    cookies["refresh_token"] = it
                }
                data["refresh_key"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                    cookies["refresh_key"] = it
                }
                data["openid"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                    cookies["openid"] = it
                    if (rawLoginType == 2) cookies["psrf_qqopenid"] = it
                    if (rawLoginType == 1) cookies["psrf_wxopenid"] = it
                }
                data["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                    cookies["access_token"] = it
                }
                data["encryptUin"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                    cookies["euin"] = it
                }
                LoginApiService.applyLoginMetadataCookies(cookies, data, rawLoginType)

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
                    ApiLogger.w("LoginApiService", "Failed to refresh user profile after phone login", e)
                }
                PhoneLoginResult.Success
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiLogger.e("LoginApiService", "loginWithPhoneAuthCode exception", e)
            PhoneLoginResult.Error(-1, e.message ?: "网络异常")
        }
    }

private fun mapPhoneLoginErrorMessage(
    code: Int,
    data: JsonObject?,
): String =
    when (code) {
        1000, 104400, 104401 -> {
            "验证码已过期，请重新获取"
        }

        20261 -> {
            "登录参数错误"
        }

        20271 -> {
            "验证码错误"
        }

        20272 -> {
            "账号绑定异常"
        }

        20274 -> {
            "账号绑定缺失"
        }

        20277, 20278, 20450 -> {
            "账号受限或已被封禁"
        }

        20279 -> {
            "登录设备数量超限"
        }

        104604 -> {
            "操作过于频繁，请稍后再试"
        }

        else -> {
            data
                ?.get("errtip")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: data
                    ?.get("errTip")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                ?: data
                    ?.get("errMsg")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                ?: "登录失败 ($code)"
        }
    }
