package org.melodist.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.LoudnessInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LoudnessNormalizationAudioProcessorTest {
    @Test
    fun `computeLinearGain returns 1 when disabled or loudness is null`() {
        val sample = LoudnessInfo(gainDb = -10f, peak = 0.99f, lra = 4f)
        assertEquals(1f, LoudnessNormalizationAudioProcessor.computeLinearGain(sample, enabled = false), 0.0001f)
        assertEquals(1f, LoudnessNormalizationAudioProcessor.computeLinearGain(null, enabled = true), 0.0001f)
    }

    @Test
    fun `computeLinearGain applies -14 LUFS offset and peak ceiling protection`() {
        // -10.0206 dB + 4.0 dB offset = -6.0206 dB => ~0.5 linear gain
        val attenuated =
            LoudnessNormalizationAudioProcessor.computeLinearGain(
                LoudnessInfo(gainDb = -10.0206f, peak = 0.99f),
                enabled = true,
            )
        assertEquals(0.5f, attenuated, 0.01f)

        // Peak ceiling (-1.0 dBTP) keeps scaled peak <= 10^(-1/20) (~0.891)
        val peakClamped =
            LoudnessNormalizationAudioProcessor.computeLinearGain(
                LoudnessInfo(gainDb = 6f, peak = 0.9f),
                enabled = true,
            )
        assertTrue(peakClamped * 0.9f <= 0.892f)
    }

    @Test
    fun `queueInput scales PCM 16-bit samples and clamps to Short range`() {
        val processor = LoudnessNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processor.updateGain(LoudnessInfo(gainDb = -10.0206f, peak = 1f), enabled = true)

        val input =
            ByteBuffer
                .allocateDirect(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putShort(10000)
                .putShort(-10000)
        input.flip()

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(5000.0, output.short.toDouble(), 20.0)
        assertEquals(-5000.0, output.short.toDouble(), 20.0)
    }

    @Test
    fun `queueInput bypasses scaling for multichannel PCM input`() {
        val processor = LoudnessNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(48000, 6, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processor.updateGain(LoudnessInfo(gainDb = -10.0206f, peak = 1f), enabled = true)

        val input =
            ByteBuffer
                .allocateDirect(12)
                .order(ByteOrder.LITTLE_ENDIAN)
        repeat(6) { idx ->
            input.putShort(((idx + 1) * 1000).toShort())
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        repeat(6) { idx ->
            assertEquals(((idx + 1) * 1000).toShort(), output.short)
        }
    }
}
