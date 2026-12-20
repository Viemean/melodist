package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.AudioQualityTier
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.zip.GZIPOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/**
 * 听歌时长上报所依赖的物理设备指纹数据。
 *
 * @property model 物理设备型号
 * @property osVersion 操作系统主版本号
 * @property sdkInt 系统 SDK API Level
 * @property androidId 系统唯一设备标识
 * @property openUdid 基于系统标识派生的设备指纹
 */
data class DeviceReportInfo(
    val model: String,
    val osVersion: String,
    val sdkInt: Int,
    val androidId: String,
    val openUdid: String,
)

/**
 * `string27` 播放场景统计快照，字段名对齐官方 `PlayerDurationStatisticHelper.a`。
 */
data class PlayReportScene(
    val screenOn: Boolean = true,
    val appIn: Boolean = true,
    val appTimeSec: Long = 0L,
    val playPageTimeSec: Long = 0L,
)

internal const val PLAY_STREAM_REPORT_URL = "https://stat6.y.qq.com/android/fcgi-bin/imusic_tj"
internal const val MAX_PLAY_REPORT_RESPONSE_BYTES = 64 * 1024
private const val PLAY_REPORT_ZLIB_HEADER_LEN = 5
private const val TIMEKEY_SALT = "gk2\$Lh-&l4#!4iow"
private val SID_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneId.systemDefault())

/**
 * 上报单曲播放时长流水。
 *
 * @param songId 歌曲数字标识
 * @param durationMs 单曲总时长（毫秒）
 * @param playTimeMs 本次有效播放时长（毫秒）
 * @param deviceInfo 设备指纹信息
 * @param optime 上报基准时间戳（秒），默认当前系统时间
 * @param songMid 歌曲 MID，用于匹配已缓存的真实 `vkey`
 * @param coSingers 歌曲歌手原名列表，按官方格式以英文逗号拼接写入 `co_singer`
 * @param scene 播放场景统计快照，非空时 Base64 编码写入 `string27`
 * @return 服务端返回 `code == 0` 时返回 `true`
 */
suspend fun MusicApiService.reportPlayStream(
    songId: Long,
    durationMs: Long,
    playTimeMs: Long,
    deviceInfo: DeviceReportInfo,
    optime: Long = System.currentTimeMillis() / 1000,
    songMid: String = "",
    singerId: Long = 0L,
    coSingers: List<String> = emptyList(),
    playMode: Int = 1,
    repeatTimes: Int = 0,
    playSpeed: Float = 1.0f,
    listenTogether: Boolean = false,
    qualityTier: AudioQualityTier? = null,
    scene: PlayReportScene? = null,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext false
        if (songId <= 0L) return@withContext false

        val safeDurationMs = durationMs.coerceAtLeast(0L)
        val rawPlayMs = playTimeMs.coerceAtLeast(0L)
        val effectivePlayMs = if (safeDurationMs > 0L) minOf(rawPlayMs, safeDurationMs) else rawPlayMs
        if (effectivePlayMs < 5_000L) return@withContext false

        val effectivePlaySec = (effectivePlayMs + 500L) / 1000L
        val effectiveDurationMs = if (safeDurationMs > 0L) maxOf(safeDurationMs, effectivePlayMs) else effectivePlayMs
        val uin = getEffectiveUin()
        val authst = getEffectiveAuthst()
        if (uin.isBlank()) return@withContext false

        val cookies = UserSession.profile.cookies
        val openid = cookies["psrf_qqopenid"] ?: cookies["openid"] ?: ""
        val accessToken = cookies["psrf_qqaccess_token"] ?: cookies["access_token"] ?: ""
        val vkey = resolvePlayReportVkey(songMid)

        val xml =
            buildPlayStreamXml(
                songId = songId,
                durationMs = effectiveDurationMs,
                playTimeSec = effectivePlaySec,
                playTimeMs = effectivePlayMs,
                deviceInfo = deviceInfo,
                uin = uin,
                authst = authst,
                openid = openid,
                accessToken = accessToken,
                optime = optime,
                vkey = vkey,
                singerId = singerId,
                coSingers = coSingers,
                playMode = playMode,
                repeatTimes = repeatTimes,
                playSpeed = playSpeed,
                listenTogether = listenTogether,
                qualityTier = qualityTier,
                scene = scene,
            )

        try {
            val compressedBytes = compressGzip(xml.toByteArray(Charsets.UTF_8))
            val mediaType = "application/x-www-form-urlencoded".toMediaType()
            val requestBody = compressedBytes.toRequestBody(mediaType)

            val request =
                Request
                    .Builder()
                    .url(PLAY_STREAM_REPORT_URL)
                    .post(requestBody)
                    .header("User-Agent", "QQMusic 12030508(android ${deviceInfo.osVersion})")
                    .header("Host", "stat6.y.qq.com")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Content-Encoding", "gzip")
                    .header("Connection", "Keep-Alive")
                    .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    ApiLogger.w("MusicApiPlayStream", "reportPlayStream http error: code=${response.code}, songId=$songId")
                    return@use false
                }
                val bytes = readBoundedBytes(response.body.byteStream(), MAX_PLAY_REPORT_RESPONSE_BYTES)
                if (bytes == null) {
                    ApiLogger.w("MusicApiPlayStream", "reportPlayStream response exceeded limit: songId=$songId")
                    return@use false
                }
                decodePlayReportResponse(bytes, songId)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlayStream", "reportPlayStream failed: songId=$songId, playTime=$effectivePlaySec", e)
            false
        }
    }

internal fun buildPlayStreamXml(
    songId: Long,
    durationMs: Long,
    playTimeSec: Long,
    deviceInfo: DeviceReportInfo,
    uin: String,
    authst: String,
    playTimeMs: Long = playTimeSec.coerceAtLeast(0L) * 1000L,
    openid: String = "",
    accessToken: String = "",
    optime: Long = System.currentTimeMillis() / 1000,
    v4ip: String = resolveLocalIpv4Address(),
    vkey: String = "",
    singerId: Long = 0L,
    coSingers: List<String> = emptyList(),
    playMode: Int = 1,
    repeatTimes: Int = 0,
    playSpeed: Float = 1.0f,
    listenTogether: Boolean = false,
    qualityTier: AudioQualityTier? = null,
    scene: PlayReportScene? = null,
    loginType: Int =
        if (UserSession.isLoggedIn) {
            UserSession.loginType
        } else if (authst.startsWith("W_X")) {
            1
        } else {
            2
        },
): String {
    val timeKey = computeTimeKey(optime, playTimeSec, uin)
    val effectiveSingerId = singerId.coerceAtLeast(0L)
    val coSingerStr =
        coSingers
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",")
    val formattedSpeed =
        String.format(Locale.US, "%.2f", playSpeed.coerceAtLeast(0.25f)).trimEnd('0').let {
            if (it.endsWith('.')) "${it}0" else it
        }
    val listenTogetherFlag = if (listenTogether) 1 else 0
    val (fileTypeCode, musicQualityCode) = mapQualityTierToReportCodes(qualityTier)
    val musicQualityAttr = if (musicQualityCode > 0) " music_quality=\"$musicQualityCode\"" else ""
    val string27Attr = scene?.let { " string27=\"${encodePlayReportScene(it)}\"" }.orEmpty()

    val uidDigits = deriveNumericUid(deviceInfo.openUdid)
    val sid = SID_FORMATTER.format(Instant.ofEpochSecond(optime)) + uidDigits
    val traceid = "11_${deriveTraceNumber(deviceInfo.openUdid, optime)}_$optime"
    val tid = deriveNumeric19(deviceInfo.openUdid)
    val taid = deriveHex88(deviceInfo.openUdid)

    val eOpenUdid = escapeXml(deviceInfo.openUdid)
    val eOsVersion = escapeXml(deviceInfo.osVersion)
    val eAndroidId = escapeXml(deviceInfo.androidId)
    val eModel = escapeXml(deviceInfo.model)
    val eV4ip = escapeXml(v4ip)
    val eUin = escapeXml(uin)
    val eAuthst = escapeXml(authst)
    val eOpenid = escapeXml(openid)
    val eAccessToken = escapeXml(accessToken)
    val eVkey = escapeXml(vkey)
    val eCoSinger = escapeXml(coSingerStr)

    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
        "<root>" +
        "<OpenUDID>$eOpenUdid</OpenUDID>" +
        "<udid>$eOpenUdid</udid>" +
        "<ct>11</ct><cv>12030508</cv><v>12030508</v>" +
        "<chid>74648</chid><os_ver>$eOsVersion</os_ver>" +
        "<aid>$eAndroidId</aid><phonetype>$eModel</phonetype>" +
        "<devicelevel>${deviceInfo.sdkInt}</devicelevel><newdevicelevel>${deviceInfo.sdkInt}</newdevicelevel>" +
        "<deviceScore>800.0</deviceScore>" +
        "<QIMEI36></QIMEI36>" +
        "<taid>$taid</taid>" +
        "<tmeAppID>qqmusic</tmeAppID><tid>$tid</tid>" +
        "<modeSwitch>6</modeSwitch><teenMode>0</teenMode>" +
        "<uid>$uidDigits</uid><sid>$sid</sid>" +
        "<OpenUDID2>$eOpenUdid</OpenUDID2>" +
        "<ui_mode>1</ui_mode><nettype>1030</nettype>" +
        "<tmeLoginType>$loginType</tmeLoginType><tmeLoginMethod>2</tmeLoginMethod>" +
        "<fPersonality>0</fPersonality><wid>$uidDigits</wid>" +
        "<v4ip>$eV4ip</v4ip>" +
        "<qq>$eUin</qq>" +
        "<authst>$eAuthst</authst>" +
        "<psrf_qqopenid>$eOpenid</psrf_qqopenid>" +
        "<psrf_access_token_expiresAt>0</psrf_access_token_expiresAt>" +
        "<psrf_qqaccess_token>$eAccessToken</psrf_qqaccess_token>" +
        "<hotfix>100000000</hotfix>" +
        "<traceid>$traceid</traceid>" +
        "<cid>228</cid>" +
        "<item cmd=\"1\" optime=\"$optime\" nettype=\"1030\" QQ=\"$eUin\" uid=\"$uidDigits\" " +
        "os=\"$eOsVersion\" model=\"$eModel\" version=\"12.3.5.8\" " +
        "songtype=\"1\" playtype=\"4\" from=\"1,132,151,\" dts=\"0\" openstore=\"0\" " +
        "crytype=\"5\" paytype=\"3\" desktoplyric=\"0\" playdevice=\"0\" playlist_mode=\"0\" " +
        "outdev=\"0\" url=\"26\" playmode=\"$playMode\" repeat_times=\"${repeatTimes.coerceAtLeast(0)}\" cdn=\"\" cdnip=\"\" " +
        "hasFirstBuffer=\"1\" hijackflag=\"0\" filetype=\"$fileTypeCode\"$musicQualityAttr err=\"0\" size=\"0\" " +
        "time=\"$playTimeSec\" retry=\"0\" issoftdecode=\"1\" component_type=\"2\" " +
        "bandwidth_policy=\"0\" secondCacheCount=\"0\" wait_time=\"0\" player_retry=\"0\" " +
        "audiotime=\"$durationMs\" timekey=\"$timeKey\" vkey=\"$eVkey\" " +
        "play_duration_mi=\"$playTimeMs\" play_speed=\"$formattedSpeed\" vip_level=\"65552\" " +
        "audio_effect=\"0:0\"$string27Attr songid=\"$songId\" singerid=\"$effectiveSingerId\" " +
        "co_singer=\"$eCoSinger\" listen_together=\"$listenTogetherFlag\" fversion=\"0\"/>" +
        "</root>"
}

internal fun encodePlayReportScene(scene: PlayReportScene): String {
    val json =
        buildJsonObject {
            put("screen_on", if (scene.screenOn) 1 else 0)
            put("app_in", if (scene.appIn) 1 else 0)
            put("app_time", scene.appTimeSec.coerceAtLeast(0L))
            put("playpage_time", scene.playPageTimeSec.coerceAtLeast(0L))
        }.toString()
    return Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
}

internal fun decodePlayReportResponse(
    body: ByteArray,
    songId: Long = 0L,
): Boolean {
    if (body.isEmpty()) {
        ApiLogger.w("MusicApiPlayStream", "reportPlayStream empty response: songId=$songId")
        return false
    }
    val payloadBytes =
        if (body.size > PLAY_REPORT_ZLIB_HEADER_LEN &&
            (0 until PLAY_REPORT_ZLIB_HEADER_LEN).all { body[it] == 0.toByte() }
        ) {
            try {
                InflaterInputStream(
                    ByteArrayInputStream(body, PLAY_REPORT_ZLIB_HEADER_LEN, body.size - PLAY_REPORT_ZLIB_HEADER_LEN),
                ).use { stream ->
                    readBoundedBytes(stream, MAX_PLAY_REPORT_RESPONSE_BYTES)
                }
            } catch (e: Exception) {
                ApiLogger.w("MusicApiPlayStream", "reportPlayStream zlib decode failed: songId=$songId", e)
                return false
            } ?: run {
                ApiLogger.w("MusicApiPlayStream", "reportPlayStream decompressed response exceeded limit: songId=$songId")
                return false
            }
        } else if (body.first() == '{'.code.toByte()) {
            body
        } else {
            ApiLogger.w("MusicApiPlayStream", "reportPlayStream unexpected response format: songId=$songId, size=${body.size}")
            return false
        }

    return try {
        val obj = Json.parseToJsonElement(payloadBytes.toString(Charsets.UTF_8)).jsonObject
        val code = obj["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code == 0) {
            true
        } else {
            val msg =
                obj["msg"]?.jsonPrimitive?.contentOrNull
                    ?: obj["errmsg"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
            ApiLogger.w("MusicApiPlayStream", "reportPlayStream rejected: songId=$songId, code=$code, msg=$msg")
            false
        }
    } catch (e: Exception) {
        ApiLogger.w("MusicApiPlayStream", "reportPlayStream json parse failed: songId=$songId", e)
        false
    }
}

private fun readBoundedBytes(
    stream: java.io.InputStream,
    maxBytes: Int,
): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

private fun escapeXml(value: String): String {
    if (value.isEmpty()) return value
    val sb = StringBuilder(value.length)
    for (ch in value) {
        when (ch) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&apos;")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

internal fun mapQualityTierToReportCodes(tier: AudioQualityTier?): Pair<Int, Int> =
    when (tier) {
        AudioQualityTier.Master -> 17 to 5500
        AudioQualityTier.Atmos -> 16 to 5000
        AudioQualityTier.Premium -> 15 to 4500
        AudioQualityTier.Dolby -> 14 to 4000
        AudioQualityTier.DtsX -> 16 to 3000
        AudioQualityTier.HiRes -> 8 to 2400
        AudioQualityTier.SQ -> 7 to 700
        AudioQualityTier.HQ -> 5 to 320
        AudioQualityTier.Standard -> 2 to 128
        null -> 4 to 0
    }

internal fun computeTimeKey(
    optime: Long,
    timeSec: Long,
    uin: String,
): String {
    val raw = "${optime}${timeSec}${uin}$TIMEKEY_SALT"
    return md5Hex(raw).uppercase()
}

internal fun md5Hex(input: String): String {
    val md = MessageDigest.getInstance("MD5")
    val digest = md.digest(input.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

internal fun compressGzip(data: ByteArray): ByteArray {
    val bos = ByteArrayOutputStream()
    GZIPOutputStream(bos).use { gzip ->
        gzip.write(data)
    }
    return bos.toByteArray()
}

private fun deriveNumericUid(openUdid: String): String {
    val hash = abs(openUdid.hashCode().toLong())
    return hash.toString().padStart(10, '0').take(10)
}

private fun deriveTraceNumber(
    openUdid: String,
    optime: Long,
): String {
    val combined = "$openUdid:$optime"
    val hash = abs(combined.hashCode().toLong())
    return hash.toString().padStart(11, '0').take(11)
}

private fun deriveNumeric19(openUdid: String): String {
    val h1 = abs(openUdid.hashCode().toLong()).toString().padStart(10, '0').take(10)
    val h2 = abs(openUdid.reversed().hashCode().toLong()).toString().padStart(9, '0').take(9)
    return "$h1$h2"
}

private fun deriveHex88(openUdid: String): String {
    val part1 = md5Hex("${openUdid}_p1")
    val part2 = md5Hex("${openUdid}_p2")
    val part3 = md5Hex("${openUdid}_p3").take(24)
    return "$part1$part2$part3"
}

internal fun resolveLocalIpv4Address(): String {
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "192.168.1.100"
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (!addr.isLoopbackAddress && addr is Inet4Address) {
                    val host = addr.hostAddress
                    if (!host.isNullOrBlank() && host != "127.0.0.1") {
                        return host
                    }
                }
            }
        }
    } catch (e: Exception) {
        ApiLogger.w("MusicApiPlayStream", "Failed to resolve local IPv4 address", e)
    }
    return "192.168.1.100"
}
