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
 * 多声道（5.1 等）立体声下混音频处理器。
 * 采用 ITU-R BS.775 下混矩阵、120Hz LFE 低通滤波与 2ms 前瞻峰值限幅。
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

    override fun onQueueEndOfStream() {
        val tailFrames = engine.lookaheadSampleCount()
        if (tailFrames <= 0 || inputAudioFormat.channelCount <= 2) return
        val encoding = inputAudioFormat.encoding
        val bytesPerSample = bytesPerSampleForEncoding(encoding)
        val outSize = tailFrames * 2 * bytesPerSample
        val outBuf = replaceOutputBuffer(outSize).order(ByteOrder.LITTLE_ENDIAN)

        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                engine.drainLookaheadPcm16(outBuf, tailFrames)
            }

            C.ENCODING_PCM_24BIT -> {
                if (reusableScratchBytes.size < outSize) {
                    reusableScratchBytes = ByteArray(outSize)
                }
                engine.drainLookaheadPcm24(reusableScratchBytes, tailFrames)
                outBuf.put(reusableScratchBytes, 0, outSize)
            }

            C.ENCODING_PCM_32BIT -> {
                engine.drainLookaheadPcm32(outBuf, tailFrames)
            }

            C.ENCODING_PCM_FLOAT -> {
                engine.drainLookaheadFloat(outBuf, tailFrames)
            }
        }
        outBuf.flip()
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
        val bytesPerSample = bytesPerSampleForEncoding(encoding)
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

    private fun bytesPerSampleForEncoding(encoding: Int): Int =
        when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 2
        }

    /**
     * 有状态环绕下混引擎，跨缓冲区维持 LFE 低通与 2ms 前瞻限幅状态。
     */
    class SpatialDownmixEngine(
        sampleRate: Int = 44100,
    ) {
        private var currentSampleRate = sampleRate.coerceAtLeast(8000)

        // LFE 低通 (~120Hz) 与 2ms 前瞻限幅起音/释放系数
        private var lfeAlpha = 0f
        private var attackCoeff = 0f
        private var releaseCoeff = 0f

        // 前瞻限幅信号延迟线与滑动窗口最小目标增益
        private var lookaheadSamples = 88
        private var lookaheadMask = 255
        private var lookaheadL = FloatArray(256)
        private var lookaheadR = FloatArray(256)
        private var lookaheadRequiredGain = FloatArray(256) { 1f }
        private var lookaheadWriteIdx = 0
        private var windowMinGain = 1f

        // 滤波器与限幅器状态
        private var lfeState = 0f
        private var limiterGain = 1f

        init {
            configure(currentSampleRate)
        }

        /**
         * 按目标采样率重算 LFE 滤波器系数与 2ms 前瞻缓冲并清零状态。
         *
         * @param sampleRate 音频采样率（Hz）
         */
        fun configure(sampleRate: Int) {
            val sr = sampleRate.coerceAtLeast(8000)
            currentSampleRate = sr
            lfeAlpha = (1.0 - exp(-2.0 * PI * 120.0 / sr)).toFloat()
            attackCoeff = exp(-1.0 / (0.0004 * sr)).toFloat()
            releaseCoeff = exp(-1.0 / (0.085 * sr)).toFloat()

            lookaheadSamples = (0.002f * sr).toInt().coerceIn(8, 512)
            val minLookaheadCap = lookaheadSamples + 16
            var lookaheadCap = 64
            while (lookaheadCap < minLookaheadCap) lookaheadCap = lookaheadCap shl 1
            if (lookaheadL.size != lookaheadCap) {
                lookaheadL = FloatArray(lookaheadCap)
                lookaheadR = FloatArray(lookaheadCap)
                lookaheadRequiredGain = FloatArray(lookaheadCap) { 1f }
            }
            lookaheadMask = lookaheadCap - 1
            reset()
        }

        internal fun lookaheadSampleCount(): Int = lookaheadSamples

        /**
         * 重置滤波器、前瞻缓冲与动态限幅器状态。
         */
        fun reset() {
            lookaheadL.fill(0f)
            lookaheadR.fill(0f)
            lookaheadRequiredGain.fill(1f)
            lookaheadWriteIdx = 0
            windowMinGain = 1f
            lfeState = 0f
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

        internal fun drainLookaheadPcm16(
            outBuf: ByteBuffer,
            frames: Int,
        ) {
            repeat(frames) {
                mixAndWriteNormalized(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 6, BASE_GAIN_6CH) { outL, outR ->
                    outBuf.putShort(softClipToShort(outL * 32767f))
                    outBuf.putShort(softClipToShort(outR * 32767f))
                }
            }
        }

        internal fun drainLookaheadPcm24(
            outputBytes: ByteArray,
            frames: Int,
        ) {
            var outIdx = 0
            repeat(frames) {
                mixAndWriteNormalized(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 6, BASE_GAIN_6CH) { outL, outR ->
                    writeInt24(outputBytes, outIdx, softClipToInt24(outL * 8388607f))
                    outIdx += 3
                    writeInt24(outputBytes, outIdx, softClipToInt24(outR * 8388607f))
                    outIdx += 3
                }
            }
        }

        internal fun drainLookaheadPcm32(
            outBuf: ByteBuffer,
            frames: Int,
        ) {
            repeat(frames) {
                mixAndWriteNormalized(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 6, BASE_GAIN_6CH) { outL, outR ->
                    outBuf.putInt(softClipToInt32(outL * 2147483647f))
                    outBuf.putInt(softClipToInt32(outR * 2147483647f))
                }
            }
        }

        internal fun drainLookaheadFloat(
            outBuf: ByteBuffer,
            frames: Int,
        ) {
            repeat(frames) {
                mixAndWriteNormalized(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 6, BASE_GAIN_6CH) { outL, outR ->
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
            // 120Hz 低通滤波提取 LFE 低频分量
            lfeState += lfeAlpha * (lfe - lfeState)
            val lfeContrib = lfeState * LFE_GAIN

            // ITU-R BS.775 下混矩阵；8 声道及以上补充混入扩展环绕与上方声道
            val surL: Float
            val surR: Float
            if (inputChannels >= 8) {
                surL = SURROUND_GAIN * (ch5 + ch7) + TOP_GAIN * topSumL
                surR = SURROUND_GAIN * (ch6 + ch8) + TOP_GAIN * topSumR
            } else {
                surL = SURROUND_GAIN * ch5
                surR = SURROUND_GAIN * ch6
            }

            val rawL = (fl + CENTER_GAIN * c + lfeContrib + surL) * baseGain
            val rawR = (fr + CENTER_GAIN * c + lfeContrib + surR) * baseGain

            // 2ms 前瞻限幅：在峰值输出前提前压低增益包络，避免瞬态削波
            val readIdx = (lookaheadWriteIdx - lookaheadSamples) and lookaheadMask
            val delayedL = lookaheadL[readIdx]
            val delayedR = lookaheadR[readIdx]
            val exitingGain = lookaheadRequiredGain[readIdx]

            val futurePeak = max(abs(rawL), abs(rawR))
            val slotGain = if (futurePeak > LIMITER_THRESHOLD) LIMITER_THRESHOLD / futurePeak else 1f

            lookaheadL[lookaheadWriteIdx] = rawL
            lookaheadR[lookaheadWriteIdx] = rawR
            lookaheadRequiredGain[lookaheadWriteIdx] = slotGain

            if (slotGain <= windowMinGain) {
                windowMinGain = slotGain
            } else if (exitingGain <= windowMinGain + 1e-6f && windowMinGain < 1f) {
                var minGain = 1f
                for (k in 0 until lookaheadSamples) {
                    val idx = (lookaheadWriteIdx - k) and lookaheadMask
                    val g = lookaheadRequiredGain[idx]
                    if (g < minGain) minGain = g
                }
                windowMinGain = minGain
            }
            lookaheadWriteIdx = (lookaheadWriteIdx + 1) and lookaheadMask

            val coeff = if (windowMinGain < limiterGain) attackCoeff else releaseCoeff
            limiterGain = coeff * limiterGain + (1f - coeff) * windowMinGain

            emit(delayedL * limiterGain, delayedR * limiterGain)
        }

        private companion object {
            const val CENTER_GAIN = 0.7071f
            const val SURROUND_GAIN = 0.7071f
            const val TOP_GAIN = 0.50f
            const val LFE_GAIN = 0.22f
            const val BASE_GAIN_6CH = 0.70f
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
            if (absVal <= 0.95) {
                return normalized
            }
            val sign = if (normalized < 0.0) -1.0 else 1.0
            val surplus = (absVal - 0.95) / 0.05
            return sign * (0.95 + 0.05 * tanh(surplus))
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
