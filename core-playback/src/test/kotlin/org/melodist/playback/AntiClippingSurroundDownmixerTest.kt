package org.melodist.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AntiClippingSurroundDownmixerTest {
    @Test
    fun `stereo input is bypassed with NOT_SET`() {
        val processor = AntiClippingSurroundDownmixer()
        val out =
            processor.configure(
                AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT),
            )
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, out)
    }

    @Test
    fun `multichannel PCM_16BIT and PCM_FLOAT configure to 2 channels`() {
        val processor = AntiClippingSurroundDownmixer()
        val out16 =
            processor.configure(
                AudioProcessor.AudioFormat(44100, 6, C.ENCODING_PCM_16BIT),
            )
        assertEquals(2, out16.channelCount)
        assertEquals(C.ENCODING_PCM_16BIT, out16.encoding)

        val outFloat =
            processor.configure(
                AudioProcessor.AudioFormat(48000, 8, C.ENCODING_PCM_FLOAT),
            )
        assertEquals(2, outFloat.channelCount)
        assertEquals(C.ENCODING_PCM_FLOAT, outFloat.encoding)
    }

    @Test
    fun `full-scale 5_1 input does not clip or wrap around`() {
        val engine = AntiClippingSurroundDownmixer.SpatialDownmixEngine(44100)
        val frames = 1024
        val buf = ByteBuffer.allocate(frames * 6 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i ->
            val v = (sin(2.0 * PI * 440.0 * i / 44100.0) * 32767.0).toInt().toShort()
            repeat(6) { buf.putShort(v) }
        }
        buf.flip()

        val outBytes = engine.downmixPcm16ToStereo(buf, 6)
        assertEquals(frames * 4, outBytes.size)
        val out = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
        var maxSample = 0
        while (out.hasRemaining()) {
            val s = abs(out.short.toInt())
            if (s > maxSample) maxSample = s
        }
        assertTrue(maxSample in 10000..Short.MAX_VALUE.toInt())
    }

    @Test
    fun `left surround channel produces delayed binaural crossfeed on right channel`() {
        val engine = AntiClippingSurroundDownmixer.SpatialDownmixEngine(44100)
        val frames = 2048
        val buf = ByteBuffer.allocate(frames * 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i ->
            val sl = (sin(2.0 * PI * 500.0 * i / 44100.0) * 0.8).toFloat()
            buf.putFloat(0f) // FL
            buf.putFloat(0f) // FR
            buf.putFloat(0f) // FC
            buf.putFloat(0f) // LFE
            buf.putFloat(sl) // SL
            buf.putFloat(0f) // SR
        }
        buf.flip()

        val stereo = engine.downmixFloatToStereo(buf, 6)
        var energyL = 0.0
        var energyR = 0.0
        for (i in 0 until frames) {
            val l = stereo[i * 2]
            val r = stereo[i * 2 + 1]
            energyL += l * l
            energyR += r * r
        }
        assertTrue(energyL > energyR * 3.0)
        assertTrue(energyR > 0.5)
    }

    @Test
    fun `LFE low frequency channel contributes to stereo output`() {
        val engine = AntiClippingSurroundDownmixer.SpatialDownmixEngine(44100)
        val frames = 2048
        val buf = ByteBuffer.allocate(frames * 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i ->
            val lfe = (sin(2.0 * PI * 60.0 * i / 44100.0) * 0.9).toFloat()
            buf.putFloat(0f) // FL
            buf.putFloat(0f) // FR
            buf.putFloat(0f) // FC
            buf.putFloat(lfe) // LFE
            buf.putFloat(0f) // SL
            buf.putFloat(0f) // SR
        }
        buf.flip()

        val stereo = engine.downmixFloatToStereo(buf, 6)
        var maxOut = 0f
        for (s in stereo) {
            if (abs(s) > maxOut) maxOut = abs(s)
        }
        assertTrue(maxOut > 0.05f)
    }
}
