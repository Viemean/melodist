package org.melodist.playback

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.AudioQualityTier
import kotlin.math.PI
import kotlin.math.sin

class AudioQualityAuditorTest {
    @Test
    fun testPowerSpectrumComputationOnPureTone() {
        val sampleRate = 44100
        val freq = 1000.0 // 1kHz 正弦波
        val samples = FloatArray(4096)
        for (i in samples.indices) {
            samples[i] = (0.8 * sin(2.0 * PI * freq * i / sampleRate)).toFloat()
        }

        val powerSpec = AudioQualityAuditor.computeLinearPowerSpectrum(samples)
        assertEquals(2048, powerSpec.size)

        val dbSpec = AudioQualityAuditor.convertPowerSpectrumsToDb(listOf(powerSpec))
        assertEquals(2048, dbSpec.size)

        val binRes = (sampleRate / 2f) / dbSpec.size
        val targetBin = (freq / binRes).toInt()

        var maxBin = 0
        var maxVal = Float.NEGATIVE_INFINITY
        for (i in dbSpec.indices) {
            if (dbSpec[i] > maxVal) {
                maxVal = dbSpec[i]
                maxBin = i
            }
        }
        assertTrue(kotlin.math.abs(maxBin - targetBin) <= 2, "Max peak should be near 1kHz")
    }

    @Test
    fun testFakeLosslessDetectionAt16kHzWithPrecedingNotchEq() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 构造频谱：在 11kHz 处设置 20dB 陷波凹陷（13kHz 恢复至 -20dB），在 16kHz 处设置持续低通截断
        for (i in 0 until bins) {
            val f = i * binRes
            when {
                f in 10800.0..11500.0 -> spectrum[i] = -42f

                // 11kHz 陷波
                f < 16000 -> spectrum[i] = -20f

                // 正常活跃乐声
                else -> spectrum[i] = -75f // 16kHz 永久死寂低通
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 900,
                tier = AudioQualityTier.SQ,
            )

        // 不应被 11kHz 陷波劫持，必须准确命中 16kHz 假无损
        assertEquals(AudioQualityVerdict.FAKE_LOSSLESS, result.verdict)
        assertTrue(result.cutoffFrequencyHz in 15000..16800)
    }

    @Test
    fun testAuthenticLosslessDetection() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 构造真无损衰减频谱 (2kHz=-20dB, 20kHz=-32dB, 22kHz=-38dB)
        for (i in 0 until bins) {
            val f = i * binRes
            spectrum[i] = -20f - (f / 22050f) * 18f
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 950,
                tier = AudioQualityTier.SQ,
            )

        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
    }

    @Test
    fun testCdNativeAntiAliasingFilterNotMisclassifiedAs320kFake() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 构造正版 CD 在 20.5kHz~22.05kHz 处的抗混叠滤波滚降 (20.5kHz 以前 -25dB，20.5kHz~22.05kHz 跌落至 -80dB)
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 20500) {
                spectrum[i] = -25f - (f / 20500f) * 5f
            } else {
                spectrum[i] = -80f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 900,
                tier = AudioQualityTier.SQ,
            )

        // 必须判定为真无损，绝不能被误判为 320k 假无损
        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
    }

    @Test
    fun testAuthenticHiResWithoutUltrasoundRecognizedCorrectly() {
        val sampleRate = 96000
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 构造 96k 录音但乐器在 22kHz 以上无泛音的母带（自然衰减到底噪 -85dB，无 44.1k/48k 升频截止）
        for (i in 0 until bins) {
            val f = i * binRes
            spectrum[i] = -22f - (f / 22000f) * 60f
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 24,
                channels = 2,
                bitrateKbps = 2800,
                tier = AudioQualityTier.HiRes,
            )

        // 必须承认其为 Hi-Res
        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
        assertTrue(result.description.contains("高解析"))
    }

    @Test
    fun testUpsampledHiResDetection() {
        val sampleRate = 96000
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 构造 44.1k 升频为 96k 的频谱 (21.8kHz 处阶跃跌落，24kHz 以上全平底噪 -90dB)
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 21800) {
                spectrum[i] = -22f - (f / 21800f) * 15f
            } else {
                spectrum[i] = -90f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 24,
                channels = 2,
                bitrateKbps = 2800,
                tier = AudioQualityTier.HiRes,
            )

        assertEquals(AudioQualityVerdict.UPSAMPLED_HIRES, result.verdict)
    }

    @Test
    fun testUpsampledHiResDetectionAt19500HzGap() {
        val sampleRate = 96000
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 构造 19.5kHz 处截断的 96k 升频测试数据
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 19500) {
                spectrum[i] = -22f - (f / 19500f) * 15f
            } else {
                spectrum[i] = -90f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 24,
                channels = 2,
                bitrateKbps = 2800,
                tier = AudioQualityTier.HiRes,
            )

        assertEquals(AudioQualityVerdict.UPSAMPLED_HIRES, result.verdict)
    }

    @Test
    fun testVotingMechanismSingleFakeSliceDoesNotMisclassifyFullTrack() {
        val sampleRate = 44100
        val fakeSlice =
            AudioAuditResult(
                verdict = AudioQualityVerdict.FAKE_LOSSLESS,
                cutoffFrequencyHz = 16000,
                confidenceScore = 0.96f,
                sampleRateHz = sampleRate,
            )
        val authenticSlice1 =
            AudioAuditResult(
                verdict = AudioQualityVerdict.AUTHENTIC,
                cutoffFrequencyHz = 22050,
                confidenceScore = 0.99f,
                sampleRateHz = sampleRate,
            )
        val authenticSlice2 =
            AudioAuditResult(
                verdict = AudioQualityVerdict.AUTHENTIC,
                cutoffFrequencyHz = 22050,
                confidenceScore = 0.99f,
                sampleRateHz = sampleRate,
            )

        // 1 票假无损（局部弱音切片），2 票真无损 -> 表决判定为真无损
        val voted = AudioQualityAuditor.voteAuditResults(listOf(fakeSlice, authenticSlice1, authenticSlice2))
        assertEquals(AudioQualityVerdict.AUTHENTIC, voted.verdict)
    }

    @Test
    fun testVotingMechanismMajorityFakeSlicesConfirmedAsFakeLossless() {
        val sampleRate = 44100
        val fakeSlice1 =
            AudioAuditResult(
                verdict = AudioQualityVerdict.FAKE_LOSSLESS,
                cutoffFrequencyHz = 16000,
                confidenceScore = 0.96f,
                sampleRateHz = sampleRate,
            )
        val fakeSlice2 =
            AudioAuditResult(
                verdict = AudioQualityVerdict.FAKE_LOSSLESS,
                cutoffFrequencyHz = 16200,
                confidenceScore = 0.96f,
                sampleRateHz = sampleRate,
            )
        val authenticSlice =
            AudioAuditResult(
                verdict = AudioQualityVerdict.AUTHENTIC,
                cutoffFrequencyHz = 22050,
                confidenceScore = 0.99f,
                sampleRateHz = sampleRate,
            )

        // 2 票假无损 -> 确认假无损
        val voted = AudioQualityAuditor.voteAuditResults(listOf(fakeSlice1, fakeSlice2, authenticSlice))
        assertEquals(AudioQualityVerdict.FAKE_LOSSLESS, voted.verdict)
    }

    @Test
    fun testAuthentic96kHiResWithHardwareFilterAt46kHzNotDegraded() {
        val sampleRate = 96000
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 构造超宽频 Hi-Res：泛音平缓延伸至 44kHz (-35dB)，并在 46kHz 处遭遇声卡硬件抗混叠硬截断 (46k~48k 跌至 -85dB)
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 46000) {
                spectrum[i] = -20f - (f / 46000f) * 15f // 46k 处约 -35dB
            } else {
                spectrum[i] = -85f // 46k 以上硬件切除
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 24,
                channels = 2,
                bitrateKbps = 3200,
                tier = AudioQualityTier.HiRes,
            )

        // 判定为 Hi-Res（46kHz 硬件低通频段）
        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
        assertTrue(result.description.contains("高解析"))
    }

    @Test
    fun testSingleSliceFakeLosslessDowngradedToIndeterminate() {
        val sampleRate = 44100
        val singleFakeSlice =
            AudioAuditResult(
                verdict = AudioQualityVerdict.FAKE_LOSSLESS,
                cutoffFrequencyHz = 16000,
                confidenceScore = 0.96f,
                sampleRateHz = sampleRate,
            )

        // 单切片样本置信度不足 -> 降级为 INDETERMINATE
        val voted = AudioQualityAuditor.voteAuditResults(listOf(singleFakeSlice))
        assertEquals(AudioQualityVerdict.INDETERMINATE, voted.verdict)
    }

    // 黄金样本库（Golden Regression Test Suite）

    @Test
    fun testGoldenAuthenticCdPopVocal() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟人声母带频谱：中频（2k~6k 约 -18dB），高频（20kHz 约 -35dB），22.05kHz 滤波滚降
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 20000) {
                spectrum[i] = -18f - (f / 20000f) * 17f
            } else {
                spectrum[i] = -35f - ((f - 20000f) / 2050f) * 45f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 950,
                tier = AudioQualityTier.SQ,
            )

        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
    }

    @Test
    fun testGoldenAuthenticAcousticGuitarSolo() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟纯木吉他/弱音器乐独奏：12kHz 以上能量自然平缓衰减到底噪 -70dB，无任何阶跃截断
        for (i in 0 until bins) {
            val f = i * binRes
            spectrum[i] = -22f - (f / 22050f) * 48f
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 750,
                tier = AudioQualityTier.SQ,
            )

        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
    }

    @Test
    fun testGoldenAuthenticOrchestraSymphony() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟交响乐：宽动态全频延伸，铜管与打击乐泛音直达 21.5kHz
        for (i in 0 until bins) {
            val f = i * binRes
            spectrum[i] = -15f - (f / 22050f) * 20f
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 1020,
                tier = AudioQualityTier.SQ,
            )

        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
    }

    @Test
    fun testGoldenAuthenticHiRes192kMaster() {
        val sampleRate = 192000
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟 192kHz 原生母带：超声泛音一直自然延伸至 60kHz+，在 85kHz 处声卡硬件滤波
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 85000) {
                spectrum[i] = -20f - (f / 85000f) * 25f
            } else {
                spectrum[i] = -90f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 24,
                channels = 2,
                bitrateKbps = 6200,
                tier = AudioQualityTier.Master,
            )

        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
        assertTrue(result.description.contains("高解析"))
    }

    @Test
    fun testGoldenFakeLossless192kMp3Transcode() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟 192k MP3 转 FLAC：在 18.2kHz 处发生 30dB 陡峭砖墙硬截断
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 18200) {
                spectrum[i] = -22f - (f / 18200f) * 12f
            } else {
                spectrum[i] = -82f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 900,
                tier = AudioQualityTier.SQ,
            )

        assertEquals(AudioQualityVerdict.FAKE_LOSSLESS, result.verdict)
        assertTrue(result.cutoffFrequencyHz in 17500..18800)
    }

    @Test
    fun testGoldenFakeLossless256kAacTranscode() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟 256k AAC 转 FLAC：在 18.5kHz 处发生 25dB 砖墙硬截断
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 18500) {
                spectrum[i] = -20f - (f / 18500f) * 10f
            } else {
                spectrum[i] = -80f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 920,
                tier = AudioQualityTier.SQ,
            )

        assertEquals(AudioQualityVerdict.FAKE_LOSSLESS, result.verdict)
        assertTrue(result.cutoffFrequencyHz in 18000..19200)
    }

    @Test
    fun testGoldenUpsampledFrom48kTo96kHiRes() {
        val sampleRate = 96000
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟 48kHz 母带升频至 96kHz：在 23.9kHz 处出现 48k 原生低通截止
        for (i in 0 until bins) {
            val f = i * binRes
            if (f < 23900) {
                spectrum[i] = -22f - (f / 23900f) * 10f
            } else {
                spectrum[i] = -90f
            }
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 24,
                channels = 2,
                bitrateKbps = 2800,
                tier = AudioQualityTier.HiRes,
            )

        assertEquals(AudioQualityVerdict.UPSAMPLED_HIRES, result.verdict)
        assertTrue(result.cutoffFrequencyHz in 23500..24500)
    }

    @Test
    fun testGoldenWarmVintageAnalogMastering() {
        val sampleRate = 44100
        val bins = 2048
        val binRes = (sampleRate / 2f) / bins
        val spectrum = FloatArray(bins)

        // 模拟磁带录音：高频自 10k 滚降至 20k 处 -65dB，无阶跃截断
        for (i in 0 until bins) {
            val f = i * binRes
            spectrum[i] = -18f - (f / 22050f) * 48f
        }

        val result =
            AudioQualityAuditor.evaluateSpectrum(
                spectrum = spectrum,
                sampleRate = sampleRate,
                bitDepth = 16,
                channels = 2,
                bitrateKbps = 820,
                tier = AudioQualityTier.SQ,
            )

        // 必须判定为真无损，并在详情中注明偏暖风格
        assertEquals(AudioQualityVerdict.AUTHENTIC, result.verdict)
        assertTrue(result.details.contains("滚降") || result.details.contains("偏暖"))
    }

    @Test
    fun testFlacHeaderSeekTableAndMiniFlacBuilder() {
        val sampleRate = 44100
        val totalSamples = sampleRate.toLong() * 240L // 240s
        val streamInfo = ByteArray(34)
        // sampleRate (20 bits) + channels-1 (3 bits) + bps-1 (5 bits) + totalSamples (36 bits)
        streamInfo[10] = ((sampleRate ushr 12) and 0xFF).toByte()
        streamInfo[11] = ((sampleRate ushr 4) and 0xFF).toByte()
        streamInfo[12] = (((sampleRate and 0x0F) shl 4) or (1 shl 1) or 0).toByte() // 2ch, 16-bit
        streamInfo[13] = ((15 shl 4) or ((totalSamples ushr 32).toInt() and 0x0F)).toByte()
        streamInfo[14] = ((totalSamples ushr 24) and 0xFF).toByte()
        streamInfo[15] = ((totalSamples ushr 16) and 0xFF).toByte()
        streamInfo[16] = ((totalSamples ushr 8) and 0xFF).toByte()
        streamInfo[17] = (totalSamples and 0xFF).toByte()
        // Non-zero MD5 to verify buildMiniFlacBytes clears it
        streamInfo[18] = 0x5A
        streamInfo[33] = 0x7F

        val seekPayload = ByteArray(3 * 18)
        val seekSamples = listOf((totalSamples * 0.30).toLong(), (totalSamples * 0.50).toLong(), (totalSamples * 0.70).toLong())
        val seekOffsets = listOf(9_000_000L, 15_000_000L, 21_000_000L)
        for (idx in 0..2) {
            val base = idx * 18
            for (b in 0..7) {
                seekPayload[base + b] = ((seekSamples[idx] ushr ((7 - b) * 8)) and 0xFF).toByte()
                seekPayload[base + 8 + b] = ((seekOffsets[idx] ushr ((7 - b) * 8)) and 0xFF).toByte()
            }
            seekPayload[base + 16] = 0x10
            seekPayload[base + 17] = 0x00 // 4096 samples
        }

        // Build: fLaC + STREAMINFO(not last) + SEEKTABLE(last)
        val header = ByteArray(4 + 4 + 34 + 4 + seekPayload.size)
        header[0] = 'f'.code.toByte()
        header[1] = 'L'.code.toByte()
        header[2] = 'a'.code.toByte()
        header[3] = 'C'.code.toByte()
        header[4] = 0x00
        header[7] = 34
        System.arraycopy(streamInfo, 0, header, 8, 34)
        val stPos = 42
        header[stPos] = (0x80 or 3).toByte()
        header[stPos + 3] = seekPayload.size.toByte()
        System.arraycopy(seekPayload, 0, header, stPos + 4, seekPayload.size)

        val info = FlacRangeProbe.parseFlacHeaderAndSeekTable(header)
        assertTrue(info != null)
        assertEquals(sampleRate, info!!.sampleRateHz)
        assertEquals(2, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals(totalSamples, info.totalSamples)
        assertEquals(3, info.seekPoints.size)
        assertEquals(header.size.toLong(), info.audioStartOffset)

        val contentLength = 31_945_085L
        val ranges = FlacRangeProbe.selectFlacProbeRanges(info, contentLength, targetSliceSeconds = 1.5)
        assertEquals(3, ranges.size)
        for (r in ranges) {
            val size = r.last - r.first + 1
            assertTrue(size in (160L * 1024L)..(512L * 1024L), "Unexpected slice size: $size")
        }

        val fakeFrames = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 0x01, 0x02)
        val mini = FlacRangeProbe.buildMiniFlacBytes(info.streamInfoPayload, fakeFrames)
        assertEquals(46, mini.size)
        assertEquals(0x80.toByte(), mini[4]) // isLast=1, type=STREAMINFO
        assertEquals(0, mini[8 + 13].toInt() and 0x0F) // total_samples cleared
        assertEquals(0.toByte(), mini[8 + 18]) // MD5 cleared
        assertEquals(0.toByte(), mini[8 + 33])
    }

    @Test
    fun testFlacHeaderWithTruncatedTrailingPictureUsesResolvedAudioStart() {
        val header = ByteArray(4 + 4 + 34 + 4 + 10)
        header[0] = 'f'.code.toByte()
        header[1] = 'L'.code.toByte()
        header[2] = 'a'.code.toByte()
        header[3] = 'C'.code.toByte()
        header[4] = 0x00
        header[7] = 34
        // 44100 Hz, 2ch, 16-bit
        header[8 + 10] = ((44100 ushr 12) and 0xFF).toByte()
        header[8 + 11] = ((44100 ushr 4) and 0xFF).toByte()
        header[8 + 12] = (((44100 and 0x0F) shl 4) or (1 shl 1)).toByte()
        header[8 + 13] = (15 shl 4).toByte()
        // Truncated PICTURE block (declares 50000 bytes, only 10 bytes present)
        header[42] = (0x80 or 6).toByte()
        header[43] = 0x00
        header[44] = 0xC3.toByte()
        header[45] = 0x50

        assertEquals(null, FlacRangeProbe.parseFlacHeaderAndSeekTable(header))
        val resolved = FlacRangeProbe.parseFlacHeaderAndSeekTable(header, resolvedAudioStartOffset = 50_046L)
        assertTrue(resolved != null)
        assertEquals(50_046L, resolved!!.audioStartOffset)
    }

    @Test
    fun testStereoCollapseDetectorFlagsJointStereoAndAllowsTrueStereoOrMono() {
        val sr = 44100
        val n = 24576 // ~0.56s
        val freqsMid = listOf(4000.0, 14200.0, 14800.0, 15300.0, 16800.0, 17400.0, 18100.0)
        val freqsWideBelowOnly = listOf(14200.0, 14800.0, 15300.0)
        val freqsWideAbove = listOf(16800.0, 17400.0, 18100.0)

        fun buildStereo(
            wideBelow: Boolean,
            wideAbove: Boolean,
        ): Pair<FloatArray, FloatArray> {
            val left = FloatArray(n)
            val right = FloatArray(n)
            for (i in 0 until n) {
                val t = i.toDouble() / sr
                var l = 0.0
                var r = 0.0
                for (f in freqsMid) {
                    val s = 0.08 * sin(2.0 * PI * f * t)
                    l += s
                    r += s
                }
                if (wideBelow) {
                    for (f in freqsWideBelowOnly) {
                        val s = 0.07 * sin(2.0 * PI * (f + 130.0) * t)
                        l += s
                        r -= s
                    }
                }
                if (wideAbove) {
                    for (f in freqsWideAbove) {
                        val s = 0.07 * sin(2.0 * PI * (f + 130.0) * t)
                        l += s
                        r -= s
                    }
                }
                left[i] = l.toFloat()
                right[i] = r.toFloat()
            }
            return left to right
        }

        val (fakeL, fakeR) = buildStereo(wideBelow = true, wideAbove = false)
        val hit = AudioQualityAuditor.detectStereoCollapseCutoff(fakeL, fakeR, sr)
        assertTrue(hit != null, "Expected stereo collapse hit on joint-stereo fake")
        assertEquals(16000, hit!!.cutoffFrequencyHz)
        assertTrue(hit.postCorr >= 0.88f)
        assertTrue(hit.sideDropDb >= 12f)

        val (trueL, trueR) = buildStereo(wideBelow = true, wideAbove = true)
        assertEquals(null, AudioQualityAuditor.detectStereoCollapseCutoff(trueL, trueR, sr))

        val (monoL, monoR) = buildStereo(wideBelow = false, wideAbove = false)
        assertEquals(null, AudioQualityAuditor.detectStereoCollapseCutoff(monoL, monoR, sr))
    }

    @Test
    fun testZeroPadded24BitDetection() {
        assertTrue(AudioQualityAuditor.detectZeroPadded24Bit(lsb8OrMask = 0, activeSampleCount = 8192))
        assertEquals(false, AudioQualityAuditor.detectZeroPadded24Bit(lsb8OrMask = 0x04, activeSampleCount = 8192))
        assertEquals(false, AudioQualityAuditor.detectZeroPadded24Bit(lsb8OrMask = 0, activeSampleCount = 512))
    }
}
