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
    fun `left surround channel maps orthogonally to left channel without cross-ear bleed`() {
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
        assertTrue(energyL > 50.0)
        assertEquals(0.0, energyR, 1e-6)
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

    @Test
    fun `lookahead limiter attenuates sudden full-scale transient before clipping threshold`() {
        val engine = AntiClippingSurroundDownmixer.SpatialDownmixEngine(48000)
        val silenceFrames = 512
        val burstFrames = 512
        val totalFrames = silenceFrames + burstFrames
        val buf = ByteBuffer.allocate(totalFrames * 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(silenceFrames) {
            repeat(6) { buf.putFloat(0f) }
        }
        repeat(burstFrames) { i ->
            val v = sin(2.0 * PI * 1000.0 * i / 48000.0).toFloat()
            repeat(6) { buf.putFloat(v) }
        }
        buf.flip()

        val stereo = engine.downmixFloatToStereo(buf, 6)
        var maxOut = 0f
        for (s in stereo) {
            if (abs(s) > maxOut) maxOut = abs(s)
        }
        assertTrue(maxOut > 0.5f)
        assertTrue(maxOut <= 0.92f, "Expected lookahead limiter to keep transient peak <= 0.92, got $maxOut")
    }

    @Test
    fun `in-phase surround channels avoid low-frequency cancellation`() {
        val engine = AntiClippingSurroundDownmixer.SpatialDownmixEngine(48000)
        val frames = 2048
        val buf = ByteBuffer.allocate(frames * 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i ->
            val bass = (sin(2.0 * PI * 150.0 * i / 48000.0) * 0.6).toFloat()
            buf.putFloat(0f) // FL
            buf.putFloat(0f) // FR
            buf.putFloat(0f) // FC
            buf.putFloat(0f) // LFE
            buf.putFloat(bass) // SL
            buf.putFloat(bass) // SR
        }
        buf.flip()

        val stereo = engine.downmixFloatToStereo(buf, 6)
        var monoSumEnergy = 0.0
        for (i in 0 until frames) {
            val mono = 0.5 * (stereo[i * 2] + stereo[i * 2 + 1])
            monoSumEnergy += mono * mono
        }
        assertTrue(monoSumEnergy > 40.0, "Expected constructive in-phase surround energy, got $monoSumEnergy")
    }

    @Test
    fun `processor drains lookahead tail on queueEndOfStream`() {
        val processor = AntiClippingSurroundDownmixer()
        processor.configure(AudioProcessor.AudioFormat(48000, 6, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val frames = 512
        val inBuf = ByteBuffer.allocate(frames * 6 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i ->
            val v = (sin(2.0 * PI * 440.0 * i / 48000.0) * 16000.0).toInt().toShort()
            repeat(6) { inBuf.putShort(v) }
        }
        inBuf.flip()

        processor.queueInput(inBuf)
        val firstOut = processor.output
        val firstBytes = firstOut.remaining()
        firstOut.position(firstOut.limit())

        processor.queueEndOfStream()
        val tailOut = processor.output
        val tailBytes = tailOut.remaining()
        tailOut.position(tailOut.limit())

        assertEquals(frames * 4, firstBytes)
        assertTrue(tailBytes > 0)
        assertTrue(processor.isEnded)
    }

    @Test
    fun `center channel downmixes symmetrically at minus 3dB relative to FL`() {
        val centerEngine = AntiClippingSurroundDownmixer.SpatialDownmixEngine(48000)
        val frontEngine = AntiClippingSurroundDownmixer.SpatialDownmixEngine(48000)
        val frames = 1024
        val centerBuf = ByteBuffer.allocate(frames * 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        val frontBuf = ByteBuffer.allocate(frames * 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i ->
            val v = (sin(2.0 * PI * 1000.0 * i / 48000.0) * 0.5).toFloat()
            centerBuf.putFloat(0f) // FL
            centerBuf.putFloat(0f) // FR
            centerBuf.putFloat(v) // FC
            centerBuf.putFloat(0f) // LFE
            centerBuf.putFloat(0f) // SL
            centerBuf.putFloat(0f) // SR

            frontBuf.putFloat(v) // FL
            frontBuf.putFloat(0f) // FR
            frontBuf.putFloat(0f) // FC
            frontBuf.putFloat(0f) // LFE
            frontBuf.putFloat(0f) // SL
            frontBuf.putFloat(0f) // SR
        }
        centerBuf.flip()
        frontBuf.flip()

        val centerStereo = centerEngine.downmixFloatToStereo(centerBuf, 6)
        val frontStereo = frontEngine.downmixFloatToStereo(frontBuf, 6)

        var centerEnergy = 0.0
        var frontEnergy = 0.0
        for (i in 0 until frames) {
            val cl = centerStereo[i * 2]
            val cr = centerStereo[i * 2 + 1]
            assertEquals(cl, cr, 1e-6f)
            centerEnergy += cl * cl
            val flOut = frontStereo[i * 2]
            frontEnergy += flOut * flOut
        }
        val ratio = centerEnergy / frontEnergy
        assertEquals(0.5, ratio, 0.01)
    }
}
