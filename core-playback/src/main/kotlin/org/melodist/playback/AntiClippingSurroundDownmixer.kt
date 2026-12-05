package org.melodist.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.tanh

/**
 * 环绕声/全景声 (5.1 / 7.1 / 7.1.4) 空间双耳下混音频处理器。
 * 在 ITU-R BS.775 矩阵基础上结合 LFE 低通混入、侧/后环绕双耳 ITD/头影 ILD 滤波、
 * 早期空间反射延时与动态包络限幅，保证响度均衡与不削波输出。
 */
class AntiClippingSurroundDownmixer : BaseAudioProcessor() {
    private val engine = SpatialDownmixEngine()
    private var reusableScratchBytes = ByteArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supported =
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_24BIT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_32BIT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supported) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return if (inputAudioFormat.channelCount > 2) {
            engine.configure(inputAudioFormat.sampleRate.coerceAtLeast(8000))
            AudioProcessor.AudioFormat(
                inputAudioFormat.sampleRate,
                2,
                inputAudioFormat.encoding,
            )
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        engine.reset()
    }

    override fun onReset() {
        engine.reset()
        reusableScratchBytes = ByteArray(0)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val inputChannelCount = inputAudioFormat.channelCount
        val encoding = inputAudioFormat.encoding
        val bytesPerSample =
            when (encoding) {
                C.ENCODING_PCM_16BIT -> 2
                C.ENCODING_PCM_24BIT -> 3
                C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
                else -> 2
            }
        val bytesPerFrame = inputChannelCount * bytesPerSample
        val frameCount = remaining / bytesPerFrame
        if (frameCount <= 0) return

        val outSize = frameCount * 2 * bytesPerSample
        val outBuf = replaceOutputBuffer(outSize)
        outBuf.order(ByteOrder.LITTLE_ENDIAN)

        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                engine.processPcm16(inputBuffer, outBuf, frameCount, inputChannelCount)
            }

            C.ENCODING_PCM_24BIT -> {
                if (reusableScratchBytes.size < outSize) {
                    reusableScratchBytes = ByteArray(outSize)
                }
                engine.processPcm24(inputBuffer, reusableScratchBytes, frameCount, inputChannelCount)
                outBuf.put(reusableScratchBytes, 0, outSize)
            }

            C.ENCODING_PCM_32BIT -> {
                engine.processPcm32(inputBuffer, outBuf, frameCount, inputChannelCount)
            }

            C.ENCODING_PCM_FLOAT -> {
                engine.processFloat(inputBuffer, outBuf, frameCount, inputChannelCount)
            }
        }
        outBuf.flip()
    }

    /**
     * 有状态空间双耳下混引擎，跨音频缓冲区连续保持滤波器与延时线状态。
     */
    class SpatialDownmixEngine(
        sampleRate: Int = 44100,
    ) {
        private var currentSampleRate = sampleRate.coerceAtLeast(8000)

        // LFE 低通滤波系数 (~120Hz) 与左右头影低通系数 (~1100Hz)
        private var lfeAlpha = 0f
        private var shadowAlpha = 0f

        // 动态包络限幅器起音/释放系数
        private var attackCoeff = 0f
        private var releaseCoeff = 0f

        // 延时线参数与环形缓冲
        private var itdSamples = 18
        private var earlyLeftSamples = 420
        private var earlyRightSamples = 550
        private var delayMask = 1023
        private var delayBufferL = FloatArray(1024)
        private var delayBufferR = FloatArray(1024)
        private var delayWriteIdx = 0

        // 滤波器与限幅器状态
        private var lfeState = 0f
        private var shadowCrossL = 0f
        private var shadowCrossR = 0f
        private var limiterGain = 1f

        init {
            configure(currentSampleRate)
        }

        /**
         * 按目标采样率重算滤波器系数与延时缓冲并清零状态。
         *
         * @param sampleRate 音频采样率（Hz）
         */
        fun configure(sampleRate: Int) {
            val sr = sampleRate.coerceAtLeast(8000)
            currentSampleRate = sr
            lfeAlpha = (1.0 - exp(-2.0 * PI * 120.0 / sr)).toFloat()
            shadowAlpha = (1.0 - exp(-2.0 * PI * 1100.0 / sr)).toFloat()
            attackCoeff = exp(-1.0 / (0.0015 * sr)).toFloat()
            releaseCoeff = exp(-1.0 / (0.085 * sr)).toFloat()

            itdSamples = (0.00042f * sr).toInt().coerceAtLeast(4)
            earlyLeftSamples = (0.0095f * sr).toInt().coerceAtLeast(16)
            earlyRightSamples = (0.0125f * sr).toInt().coerceAtLeast(24)

            val minBuf = max(earlyRightSamples + 16, 1024)
            var cap = 1024
            while (cap < minBuf) cap = cap shl 1
            if (delayBufferL.size != cap) {
                delayBufferL = FloatArray(cap)
                delayBufferR = FloatArray(cap)
            }
            delayMask = cap - 1
            reset()
        }

        /**
         * 重置滤波器、延时线与动态限幅器状态。
         */
        fun reset() {
            delayBufferL.fill(0f)
            delayBufferR.fill(0f)
            delayWriteIdx = 0
            lfeState = 0f
            shadowCrossL = 0f
            shadowCrossR = 0f
            limiterGain = 1f
        }

        fun downmixPcm16ToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): ByteArray {
            val frameCount = inputBuffer.remaining() / (inputChannels * 2)
            val outputBytes = ByteArray(frameCount * 4)
            val outBuf = ByteBuffer.wrap(outputBytes).order(ByteOrder.LITTLE_ENDIAN)
            processPcm16(inputBuffer, outBuf, frameCount, inputChannels)
            return outputBytes
        }

        fun downmixPcm24ToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): ByteArray {
            val frameCount = inputBuffer.remaining() / (inputChannels * 3)
            val outputBytes = ByteArray(frameCount * 6)
            processPcm24(inputBuffer, outputBytes, frameCount, inputChannels)
            return outputBytes
        }

        fun downmixPcm32ToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): ByteArray {
            val frameCount = inputBuffer.remaining() / (inputChannels * 4)
            val outputBytes = ByteArray(frameCount * 8)
            val outBuf = ByteBuffer.wrap(outputBytes).order(ByteOrder.LITTLE_ENDIAN)
            processPcm32(inputBuffer, outBuf, frameCount, inputChannels)
            return outputBytes
        }

        fun downmixFloatToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): FloatArray {
            val frameCount = inputBuffer.remaining() / (inputChannels * 4)
            val output = FloatArray(frameCount * 2)
            var outIdx = 0
            val baseGain = if (inputChannels >= 8) BASE_GAIN_8CH else BASE_GAIN_6CH

            repeat(frameCount) {
                val fl = inputBuffer.float
                val fr = inputBuffer.float
                val c = if (inputChannels >= 3) inputBuffer.float else 0f
                val lfe = if (inputChannels >= 4) inputBuffer.float else 0f
                val ch5 = if (inputChannels >= 5) inputBuffer.float else 0f
                val ch6 = if (inputChannels >= 6) inputBuffer.float else 0f
                val ch7 = if (inputChannels >= 7) inputBuffer.float else 0f
                val ch8 = if (inputChannels >= 8) inputBuffer.float else 0f

                var topSumL = 0f
                var topSumR = 0f
                val extra = inputChannels - 8
                for (ch in 0 until extra) {
                    val s = inputBuffer.float
                    if (ch % 2 == 0) topSumL += s else topSumR += s
                }

                mixAndWriteNormalized(
                    fl,
                    fr,
                    c,
                    lfe,
                    ch5,
                    ch6,
                    ch7,
                    ch8,
                    topSumL,
                    topSumR,
                    inputChannels,
                    baseGain,
                ) { outL, outR ->
                    output[outIdx++] = softClipFloat(outL)
                    output[outIdx++] = softClipFloat(outR)
                }
            }
            return output
        }

        internal fun processPcm16(
            inputBuffer: ByteBuffer,
            outBuf: ByteBuffer,
            frameCount: Int,
            inputChannels: Int,
        ) {
            val baseGain = if (inputChannels >= 8) BASE_GAIN_8CH else BASE_GAIN_6CH
            val invMax = 1f / 32768f

            repeat(frameCount) {
                val fl = inputBuffer.short * invMax
                val fr = inputBuffer.short * invMax
                val c = if (inputChannels >= 3) inputBuffer.short * invMax else 0f
                val lfe = if (inputChannels >= 4) inputBuffer.short * invMax else 0f
                val ch5 = if (inputChannels >= 5) inputBuffer.short * invMax else 0f
                val ch6 = if (inputChannels >= 6) inputBuffer.short * invMax else 0f
                val ch7 = if (inputChannels >= 7) inputBuffer.short * invMax else 0f
                val ch8 = if (inputChannels >= 8) inputBuffer.short * invMax else 0f

                var topSumL = 0f
                var topSumR = 0f
                val extra = inputChannels - 8
                for (ch in 0 until extra) {
                    val s = inputBuffer.short * invMax
                    if (ch % 2 == 0) topSumL += s else topSumR += s
                }

                mixAndWriteNormalized(
                    fl,
                    fr,
                    c,
                    lfe,
                    ch5,
                    ch6,
                    ch7,
                    ch8,
                    topSumL,
                    topSumR,
                    inputChannels,
                    baseGain,
                ) { outL, outR ->
                    outBuf.putShort(softClipToShort(outL * 32767f))
                    outBuf.putShort(softClipToShort(outR * 32767f))
                }
            }
        }

        internal fun processPcm24(
            inputBuffer: ByteBuffer,
            outputBytes: ByteArray,
            frameCount: Int,
            inputChannels: Int,
        ) {
            val baseGain = if (inputChannels >= 8) BASE_GAIN_8CH else BASE_GAIN_6CH
            val invMax = 1f / 8388608f
            var outIdx = 0

            repeat(frameCount) {
                val fl = readInt24(inputBuffer) * invMax
                val fr = readInt24(inputBuffer) * invMax
                val c = if (inputChannels >= 3) readInt24(inputBuffer) * invMax else 0f
                val lfe = if (inputChannels >= 4) readInt24(inputBuffer) * invMax else 0f
                val ch5 = if (inputChannels >= 5) readInt24(inputBuffer) * invMax else 0f
                val ch6 = if (inputChannels >= 6) readInt24(inputBuffer) * invMax else 0f
                val ch7 = if (inputChannels >= 7) readInt24(inputBuffer) * invMax else 0f
                val ch8 = if (inputChannels >= 8) readInt24(inputBuffer) * invMax else 0f

                var topSumL = 0f
                var topSumR = 0f
                val extra = inputChannels - 8
                for (ch in 0 until extra) {
                    val s = readInt24(inputBuffer) * invMax
                    if (ch % 2 == 0) topSumL += s else topSumR += s
                }

                mixAndWriteNormalized(
                    fl,
                    fr,
                    c,
                    lfe,
                    ch5,
                    ch6,
                    ch7,
                    ch8,
                    topSumL,
                    topSumR,
                    inputChannels,
                    baseGain,
                ) { outL, outR ->
                    writeInt24(outputBytes, outIdx, softClipToInt24(outL * 8388607f))
                    outIdx += 3
                    writeInt24(outputBytes, outIdx, softClipToInt24(outR * 8388607f))
                    outIdx += 3
                }
            }
        }

        internal fun processPcm32(
            inputBuffer: ByteBuffer,
            outBuf: ByteBuffer,
            frameCount: Int,
            inputChannels: Int,
        ) {
            val baseGain = if (inputChannels >= 8) BASE_GAIN_8CH else BASE_GAIN_6CH
            val invMax = 1f / 2147483648f

            repeat(frameCount) {
                val fl = inputBuffer.int * invMax
                val fr = inputBuffer.int * invMax
                val c = if (inputChannels >= 3) inputBuffer.int * invMax else 0f
                val lfe = if (inputChannels >= 4) inputBuffer.int * invMax else 0f
                val ch5 = if (inputChannels >= 5) inputBuffer.int * invMax else 0f
                val ch6 = if (inputChannels >= 6) inputBuffer.int * invMax else 0f
                val ch7 = if (inputChannels >= 7) inputBuffer.int * invMax else 0f
                val ch8 = if (inputChannels >= 8) inputBuffer.int * invMax else 0f

                var topSumL = 0f
                var topSumR = 0f
                val extra = inputChannels - 8
                for (ch in 0 until extra) {
                    val s = inputBuffer.int * invMax
                    if (ch % 2 == 0) topSumL += s else topSumR += s
                }

                mixAndWriteNormalized(
                    fl,
                    fr,
                    c,
                    lfe,
                    ch5,
                    ch6,
                    ch7,
                    ch8,
                    topSumL,
                    topSumR,
                    inputChannels,
                    baseGain,
                ) { outL, outR ->
                    outBuf.putInt(softClipToInt32(outL * 2147483647f))
                    outBuf.putInt(softClipToInt32(outR * 2147483647f))
                }
            }
        }

        internal fun processFloat(
            inputBuffer: ByteBuffer,
            outBuf: ByteBuffer,
            frameCount: Int,
            inputChannels: Int,
        ) {
            val baseGain = if (inputChannels >= 8) BASE_GAIN_8CH else BASE_GAIN_6CH

            repeat(frameCount) {
                val fl = inputBuffer.float
                val fr = inputBuffer.float
                val c = if (inputChannels >= 3) inputBuffer.float else 0f
                val lfe = if (inputChannels >= 4) inputBuffer.float else 0f
                val ch5 = if (inputChannels >= 5) inputBuffer.float else 0f
                val ch6 = if (inputChannels >= 6) inputBuffer.float else 0f
                val ch7 = if (inputChannels >= 7) inputBuffer.float else 0f
                val ch8 = if (inputChannels >= 8) inputBuffer.float else 0f

                var topSumL = 0f
                var topSumR = 0f
                val extra = inputChannels - 8
                for (ch in 0 until extra) {
                    val s = inputBuffer.float
                    if (ch % 2 == 0) topSumL += s else topSumR += s
                }

                mixAndWriteNormalized(
                    fl,
                    fr,
                    c,
                    lfe,
                    ch5,
                    ch6,
                    ch7,
                    ch8,
                    topSumL,
                    topSumR,
                    inputChannels,
                    baseGain,
                ) { outL, outR ->
                    outBuf.putFloat(softClipFloat(outL))
                    outBuf.putFloat(softClipFloat(outR))
                }
            }
        }

        private inline fun mixAndWriteNormalized(
            fl: Float,
            fr: Float,
            c: Float,
            lfe: Float,
            ch5: Float,
            ch6: Float,
            ch7: Float,
            ch8: Float,
            topSumL: Float,
            topSumR: Float,
            inputChannels: Int,
            baseGain: Float,
            emit: (Float, Float) -> Unit,
        ) {
            // 120Hz 低通滤波提取纯净 LFE 低频
            lfeState += lfeAlpha * (lfe - lfeState)
            val lfeContrib = lfeState * LFE_GAIN

            // 5.1(side) / 7.1 环绕信号汇聚（7.1 时额外融入第 7/8 侧环绕）
            val surL: Float
            val surR: Float
            if (inputChannels >= 8) {
                surL = ch5 * 0.65f + ch7 * 0.75f + topSumL * 0.60f
                surR = ch6 * 0.65f + ch8 * 0.75f + topSumR * 0.60f
            } else {
                surL = ch5
                surR = ch6
            }

            // 写入环形延时缓冲，供 ITD 双耳时间差与早期反射读取
            delayBufferL[delayWriteIdx] = surL
            delayBufferR[delayWriteIdx] = surR

            val itdR = delayBufferR[(delayWriteIdx - itdSamples) and delayMask]
            val itdL = delayBufferL[(delayWriteIdx - itdSamples) and delayMask]
            val earlyL = delayBufferL[(delayWriteIdx - earlyLeftSamples) and delayMask]
            val earlyR = delayBufferR[(delayWriteIdx - earlyRightSamples) and delayMask]

            delayWriteIdx = (delayWriteIdx + 1) and delayMask

            // 对侧耳头影低通滤波（ILD 模拟）
            shadowCrossL += shadowAlpha * (itdR - shadowCrossL)
            shadowCrossR += shadowAlpha * (itdL - shadowCrossR)

            // 空间下混组合：前置主声道 + 等功率中置 + LFE + 环绕双耳交叉矩阵 + 早期反射纵深
            val rawL =
                (
                    fl +
                        CENTER_GAIN * c +
                        lfeContrib +
                        SURROUND_DIRECT_GAIN * surL -
                        SURROUND_OPPOSITE_PHASE_GAIN * shadowCrossL +
                        EARLY_REFLECT_SAME_GAIN * earlyL -
                        EARLY_REFLECT_CROSS_GAIN * earlyR
                ) * baseGain

            val rawR =
                (
                    fr +
                        CENTER_GAIN * c +
                        lfeContrib +
                        SURROUND_DIRECT_GAIN * surR -
                        SURROUND_OPPOSITE_PHASE_GAIN * shadowCrossR +
                        EARLY_REFLECT_SAME_GAIN * earlyR -
                        EARLY_REFLECT_CROSS_GAIN * earlyL
                ) * baseGain

            // 动态包络前瞻限幅：常态不压缩响度，仅在峰值超阈时平滑压限
            val peak = max(abs(rawL), abs(rawR))
            val targetGain = if (peak > LIMITER_THRESHOLD) LIMITER_THRESHOLD / peak else 1f
            val coeff = if (targetGain < limiterGain) attackCoeff else releaseCoeff
            limiterGain = coeff * limiterGain + (1f - coeff) * targetGain

            emit(rawL * limiterGain, rawR * limiterGain)
        }

        private companion object {
            const val CENTER_GAIN = 0.7071f
            const val LFE_GAIN = 0.35f
            const val SURROUND_DIRECT_GAIN = 0.78f
            const val SURROUND_OPPOSITE_PHASE_GAIN = 0.28f
            const val EARLY_REFLECT_SAME_GAIN = 0.16f
            const val EARLY_REFLECT_CROSS_GAIN = 0.10f
            const val BASE_GAIN_6CH = 0.68f
            const val BASE_GAIN_8CH = 0.58f
            const val LIMITER_THRESHOLD = 0.90f
        }
    }

    companion object {
        fun downmixPcm16ToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): ByteArray = SpatialDownmixEngine().downmixPcm16ToStereo(inputBuffer, inputChannels)

        fun duplicateMonoPcm16(inputBuffer: ByteBuffer): ByteArray {
            val remaining = inputBuffer.remaining()
            val frameCount = remaining / 2
            val outputBytes = ByteArray(frameCount * 4)
            val outputBuffer = ByteBuffer.wrap(outputBytes).order(ByteOrder.LITTLE_ENDIAN)
            repeat(frameCount) {
                val sample = inputBuffer.short
                outputBuffer.putShort(sample)
                outputBuffer.putShort(sample)
            }
            return outputBytes
        }

        fun downmixPcm24ToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): ByteArray = SpatialDownmixEngine().downmixPcm24ToStereo(inputBuffer, inputChannels)

        fun duplicateMonoPcm24(inputBuffer: ByteBuffer): ByteArray {
            val remaining = inputBuffer.remaining()
            val frameCount = remaining / 3
            val outputBytes = ByteArray(frameCount * 6)
            var outIdx = 0
            repeat(frameCount) {
                val b0 = inputBuffer.get()
                val b1 = inputBuffer.get()
                val b2 = inputBuffer.get()
                outputBytes[outIdx++] = b0
                outputBytes[outIdx++] = b1
                outputBytes[outIdx++] = b2
                outputBytes[outIdx++] = b0
                outputBytes[outIdx++] = b1
                outputBytes[outIdx++] = b2
            }
            return outputBytes
        }

        fun downmixPcm32ToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): ByteArray = SpatialDownmixEngine().downmixPcm32ToStereo(inputBuffer, inputChannels)

        fun duplicateMonoPcm32(inputBuffer: ByteBuffer): ByteArray {
            val remaining = inputBuffer.remaining()
            val frameCount = remaining / 4
            val outputBytes = ByteArray(frameCount * 8)
            val outputBuffer = ByteBuffer.wrap(outputBytes).order(ByteOrder.LITTLE_ENDIAN)
            repeat(frameCount) {
                val sample = inputBuffer.int
                outputBuffer.putInt(sample)
                outputBuffer.putInt(sample)
            }
            return outputBytes
        }

        fun downmixFloatToStereo(
            inputBuffer: ByteBuffer,
            inputChannels: Int,
        ): FloatArray = SpatialDownmixEngine().downmixFloatToStereo(inputBuffer, inputChannels)

        fun duplicateMonoFloat(inputBuffer: ByteBuffer): FloatArray {
            val remaining = inputBuffer.remaining()
            val frameCount = remaining / 4
            val output = FloatArray(frameCount * 2)
            var outIdx = 0
            repeat(frameCount) {
                val sample = inputBuffer.float
                output[outIdx++] = sample
                output[outIdx++] = sample
            }
            return output
        }

        private fun readInt24(buffer: ByteBuffer): Int {
            val b0 = buffer.get().toInt() and 0xFF
            val b1 = buffer.get().toInt() and 0xFF
            val b2 = buffer.get().toInt()
            return (b2 shl 16) or (b1 shl 8) or b0
        }

        private fun writeInt24(
            dest: ByteArray,
            offset: Int,
            value: Int,
        ) {
            dest[offset] = (value and 0xFF).toByte()
            dest[offset + 1] = ((value shr 8) and 0xFF).toByte()
            dest[offset + 2] = ((value shr 16) and 0xFF).toByte()
        }

        private fun softClipNormalized(normalized: Double): Double {
            val absVal = abs(normalized)
            if (absVal <= 0.85) {
                return normalized
            }
            val sign = if (normalized < 0.0) -1.0 else 1.0
            val surplus = (absVal - 0.85) / 0.15
            return sign * (0.85 + 0.15 * tanh(surplus))
        }

        private fun softClipToShort(sample: Float): Short {
            val clipped = softClipNormalized(sample / 32767.0) * 32767.0
            return clipped.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        private fun softClipToInt24(sample: Float): Int {
            val clipped = softClipNormalized(sample / 8388607.0) * 8388607.0
            return clipped.toInt().coerceIn(-8388608, 8388607)
        }

        private fun softClipToInt32(sample: Float): Int {
            val clipped = softClipNormalized(sample / 2147483647.0) * 2147483647.0
            return clipped.toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        }

        private fun softClipFloat(sample: Float): Float = softClipNormalized(sample.toDouble()).toFloat()
    }
}
