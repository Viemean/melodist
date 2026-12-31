package org.melodist.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.regex.Pattern

private val CODE_PATTERN = Pattern.compile("[?&]code=([^&\\s\"']+)")

private fun getACSRFToken(pSkey: String): Int {
    var hash = 5381
    for (ch in pSkey) {
        hash += (hash shl 5) + ch.code
    }
    return hash and 0x7fffffff
}

/**
 * 利用 QQ 网页登录生成的 `p_skey`/`skey` 凭证换取 QQ 音乐官方 `qm_keyst` / `musickey`。
 *
 * @param cookies 会话 Cookie 字典，换取成功后将直接在其中更新注入新的登录凭证
 * @return 换取成功返回 `true`；缺少关键凭据或网络异常返回 `false`
 */
internal suspend fun LoginApiService.exchangeOAuthForMusicKeyImpl(cookies: MutableMap<String, String>): Boolean =
    withContext(Dispatchers.IO) {
        val pSkey = cookies["p_skey"] ?: cookies["skey"] ?: return@withContext false
        val gtk = getACSRFToken(pSkey)

        try {
            val formBody =
                FormBody
                    .Builder()
                    .add("response_type", "code")
                    .add("client_id", "100497308")
                    .add("redirect_uri", "https://y.qq.com/wk_v17/common_login.html?type=QQ&&redirect=")
                    .add("scope", "get_user_info")
                    .add("state", "y_new.top.pop.logout")
                    .add("switch", "")
                    .add("from_ptlogin", "1")
                    .add("src", "1")
                    .add("update_auth", "1")
                    .add("openapi", "8090_1010_1030_1050")
                    .add("g_tk", gtk.toString())
                    .build()

            val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            val authReq =
                Request
                    .Builder()
                    .url("https://graph.qq.com/oauth2.0/authorize")
                    .post(formBody)
                    .header("Cookie", cookieHeader)
                    .header(
                        "Referer",
                        "https://graph.qq.com/oauth2.0/show?which=Login&display=pc&response_type=code&client_id=100497308&redirect_uri=https%3A%2F%2Fy.qq.com%2Fwk_v17%2Fcommon_login.html%3Ftype%3DQQ%26%26redirect%3D&state=y_new.top.pop.logout&display=pc&scope=get_user_info",
                    ).build()

            var code = ""
            client.newCall(authReq).execute().use { authResp ->
                val location = authResp.header("Location")
                if (!location.isNullOrEmpty()) {
                    val m = CODE_PATTERN.matcher(location)
                    if (m.find()) {
                        code = m.group(1)
                    }
                }
                if (code.isEmpty()) {
                    val body = authResp.body.string()
                    val m = CODE_PATTERN.matcher(body)
                    if (m.find()) {
                        code = m.group(1)
                    }
                }
            }

            if (code.isEmpty()) {
                return@withContext false
            }

            val payload =
                """
                {"comm":{"ct":19,"cv":1,"tmeLoginType":"1"},"login":{"module":"QQConnectLogin.LoginServer","method":"QQLogin","param":{"onlyNeedAccessToken":0,"forceRefreshToken":0,"appid":100497308,"code":"$code"}}}
                """.trimIndent()

            val loginReq =
                Request
                    .Builder()
                    .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                    .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .build()

            client.newCall(loginReq).execute().use { loginResp ->
                val json = loginResp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val loginObj = jsonElement["login"]?.jsonObject ?: return@withContext false
                val loginData = loginObj["data"]?.jsonObject ?: return@withContext false

                val musicId =
                    loginData["str_musicid"]?.jsonPrimitive?.contentOrNull
                        ?: loginData["musicid"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                val musicKey = loginData["musickey"]?.jsonPrimitive?.contentOrNull ?: ""
                val openid = loginData["openid"]?.jsonPrimitive?.contentOrNull ?: ""
                val accessToken = loginData["access_token"]?.jsonPrimitive?.contentOrNull ?: ""
                val refreshToken = loginData["refresh_token"]?.jsonPrimitive?.contentOrNull ?: ""
                val unionid = loginData["unionid"]?.jsonPrimitive?.contentOrNull ?: ""

                if (musicKey.isNotEmpty()) {
                    if (musicId.isNotEmpty()) {
                        cookies["musicid"] = musicId
                        cookies["uin"] = musicId
                        cookies["qqmusic_uin"] = musicId
                    }
                    cookies["qqmusic_key"] = musicKey
                    cookies["qm_keyst"] = musicKey
                    cookies["qqmusic_version"] = "17"
                    cookies["qqmusic_miniversion"] = "70"
                    cookies["tmeLoginType"] = "2"
                    if (openid.isNotEmpty()) cookies["psrf_qqopenid"] = openid
                    if (accessToken.isNotEmpty()) cookies["psrf_qqaccess_token"] = accessToken
                    if (refreshToken.isNotEmpty()) {
                        cookies["refresh_token"] = refreshToken
                        cookies["psrf_qqrefresh_token"] = refreshToken
                    }
                    if (unionid.isNotEmpty()) cookies["psrf_qqunionid"] = unionid
                    LoginApiService.applyLoginMetadataCookies(cookies, loginData, loginType = 2)

                    UserSession.update(
                        uin = musicId.ifEmpty { UserSession.profile.uin },
                        nick = UserSession.profile.nick,
                        musicKey = musicKey,
                        cookies = cookies,
                        avatarUrl = UserSession.profile.avatarUrl,
                    )
                    return@withContext true
                }
            }
            false
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("LoginApiService", "refreshByExistingMusicKey failed", e)
            false
        }
    }

/**
 * 通过 QQ 互联 openid 与 accessToken 刷新登录态并更新 `musickey`。
 *
 * @param openid QQ 互联唯一用户标识
 * @param accessToken QQ 互联访问令牌
 * @return 刷新并更新成功返回 `true`；网络失败或凭证无效返回 `false`
 */
internal suspend fun LoginApiService.refreshQQLoginTokenImpl(
    openid: String,
    accessToken: String,
    refreshToken: String = "",
    musicId: String = "",
    musicKey: String = "",
): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val url = "https://u.y.qq.com/cgi-bin/musicu.fcg"
            val cleanMusicId = musicId.trimStart('o').ifEmpty { UserSession.profile.uin.trimStart('o') }
            val currentKey = musicKey.ifEmpty { UserSession.profile.musicKey }
            val currentRefreshToken =
                refreshToken.ifEmpty {
                    UserSession.profile.cookies["refresh_token"] ?: UserSession.profile.cookies["psrf_qqrefresh_token"]
                        ?: ""
                }

            val paramObj =
                buildJsonObject {
                    put("openid", openid)
                    put("access_token", accessToken)
                    if (currentRefreshToken.isNotEmpty()) put("refresh_token", currentRefreshToken)
                    if (cleanMusicId.isNotEmpty()) {
                        val numUin = cleanMusicId.toLongOrNull()
                        if (numUin != null && numUin > 0L) {
                            put("musicid", numUin)
                        } else {
                            put("musicid", cleanMusicId)
                        }
                    }
                    if (currentKey.isNotEmpty()) put("musickey", currentKey)
                    put("onlyNeedAccessToken", 0)
                    put("forceRefreshToken", if (currentRefreshToken.isNotEmpty()) 0 else 1)
                    put("appid", 100497308)
                }
            val payload =
                buildJsonObject {
                    put(
                        "comm",
                        buildJsonObject {
                            put("ct", 19)
                            put("cv", 1)
                            put("tmeLoginType", "1")
                        },
                    )
                    put(
                        "login",
                        buildJsonObject {
                            put("module", "QQConnectLogin.LoginServer")
                            put("method", "QQLogin")
                            put("param", paramObj)
                        },
                    )
                }.toString()

            val requestBuilder =
                Request
                    .Builder()
                    .url(url)
                    .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Referer", "https://y.qq.com/")
                    .header("Origin", "https://y.qq.com")

            val cookieHeader = UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(requestBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val json = resp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val loginObj = jsonElement["login"]?.jsonObject ?: return@withContext false
                val code = loginObj["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1
                if (code != 0) return@withContext false
                val loginData = loginObj["data"]?.jsonObject ?: return@withContext false

                val returnedMusicId =
                    loginData["str_musicid"]?.jsonPrimitive?.contentOrNull
                        ?: loginData["musicid"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                val newMusicKey = loginData["musickey"]?.jsonPrimitive?.contentOrNull ?: ""
                val newOpenid = loginData["openid"]?.jsonPrimitive?.contentOrNull ?: openid
                val newAccessToken = loginData["access_token"]?.jsonPrimitive?.contentOrNull ?: accessToken
                val newRefreshToken = loginData["refresh_token"]?.jsonPrimitive?.contentOrNull ?: currentRefreshToken
                val unionid = loginData["unionid"]?.jsonPrimitive?.contentOrNull ?: ""

                if (newMusicKey.isNotEmpty()) {
                    val cookies = UserSession.profile.cookies.toMutableMap()
                    if (returnedMusicId.isNotEmpty()) {
                        cookies["musicid"] = returnedMusicId
                        cookies["uin"] = returnedMusicId
                        cookies["qqmusic_uin"] = returnedMusicId
                    }
                    cookies["qqmusic_key"] = newMusicKey
                    cookies["qm_keyst"] = newMusicKey
                    cookies["qqmusic_version"] = "17"
                    cookies["qqmusic_miniversion"] = "70"
                    cookies["tmeLoginType"] = "2"
                    if (newOpenid.isNotEmpty()) cookies["psrf_qqopenid"] = newOpenid
                    if (newAccessToken.isNotEmpty()) cookies["psrf_qqaccess_token"] = newAccessToken
                    if (newRefreshToken.isNotEmpty()) {
                        cookies["refresh_token"] = newRefreshToken
                        cookies["psrf_qqrefresh_token"] = newRefreshToken
                    }
                    if (unionid.isNotEmpty()) cookies["psrf_qqunionid"] = unionid
                    LoginApiService.applyLoginMetadataCookies(cookies, loginData, loginType = 2)

                    if (!UserSession.isLoggedIn || UserSession.profile.uin != musicId) {
                        return@withContext false
                    }
                    UserSession.update(
                        uin = returnedMusicId.ifEmpty { UserSession.profile.uin },
                        nick = UserSession.profile.nick,
                        musicKey = newMusicKey,
                        cookies = cookies,
                        avatarUrl = UserSession.profile.avatarUrl,
                        isVip = UserSession.profile.isVip,
                    )
                    return@withContext true
                }
            }
            false
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("LoginApiService", "refreshQQLoginToken failed", e)
            false
        }
    }

internal suspend fun LoginApiService.refreshQQPlaybackCredentials(
    creds: PlaybackCredentials,
    openid: String,
    accessToken: String,
    refreshToken: String = "",
): PlaybackCredentials? =
    withContext(Dispatchers.IO) {
        try {
            val url = "https://u.y.qq.com/cgi-bin/musicu.fcg"
            val cleanMusicId = creds.uin.trimStart('o')
            val currentKey = creds.musicKey
            val currentRefreshToken = refreshToken.ifEmpty { creds.cookies["refresh_token"] ?: creds.cookies["psrf_qqrefresh_token"] ?: "" }

            val paramObj =
                buildJsonObject {
                    put("openid", openid)
                    put("access_token", accessToken)
                    if (currentRefreshToken.isNotEmpty()) put("refresh_token", currentRefreshToken)
                    if (cleanMusicId.isNotEmpty()) {
                        val numUin = cleanMusicId.toLongOrNull()
                        if (numUin != null && numUin > 0L) {
                            put("musicid", numUin)
                        } else {
                            put("musicid", cleanMusicId)
                        }
                    }
                    if (currentKey.isNotEmpty()) put("musickey", currentKey)
                    put("onlyNeedAccessToken", 0)
                    put("forceRefreshToken", if (currentRefreshToken.isNotEmpty()) 0 else 1)
                    put("appid", 100497308)
                }
            val payload =
                buildJsonObject {
                    put(
                        "comm",
                        buildJsonObject {
                            put("ct", 19)
                            put("cv", 1)
                            put("tmeLoginType", "1")
                        },
                    )
                    put(
                        "login",
                        buildJsonObject {
                            put("module", "QQConnectLogin.LoginServer")
                            put("method", "QQLogin")
                            put("param", paramObj)
                        },
                    )
                }.toString()

            val request =
                Request
                    .Builder()
                    .url(url)
                    .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Referer", "https://y.qq.com/")
                    .header("Origin", "https://y.qq.com")
                    .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = resp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val loginObj = jsonElement["login"]?.jsonObject ?: return@withContext null
                if (loginObj["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() != 0) return@withContext null
                val loginData = loginObj["data"]?.jsonObject ?: return@withContext null

                val newMusicKey = loginData["musickey"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
                if (newMusicKey.isEmpty()) return@withContext null

                val updatedCookies = creds.cookies.toMutableMap()
                updatedCookies["musickey"] = newMusicKey
                updatedCookies["qm_keyst"] = newMusicKey
                updatedCookies["qqmusic_key"] = newMusicKey
                loginData["openid"]?.jsonPrimitive?.contentOrNull?.let { updatedCookies["psrf_qqopenid"] = it }
                loginData["access_token"]?.jsonPrimitive?.contentOrNull?.let { updatedCookies["psrf_qqaccess_token"] = it }
                val newRefreshToken = loginData["refresh_token"]?.jsonPrimitive?.contentOrNull ?: currentRefreshToken
                if (newRefreshToken.isNotEmpty()) {
                    updatedCookies["refresh_token"] = newRefreshToken
                    updatedCookies["psrf_qqrefresh_token"] = newRefreshToken
                }

                val musicId =
                    loginData["str_musicid"]?.jsonPrimitive?.contentOrNull
                        ?: loginData["musicid"]?.jsonPrimitive?.contentOrNull
                        ?: creds.uin

                creds.copy(
                    uin = musicId.ifBlank { creds.uin },
                    musicKey = newMusicKey,
                    cookies = updatedCookies.toMap(),
                    updateTime = System.currentTimeMillis(),
                    isRevoked = false,
                )
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("LoginApiService", "refreshQQPlaybackCredentials exception", e)
            null
        }
    }

/**
 * 使用当前已有的 musickey 与 uin 申请 90 天凭据续期。
 *
 * @param musicId 用户识别标识（musicid 或 uin）
 * @param musicKey 当前生效的旧 musickey
 * @return 刷新并更新成功返回 `true`；失败返回 `false`
 */
internal suspend fun LoginApiService.refreshByExistingMusicKeyImpl(
    musicId: String,
    musicKey: String,
): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val cleanUin = musicId.trimStart('o')
            val url = "https://u.y.qq.com/cgi-bin/musicu.fcg"
            val payload =
                """{"comm":{"ct":11,"cv":14090008,"v":14090008,"platform":"android"},"login":{"module":"QQConnectLogin.LoginServer","method":"QQLogin","param":{"musicid":"$cleanUin","musickey":"$musicKey","expired_in":7776000}}}"""

            val requestBuilder =
                Request
                    .Builder()
                    .url(url)
                    .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                    .header("User-Agent", "QQMusic 14090008(android 14)")

            val cookieHeader = UserSession.getCookieHeader()
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(requestBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val json = resp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val loginObj = jsonElement["login"]?.jsonObject ?: return@withContext false
                val code = loginObj["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1
                if (code != 0) return@withContext false
                val loginData = loginObj["data"]?.jsonObject ?: return@withContext false

                val newMusicKey = loginData["musickey"]?.jsonPrimitive?.contentOrNull ?: ""
                if (newMusicKey.isEmpty()) return@withContext false

                val returnedMusicId =
                    loginData["str_musicid"]?.jsonPrimitive?.contentOrNull
                        ?: loginData["musicid"]?.jsonPrimitive?.contentOrNull
                        ?: musicId
                val newOpenid = loginData["openid"]?.jsonPrimitive?.contentOrNull
                val newAccessToken = loginData["access_token"]?.jsonPrimitive?.contentOrNull
                val unionid = loginData["unionid"]?.jsonPrimitive?.contentOrNull

                val cookies = UserSession.profile.cookies.toMutableMap()
                if (returnedMusicId.isNotEmpty()) {
                    cookies["musicid"] = returnedMusicId
                    cookies["uin"] = returnedMusicId
                    cookies["qqmusic_uin"] = returnedMusicId
                }
                cookies["qqmusic_key"] = newMusicKey
                cookies["qm_keyst"] = newMusicKey
                cookies["musickey"] = newMusicKey
                cookies["qqmusic_version"] = "17"
                cookies["qqmusic_miniversion"] = "70"
                if (cookies["tmeLoginType"].isNullOrEmpty()) cookies["tmeLoginType"] = "2"
                if (!newOpenid.isNullOrEmpty()) cookies["psrf_qqopenid"] = newOpenid
                if (!newAccessToken.isNullOrEmpty()) cookies["psrf_qqaccess_token"] = newAccessToken
                if (!unionid.isNullOrEmpty()) cookies["psrf_qqunionid"] = unionid
                LoginApiService.applyLoginMetadataCookies(
                    cookies,
                    loginData,
                    loginType = cookies["tmeLoginType"]?.toIntOrNull() ?: 2,
                )

                if (!UserSession.isLoggedIn || UserSession.profile.uin != musicId) {
                    return@withContext false
                }
                UserSession.update(
                    uin = returnedMusicId.ifEmpty { UserSession.profile.uin },
                    nick = UserSession.profile.nick,
                    musicKey = newMusicKey,
                    cookies = cookies,
                    avatarUrl = UserSession.profile.avatarUrl,
                    isVip = UserSession.profile.isVip,
                )
                true
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("LoginApiService", "refreshByExistingMusicKey exception", e)
            false
        }
    }

/**
 * 为独立的 PlaybackCredentials 凭据使用当前已有的 musickey 与 uin 申请 90 天凭据续期。
 *
 * @param creds 待续签的播放凭据
 * @param musicId 用户识别标识（musicid 或 uin）
 * @param musicKey 当前生效的旧 musickey
 * @return 续签成功后的新凭据，失败时返回 null
 */
internal suspend fun LoginApiService.refreshByExistingMusicPlaybackCredentials(
    creds: PlaybackCredentials,
    musicId: String,
    musicKey: String,
): PlaybackCredentials? =
    withContext(Dispatchers.IO) {
        try {
            val cleanUin = musicId.trimStart('o')
            val url = "https://u.y.qq.com/cgi-bin/musicu.fcg"
            val payload =
                """{"comm":{"ct":11,"cv":14090008,"v":14090008,"platform":"android"},"login":{"module":"QQConnectLogin.LoginServer","method":"QQLogin","param":{"musicid":"$cleanUin","musickey":"$musicKey","expired_in":7776000}}}"""

            val requestBuilder =
                Request
                    .Builder()
                    .url(url)
                    .post(payload.toRequestBody(LoginApiService.JSON_TYPE))
                    .header("User-Agent", "QQMusic 14090008(android 14)")

            val cookieHeader = creds.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            if (cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(requestBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = resp.body.string()
                val jsonElement = Json.parseToJsonElement(json).jsonObject
                val loginObj = jsonElement["login"]?.jsonObject ?: return@withContext null
                val code = loginObj["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1
                if (code != 0) return@withContext null
                val loginData = loginObj["data"]?.jsonObject ?: return@withContext null

                val newMusicKey = loginData["musickey"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
                if (newMusicKey.isEmpty()) return@withContext null

                val returnedMusicId =
                    loginData["str_musicid"]?.jsonPrimitive?.contentOrNull
                        ?: loginData["musicid"]?.jsonPrimitive?.contentOrNull
                        ?: creds.uin

                val updatedCookies = creds.cookies.toMutableMap()
                if (returnedMusicId.isNotBlank()) {
                    updatedCookies["musicid"] = returnedMusicId
                    updatedCookies["uin"] = returnedMusicId
                    updatedCookies["qqmusic_uin"] = returnedMusicId
                }
                updatedCookies["musickey"] = newMusicKey
                updatedCookies["qm_keyst"] = newMusicKey
                updatedCookies["qqmusic_key"] = newMusicKey
                loginData["openid"]?.jsonPrimitive?.contentOrNull?.let { updatedCookies["psrf_qqopenid"] = it }
                loginData["access_token"]?.jsonPrimitive?.contentOrNull?.let { updatedCookies["psrf_qqaccess_token"] = it }

                creds.copy(
                    uin = returnedMusicId.ifBlank { creds.uin },
                    musicKey = newMusicKey,
                    cookies = updatedCookies.toMap(),
                    updateTime = System.currentTimeMillis(),
                    isRevoked = false,
                )
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ApiLogger.w("LoginApiService", "refreshByExistingMusicPlaybackCredentials exception", e)
            null
        }
    }
