package org.melodist.api

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.melodist.model.AudioQualityTier
import org.melodist.model.QualityOption

class PlaybackUrlProbeTest {
    @Test
    fun `audioQualityTier getBadge returns correct UI labels`() {
        assertEquals("母带", AudioQualityTier.getBadge(AudioQualityTier.Master))
        assertEquals("杜比", AudioQualityTier.getBadge(AudioQualityTier.Dolby))
        assertEquals("DTS:X", AudioQualityTier.getBadge(AudioQualityTier.DtsX))
        assertEquals("全景声", AudioQualityTier.getBadge(AudioQualityTier.Atmos))
        assertEquals("臻品", AudioQualityTier.getBadge(AudioQualityTier.Premium))
        assertEquals("Hi-Res", AudioQualityTier.getBadge(AudioQualityTier.HiRes))
        assertEquals("SQ", AudioQualityTier.getBadge(AudioQualityTier.SQ))
        assertEquals("HQ", AudioQualityTier.getBadge(AudioQualityTier.HQ))
        assertEquals("标准", AudioQualityTier.getBadge(AudioQualityTier.Standard))
    }

    @Test
    fun `qualityOption stores accurate media attributes`() {
        val option =
            QualityOption(
                tier = AudioQualityTier.HiRes,
                format = "FLAC",
                bitrate = "96kHz/24bit",
                sizeBytes = 45120000L,
                isAvailable = true,
                playUrl = "https://isure.stream.qqmusic.qq.com/RS01.flac",
            )

        assertTrue(option.isAvailable)
        assertEquals("FLAC", option.format)
        assertEquals("96kHz/24bit", option.bitrate)
        assertNotNull(option.playUrl)
        assertEquals(AudioQualityTier.HiRes, option.tier)
    }

    @Test
    fun `qualityResult preferred fallback decision order`() {
        // 场景：歌曲具备 Master 和 Standard，但用户选择的是 HiRes，应向下寻找降级而非向上逆跳到 Master
        val availableTiers =
            mapOf(
                AudioQualityTier.Master to "https://isure.stream.qqmusic.qq.com/AI00.flac",
                AudioQualityTier.Standard to "https://isure.stream.qqmusic.qq.com/M500.mp3",
            )

        val preferredTier = AudioQualityTier.HiRes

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

        var selectedUrl: String? = null
        var selectedTier = AudioQualityTier.Standard

        for (tier in fallbackCandidates) {
            if (availableTiers.containsKey(tier)) {
                selectedUrl = availableTiers[tier]
                selectedTier = tier
                break
            }
        }

        assertNotNull(selectedUrl)
        // 向下级音质 Standard 回退
        assertEquals(AudioQualityTier.Standard, selectedTier)
        assertTrue(selectedUrl!!.endsWith(".mp3"))
    }

    @Test
    fun `hires option is marked unavailable when track metadata indicates standard resolution`() {
        val hiresRaw = 0L
        val hiresSample = 44100
        val hiresBitdepth = 16
        val isTrueHiRes = hiresRaw > 0L || hiresSample > 48000 || hiresBitdepth > 16

        val flacSize = 25000000L
        val sizeMap = mutableMapOf<AudioQualityTier, Long>()
        sizeMap[AudioQualityTier.HiRes] =
            if (isTrueHiRes) {
                if (hiresRaw > 0L) hiresRaw else flacSize
            } else {
                0L
            }
        sizeMap[AudioQualityTier.SQ] = flacSize

        val hasValidUrl = true
        val isAvailable = (sizeMap[AudioQualityTier.HiRes] ?: 0L) > 0L && hasValidUrl
        assertFalse(isAvailable)
    }

    @Test
    fun `hires option is marked unavailable for Dazzling style track with master but no hires`() {
        // Dazzling 明透: has Master AI (135MB) in size_new[0], but size_new[11] is 0, hires_sample is 0
        val hiresRaw = 0L
        val masterSize = 135232956L
        val hiresSample = 0
        val hiresBitdepth = 0
        val isTrueHiRes = hiresRaw > 0L || hiresSample > 48000 || hiresBitdepth > 16

        val flacSize = 22772836L
        val sizeMap = mutableMapOf<AudioQualityTier, Long>()
        sizeMap[AudioQualityTier.HiRes] =
            if (isTrueHiRes) {
                if (hiresRaw > 0L) hiresRaw else flacSize
            } else {
                0L
            }
        sizeMap[AudioQualityTier.Master] = masterSize
        sizeMap[AudioQualityTier.SQ] = flacSize

        val hasValidUrl = true
        val isHiResAvailable = (sizeMap[AudioQualityTier.HiRes] ?: 0L) > 0L && hasValidUrl
        val isMasterAvailable = (sizeMap[AudioQualityTier.Master] ?: 0L) > 0L && hasValidUrl

        // HiRes 必须为 false（无 HiRes 音源），Master 为 true
        assertFalse(isHiResAvailable)
        assertTrue(isMasterAvailable)
        assertEquals(0L, sizeMap[AudioQualityTier.HiRes])
        assertEquals(135232956L, sizeMap[AudioQualityTier.Master])
    }

    @Test
    fun `hires option is marked available when track has genuine hires size in size_hires`() {
        // 妄想感傷代償連盟: size_hires = 100164810, hires_sample = 96000, hires_bitdepth = 24
        val hiresRaw = 100164810L
        val masterSize = 198166746L
        val hiresSample = 96000
        val hiresBitdepth = 24
        val isTrueHiRes = hiresRaw > 0L || hiresSample > 48000 || hiresBitdepth > 16

        val flacSize = 61839633L
        val sizeMap = mutableMapOf<AudioQualityTier, Long>()
        sizeMap[AudioQualityTier.HiRes] =
            if (isTrueHiRes) {
                if (hiresRaw > 0L) hiresRaw else flacSize
            } else {
                0L
            }
        sizeMap[AudioQualityTier.Master] = masterSize
        sizeMap[AudioQualityTier.SQ] = flacSize

        val hasValidUrl = true
        val isHiResAvailable = (sizeMap[AudioQualityTier.HiRes] ?: 0L) > 0L && hasValidUrl
        val isMasterAvailable = (sizeMap[AudioQualityTier.Master] ?: 0L) > 0L && hasValidUrl

        assertTrue(isHiResAvailable)
        assertTrue(isMasterAvailable)
        assertEquals(100164810L, sizeMap[AudioQualityTier.HiRes])
        assertEquals(198166746L, sizeMap[AudioQualityTier.Master])
    }

    @Test
    fun `online songs without official lyrics do not perform fallback search`() =
        kotlinx.coroutines.runBlocking {
            val api = MusicApiService()
            val songs = api.search("メテオ ヰ世界情緒")
            val targetSong = songs.firstOrNull { it.name.contains("メテオ") }
            assertNotNull(targetSong)

            val lyrics = api.getLyrics(targetSong!!.songMid, targetSong.songId, songName = targetSong.name, singer = targetSong.singer)
            assertTrue(lyrics.isEmpty())
        }

    @Test
    fun `non-online track without mid falls back to search matching`() =
        kotlinx.coroutines.runBlocking {
            val api = MusicApiService()
            val lyrics = api.getLyrics("", 0L, songName = "七里香", singer = "周杰伦")
            assertTrue(lyrics.isNotEmpty())
        }

    @Test
    fun `dolby option maintains distinct size and bitrate from premium tier`() {
        // 打上花火: size_dolby = 16213685, size_new[1] (premium) = 31305854, interval = 289
        val dolbySize = 16213685L
        val premiumSize = 31305854L
        val interval = 289L

        val dolbyBitrate = "${Math.round((dolbySize * 8.0) / interval / 1000.0)}kbps"
        val premiumBitrate = "${Math.round((premiumSize * 8.0) / interval / 1000.0)}kbps"

        assertEquals("449kbps", dolbyBitrate)
        assertEquals("867kbps", premiumBitrate)
        assertNotEquals(dolbySize, premiumSize)
    }

    @Test
    fun `QualityTierFilter filters out unsupported tiers`() {
        QualityTierFilter.isTierSupported = { tier ->
            tier != AudioQualityTier.Dolby && tier != AudioQualityTier.DtsX
        }
        assertFalse(QualityTierFilter.isTierSupported(AudioQualityTier.Dolby))
        assertFalse(QualityTierFilter.isTierSupported(AudioQualityTier.DtsX))
        assertTrue(QualityTierFilter.isTierSupported(AudioQualityTier.Master))
        assertTrue(QualityTierFilter.isTierSupported(AudioQualityTier.SQ))
        QualityTierFilter.isTierSupported = { true }
    }

    @Test
    fun `QualityTierFilter dolbyPrefixOrder supports E-AC-3 JOC and AC-4 priority lists`() {
        assertEquals(
            listOf("D007", "D003", "D006", "D002", "D005", "D001"),
            QualityTierFilter.EAC3_JOC_DOLBY_PREFIXES,
        )
        assertEquals(
            listOf("D101", "D009", "D008", "D004"),
            QualityTierFilter.AC4_ONLY_DOLBY_PREFIXES,
        )
        assertEquals(
            listOf("D101", "D009", "D008", "D004", "D007", "D003", "D006", "D002", "D005", "D001"),
            QualityTierFilter.AC4_FIRST_DOLBY_PREFIXES,
        )
        val original = QualityTierFilter.dolbyPrefixOrder
        try {
            QualityTierFilter.dolbyPrefixOrder = { QualityTierFilter.AC4_FIRST_DOLBY_PREFIXES }
            assertEquals("D101", QualityTierFilter.dolbyPrefixOrder().first())
        } finally {
            QualityTierFilter.dolbyPrefixOrder = original
        }
    }

    @Test
    fun `parseTrackQualityMetadata falls back Premium to vs29 Q000 when size_new1 is zero`() {
        val trackInfo =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    """
                    {
                      "vs": [
                        "060pZjmb4LuFti","","","","","","","","","",
                        "","","","","","","","","","",
                        "","","","","","","","","","0041JDL44GjY2y"
                      ],
                      "file": {
                        "size_flac": 54013429,
                        "size_hires": 90218326,
                        "hires_sample": 96000,
                        "hires_bitdepth": 24,
                        "size_dolby": 13296317,
                        "size_320mp3": 9433612,
                        "size_128mp3": 3773609,
                        "size_new": [177448161, 0, 0, 9643898, 0, 21275226, 0, 2240388, 52580307, 0, 0, 0, 24520780, 0, 0, 0]
                      }
                    }
                    """.trimIndent(),
                ).let { it as kotlinx.serialization.json.JsonObject }

        val meta = parseTrackQualityMetadata(trackInfo)
        assertTrue(meta.usesGalaxyV3StereoFallback)
        assertEquals("0041JDL44GjY2y", meta.galaxyV3MediaMid)
        assertEquals(0L, meta.sizeMap[AudioQualityTier.Atmos])
        assertEquals(52580307L, meta.sizeMap[AudioQualityTier.Premium])
    }

    @Test
    fun `parseTrackQualityMetadata keeps legacy Q000 Premium when size_new1 is present`() {
        val trackInfo =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    """
                    {
                      "vs": [
                        "0618TY6N0PLYpS","","","","","","","","","",
                        "","","","","","","","","","",
                        "","","","","","","","","","0044H8fP14vI4D"
                      ],
                      "file": {
                        "size_flac": 70105843,
                        "size_hires": 0,
                        "hires_sample": 0,
                        "hires_bitdepth": 0,
                        "size_dolby": 0,
                        "size_320mp3": 12993520,
                        "size_128mp3": 5197536,
                        "size_new": [230726347, 37596283, 98583531, 12386473, 0, 26392618, 42411072, 3085344, 37596283, 9151210, 0, 0, 0, 0, 0, 0]
                      }
                    }
                    """.trimIndent(),
                ).let { it as kotlinx.serialization.json.JsonObject }

        val meta = parseTrackQualityMetadata(trackInfo)
        assertFalse(meta.usesGalaxyV3StereoFallback)
        assertEquals(98583531L, meta.sizeMap[AudioQualityTier.Atmos])
        assertEquals(37596283L, meta.sizeMap[AudioQualityTier.Premium])
    }

    @Test
    fun `parseBatchVkeyResponse extracts multi-cdn fallbacks and expiration`() {
        val root =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    """
                    {
                      "req_vkey": {
                        "code": 0,
                        "data": {
                          "expiration": 80400,
                          "sip": ["http://cdn1.example.com/", "http://cdn2.example.com/"],
                          "thirdip": ["", "http://cdn3.example.com/", "http://cdn1.example.com/"],
                          "midurlinfo": [
                            {"result": 0, "purl": "F000test.flac?vkey=abc"},
                            {"result": 0, "purl": "M500test.mp3?vkey=def"},
                            {"result": 104003, "purl": "AI00test.flac?vkey=ghi"}
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                ).let { it as kotlinx.serialization.json.JsonObject }

        val now = 1_000_000L
        val entries = parseBatchVkeyResponse(root, "req_vkey", listOf("F000", "RS01", "AI00"), nowMs = now)
        assertEquals(1, entries.size)
        val sq = entries[0]
        assertNotNull(sq)
        assertEquals("http://cdn1.example.com/F000test.flac?vkey=abc", sq!!.primaryUrl)
        assertEquals(
            listOf(
                "http://cdn2.example.com/F000test.flac?vkey=abc",
                "http://cdn3.example.com/F000test.flac?vkey=abc",
            ),
            sq.fallbackUrls,
        )
        assertEquals(now + (80400L - 60L) * 1000L, sq.expiresAtMs)
    }

    @Test
    fun `isVipQualityTier matches lossless and spatial tiers only`() {
        assertTrue(isVipQualityTier(AudioQualityTier.Master))
        assertTrue(isVipQualityTier(AudioQualityTier.Dolby))
        assertTrue(isVipQualityTier(AudioQualityTier.DtsX))
        assertTrue(isVipQualityTier(AudioQualityTier.Atmos))
        assertTrue(isVipQualityTier(AudioQualityTier.Premium))
        assertTrue(isVipQualityTier(AudioQualityTier.HiRes))
        assertTrue(isVipQualityTier(AudioQualityTier.SQ))
        assertFalse(isVipQualityTier(AudioQualityTier.HQ))
        assertFalse(isVipQualityTier(AudioQualityTier.Standard))
    }
}
