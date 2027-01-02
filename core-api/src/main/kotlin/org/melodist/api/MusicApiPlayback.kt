package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Request
import org.melodist.model.AudioQualityTier
import org.melodist.model.QualityOption
import java.io.IOException

/**
 * 歌曲多音质并发探测与直链解析扩展
 */
suspend fun MusicApiService.probeSongQualities(
    songMid: String,
    mediaMid: String = "",
    preferMp3ForStandard: Boolean = false,
): List<QualityOption> =
    probeSongQualitiesInternal(
        songMid = songMid,
        mediaMid = mediaMid,
        canRetryWithRenew = true,
        preferMp3ForStandard = preferMp3ForStandard,
    )

private suspend fun MusicApiService.probeSongQualitiesInternal(
    songMid: String,
    mediaMid: String = "",
    canRetryWithRenew: Boolean = true,
    preferMp3ForStandard: Boolean = false,
): List<QualityOption> =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank()) return@withContext emptyList()
        if (!PlaybackCredentialsManager.hasCustomCredentials || PlaybackCredentialsManager.isCredentialInvalid()) {
            ensureMusicKeySafe()
        }

        val targetMediaMid = mediaMid.ifBlank { songMid }
        val uin = PlaybackCredentialsManager.getActiveUin()
        val authst = PlaybackCredentialsManager.getActiveAuthst()
        val cookieHeader = PlaybackCredentialsManager.getActiveCookieHeader()
        val (activeRequests, dolbyCandidates) = buildActiveQualityRequests(preferMp3ForStandard = preferMp3ForStandard)

        val sb = StringBuilder(1024)
        sb.append("""{"comm":{"uin":"$uin","format":"json","ct":28,"cv":1,"authst":"$authst"}""")
        sb.append(""", "songinfo":{"module":"music.pf_song_detail_svr","method":"get_song_detail_yqq","param":{"song_mid":"$songMid"}}""")
        sb.append(""", "req_vkey":""")
        sb.append(
            buildBatchVkeyRequestJson(
                songMid = songMid,
                filenames = activeRequests.map { "${it.third.first}$targetMediaMid${it.third.second}" },
                uin = uin,
            ),
        )
        sb.append("}")

        try {
            val respJson = postGateway(sb.toString(), customCookieHeader = cookieHeader)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val vkeyEntries =
                parseBatchVkeyResponse(
                    root = root,
                    reqKey = "req_vkey",
                    expectedPrefixes = activeRequests.map { it.third.first },
                )
            val keyToIndex = activeRequests.mapIndexed { idx, req -> req.first to idx }.toMap()

            val trackInfo =
                root["songinfo"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("track_info")
                    ?.jsonObject
            val interval = trackInfo?.get("interval")?.jsonPrimitive?.longOrNull ?: 0L
            val fileObj = trackInfo?.get("file")?.jsonObject
            val meta = parseTrackQualityMetadata(trackInfo)
            val sizeMap = meta.sizeMap
            val hiresSample = meta.hiresSample
            val hiresBitdepth = meta.hiresBitdepth
            val flacSize = meta.flacSize
            val dolbySize = meta.dolbySize

            // 新版臻品全景声（如含原生空间母带的曲目）常将 size_new[1] 置 0，
            // 改由独立媒体 ID vs[29] 提供 24bit/48kHz 双声道 Q000.flac（大小在 size_new[8]），归入 Premium 档位
            val v3Mid =
                if (QualityTierFilter.isTierSupported(AudioQualityTier.Premium) && meta.usesGalaxyV3StereoFallback) {
                    meta.galaxyV3MediaMid
                } else {
                    null
                }
            val needsDolbyProbe = dolbyCandidates.isNotEmpty() && dolbySize > 0L
            val (fallbackPremiumEntry, resolvedDolby) =
                if (v3Mid != null && needsDolbyProbe) {
                    coroutineScope {
                        val premiumDeferred =
                            async {
                                fetchSingleVkeyEntry(
                                    songMid = songMid,
                                    mediaMid = v3Mid,
                                    prefix = "Q000",
                                    ext = ".flac",
                                    uin = uin,
                                    authst = authst,
                                    cookieHeader = cookieHeader,
                                )
                            }
                        val dolbyDeferred = async { resolveFirstReachableDolbyUrl(vkeyEntries, keyToIndex, dolbyCandidates, meta) }
                        premiumDeferred.await() to dolbyDeferred.await()
                    }
                } else {
                    val premiumEntry =
                        if (v3Mid != null) {
                            fetchSingleVkeyEntry(
                                songMid = songMid,
                                mediaMid = v3Mid,
                                prefix = "Q000",
                                ext = ".flac",
                                uin = uin,
                                authst = authst,
                                cookieHeader = cookieHeader,
                            )
                        } else {
                            null
                        }
                    val dolby = if (needsDolbyProbe) resolveFirstReachableDolbyUrl(vkeyEntries, keyToIndex, dolbyCandidates, meta) else null
                    premiumEntry to dolby
                }

            val resultList = mutableListOf<QualityOption>()
            var dolbyProcessed = false
            var standardProcessed = false
            for ((reqIndex, req) in activeRequests.withIndex()) {
                val tier = req.second
                if (tier == AudioQualityTier.Standard) {
                    if (standardProcessed) continue
                    standardProcessed = true
                    val oggEntry = keyToIndex["req_std_ogg"]?.let { vkeyEntries[it] }
                    val mp3Entry = keyToIndex["req_std"]?.let { vkeyEntries[it] }
                    val oggAvailable = !preferMp3ForStandard && oggEntry != null && (fileObj == null || meta.standardOggSize > 0L)
                    val mp3Available = mp3Entry != null && (fileObj == null || meta.standardMp3Size > 0L)
                    val chosenEntry =
                        when {
                            oggAvailable -> oggEntry
                            mp3Available -> mp3Entry
                            else -> null
                        }
                    val useOggMeta =
                        if (chosenEntry != null) {
                            oggAvailable
                        } else {
                            !preferMp3ForStandard && meta.standardOggSize > 0L
                        }
                    val resolvedSize = if (useOggMeta) meta.standardOggSize else meta.standardMp3Size
                    val format = if (useOggMeta) "OGG" else "MP3"
                    val bitrate =
                        if (resolvedSize > 0L && interval > 0L) {
                            "${Math.round((resolvedSize * 8.0) / interval / 1000.0)}kbps"
                        } else if (useOggMeta) {
                            "192kbps"
                        } else {
                            "128kbps"
                        }
                    resultList.add(
                        QualityOption(
                            tier = AudioQualityTier.Standard,
                            format = format,
                            bitrate = bitrate,
                            sizeBytes = resolvedSize,
                            isAvailable = chosenEntry != null,
                            playUrl = chosenEntry?.primaryUrl,
                        ),
                    )
                    continue
                }
                if (tier == AudioQualityTier.Dolby) {
                    if (dolbyProcessed) continue
                    dolbyProcessed = true
                    val playUrl = resolvedDolby?.first?.primaryUrl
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

                val entry =
                    if (tier == AudioQualityTier.Premium && meta.usesGalaxyV3StereoFallback) {
                        fallbackPremiumEntry
                    } else {
                        vkeyEntries[reqIndex]
                    }
                val candidateUrl = entry?.primaryUrl
                val purl = entry?.purl.orEmpty()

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
                    val probe = probeHeadContentLength(playUrl)
                    if (probe is HeadProbeResult.Reachable && probe.contentLength > 0L) {
                        resolvedSize = probe.contentLength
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

            val hasVipSource = resultList.any { isVipQualityTier(it.tier) && it.sizeBytes > 0 }
            val hasVipUrl = resultList.any { isVipQualityTier(it.tier) && it.isAvailable }
            if (PlaybackCredentialsManager.hasCustomCredentials && hasVipSource && !hasVipUrl) {
                if (canRetryWithRenew && PlaybackCredentialsManager.canRefreshCredentials()) {
                    val current = PlaybackCredentialsManager.currentCredentials
                    if (current != null) {
                        ApiLogger.i("MusicApiPlayback", "probeSongQualities: Custom credentials support refresh, attempting auto-renewal...")
                        val refreshed = loginApiService.refreshPlaybackCredentials(current)
                        if (refreshed != null) {
                            return@withContext probeSongQualitiesInternal(
                                songMid = songMid,
                                mediaMid = mediaMid,
                                canRetryWithRenew = false,
                                preferMp3ForStandard = preferMp3ForStandard,
                            )
                        }
                    }
                }
                ApiLogger.w("MusicApiPlayback", "probeSongQualities: Custom credentials failed to obtain VIP track URL, marking as revoked.")
                PlaybackCredentialsManager.markCredentialsRevoked()
            }
            if (canRetryWithRenew && UserSession.isLoggedIn && !PlaybackCredentialsManager.hasCustomCredentials) {
                val isFormalVip = UserSession.profile.vipTier.isFormalVip
                val noAvailableUrl = resultList.none { it.isAvailable }
                val shouldRenewForMissingVip =
                    hasVipSource && !hasVipUrl && (isFormalVip || noAvailableUrl)
                if (shouldRenewForMissingVip) {
                    ApiLogger.i("MusicApiPlayback", "probeSongQualities: VIP track detected without valid URL, attempting token renewal...")
                    val renewed = loginApiService.forceRefreshMusicKey()
                    if (renewed) {
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                refreshCurrentUserProfile()
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                ApiLogger.w("MusicApiPlayback", "Background profile refresh failed during quality probe", e)
                            }
                        }
                        return@withContext probeSongQualitiesInternal(
                            songMid = songMid,
                            mediaMid = mediaMid,
                            canRetryWithRenew = false,
                            preferMp3ForStandard = preferMp3ForStandard,
                        )
                    }
                }
                if (!isFormalVip && UserSession.profile.hasFreeListen && noAvailableUrl) {
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            refreshCurrentUserProfile()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            ApiLogger.w("MusicApiPlayback", "Background free-listen re-check failed during quality probe", e)
                        }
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
    val fallbackUrls: List<String> = emptyList(),
    val expiresAtMs: Long = 0L,
    val isNetworkError: Boolean = false,
)

/**
 * 探测歌曲各音质档位直链并获取最佳可用播放 URL
 *
 * @param preferMp3ForStandard 为 `true` 时标准档位仅请求 `M500` MP3（供离线下载保证通用格式与标签兼容）；
 *   默认 `false` 时在线播放优先 `O600`（192k OGG），缺源时回落 `M500`
 */
suspend fun MusicApiService.getPlayUrl(
    songMid: String,
    mediaMid: String = "",
    preferredTier: AudioQualityTier = AudioQualityTier.SQ,
    forceTrial: Boolean = false,
    preferMp3ForStandard: Boolean = false,
): QualityResult =
    getPlayUrlInternal(
        songMid = songMid,
        mediaMid = mediaMid,
        preferredTier = preferredTier,
        canRetryWithRenew = true,
        forceTrial = forceTrial,
        preferMp3ForStandard = preferMp3ForStandard,
    )

private suspend fun MusicApiService.getPlayUrlInternal(
    songMid: String,
    mediaMid: String = "",
    preferredTier: AudioQualityTier = AudioQualityTier.SQ,
    canRetryWithRenew: Boolean = true,
    forceTrial: Boolean = false,
    preferMp3ForStandard: Boolean = false,
): QualityResult =
    withContext(Dispatchers.IO) {
        if (!PlaybackCredentialsManager.hasCustomCredentials || PlaybackCredentialsManager.isCredentialInvalid()) {
            ensureMusicKeySafe()
        }

        val targetMediaMid = mediaMid.ifBlank { songMid }
        val uin = PlaybackCredentialsManager.getActiveUin()
        val authst = PlaybackCredentialsManager.getActiveAuthst()
        val cookieHeader = PlaybackCredentialsManager.getActiveCookieHeader()

        if (forceTrial) {
            val trialPayload =
                """{"comm":{"uin":"$uin","format":"json","ct":28,"cv":1,"authst":"$authst"}, "req_trial":${
                    buildBatchVkeyRequestJson(
                        songMid = songMid,
                        filenames = listOf("RS02$targetMediaMid.mp3"),
                        uin = uin,
                    )
                }}"""
            try {
                val respJson = postGateway(trialPayload, customCookieHeader = cookieHeader)
                val root = Json.parseToJsonElement(respJson).jsonObject
                val trialEntry =
                    parseBatchVkeyResponse(
                        root = root,
                        reqKey = "req_trial",
                        expectedPrefixes = listOf("RS02"),
                    )[0]
                if (trialEntry != null) {
                    return@withContext toQualityResult(
                        songMid = songMid,
                        entry = trialEntry,
                        tier = AudioQualityTier.Standard,
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiPlayback", "Failed to fetch trial play url for $songMid", e)
                return@withContext QualityResult(
                    url = null,
                    tier = AudioQualityTier.Standard,
                    badge = AudioQualityTier.getBadge(AudioQualityTier.Standard),
                    isNetworkError = e is IOException,
                )
            }
            return@withContext QualityResult(null, AudioQualityTier.Standard, AudioQualityTier.getBadge(AudioQualityTier.Standard))
        }

        val (activeRequests, dolbyCandidates) = buildActiveQualityRequests(preferMp3ForStandard = preferMp3ForStandard)

        val sb = StringBuilder(1024)
        sb.append("""{"comm":{"uin":"$uin","format":"json","ct":28,"cv":1,"authst":"$authst"}""")
        sb.append(
            """, "songinfo":{"module":"music.pf_song_detail_svr","method":"get_song_detail_yqq","param":{"song_mid":"$songMid"}}""",
        )
        sb.append(""", "req_vkey":""")
        sb.append(
            buildBatchVkeyRequestJson(
                songMid = songMid,
                filenames = activeRequests.map { "${it.third.first}$targetMediaMid${it.third.second}" },
                uin = uin,
            ),
        )
        sb.append("}")

        try {
            val respJson = postGateway(sb.toString(), customCookieHeader = cookieHeader)
            val root = Json.parseToJsonElement(respJson).jsonObject
            val vkeyEntries =
                parseBatchVkeyResponse(
                    root = root,
                    reqKey = "req_vkey",
                    expectedPrefixes = activeRequests.map { it.third.first },
                )
            val keyToIndex = activeRequests.mapIndexed { idx, req -> req.first to idx }.toMap()

            val trackInfo =
                root["songinfo"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("track_info")
                    ?.jsonObject
            val fileObj = trackInfo?.get("file")?.jsonObject
            val meta = parseTrackQualityMetadata(trackInfo)
            val sizeMap = meta.sizeMap
            val dolbySize = meta.dolbySize

            val availableMap = mutableMapOf<AudioQualityTier, VkeyUrlEntry>()
            for ((reqIndex, req) in activeRequests.withIndex()) {
                val tier = req.second
                if (tier == AudioQualityTier.Dolby) continue
                if (tier == AudioQualityTier.Premium && meta.usesGalaxyV3StereoFallback) continue
                val entry = vkeyEntries[reqIndex] ?: continue
                val fileSize =
                    when {
                        tier == AudioQualityTier.Standard && req.third.first == "O600" -> meta.standardOggSize
                        tier == AudioQualityTier.Standard -> meta.standardMp3Size
                        else -> sizeMap[tier] ?: 0L
                    }
                val isAvailable =
                    if (tier == AudioQualityTier.DtsX) {
                        (sizeMap[AudioQualityTier.DtsX] ?: 0L) > 0L
                    } else if (fileObj != null) {
                        if (tier == AudioQualityTier.HiRes) {
                            fileSize > 0L || meta.hiresSample > 48000 || meta.hiresBitdepth > 16
                        } else {
                            fileSize > 0L
                        }
                    } else {
                        true
                    }
                if (isAvailable) {
                    // 彻底过滤 12ch/16ch 私有空间 Vorbis 流（保留双声道 O600）
                    if (entry.primaryUrl.contains("Q003", ignoreCase = true) ||
                        entry.primaryUrl.contains("Q005", ignoreCase = true)
                    ) {
                        continue
                    }
                    availableMap.putIfAbsent(tier, entry)
                }
            }
            if (QualityTierFilter.isTierSupported(AudioQualityTier.Premium) &&
                availableMap[AudioQualityTier.Premium] == null &&
                meta.usesGalaxyV3StereoFallback &&
                (preferredTier == AudioQualityTier.Premium || availableMap[preferredTier] == null || availableMap.keys.none(::isVipQualityTier))
            ) {
                val v3Mid = meta.galaxyV3MediaMid
                if (v3Mid != null) {
                    fetchSingleVkeyEntry(
                        songMid = songMid,
                        mediaMid = v3Mid,
                        prefix = "Q000",
                        ext = ".flac",
                        uin = uin,
                        authst = authst,
                        cookieHeader = cookieHeader,
                    )?.let { entry ->
                        availableMap[AudioQualityTier.Premium] = entry
                    }
                }
            }
            if (dolbyCandidates.isNotEmpty() && dolbySize > 0L &&
                (preferredTier == AudioQualityTier.Dolby || availableMap[preferredTier] == null || availableMap.keys.none(::isVipQualityTier))
            ) {
                resolveFirstReachableDolbyUrl(vkeyEntries, keyToIndex, dolbyCandidates, meta)?.let { (entry, _) ->
                    availableMap[AudioQualityTier.Dolby] = entry
                }
            }

            val hasVipSource = sizeMap.any { isVipQualityTier(it.key) && it.value > 0L }
            val hasVipUrl = availableMap.keys.any(::isVipQualityTier)
            if (PlaybackCredentialsManager.hasCustomCredentials && hasVipSource && !hasVipUrl) {
                if (canRetryWithRenew && PlaybackCredentialsManager.canRefreshCredentials()) {
                    val current = PlaybackCredentialsManager.currentCredentials
                    if (current != null) {
                        ApiLogger.i("MusicApiPlayback", "getPlayUrl: Custom credentials support refresh, attempting auto-renewal...")
                        val refreshed = loginApiService.refreshPlaybackCredentials(current)
                        if (refreshed != null) {
                            return@withContext getPlayUrlInternal(
                                songMid = songMid,
                                mediaMid = mediaMid,
                                preferredTier = preferredTier,
                                canRetryWithRenew = false,
                                preferMp3ForStandard = preferMp3ForStandard,
                            )
                        }
                    }
                }
                ApiLogger.w("MusicApiPlayback", "getPlayUrl: Custom credentials failed to obtain VIP track URL, marking as revoked.")
                PlaybackCredentialsManager.markCredentialsRevoked()
            }
            if (canRetryWithRenew && UserSession.isLoggedIn && !PlaybackCredentialsManager.hasCustomCredentials) {
                val isFormalVip = UserSession.profile.vipTier.isFormalVip
                val shouldRenew =
                    hasVipSource && !hasVipUrl && (isFormalVip || availableMap.isEmpty())
                if (shouldRenew) {
                    ApiLogger.i("MusicApiPlayback", "getPlayUrl: VIP tracks available but no valid URL obtained, attempting token renewal...")
                    val refreshed = loginApiService.forceRefreshMusicKey()
                    if (refreshed) {
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                refreshCurrentUserProfile()
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                ApiLogger.w("MusicApiPlayback", "Background profile refresh failed during play URL retrieval", e)
                            }
                        }
                        return@withContext getPlayUrlInternal(
                            songMid = songMid,
                            mediaMid = mediaMid,
                            preferredTier = preferredTier,
                            canRetryWithRenew = false,
                            preferMp3ForStandard = preferMp3ForStandard,
                        )
                    }
                }
                if (!isFormalVip && UserSession.profile.hasFreeListen && availableMap.isEmpty()) {
                    // 免费听权益可能已到期，后台重探测并更新账号状态
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            refreshCurrentUserProfile()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            ApiLogger.w("MusicApiPlayback", "Background free-listen re-check failed", e)
                        }
                    }
                }
            }

            // 优先检查 preferredTier
            availableMap[preferredTier]?.let { entry ->
                return@withContext toQualityResult(
                    songMid = songMid,
                    entry = entry,
                    tier = preferredTier,
                )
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
                availableMap[tier]?.let { entry ->
                    return@withContext toQualityResult(
                        songMid = songMid,
                        entry = entry,
                        tier = tier,
                    )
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
                availableMap[tier]?.let { entry ->
                    return@withContext toQualityResult(
                        songMid = songMid,
                        entry = entry,
                        tier = tier,
                    )
                }
            }

            QualityResult(null, AudioQualityTier.Standard, "无音源")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiPlayback", "getPlayUrl failed: songMid=$songMid", e)
            QualityResult(null, AudioQualityTier.Standard, "解析失败", isNetworkError = e is IOException)
        }
    }

internal fun isVipQualityTier(tier: AudioQualityTier): Boolean =
    when (tier) {
        AudioQualityTier.Master,
        AudioQualityTier.Dolby,
        AudioQualityTier.DtsX,
        AudioQualityTier.Atmos,
        AudioQualityTier.Premium,
        AudioQualityTier.HiRes,
        AudioQualityTier.SQ,
        -> true

        AudioQualityTier.HQ,
        AudioQualityTier.Standard,
        -> false
    }

private fun MusicApiService.toQualityResult(
    songMid: String,
    entry: VkeyUrlEntry,
    tier: AudioQualityTier,
): QualityResult {
    rememberPlayReportVkey(songMid, entry.primaryUrl, entry.expiresAtMs)
    return QualityResult(
        url = entry.primaryUrl,
        tier = tier,
        badge = AudioQualityTier.getBadge(tier),
        fallbackUrls = entry.fallbackUrls,
        expiresAtMs = entry.expiresAtMs,
    )
}

/**
 * 构建当前设备支持的音质探测请求列表，并将杜比档位按端侧解码偏好展开为多前缀候选
 */
private fun buildActiveQualityRequests(
    preferMp3ForStandard: Boolean = false,
): Pair<List<Triple<String, AudioQualityTier, Pair<String, String>>>, List<Pair<String, String>>> {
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
        if (!preferMp3ForStandard) {
            requests.add(Triple("req_std_ogg", AudioQualityTier.Standard, Pair("O600", ".ogg")))
        }
        requests.add(Triple("req_std", AudioQualityTier.Standard, Pair("M500", ".mp3")))
    }
    return requests to dolbyCandidates
}

internal data class VkeyUrlEntry(
    val primaryUrl: String,
    val fallbackUrls: List<String>,
    val purl: String,
    val expiresAtMs: Long,
)

private const val VKEY_EXPIRATION_SAFETY_MARGIN_SEC = 60L

internal fun buildBatchVkeyRequestJson(
    songMid: String,
    filenames: List<String>,
    uin: String,
): String {
    val songMidsJson = filenames.joinToString(",") { "\"$songMid\"" }
    val songTypesJson = filenames.joinToString(",") { "0" }
    val filenamesJson = filenames.joinToString(",") { "\"$it\"" }
    return buildString {
        append("""{"module":"music.vkey.GetEVkey","method":"UrlGetVkey","param":{""")
        append(""""guid":"10000","songmid":[$songMidsJson],"songtype":[$songTypesJson],""")
        append(""""uin":"$uin","loginflag":1,"platform":"20","filename":[$filenamesJson],"ctx":1}}""")
    }
}

internal fun parseBatchVkeyResponse(
    root: JsonObject,
    reqKey: String,
    expectedPrefixes: List<String>,
    nowMs: Long = System.currentTimeMillis(),
): Map<Int, VkeyUrlEntry> {
    val reqData = root[reqKey]?.jsonObject?.get("data")?.jsonObject ?: return emptyMap()
    val sips =
        buildList {
            reqData["sip"]?.jsonArray?.forEach { elem ->
                elem.jsonPrimitive.contentOrNull
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(::add)
            }
            reqData["thirdip"]?.jsonArray?.forEach { elem ->
                elem.jsonPrimitive.contentOrNull
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(::add)
            }
        }.distinct()
    if (sips.isEmpty()) return emptyMap()

    val expirationSec = reqData["expiration"]?.jsonPrimitive?.longOrNull ?: 0L
    val expiresAtMs =
        if (expirationSec > VKEY_EXPIRATION_SAFETY_MARGIN_SEC) {
            nowMs + (expirationSec - VKEY_EXPIRATION_SAFETY_MARGIN_SEC) * 1000L
        } else {
            0L
        }

    val midUrlInfos = reqData["midurlinfo"]?.jsonArray ?: return emptyMap()
    val result = mutableMapOf<Int, VkeyUrlEntry>()
    for (idx in expectedPrefixes.indices) {
        val info = midUrlInfos.getOrNull(idx)?.jsonObject ?: continue
        val purl = info["purl"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val code = info["result"]?.jsonPrimitive?.intOrNull ?: 0
        val prefix = expectedPrefixes[idx]
        if (purl.length > 5 && code == 0 && purl.contains(prefix, ignoreCase = true)) {
            val allUrls = sips.map { it.trimEnd('/') + "/" + purl.trimStart('/') }
            result[idx] =
                VkeyUrlEntry(
                    primaryUrl = allUrls.first(),
                    fallbackUrls = allUrls.drop(1),
                    purl = purl,
                    expiresAtMs = expiresAtMs,
                )
        }
    }
    return result
}

/**
 * 探测直链的 HTTP 可达性与文件大小；网关对不存在的杜比前缀仍可能返回 purl，需用 HEAD 过滤 404
 */
private sealed interface HeadProbeResult {
    data class Reachable(
        val contentLength: Long,
    ) : HeadProbeResult

    data object NotFound : HeadProbeResult

    data object Error : HeadProbeResult
}

private fun MusicApiService.probeHeadContentLength(url: String): HeadProbeResult =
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
            when {
                response.isSuccessful -> HeadProbeResult.Reachable(response.header("Content-Length")?.toLongOrNull() ?: 0L)
                response.code == 404 -> HeadProbeResult.NotFound
                else -> HeadProbeResult.Error
            }
        }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        ApiLogger.w("MusicApiPlayback", "HEAD probe failed for url", e)
        HeadProbeResult.Error
    }

private fun MusicApiService.resolveFirstReachableDolbyUrl(
    vkeyEntries: Map<Int, VkeyUrlEntry>,
    keyToIndex: Map<String, Int>,
    dolbyCandidates: List<Pair<String, String>>,
    meta: TrackQualityMetadata,
): Pair<VkeyUrlEntry, Long>? {
    for ((key, prefix) in dolbyCandidates) {
        // 依据 size_new[11]/[10] 提前剪枝不存在的高码率 AC-4 档位，避免无效 HEAD 往返
        if (prefix == "D101" && meta.dolbyAjoc1500Size <= 0L) continue
        if (prefix == "D009" && meta.dolbyAjoc448Size <= 0L) continue
        val idx = keyToIndex[key] ?: continue
        val entry = vkeyEntries[idx] ?: continue
        val allUrls = listOf(entry.primaryUrl) + entry.fallbackUrls
        for ((urlIdx, candidateUrl) in allUrls.withIndex()) {
            when (val probe = probeHeadContentLength(candidateUrl)) {
                is HeadProbeResult.Reachable -> {
                    val resolvedEntry =
                        if (urlIdx == 0) {
                            entry
                        } else {
                            entry.copy(
                                primaryUrl = candidateUrl,
                                fallbackUrls = allUrls.filterIndexed { i, _ -> i != urlIdx },
                            )
                        }
                    return resolvedEntry to probe.contentLength
                }

                HeadProbeResult.NotFound -> {
                    break
                }

                HeadProbeResult.Error -> {
                    continue
                }
            }
        }
    }
    return null
}

/**
 * 曲目音质元数据解析结果。
 *
 * QQ 音乐 `track_info.file.size_new` 关键槽位与真实文件前缀映射（基于官方 APK 与网关实测）：
 * - `size_new[0]`：`AI00.flac`（臻品母带）
 * - `size_new[1]`：`Q000.flac`（主 `media_mid` 臻品全景声-双声道，历史兼容映射为 `Premium`；
 *   官方「臻品音质 2.0」本身无独立 FLAC 前缀，端侧由常规流叠加本地超分算法实现）
 * - `size_new[2]`：`Q001.flac`（主 `media_mid` 臻品全景声-5.1 声道，16bit/44.1kHz 6ch 上混，映射为 `Atmos`）
 * - `size_new[3]` / `size_new[5]`：`O800.ogg`（320kbps HQ）/ `O801.ogg`（640kbps 4ch 伴唱轨）
 * - `size_new[6]`：`Q003.ogg`（臻品全景声-7.1.4 声道，12ch Vorbis，需私有 AEP 渲染）
 * - `size_new[7]`：`TL01.nac`（NAC 神经音频编码）
 * - `size_new[8]` + `vs[29]`：独立媒体 ID（`track_info.vs[29]`）的 `Q000.flac`（双声道臻品全景声）与 `Q005.ogg`（16ch 9.1.6）。
 *   含原生空间母带的曲目常将 `size_new[1]`/`size_new[2]` 置 0，仅在 `vs[29]` 下发 24bit/48kHz 双声道 `Q000.flac`，
 *   当 `size_new[1] == 0` 且 `size_new[8] > 0`、`vs[29]` 非空时，回退探测该流并归入 `Premium` 档位。
 * - `size_new[9]`：`DT03.mp4`（DTS:X）
 * - `size_new[10]`：`D009.mp4`（杜比 AC-4 A-JOC 448kbps）
 * - `size_new[11]`：`D101.mp4`（杜比 AC-4 A-JOC 1500kbps）
 */
internal data class TrackQualityMetadata(
    val sizeMap: MutableMap<AudioQualityTier, Long>,
    val hiresSample: Int,
    val hiresBitdepth: Int,
    val flacSize: Long,
    val dolbySize: Long,
    val dolbyAjoc448Size: Long,
    val dolbyAjoc1500Size: Long,
    val standardOggSize: Long,
    val standardMp3Size: Long,
    val galaxyV3MediaMid: String?,
    val usesGalaxyV3StereoFallback: Boolean,
)

private const val VS_INDEX_GALAXY_V3_MEDIA_MID = 29

internal fun parseTrackQualityMetadata(trackInfo: JsonObject?): TrackQualityMetadata {
    val fileObj = trackInfo?.get("file")?.jsonObject
    val sizeMap = mutableMapOf<AudioQualityTier, Long>()
    var hiresSample = 0
    var hiresBitdepth = 0
    var flacSize = 0L
    var dolbySize = 0L
    var dolbyAjoc448Size = 0L
    var dolbyAjoc1500Size = 0L
    var standardOggSize = 0L
    var standardMp3Size = 0L
    var usesGalaxyV3StereoFallback = false

    val galaxyV3MediaMid =
        trackInfo
            ?.get("vs")
            ?.jsonArray
            ?.getOrNull(VS_INDEX_GALAXY_V3_MEDIA_MID)
            ?.jsonPrimitive
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }

    if (fileObj != null) {
        val sizeNew = fileObj["size_new"]?.jsonArray
        val masterSize = sizeNew?.getOrNull(0)?.jsonPrimitive?.longOrNull ?: 0L
        val galaxyStereoLegacySize = sizeNew?.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
        val galaxy51Size = sizeNew?.getOrNull(2)?.jsonPrimitive?.longOrNull ?: 0L
        val galaxyV3StereoSize = sizeNew?.getOrNull(8)?.jsonPrimitive?.longOrNull ?: 0L

        sizeMap[AudioQualityTier.Master] = masterSize
        sizeMap[AudioQualityTier.Atmos] = galaxy51Size
        if (galaxyStereoLegacySize > 0L) {
            sizeMap[AudioQualityTier.Premium] = galaxyStereoLegacySize
        } else if (galaxyV3StereoSize > 0L && galaxyV3MediaMid != null) {
            sizeMap[AudioQualityTier.Premium] = galaxyV3StereoSize
            usesGalaxyV3StereoFallback = true
        } else {
            sizeMap[AudioQualityTier.Premium] = 0L
        }
        sizeMap[AudioQualityTier.DtsX] = sizeNew?.getOrNull(9)?.jsonPrimitive?.longOrNull ?: 0L
        dolbyAjoc448Size = sizeNew?.getOrNull(10)?.jsonPrimitive?.longOrNull ?: 0L
        dolbyAjoc1500Size = sizeNew?.getOrNull(11)?.jsonPrimitive?.longOrNull ?: 0L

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
        standardOggSize = fileObj["size_192ogg"]?.jsonPrimitive?.longOrNull ?: 0L
        standardMp3Size = fileObj["size_128mp3"]?.jsonPrimitive?.longOrNull ?: 0L
        sizeMap[AudioQualityTier.Standard] = if (standardOggSize > 0L) standardOggSize else standardMp3Size
    }

    return TrackQualityMetadata(
        sizeMap = sizeMap,
        hiresSample = hiresSample,
        hiresBitdepth = hiresBitdepth,
        flacSize = flacSize,
        dolbySize = dolbySize,
        dolbyAjoc448Size = dolbyAjoc448Size,
        dolbyAjoc1500Size = dolbyAjoc1500Size,
        standardOggSize = standardOggSize,
        standardMp3Size = standardMp3Size,
        galaxyV3MediaMid = galaxyV3MediaMid,
        usesGalaxyV3StereoFallback = usesGalaxyV3StereoFallback,
    )
}

private suspend fun MusicApiService.fetchSingleVkeyEntry(
    songMid: String,
    mediaMid: String,
    prefix: String,
    ext: String,
    uin: String,
    authst: String,
    cookieHeader: String,
): VkeyUrlEntry? =
    try {
        val payload =
            """{"comm":{"uin":"$uin","format":"json","ct":28,"cv":1,"authst":"$authst"},"req_single":${
                buildBatchVkeyRequestJson(
                    songMid = songMid,
                    filenames = listOf("$prefix$mediaMid$ext"),
                    uin = uin,
                )
            }}"""
        val respJson = postGateway(payload, customCookieHeader = cookieHeader)
        val root = Json.parseToJsonElement(respJson).jsonObject
        parseBatchVkeyResponse(root, "req_single", listOf(prefix))[0]
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        ApiLogger.w("MusicApiPlayback", "fetchSingleVkeyEntry failed: songMid=$songMid, prefix=$prefix", e)
        null
    }
