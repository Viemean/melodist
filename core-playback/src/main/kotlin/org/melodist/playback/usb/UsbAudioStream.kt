package org.melodist.playback.usb

import android.util.Log
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

class UsbAudioStream(
    fd: Int,
    interfaceId: Int,
    endpointOut: Int,
    endpointFeedback: Int,
    sampleRate: Int,
    channelCount: Int,
    bitDepth: Int,
    maxPacketSize: Int,
) {
    private val handleLock = ReentrantReadWriteLock()
    private val ioLock = Any()

    @Volatile
    var nativeHandle: Long = 0L
        private set

    init {
        nativeHandle =
            nativeUsbAudioCreate(
                fd,
                interfaceId,
                endpointOut,
                endpointFeedback,
                sampleRate,
                channelCount,
                bitDepth,
                maxPacketSize,
            )
        if (nativeHandle == 0L) {
            Log.e(TAG, "nativeUsbAudioCreate returned 0 — check logcat for native errors")
        }
    }

    val isReady: Boolean
        get() = nativeHandle != 0L

    val isAlive: Boolean
        get() = handleLock.read { nativeHandle != 0L && nativeIsRunning(nativeHandle) }

    val framesWritten: Long
        get() = handleLock.read { if (nativeHandle != 0L) nativeGetFramesWritten(nativeHandle) else 0L }

    fun setAltSetting(altSetting: Int): Boolean =
        handleLock.read {
            if (nativeHandle == 0L) return@read false
            synchronized(ioLock) {
                if (nativeHandle == 0L) return@synchronized false
                nativeUsbAudioSetAltSetting(nativeHandle, altSetting)
            }
        }

    fun setSampleRate(
        sampleRateHz: Int,
        clockSourceId: Int = 0,
    ): Boolean =
        handleLock.read {
            if (nativeHandle == 0L) return@read false
            synchronized(ioLock) {
                if (nativeHandle == 0L) return@synchronized false
                nativeUsbAudioSetSampleRate(nativeHandle, sampleRateHz, clockSourceId)
            }
        }

    fun start(): Boolean =
        handleLock.read {
            if (nativeHandle == 0L) return@read false
            synchronized(ioLock) {
                if (nativeHandle == 0L) return@synchronized false
                nativeUsbAudioStart(nativeHandle)
            }
        }

    fun write(pcmBuffer: FloatArray) {
        handleLock.read {
            if (nativeHandle == 0L) return@read
            synchronized(ioLock) {
                if (nativeHandle == 0L) return@synchronized
                nativeUsbAudioWrite(nativeHandle, pcmBuffer)
            }
        }
    }

    fun writeRaw(
        pcmBuffer: ByteArray,
        inputBitDepth: Int,
    ) {
        handleLock.read {
            if (nativeHandle == 0L) return@read
            synchronized(ioLock) {
                if (nativeHandle == 0L) return@synchronized
                nativeUsbAudioWriteRaw(nativeHandle, pcmBuffer, inputBitDepth)
            }
        }
    }

    fun setVolume(volume: Float) {
        handleLock.read {
            if (nativeHandle == 0L) return@read
            nativeSetVolume(nativeHandle, volume)
        }
    }

    fun stop() {
        handleLock.read {
            val handle = nativeHandle
            if (handle == 0L) return@read
            nativeUsbAudioStop(handle)
        }
    }

    fun flush() {
        handleLock.read {
            if (nativeHandle == 0L) return@read
            synchronized(ioLock) {
                if (nativeHandle == 0L) return@synchronized
                nativeFlush(nativeHandle)
            }
        }
    }

    fun drainUrbs(): Int =
        handleLock.read {
            if (nativeHandle == 0L) return@read 0
            synchronized(ioLock) {
                if (nativeHandle == 0L) return@synchronized 0
                nativeDrainUrbs(nativeHandle)
            }
        }

    fun release() {
        stop()
        val handleToDestroy =
            handleLock.write {
                val h = nativeHandle
                nativeHandle = 0L
                h
            }
        if (handleToDestroy != 0L) {
            nativeUsbAudioDestroy(handleToDestroy)
        }
    }

    private external fun nativeUsbAudioCreate(
        fd: Int,
        interfaceId: Int,
        endpointOut: Int,
        endpointFeedback: Int,
        sampleRate: Int,
        channelCount: Int,
        bitDepth: Int,
        maxPacketSize: Int,
    ): Long

    private external fun nativeUsbAudioSetAltSetting(
        handle: Long,
        altSetting: Int,
    ): Boolean

    private external fun nativeUsbAudioSetSampleRate(
        handle: Long,
        sampleRateHz: Int,
        clockSourceId: Int,
    ): Boolean

    private external fun nativeUsbAudioStart(handle: Long): Boolean

    private external fun nativeUsbAudioWrite(
        handle: Long,
        pcmBuffer: FloatArray,
    )

    private external fun nativeUsbAudioWriteRaw(
        handle: Long,
        pcmBuffer: ByteArray,
        inputBitDepth: Int,
    )

    private external fun nativeUsbAudioStop(handle: Long)

    private external fun nativeFlush(handle: Long)

    private external fun nativeDrainUrbs(handle: Long): Int

    private external fun nativeUsbAudioDestroy(handle: Long)

    private external fun nativeIsRunning(handle: Long): Boolean

    private external fun nativeGetFramesWritten(handle: Long): Long

    private external fun nativeSetVolume(
        handle: Long,
        volume: Float,
    )

    companion object {
        private const val TAG = "UsbAudioStream"

        init {
            System.loadLibrary("melodist_usb_audio")
        }

        @JvmStatic
        external fun nativeUsbReset(fd: Int): Int
    }
}
