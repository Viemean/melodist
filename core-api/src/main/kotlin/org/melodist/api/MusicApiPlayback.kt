package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Request
import org.melodist.model.AudioQualityTier
import org.melodist.model.QualityOption

/**
 * 歌曲多音质并发探测与直链解析扩展
 */
suspend fun MusicApiService.probeSongQualities(
    songMid: String,
    mediaMid: String = "",
): List<QualityOption> = probeSongQualitiesInternal(songMid, mediaMid, canRetryWithRenew = true)

private suspend fun MusicApiService.probeSongQualitiesInternal(
    songMid: String,
    mediaMid: String = "",
    canRetryWithRenew: Boolean = true,
): List<QualityOption> =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank()) return@withContext emptyList()
        if (!PlaybackCredentialsManager.hasCustomCredentials) {
            ensureMusicKeySafe()
        }

        val targetMediaMid = mediaMid.ifBlank { songMid }
        val uin = PlaybackCredentialsManager.getActiveUin()
        val authst = PlaybackCredentialsManager.getActiveAuthst()
        val cookieHeader = PlaybackCredentialsManager.getActiveCookieHeader()
        val (activeRequests, dolbyCandidates) = buildActiveQualityRequests()

        val sb = StringBuilder(1536)
        sb.append("""{"comm":{"uin":"$uin","format":"json","ct":28,"cv":1,"authst":"$authst"}""")
        sb.append(""", "songinfo":{"module":"music.pf_song_detail_svr","method":"get_song_detail_yqq","param":{"song_mid":"$songMid"}}""")

        for (req in activeRequests) {
            val key = req.first
            val prefix = req.third.first
            val ext = req.third.second
            sb.append(
                """, "$key":{"module":"vkey.GetVkeyServer","method":"CgiGetVkey","param":{"guid":"10000","songmid":["$songMid"],"songtype":[0],"uin":"$uin","loginflag":1,"platform":"20","filename":["$prefix$targetMediaMid$ext"]}}""",
            )
        }
        sb.append("}")

        try {
            val respJson = postGateway(sb.toString(), customCookieHeader = cookieHeader)
            val root = Json.parseToJsonElement(respJson).jsonObject

            val trackInfo =
                root["songinfo"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("track_info")
                    ?.jsonObject
            val interval = trackInfo?.get("interval")?.jsonPrimitive?.longOrNull ?: 0L
            val fileObj = trackInfo?.get("file")?.jsonObject

            val sizeMap = mutableMapOf<AudioQualityTier, Long>()
            var hiresSample = 0
            var hiresBitdepth = 0
            var flacSize = 0L
            var dolbySize = 0L
            if (fileObj != null) {
                val sizeNew = fileObj["size_new"]?.jsonArray
                val masterSize = sizeNew?.getOrNull(0)?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Master] = masterSize
                sizeMap[AudioQualityTier.Premium] = sizeNew?.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Atmos] = sizeNew?.getOrNull(2)?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.DtsX] = sizeNew?.getOrNull(9)?.jsonPrimitive?.longOrNull ?: 0L

                dolbySize = fileObj["size_dolby"]?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Dolby] = dolbySize

                val hiresRaw =
                    fileObj["size_hires"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
                        ?: fileObj["size_96flac"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
                        ?: fileObj["size_24bit"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
                        ?: 0L
                flacSize = fileObj["size_flac"]?.jsonPrimitive?.longOrNull ?: 0L
                hiresSample = fileObj["hires_sample"]?.jsonPrimitive?.intOrNull ?: 0
                hiresBitdepth = fileObj["hires_bitdepth"]?.jsonPrimitive?.intOrNull ?: 0

                val isTrueHiRes = hiresRaw > 0L || hiresSample > 48000 || hiresBitdepth > 16
                sizeMap[AudioQualityTier.HiRes] =
                    if (isTrueHiRes) {
                        if (hiresRaw > 0L) hiresRaw else flacSize
                    } else {
                        0L
                    }
                sizeMap[AudioQualityTier.SQ] = flacSize
                sizeMap[AudioQualityTier.HQ] = fileObj["size_320mp3"]?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Standard] = fileObj["size_128mp3"]?.jsonPrimitive?.longOrNull ?: 0L
            }

            val resultList = mutableListOf<QualityOption>()
            var dolbyProcessed = false
            for (req in activeRequests) {
                val key = req.first
                val tier = req.second
                val prefix = req.third.first
                if (tier == AudioQualityTier.Dolby) {
                    if (dolbyProcessed) continue
                    dolbyProcessed = true
                    val resolvedDolby =
                        if (dolbySize > 0L) {
                            resolveFirstReachableDolbyUrl(root, dolbyCandidates)
                        } else {
                            null
                        }
                    val playUrl = resolvedDolby?.first
                    val isAvailable = dolbySize > 0L && playUrl != null
                    val resolvedSize = resolvedDolby?.second?.takeIf { it > 0L } ?: dolbySize
                    val bitrate =
                        if (resolvedSize > 0L && interval > 0L) {
                            "${Math.round((resolvedSize * 8.0) / interval / 1000.0)}kbps"
                        } else {
                            ""
                        }
                    resultList.add(
                        QualityOption(
                            tier = AudioQualityTier.Dolby,
                            format = "MP4",
                            bitrate = bitrate,
                            sizeBytes = resolvedSize,
                            isAvailable = isAvailable,
                            playUrl = playUrl,
                        ),
                    )
                    continue
                }

                val candidateUrl = extractValidVkeyUrl(root, key, prefix)
                val reqData = root[key]?.jsonObject?.get("data")?.jsonObject
                val purl =
                    reqData
                        ?.get("midurlinfo")
                        ?.jsonArray
                        ?.firstOrNull()
                        ?.jsonObject
                        ?.get("purl")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()

                val fileSize = sizeMap[tier] ?: 0L
                val hasValidUrl = candidateUrl != null
                val isAvailable =
                    if (tier == AudioQualityTier.DtsX) {
                        (sizeMap[AudioQualityTier.DtsX] ?: 0L) > 0L && hasValidUrl
                    } else if (fileObj != null) {
                        if (tier == AudioQualityTier.HiRes) {
                            (fileSize > 0L || hiresSample > 48000 || hiresBitdepth > 16) && hasValidUrl
                        } else {
                            fileSize > 0L && hasValidUrl
                        }
                    } else {
                        hasValidUrl
                    }
                val playUrl = if (isAvailable) candidateUrl else null
                val format =
                    if (purl.isNotBlank()) {
                        purl.substringBefore('?').substringAfterLast('.', "").uppercase().ifBlank {
                            req.third.second
                                .removePrefix(".")
                                .uppercase()
                        }
                    } else {
                        req.third.second
                            .removePrefix(".")
                            .uppercase()
                    }

                val isMaster = tier == AudioQualityTier.Master
                val isHiRes = tier == AudioQualityTier.HiRes
                val sampleRateHz =
                    if (isHiRes || isMaster) {
                        if (hiresSample > 0) {
                            hiresSample
                        } else if (isMaster) {
                            96000
                        } else {
                            0
                        }
                    } else {
                        0
                    }
                val bitDepth =
                    if (isHiRes || isMaster) {
                        if (hiresBitdepth > 0) hiresBitdepth else 24
                    } else {
                        0
                    }

                var resolvedSize = sizeMap[tier] ?: 0L
                val needsCorrection =
                    isAvailable &&
                        (
                            (tier == AudioQualityTier.HiRes && (resolvedSize <= 0L || (flacSize > 0L && resolvedSize <= flacSize))) ||
                                resolvedSize <= 0L
                        )

                if (needsCorrection && playUrl != null) {
                    val len = probeHeadContentLength(playUrl)
                    if (len != null && len > 0L) {
                        resolvedSize = len
                    }
                }

                val bitrate =
                    if (sampleRateHz > 0 && bitDepth > 0) {
                        "${sampleRateHz / 1000}kHz/${bitDepth}bit"
                    } else if (resolvedSize > 0L && interval > 0L) {
                        "${Math.round((resolvedSize * 8.0) / interval / 1000.0)}kbps"
                    } else {
                        ""
                    }

                resultList.add(
                    QualityOption(
                        tier = tier,
                        format = format,
                        bitrate = bitrate,
                        sizeBytes = resolvedSize,
                        isAvailable = isAvailable,
                        playUrl = playUrl,
                        sampleRateHz = sampleRateHz,
                        bitDepth = bitDepth,
                    ),
                )
            }

            val hasVipSource = resultList.any { it.tier > AudioQualityTier.HQ && it.sizeBytes > 0 }
            val hasVipUrl = resultList.any { it.tier > AudioQualityTier.HQ && it.isAvailable }
            if (PlaybackCredentialsManager.hasCustomCredentials && hasVipSource && !hasVipUrl) {
                if (canRetryWithRenew && PlaybackCredentialsManager.canRefreshCredentials()) {
                    val current = PlaybackCredentialsManager.currentCredentials
                    if (current != null) {
                        ApiLogger.i("MusicApiPlayback", "probeSongQualities: Custom credentials support refresh, attempting auto-renewal...")
                        val refreshed = LoginApiService().refreshPlaybackCredentials(current)
                        if (refreshed != null) {
                            PlaybackCredentialsManager.setCredentials(refreshed)
                            return@withContext probeSongQualitiesInternal(songMid, mediaMid, canRetryWithRenew = false)
                        }
                    }
                }
                ApiLogger.w("MusicApiPlayback", "probeSongQualities: Custom credentials failed to obtain VIP track URL, marking as revoked.")
                PlaybackCredentialsManager.markCredentialsRevoked()
            }
            if (canRetryWithRenew && UserSession.isLoggedIn && !PlaybackCredentialsManager.hasCustomCredentials) {
                if (hasVipSource && !hasVipUrl) {
                    ApiLogger.i("MusicApiPlayback", "probeSongQualities: VIP track detected without valid URL, attempting token renewal...")
                    val renewed = LoginApiService().forceRefreshMusicKey()
                    if (renewed) {
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                refreshCurrentUserProfile()
                            } catch (e: Exception) {
                                ApiLogger.w("MusicApiPlayback", "Background profile refresh failed during quality probe", e)
                            }
                        }
                        return@withContext probeSongQualitiesInternal(songMid, mediaMid, canRetryWithRenew = false)
                    }
                }
            }

            resultList
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlayback", "probeSongQualities failed: songMid=$songMid", e)
            emptyList()
        }
    }

data class QualityResult(
    val url: String?,
    val tier: AudioQualityTier,
    val badge: String,
)

/**
 * 探测歌曲各音质档位直链并获取最佳可用播放 URL
 */
suspend fun MusicApiService.getPlayUrl(
    songMid: String,
    mediaMid: String = "",
    preferredTier: AudioQualityTier = AudioQualityTier.SQ,
    forceTrial: Boolean = false,
): QualityResult = getPlayUrlInternal(songMid, mediaMid, preferredTier, canRetryWithRenew = true, forceTrial = forceTrial)

private suspend fun MusicApiService.getPlayUrlInternal(
    songMid: String,
    mediaMid: String = "",
    preferredTier: AudioQualityTier = AudioQualityTier.SQ,
    canRetryWithRenew: Boolean = true,
    forceTrial: Boolean = false,
): QualityResult =
    withContext(Dispatchers.IO) {
        if (!PlaybackCredentialsManager.hasCustomCredentials) {
            ensureMusicKeySafe()
        }

        val targetMediaMid = mediaMid.ifBlank { songMid }
        val uin = PlaybackCredentialsManager.getActiveUin()
        val authst = PlaybackCredentialsManager.getActiveAuthst()
        val cookieHeader = PlaybackCredentialsManager.getActiveCookieHeader()

        if (forceTrial) {
            val trialPayload =
                """{"comm":{"uin":"$uin","format":"json","ct":28,"cv":1,"authst":"$authst"}, "req_trial":{"module":"vkey.GetVkeyServer","method":"CgiGetVkey","param":{"guid":"10000","songmid":["$songMid"],"songtype":[0],"uin":"$uin","loginflag":1,"platform":"20","filename":["RS02$targetMediaMid.mp3"]}}}"""
            try {
                val respJson = postGateway(trialPayload, customCookieHeader = cookieHeader)
                val root = Json.parseToJsonElement(respJson).jsonObject
                val reqData = root["req_trial"]?.jsonObject?.get("data")?.jsonObject
                val sips = reqData?.get("sip")?.jsonArray
                val sip =
                    sips
                        ?.firstOrNull()
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val midInfo =
                    reqData
                        ?.get("midurlinfo")
                        ?.jsonArray
                        ?.firstOrNull()
                        ?.jsonObject
                val purl =
                    midInfo
                        ?.get("purl")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val result = midInfo?.get("result")?.jsonPrimitive?.intOrNull ?: -1
                if (result == 0 && purl.isNotBlank() && sip.isNotBlank()) {
                    return@withContext QualityResult(
                        url = sip + purl,
                        tier = AudioQualityTier.Standard,
                        badge = AudioQualityTier.getBadge(AudioQualityTier.Standard),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiPlayback", "Failed to fetch trial play url for $songMid", e)
            }
            return@withContext QualityResult(null, AudioQualityTier.Standard, AudioQualityTier.getBadge(AudioQualityTier.Standard))
        }

        val (activeRequests, dolbyCandidates) = buildActiveQualityRequests()

        val sb = StringBuilder(1536)
        sb.append("""{"comm":{"uin":"$uin","format":"json","ct":28,"cv":1,"authst":"$authst"}""")
        sb.append(
            """, "songinfo":{"module":"music.pf_song_detail_svr","method":"get_song_detail_yqq","param":{"song_mid":"$songMid"}}""",
        )
        for (req in activeRequests) {
            val key = req.first
            val prefix = req.third.first
            val ext = req.third.second
            sb.append(
                """, "$key":{"module":"vkey.GetVkeyServer","method":"CgiGetVkey","param":{"guid":"10000","songmid":["$songMid"],"songtype":[0],"uin":"$uin","loginflag":1,"platform":"20","filename":["$prefix$targetMediaMid$ext"]}}""",
            )
        }
        sb.append("}")

        try {
            val respJson = postGateway(sb.toString(), customCookieHeader = cookieHeader)
            val root = Json.parseToJsonElement(respJson).jsonObject

            val fileObj =
                root["songinfo"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("track_info")
                    ?.jsonObject
                    ?.get("file")
                    ?.jsonObject

            val sizeMap = mutableMapOf<AudioQualityTier, Long>()
            var dolbySize = 0L
            if (fileObj != null) {
                val sizeNew = fileObj["size_new"]?.jsonArray
                val masterSize = sizeNew?.getOrNull(0)?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Master] = masterSize
                sizeMap[AudioQualityTier.Premium] = sizeNew?.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Atmos] = sizeNew?.getOrNull(2)?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.DtsX] = sizeNew?.getOrNull(9)?.jsonPrimitive?.longOrNull ?: 0L
                dolbySize = fileObj["size_dolby"]?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Dolby] = dolbySize
                val hiresRaw =
                    fileObj["size_hires"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
                        ?: fileObj["size_96flac"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
                        ?: fileObj["size_24bit"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
                        ?: 0L
                val flacSize = fileObj["size_flac"]?.jsonPrimitive?.longOrNull ?: 0L
                val hiresSample = fileObj["hires_sample"]?.jsonPrimitive?.intOrNull ?: 0
                val hiresBitdepth = fileObj["hires_bitdepth"]?.jsonPrimitive?.intOrNull ?: 0

                val isTrueHiRes = hiresRaw > 0L || hiresSample > 48000 || hiresBitdepth > 16
                sizeMap[AudioQualityTier.HiRes] =
                    if (isTrueHiRes) {
                        if (hiresRaw > 0L) hiresRaw else flacSize
                    } else {
                        0L
                    }
                sizeMap[AudioQualityTier.SQ] = flacSize
                sizeMap[AudioQualityTier.HQ] = fileObj["size_320mp3"]?.jsonPrimitive?.longOrNull ?: 0L
                sizeMap[AudioQualityTier.Standard] = fileObj["size_128mp3"]?.jsonPrimitive?.longOrNull ?: 0L
            }

            val availableMap = mutableMapOf<AudioQualityTier, String>()
            for (req in activeRequests) {
                val key = req.first
                val tier = req.second
                if (tier == AudioQualityTier.Dolby) continue
                val prefix = req.third.first
                val candidateUrl = extractValidVkeyUrl(root, key, prefix) ?: continue
                val fileSize = sizeMap[tier] ?: 0L
                val isAvailable =
                    if (tier == AudioQualityTier.DtsX) {
                        (sizeMap[AudioQualityTier.DtsX] ?: 0L) > 0L
                    } else if (fileObj != null) {
                        fileSize > 0L
                    } else {
                        true
                    }
                if (isAvailable) {
                    // 彻底过滤 12 声道 Q003 Vorbis 流
                    if (candidateUrl.contains("Q003", ignoreCase = true) || candidateUrl.endsWith(".ogg", ignoreCase = true)) {
                        continue
                    }
                    availableMap[tier] = candidateUrl
                }
            }
            if (dolbyCandidates.isNotEmpty() && dolbySize > 0L &&
                (preferredTier == AudioQualityTier.Dolby || availableMap[preferredTier] == null || availableMap.keys.none { it > AudioQualityTier.HQ })
            ) {
                resolveFirstReachableDolbyUrl(root, dolbyCandidates)?.let { (url, _) ->
                    availableMap[AudioQualityTier.Dolby] = url
                }
            }

            val hasVipSource = sizeMap.any { it.key > AudioQualityTier.HQ && it.value > 0L }
            val hasVipUrl = availableMap.keys.any { it > AudioQualityTier.HQ }
            if (PlaybackCredentialsManager.hasCustomCredentials && hasVipSource && !hasVipUrl) {
                if (canRetryWithRenew && PlaybackCredentialsManager.canRefreshCredentials()) {
                    val current = PlaybackCredentialsManager.currentCredentials
                    if (current != null) {
                        ApiLogger.i("MusicApiPlayback", "getPlayUrl: Custom credentials support refresh, attempting auto-renewal...")
                        val refreshed = LoginApiService().refreshPlaybackCredentials(current)
                        if (refreshed != null) {
                            PlaybackCredentialsManager.setCredentials(refreshed)
                            return@withContext getPlayUrlInternal(songMid, mediaMid, preferredTier, canRetryWithRenew = false)
                        }
                    }
                }
                ApiLogger.w("MusicApiPlayback", "getPlayUrl: Custom credentials failed to obtain VIP track URL, marking as revoked.")
                PlaybackCredentialsManager.markCredentialsRevoked()
            }
            if (canRetryWithRenew && UserSession.isLoggedIn && !PlaybackCredentialsManager.hasCustomCredentials && hasVipSource && !hasVipUrl) {
                ApiLogger.i("MusicApiPlayback", "getPlayUrl: VIP tracks available but no valid VIP URL obtained, attempting token renewal...")
                val refreshed = LoginApiService().forceRefreshMusicKey()
                if (refreshed) {
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            refreshCurrentUserProfile()
                        } catch (e: Exception) {
                            ApiLogger.w("MusicApiPlayback", "Background profile refresh failed during play URL retrieval", e)
                        }
                    }
                    return@withContext getPlayUrlInternal(songMid, mediaMid, preferredTier, canRetryWithRenew = false)
                }
            }

            // 优先检查 preferredTier
            availableMap[preferredTier]?.let { url ->
                return@withContext QualityResult(url, preferredTier, AudioQualityTier.getBadge(preferredTier))
            }

            // 向下音质降级
            val fallbackCandidates =
                when (preferredTier) {
                    AudioQualityTier.Master,
                    AudioQualityTier.Dolby,
                    AudioQualityTier.DtsX,
                    AudioQualityTier.Atmos,
                    AudioQualityTier.Premium,
                    -> {
                        listOf(
                            AudioQualityTier.HiRes,
                            AudioQualityTier.SQ,
                            AudioQualityTier.HQ,
                            AudioQualityTier.Standard,
                        )
                    }

                    AudioQualityTier.HiRes -> {
                        listOf(
                            AudioQualityTier.SQ,
                            AudioQualityTier.HQ,
                            AudioQualityTier.Standard,
                        )
                    }

                    AudioQualityTier.SQ -> {
                        listOf(
                            AudioQualityTier.HQ,
                            AudioQualityTier.Standard,
                        )
                    }

                    AudioQualityTier.HQ -> {
                        listOf(
                            AudioQualityTier.Standard,
                        )
                    }

                    AudioQualityTier.Standard -> {
                        emptyList()
                    }
                }

            for (tier in fallbackCandidates) {
                availableMap[tier]?.let { url ->
                    return@withContext QualityResult(url, tier, AudioQualityTier.getBadge(tier))
                }
            }

            // 兜底保障（若向下候选未命中，则回退到基础可用流）
            val ultimateFallback =
                listOf(
                    AudioQualityTier.Master,
                    AudioQualityTier.Dolby,
                    AudioQualityTier.DtsX,
                    AudioQualityTier.Atmos,
                    AudioQualityTier.Premium,
                    AudioQualityTier.HiRes,
                    AudioQualityTier.SQ,
                    AudioQualityTier.HQ,
                    AudioQualityTier.Standard,
                )
            for (tier in ultimateFallback) {
                availableMap[tier]?.let { url ->
                    return@withContext QualityResult(url, tier, AudioQualityTier.getBadge(tier))
                }
            }

            QualityResult(null, AudioQualityTier.Standard, "无音源")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlayback", "getPlayUrl failed: songMid=$songMid", e)
            QualityResult(null, AudioQualityTier.Standard, "解析失败")
        }
    }

/**
 * 构建当前设备支持的音质探测请求列表，并将杜比档位按端侧解码偏好展开为多前缀候选
 */
private fun buildActiveQualityRequests(): Pair<List<Triple<String, AudioQualityTier, Pair<String, String>>>, List<Pair<String, String>>> {
    val requests = mutableListOf<Triple<String, AudioQualityTier, Pair<String, String>>>()
    val dolbyCandidates = mutableListOf<Pair<String, String>>()

    if (QualityTierFilter.isTierSupported(AudioQualityTier.Master)) {
        requests.add(Triple("req_master", AudioQualityTier.Master, Pair("AI00", ".flac")))
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.Dolby)) {
        val prefixes = QualityTierFilter.dolbyPrefixOrder().ifEmpty { QualityTierFilter.EAC3_JOC_DOLBY_PREFIXES }
        for (prefix in prefixes) {
            val key = "req_dolby_$prefix"
            requests.add(Triple(key, AudioQualityTier.Dolby, Pair(prefix, ".mp4")))
            dolbyCandidates.add(key to prefix)
        }
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.DtsX)) {
        requests.add(Triple("req_dtsx", AudioQualityTier.DtsX, Pair("DT03", ".mp4")))
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.Atmos)) {
        requests.add(Triple("req_atmos", AudioQualityTier.Atmos, Pair("Q001", ".flac")))
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.Premium)) {
        requests.add(Triple("req_premium", AudioQualityTier.Premium, Pair("Q000", ".flac")))
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.HiRes)) {
        requests.add(Triple("req_hires", AudioQualityTier.HiRes, Pair("RS01", ".flac")))
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.SQ)) {
        requests.add(Triple("req_sq", AudioQualityTier.SQ, Pair("F000", ".flac")))
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.HQ)) {
        requests.add(Triple("req_hq", AudioQualityTier.HQ, Pair("M800", ".mp3")))
    }
    if (QualityTierFilter.isTierSupported(AudioQualityTier.Standard)) {
        requests.add(Triple("req_std", AudioQualityTier.Standard, Pair("M500", ".mp3")))
    }
    return requests to dolbyCandidates
}

private fun extractValidVkeyUrl(
    root: JsonObject,
    key: String,
    prefix: String,
): String? {
    val reqData = root[key]?.jsonObject?.get("data")?.jsonObject ?: return null
    val sip =
        reqData["sip"]
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
    val midurlinfo =
        reqData["midurlinfo"]
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonObject
            ?: return null
    val purl = midurlinfo["purl"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val result = midurlinfo["result"]?.jsonPrimitive?.intOrNull ?: 0
    val isValid = purl.length > 5 && sip.isNotEmpty() && result == 0 && purl.contains(prefix, ignoreCase = true)
    return if (isValid) sip + purl else null
}

/**
 * 探测直链的 HTTP 可达性与文件大小；网关对不存在的杜比前缀仍可能返回 purl，需用 HEAD 过滤 404
 */
private fun MusicApiService.probeHeadContentLength(url: String): Long? =
    try {
        val request =
            Request
                .Builder()
                .url(url)
                .head()
                .header("Referer", "https://y.qq.com/")
                .header("User-Agent", "Mozilla/5.0")
                .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.header("Content-Length")?.toLongOrNull() ?: 0L
        }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        ApiLogger.w("MusicApiPlayback", "HEAD probe failed for url", e)
        null
    }

private fun MusicApiService.resolveFirstReachableDolbyUrl(
    root: JsonObject,
    dolbyCandidates: List<Pair<String, String>>,
): Pair<String, Long>? {
    for ((key, prefix) in dolbyCandidates) {
        val url = extractValidVkeyUrl(root, key, prefix) ?: continue
        val contentLength = probeHeadContentLength(url)
        if (contentLength != null) {
            return url to contentLength
        }
    }
    return null
}
