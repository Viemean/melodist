package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.AudioQualityTier
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPOutputStream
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

internal const val PLAY_STREAM_REPORT_URL = "https://stat6.y.qq.com/android/fcgi-bin/imusic_tj"
private const val TIMEKEY_SALT = "gk2\$Lh-&l4#!4iow"
private val SID_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneId.systemDefault())

/**
 * 上报单曲播放时长流水。
 *
 * @param songId 歌曲数字标识
 * @param durationSec 单曲总时长（秒）
 * @param playTimeSec 本次有效播放时长（秒）
 * @param deviceInfo 设备指纹信息
 * @param optime 上报基准时间戳（秒），默认当前系统时间
 * @return 是否上报成功
 */
suspend fun MusicApiService.reportPlayStream(
    songId: Long,
    durationSec: Long,
    playTimeSec: Long,
    deviceInfo: DeviceReportInfo,
    optime: Long = System.currentTimeMillis() / 1000,
    singerId: Long = 0L,
    coSingerIds: List<Long> = emptyList(),
    playMode: Int = 1,
    repeatTimes: Int = 0,
    playSpeed: Float = 1.0f,
    listenTogether: Boolean = false,
    qualityTier: AudioQualityTier? = null,
): Boolean =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext false
        if (songId <= 0L || playTimeSec < 5L) return@withContext false

        val effectivePlaySec = if (durationSec > 0L) minOf(playTimeSec, durationSec) else playTimeSec
        if (effectivePlaySec < 5L) return@withContext false

        val effectiveDuration = if (durationSec > 0L) maxOf(durationSec, effectivePlaySec) else effectivePlaySec
        val uin = getEffectiveUin()
        val authst = getEffectiveAuthst()
        if (uin.isBlank()) return@withContext false

        val cookies = UserSession.profile.cookies
        val openid = cookies["psrf_qqopenid"] ?: cookies["openid"] ?: ""
        val accessToken = cookies["psrf_qqaccess_token"] ?: cookies["access_token"] ?: ""

        val xml =
            buildPlayStreamXml(
                songId = songId,
                durationSec = effectiveDuration,
                playTimeSec = effectivePlaySec,
                deviceInfo = deviceInfo,
                uin = uin,
                authst = authst,
                openid = openid,
                accessToken = accessToken,
                optime = optime,
                singerId = singerId,
                coSingerIds = coSingerIds,
                playMode = playMode,
                repeatTimes = repeatTimes,
                playSpeed = playSpeed,
                listenTogether = listenTogether,
                qualityTier = qualityTier,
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
                response.isSuccessful
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlayStream", "reportPlayStream failed: songId=$songId, playTime=$playTimeSec", e)
            false
        }
    }

internal fun buildPlayStreamXml(
    songId: Long,
    durationSec: Long,
    playTimeSec: Long,
    deviceInfo: DeviceReportInfo,
    uin: String,
    authst: String,
    openid: String = "",
    accessToken: String = "",
    optime: Long = System.currentTimeMillis() / 1000,
    v4ip: String = resolveLocalIpv4Address(),
    singerId: Long = 0L,
    coSingerIds: List<Long> = emptyList(),
    playMode: Int = 1,
    repeatTimes: Int = 0,
    playSpeed: Float = 1.0f,
    listenTogether: Boolean = false,
    qualityTier: AudioQualityTier? = null,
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
    val playTimeMs = playTimeSec * 1000L
    val effectiveSingerId = singerId.coerceAtLeast(0L)
    val coSingerStr = coSingerIds.filter { it > 0L && it != effectiveSingerId }.distinct().joinToString(",")
    val formattedSpeed =
        String.format(Locale.US, "%.2f", playSpeed.coerceAtLeast(0.25f)).trimEnd('0').let {
            if (it.endsWith('.')) "${it}0" else it
        }
    val listenTogetherFlag = if (listenTogether) 1 else 0
    val (fileTypeCode, musicQualityCode) = mapQualityTierToReportCodes(qualityTier)
    val musicQualityAttr = if (musicQualityCode > 0) " music_quality=\"$musicQualityCode\"" else ""

    val uidDigits = deriveNumericUid(deviceInfo.openUdid)
    val sid = SID_FORMATTER.format(Instant.ofEpochSecond(optime)) + uidDigits
    val traceid = "11_${deriveTraceNumber(deviceInfo.openUdid, optime)}_$optime"
    val vkey = deriveHex32(deviceInfo.openUdid, optime)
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
        "audiotime=\"$durationSec\" timekey=\"$timeKey\" vkey=\"$vkey\" " +
        "play_duration_mi=\"$playTimeMs\" play_speed=\"$formattedSpeed\" vip_level=\"65552\" " +
        "audio_effect=\"0:0\" songid=\"$songId\" singerid=\"$effectiveSingerId\" " +
        "co_singer=\"$coSingerStr\" listen_together=\"$listenTogetherFlag\" fversion=\"0\"/>" +
        "</root>"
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

private fun deriveHex32(
    openUdid: String,
    optime: Long,
): String = md5Hex("$openUdid:$optime")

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
