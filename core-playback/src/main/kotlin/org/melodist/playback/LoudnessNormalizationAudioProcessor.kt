package org.melodist.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import org.melodist.model.LoudnessInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 基于曲目响度元数据（EBU R128 / ReplayGain）的 PCM 静态增益处理器。
 * 结合峰值幅度（peak）做防削波限幅；当未启用或增益接近 1.0 时直接透传。
 */
class LoudnessNormalizationAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var currentLinearGain: Float = 1f

    fun updateGain(
        loudness: LoudnessInfo?,
        enabled: Boolean,
    ) {
        currentLinearGain = computeLinearGain(loudness, enabled)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT,
            -> inputAudioFormat

            else -> AudioProcessor.AudioFormat.NOT_SET
        }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val gain = currentLinearGain
        val outputBuffer = replaceOutputBuffer(remaining)
        if (gain == 1f || inputAudioFormat.channelCount > STEREO_CHANNEL_COUNT) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> scalePcm16(inputBuffer, outputBuffer, remaining, gain)
            C.ENCODING_PCM_24BIT -> scalePcm24(inputBuffer, outputBuffer, remaining, gain)
            C.ENCODING_PCM_32BIT -> scalePcm32(inputBuffer, outputBuffer, remaining, gain)
            C.ENCODING_PCM_FLOAT -> scalePcmFloat(inputBuffer, outputBuffer, remaining, gain)
            else -> outputBuffer.put(inputBuffer)
        }
        outputBuffer.flip()
    }

    private fun scalePcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        bytes: Int,
        gain: Float,
    ) {
        val samples = bytes / 2
        repeat(samples) {
            val scaled = (input.short.toFloat() * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output.putShort(scaled.toShort())
        }
        val leftover = bytes % 2
        repeat(leftover) { output.put(input.get()) }
    }

    private fun scalePcm24(
        input: ByteBuffer,
        output: ByteBuffer,
        bytes: Int,
        gain: Float,
    ) {
        val samples = bytes / 3
        repeat(samples) {
            val b0 = input.get().toInt() and 0xFF
            val b1 = input.get().toInt() and 0xFF
            val b2 = input.get().toInt()
            val sample = b0 or (b1 shl 8) or (b2 shl 16)
            val scaled =
                (sample.toFloat() * gain)
                    .roundToInt()
                    .coerceIn(PCM_24_MIN, PCM_24_MAX)
            output.put((scaled and 0xFF).toByte())
            output.put(((scaled shr 8) and 0xFF).toByte())
            output.put(((scaled shr 16) and 0xFF).toByte())
        }
        val leftover = bytes % 3
        repeat(leftover) { output.put(input.get()) }
    }

    private fun scalePcm32(
        input: ByteBuffer,
        output: ByteBuffer,
        bytes: Int,
        gain: Float,
    ) {
        val samples = bytes / 4
        repeat(samples) {
            val scaled =
                (input.int.toDouble() * gain.toDouble())
                    .coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble())
                    .toInt()
            output.putInt(scaled)
        }
        val leftover = bytes % 4
        repeat(leftover) { output.put(input.get()) }
    }

    private fun scalePcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        bytes: Int,
        gain: Float,
    ) {
        val samples = bytes / 4
        repeat(samples) {
            val scaled = (input.float * gain).coerceIn(-1f, 1f)
            output.putFloat(scaled)
        }
        val leftover = bytes % 4
        repeat(leftover) { output.put(input.get()) }
    }

    companion object {
        private const val STEREO_CHANNEL_COUNT = 2
        private const val TARGET_LUFS_OFFSET_DB = 4.0f
        private const val PEAK_CEILING_DB = -1.0f
        private const val MIN_GAIN_DB = -30f
        private const val MAX_GAIN_DB = 12f
        private const val GAIN_EPSILON = 0.001f
        private const val PCM_24_MIN = -8388608
        private const val PCM_24_MAX = 8388607

        fun computeLinearGain(
            loudness: LoudnessInfo?,
            enabled: Boolean,
        ): Float {
            if (!enabled || loudness == null) return 1f
            val targetGainDb = loudness.gainDb + TARGET_LUFS_OFFSET_DB
            val maxSafeGainDb =
                if (loudness.peak > 0f) {
                    PEAK_CEILING_DB + (-20.0 * log10(loudness.peak.toDouble())).toFloat()
                } else {
                    PEAK_CEILING_DB
                }
            val effectiveGainDb = minOf(targetGainDb, maxSafeGainDb).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            val linear = 10.0.pow(effectiveGainDb / 20.0).toFloat()
            return if (abs(linear - 1f) < GAIN_EPSILON) 1f else linear
        }
    }
}
