package org.melodist.playback

import org.melodist.model.AudioQualityTier
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 音频频谱计算与真假无损判定算法。
 */
internal object AudioSpectrumAnalyzer {
    const val FFT_SIZE = 4096
    const val FFT_HOP = FFT_SIZE / 2
    const val MAX_STFT_FRAMES = 24

    fun calculateRms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sumSquares = 0.0
        for (s in samples) {
            sumSquares += (s * s)
        }
        return sqrt(sumSquares / samples.size).toFloat()
    }

    /**
     * 在线性功率域（Power Spectrum Density）计算 50% 重叠加窗 FFT，严格除以 N^2 归一化。
     */
    fun computeLinearPowerSpectrum(samples: FloatArray): FloatArray {
        val spectrumBins = FFT_SIZE / 2
        val accumulatedPower = FloatArray(spectrumBins)

        if (samples.size < FFT_SIZE) {
            val padded = FloatArray(FFT_SIZE)
            System.arraycopy(samples, 0, padded, 0, samples.size)
            applyHanningWindow(padded)
            val real = padded.clone()
            val imag = FloatArray(FFT_SIZE)
            radix2Fft(real, imag)
            val singleNorm = (FFT_SIZE.toDouble() * FFT_SIZE.toDouble()).toFloat()
            for (i in 0 until spectrumBins) {
                accumulatedPower[i] = (real[i] * real[i] + imag[i] * imag[i]) / singleNorm
            }
            return accumulatedPower
        }

        val numFrames = min((samples.size - FFT_SIZE) / FFT_HOP + 1, MAX_STFT_FRAMES)
        val normFactor = (FFT_SIZE.toDouble() * FFT_SIZE.toDouble() * numFrames).toFloat()

        for (f in 0 until numFrames) {
            val start = f * FFT_HOP
            val frameData = FloatArray(FFT_SIZE)
            System.arraycopy(samples, start, frameData, 0, FFT_SIZE)
            applyHanningWindow(frameData)

            val real = frameData.clone()
            val imag = FloatArray(FFT_SIZE)
            radix2Fft(real, imag)

            for (i in 0 until spectrumBins) {
                accumulatedPower[i] += (real[i] * real[i] + imag[i] * imag[i]) / normFactor
            }
        }

        return accumulatedPower
    }

    fun detectZeroPadded24Bit(
        lsb8OrMask: Int,
        activeSampleCount: Int,
    ): Boolean = activeSampleCount >= 4096 && lsb8OrMask == 0

    fun detectStereoCollapseCutoff(
        leftSamples: FloatArray,
        rightSamples: FloatArray,
        sampleRate: Int,
    ): AudioQualityAuditor.StereoCollapseHit? {
        val len = min(leftSamples.size, rightSamples.size)
        if (len < FFT_SIZE || sampleRate < 40000) return null

        val spectrumBins = FFT_SIZE / 2
        val numFrames = min((len - FFT_SIZE) / FFT_HOP + 1, MAX_STFT_FRAMES)
        val norm = FFT_SIZE.toDouble() * FFT_SIZE.toDouble() * numFrames

        val pL = DoubleArray(spectrumBins)
        val pR = DoubleArray(spectrumBins)
        val pMid = DoubleArray(spectrumBins)
        val pSide = DoubleArray(spectrumBins)
        val crossReal = DoubleArray(spectrumBins)

        val lReal = FloatArray(FFT_SIZE)
        val lImag = FloatArray(FFT_SIZE)
        val rReal = FloatArray(FFT_SIZE)
        val rImag = FloatArray(FFT_SIZE)

        for (f in 0 until numFrames) {
            val start = f * FFT_HOP
            System.arraycopy(leftSamples, start, lReal, 0, FFT_SIZE)
            System.arraycopy(rightSamples, start, rReal, 0, FFT_SIZE)
            lImag.fill(0f)
            rImag.fill(0f)
            applyHanningWindow(lReal)
            applyHanningWindow(rReal)
            radix2Fft(lReal, lImag)
            radix2Fft(rReal, rImag)

            for (i in 0 until spectrumBins) {
                val lr = lReal[i].toDouble()
                val li = lImag[i].toDouble()
                val rr = rReal[i].toDouble()
                val ri = rImag[i].toDouble()
                val midR = (lr + rr) * 0.5
                val midI = (li + ri) * 0.5
                val sideR = (lr - rr) * 0.5
                val sideI = (li - ri) * 0.5

                pL[i] += (lr * lr + li * li) / norm
                pR[i] += (rr * rr + ri * ri) / norm
                pMid[i] += (midR * midR + midI * midI) / norm
                pSide[i] += (sideR * sideR + sideI * sideI) / norm
                crossReal[i] += (lr * rr + li * ri) / norm
            }
        }

        val nyquistHz = sampleRate / 2
        val binResHz = nyquistHz.toDouble() / spectrumBins

        fun meanPower(
            arr: DoubleArray,
            startHz: Int,
            endHz: Int,
        ): Double {
            val sb = (startHz / binResHz).toInt().coerceIn(0, spectrumBins - 1)
            val eb = (endHz / binResHz).toInt().coerceIn(0, spectrumBins - 1)
            if (eb <= sb) return arr[sb]
            var sum = 0.0
            for (k in sb..eb) sum += arr[k]
            return sum / (eb - sb + 1)
        }

        fun bandCorr(
            startHz: Int,
            endHz: Int,
        ): Double {
            val sb = (startHz / binResHz).toInt().coerceIn(0, spectrumBins - 1)
            val eb = (endHz / binResHz).toInt().coerceIn(0, spectrumBins - 1)
            if (eb <= sb) return 0.0
            var cSum = 0.0
            var lSum = 0.0
            var rSum = 0.0
            for (k in sb..eb) {
                cSum += crossReal[k]
                lSum += pL[k]
                rSum += pR[k]
            }
            val denom = sqrt(lSum * rSum)
            return if (denom > 1e-18) cSum / denom else 0.0
        }

        val midRefDb = 10.0 * log10(max(meanPower(pMid, 2000, 8000), 1e-18))

        for (fc in listOf(16000, 17000, 18000)) {
            val preStart = max(2000, fc - 2500)
            val preEnd = fc - 200
            val postStart = fc + 200
            val postEnd = min(nyquistHz - 200, fc + 2500)
            if (postEnd <= postStart + 400) continue

            val preMidDb = 10.0 * log10(max(meanPower(pMid, preStart, preEnd), 1e-18))
            val postMidDb = 10.0 * log10(max(meanPower(pMid, postStart, postEnd), 1e-18))
            val preSideDb = 10.0 * log10(max(meanPower(pSide, preStart, preEnd), 1e-18))
            val postSideDb = 10.0 * log10(max(meanPower(pSide, postStart, postEnd), 1e-18))

            val preCorr = bandCorr(preStart, preEnd)
            val postCorr = bandCorr(postStart, postEnd)
            val corrJump = postCorr - preCorr
            val sideDropDb = preSideDb - postSideDb

            if (preMidDb >= midRefDb - 34.0 &&
                postMidDb >= -118.0 &&
                preCorr <= 0.68 &&
                postCorr >= 0.88 &&
                corrJump >= 0.32 &&
                sideDropDb >= 12.0
            ) {
                return AudioQualityAuditor.StereoCollapseHit(
                    cutoffFrequencyHz = fc,
                    preCorr = preCorr.toFloat(),
                    postCorr = postCorr.toFloat(),
                    sideDropDb = sideDropDb.toFloat(),
                )
            }
        }
        return null
    }

    /**
     * 线性功率域平均合并，最后统一做对数换算为物理标准 dBFS。
     */
    fun convertPowerSpectrumsToDb(spectrums: List<FloatArray>): FloatArray {
        if (spectrums.isEmpty()) return FloatArray(FFT_SIZE / 2) { -120f }
        val size = spectrums[0].size
        val avgPower = FloatArray(size)
        for (spec in spectrums) {
            for (i in 0 until size) {
                avgPower[i] += spec[i] / spectrums.size
            }
        }

        val dbSpectrum = FloatArray(size)
        for (i in 0 until size) {
            val p = max(avgPower[i], 1e-15f)
            dbSpectrum[i] = (10.0 * log10(p.toDouble())).toFloat()
        }
        return dbSpectrum
    }

    /**
     * 移动窗口平滑算法（约 400Hz 窗口），滤除梳状谐波毛刺，提取真实频响包络。
     */
    fun smoothSpectrumEnvelope(
        spectrum: FloatArray,
        windowBins: Int = 15,
    ): FloatArray {
        val size = spectrum.size
        val smoothed = FloatArray(size)
        val halfW = windowBins / 2

        for (i in 0 until size) {
            val start = max(0, i - halfW)
            val end = min(size - 1, i + halfW)
            var sum = 0f
            for (k in start..end) {
                sum += spectrum[k]
            }
            smoothed[i] = sum / (end - start + 1)
        }
        return smoothed
    }

    private fun getBandAverageDb(
        spectrum: FloatArray,
        binResHz: Float,
        startHz: Int,
        endHz: Int,
    ): Float {
        val startBin = (startHz / binResHz).toInt().coerceIn(0, spectrum.size - 1)
        val endBin = (endHz / binResHz).toInt().coerceIn(0, spectrum.size - 1)
        if (startBin >= endBin) return spectrum[startBin]
        var sum = 0f
        for (i in startBin..endBin) sum += spectrum[i]
        return sum / (endBin - startBin + 1)
    }

    /**
     * 频谱特征判定逻辑。
     */
    fun evaluateSpectrum(
        spectrum: FloatArray,
        sampleRate: Int,
        bitDepth: Int,
        channels: Int,
        bitrateKbps: Int,
        tier: AudioQualityTier,
    ): AudioAuditResult {
        val nyquistHz = sampleRate / 2
        val binResolutionHz = nyquistHz.toFloat() / spectrum.size

        val windowBins = max(5, (400 / binResolutionHz).toInt())
        val smoothed = smoothSpectrumEnvelope(spectrum, windowBins)

        val midRefDb = getBandAverageDb(smoothed, binResolutionHz, 2000, 8000)

        val scanStartBin = (10000 / binResolutionHz).toInt().coerceIn(0, smoothed.size - 1)
        val scanEndBin = ((min(nyquistHz.toFloat(), 25000f)) / binResolutionHz).toInt().coerceIn(0, smoothed.size - 1)
        val stepBins = max(3, (800 / binResolutionHz).toInt())
        val activeSignalThresholdDb = midRefDb - 28f

        var brickwallCutoffHz = 0
        var maxCliffDepthDb = 0f

        for (i in (scanEndBin - stepBins - 1) downTo scanStartBin) {
            val centerFreqHz = ((i + stepBins / 2) * binResolutionHz).toInt()
            val preStartHz = max(2000, centerFreqHz - 600)
            val postStartHz = min(nyquistHz, centerFreqHz + 200)
            val postEndHz = min(nyquistHz, centerFreqHz + 1600)

            val preEnergy = getBandAverageDb(smoothed, binResolutionHz, preStartHz, centerFreqHz)
            val postEnergy = getBandAverageDb(smoothed, binResolutionHz, postStartHz, postEndHz)
            val cliffDepth = preEnergy - postEnergy

            if (smoothed[i] >= activeSignalThresholdDb && cliffDepth >= 18f) {
                brickwallCutoffHz = centerFreqHz
                maxCliffDepthDb = cliffDepth
                break
            }
        }

        if (sampleRate >= 88200 && (tier == AudioQualityTier.HiRes || tier == AudioQualityTier.Master)) {
            if (brickwallCutoffHz in 19201..24500 && maxCliffDepthDb >= 18f) {
                val baseRate = if (brickwallCutoffHz <= 22500) "44.1kHz" else "48kHz"
                return AudioAuditResult(
                    verdict = AudioQualityVerdict.UPSAMPLED_HIRES,
                    cutoffFrequencyHz = brickwallCutoffHz,
                    confidenceScore = 0.98f,
                    sampleRateHz = sampleRate,
                    bitDepth = bitDepth,
                    channels = channels,
                    bitrateKbps = bitrateKbps,
                    description = "疑似 $baseRate 升频",
                    details = "在 ${(brickwallCutoffHz / 1000.0).format(1)} kHz 检测到标准母带截断，未见有效超声泛音。",
                )
            }
        }

        if (tier == AudioQualityTier.SQ || tier == AudioQualityTier.HiRes || tier == AudioQualityTier.Master) {
            if (maxCliffDepthDb >= 18f && brickwallCutoffHz in 14000..19200) {
                val (verdictDesc, detailsDesc) =
                    when (brickwallCutoffHz) {
                        in 14000..16800 -> "疑似 128k 有损转码" to "128kbps 低通截断特征"
                        else -> "疑似 192k~256k 有损转码" to "中高码率低通截断特征"
                    }

                return AudioAuditResult(
                    verdict = AudioQualityVerdict.FAKE_LOSSLESS,
                    cutoffFrequencyHz = brickwallCutoffHz,
                    confidenceScore = 0.96f,
                    sampleRateHz = sampleRate,
                    bitDepth = bitDepth,
                    channels = channels,
                    bitrateKbps = bitrateKbps,
                    description = verdictDesc,
                    details = "在 ${(brickwallCutoffHz / 1000.0).format(1)} kHz 检测到陡峭低通截断，符合 $detailsDesc。",
                )
            }
        }

        val isHiResAuthentic = (sampleRate >= 88200 || (sampleRate > 48000 && bitDepth > 16) || bitDepth >= 24) && maxCliffDepthDb < 18f
        val hasUltrasoundEnergy =
            sampleRate >= 88200 && isHiResAuthentic && getBandAverageDb(smoothed, binResolutionHz, 26000, min(nyquistHz, 30000)) > (midRefDb - 42f)
        val highFreqDb = getBandAverageDb(smoothed, binResolutionHz, 19500, min(nyquistHz, 20500))
        val isWarmMaster = sampleRate <= 48000 && highFreqDb < midRefDb - 25f

        return AudioAuditResult(
            verdict = AudioQualityVerdict.AUTHENTIC,
            cutoffFrequencyHz = nyquistHz,
            confidenceScore = 0.99f,
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channels = channels,
            bitrateKbps = bitrateKbps,
            description = if (isHiResAuthentic) "真高解析度" else "真无损",
            details =
                when {
                    hasUltrasoundEnergy -> "超声泛音自然充沛，完整覆盖高解析频宽。"
                    isHiResAuthentic -> "母带高频自然延伸，未见升频截断。"
                    isWarmMaster -> "高频随母带风格自然滚降，未见有损截断。"
                    else -> "频响完整延伸至 ${(nyquistHz / 1000.0).format(1)} kHz，高频泛音自然。"
                },
        )
    }

    private fun Double.format(digits: Int) = String.format(Locale.US, "%.${digits}f", this)

    private fun applyHanningWindow(data: FloatArray) {
        val n = data.size
        for (i in 0 until n) {
            val multiplier = 0.5 * (1 - cos(2.0 * PI * i / (n - 1)))
            data[i] = (data[i] * multiplier).toFloat()
        }
    }

    private fun radix2Fft(
        real: FloatArray,
        imag: FloatArray,
    ) {
        val n = real.size
        var j = 0
        for (i in 0 until n - 1) {
            if (i < j) {
                val tempR = real[i]
                real[i] = real[j]
                real[j] = tempR
                val tempI = imag[i]
                imag[i] = imag[j]
                imag[j] = tempI
            }
            var k = n shr 1
            while (k <= j) {
                j -= k
                k = k shr 1
            }
            j += k
        }

        var len = 2
        while (len <= n) {
            val halfLen = len shr 1
            val angle = -2.0 * PI / len
            val wStepR = cos(angle).toFloat()
            val wStepI = sin(angle).toFloat()

            var i = 0
            while (i < n) {
                var wR = 1.0f
                var wI = 0.0f
                for (k in 0 until halfLen) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + halfLen] * wR - imag[i + k + halfLen] * wI
                    val vI = real[i + k + halfLen] * wI + imag[i + k + halfLen] * wR

                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + halfLen] = uR - vR
                    imag[i + k + halfLen] = uI - vI

                    val nextWR = wR * wStepR - wI * wStepI
                    val nextWI = wR * wStepI + wI * wStepR
                    wR = nextWR
                    wI = nextWI
                }
                i += len
            }
            len = len shl 1
        }
    }
}
