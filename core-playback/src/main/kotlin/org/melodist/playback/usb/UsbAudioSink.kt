package org.melodist.playback.usb

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import org.melodist.playback.AntiClippingSurroundDownmixer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
class UsbAudioSink(
    private val delegate: DefaultAudioSink,
    private val context: Context,
    private val config: UsbAudioSinkConfig = UsbAudioSinkConfig(),
) : ForwardingAudioSink(delegate) {
    private val pipelineLock = Any()

    @Volatile
    private var usbAudioStream: UsbAudioStream? = null

    @Volatile
    private var usbStreamingThread: UsbStreamingThread? = null
    private var volumeObserver: android.database.ContentObserver? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val detachedListener: () -> Unit = { onUsbDeviceDetached() }
    private val volumeControlListener: (Boolean) -> Unit = { updateUsbVolume() }
    private val detachGeneration = AtomicLong(0L)
    private val silentHeartbeat = SilentAudioTrackHeartbeat(context)
    private val downmixEngine = AntiClippingSurroundDownmixer.SpatialDownmixEngine()

    @Volatile
    private var isPlaying: Boolean = false

    @Volatile
    private var isEndOfStreamHandled: Boolean = false

    private var basePresentationTimeUs: Long = C.TIME_UNSET
    private var startFramesWritten: Long = 0L

    private var currentSampleRate: Int = 0
    private var currentChannels: Int = 0
    private var inputChannels: Int = 2
    private var currentEncoding: Int = 0
    private var currentSourceBitDepth: Int = 16
    private var handleBufferCallCount = 0L

    @Volatile
    private var isMutedOnDetached = false

    @Volatile
    private var pendingDelegateResetOnDetach = false

    @Volatile
    private var usbStreamFailed = false

    private val usbAudioDevice: UsbAudioDevice by lazy {
        UsbAudioDevice.getInstance(context)
    }

    init {
        usbAudioDevice.onDeviceDetachedListener = detachedListener
        org.melodist.data.AppSettingsManager.onUsbVolumeControlChangedListener = volumeControlListener
        try {
            val observer =
                object : android.database.ContentObserver(mainHandler) {
                    override fun onChange(selfChange: Boolean) {
                        super.onChange(selfChange)
                        updateUsbVolume()
                    }
                }
            context.contentResolver.registerContentObserver(
                android.provider.Settings.System.CONTENT_URI,
                true,
                observer,
            )
            volumeObserver = observer
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register volume ContentObserver", e)
        }
    }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        isMutedOnDetached = false
        pendingDelegateResetOnDetach = false
        usbStreamFailed = false
        isEndOfStreamHandled = false
        basePresentationTimeUs = C.TIME_UNSET
        startFramesWritten = 0L
        val inputFormat = audioSinkConfig.format
        val sampleRate = inputFormat.sampleRate
        val channelCount = inputFormat.channelCount
        val pcmEncoding = inputFormat.pcmEncoding

        if (config.bitPerfectEnabled) {
            val device = usbAudioDevice.findUsbAudioDevice()
            if (device != null && usbAudioDevice.hasPermission(device)) {
                configureUsbBitPerfect(sampleRate, channelCount, pcmEncoding)
            } else {
                tearDownUsbPipeline(isReleasing = false, isDeviceDetached = false)
            }
        } else {
            tearDownUsbPipeline(isReleasing = false, isDeviceDetached = false)
        }

        super.configure(audioSinkConfig)
        if (config.forceRouteToSpeaker && usbAudioStream != null) {
            routeDelegateToSpeaker()
        } else if (usbAudioStream == null) {
            clearDelegateDevice()
        }
    }

    private fun configureUsbBitPerfect(
        sampleRate: Int,
        channelCount: Int,
        pcmEncoding: Int,
    ) {
        if (sampleRate <= 0 || channelCount <= 0) return

        if (usbAudioStream != null &&
            usbAudioStream?.isAlive == true &&
            currentSampleRate == sampleRate &&
            currentChannels == 2 &&
            inputChannels == channelCount &&
            currentEncoding == pcmEncoding
        ) {
            return
        }

        tearDownUsbPipeline(isReleasing = false, isDeviceDetached = false)

        val generation = detachGeneration.get()
        val device = usbAudioDevice.findUsbAudioDevice() ?: return
        val info = usbAudioDevice.openDevice(device) ?: return

        val sourceBitDepth =
            when (pcmEncoding) {
                C.ENCODING_PCM_16BIT -> 16
                C.ENCODING_PCM_24BIT -> 24
                C.ENCODING_PCM_32BIT -> 32
                C.ENCODING_PCM_FLOAT -> 32
                else -> 16
            }

        // Match the optimal alt setting and hardware bit depth on the DAC
        val (targetAlt, dacBitDepth) = usbAudioDevice.findAltSettingForBitDepth(sourceBitDepth)
        val altEndpoints = usbAudioDevice.getEndpointInfoForAltSetting(targetAlt)
        val epOut = altEndpoints?.first ?: info.endpointOutAddress
        val epFb = altEndpoints?.second ?: info.endpointFeedbackAddress
        val maxPkt = altEndpoints?.third ?: info.maxPacketSize

        Log.i(
            TAG,
            "Opening direct USB audio: ${info.deviceName}, rate=$sampleRate, inputCh=$channelCount, hwCh=2, " +
                "sourceBitDepth=$sourceBitDepth, dacBitDepth=$dacBitDepth, targetAlt=$targetAlt, " +
                "epOut=0x${epOut.toString(16)}, maxPkt=$maxPkt",
        )

        val stream =
            UsbAudioStream(
                fd = info.fd,
                interfaceId = info.interfaceId,
                endpointOut = epOut,
                endpointFeedback = epFb,
                sampleRate = sampleRate,
                channelCount = 2,
                bitDepth = dacBitDepth,
                maxPacketSize = maxPkt,
            )

        if (!stream.isReady) {
            Log.e(TAG, "Failed to create native UsbAudioStream")
            stream.release()
            return
        }

        usbAudioDevice.setSampleRate(sampleRate)
        if (targetAlt > 0) {
            stream.setAltSetting(targetAlt)
        }

        if (!stream.start()) {
            Log.e(TAG, "Failed to start native UsbAudioStream")
            stream.release()
            return
        }

        var abortedByDetach = false
        synchronized(pipelineLock) {
            if (detachGeneration.get() != generation) {
                abortedByDetach = true
            } else {
                usbStreamFailed = false
                usbAudioStream = stream
                currentSampleRate = sampleRate
                currentChannels = 2
                inputChannels = channelCount
                currentEncoding = pcmEncoding
                currentSourceBitDepth = sourceBitDepth
                handleBufferCallCount = 0L
                downmixEngine.configure(sampleRate)

                usbStreamingThread =
                    UsbStreamingThread(
                        usbStream = stream,
                        initiallyPaused = !isPlaying,
                        onStreamError = {
                            isMutedOnDetached = true
                            usbStreamFailed = true
                        },
                    ).also {
                        it.start()
                    }
            }
        }
        if (abortedByDetach) {
            Log.w(TAG, "USB device detached during configureUsbBitPerfect; releasing newly created stream")
            stream.stop()
            stream.drainUrbs()
            stream.release()
            return
        }
        silentHeartbeat.start()
        if (isPlaying) {
            silentHeartbeat.resume()
        } else {
            silentHeartbeat.pause()
        }
        org.melodist.playback.PlaybackManager
            .onUsbBitPerfectStreamEstablished(device.deviceId)
        org.melodist.playback.PlaybackManager.updateUsbBitPerfectStatus(
            isConnected = true,
            deviceName = info.deviceName,
            sampleRate = sampleRate,
            bitDepth = sourceBitDepth,
            isStreaming = isPlaying,
        )
        updateUsbVolume()
        Log.i(TAG, "USB Bit-Perfect audio sink established successfully")
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        applyPendingDelegateResetIfNeeded()
        if (usbStreamFailed) {
            usbStreamFailed = false
            handleUnexpectedUsbStreamDeath()
        }
        val thread: UsbStreamingThread?
        val stream: UsbAudioStream?
        synchronized(pipelineLock) {
            thread = usbStreamingThread
            stream = usbAudioStream
        }
        if (thread == null || stream == null || !stream.isAlive) {
            if (stream != null && !stream.isAlive) {
                handleUnexpectedUsbStreamDeath()
            }
            if (isMutedOnDetached) {
                buffer.position(buffer.limit())
                return true
            }
            return delegate.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        if (thread.queueSize() >= QUEUE_BACKPRESSURE_THRESHOLD) {
            return false
        }

        handleBufferCallCount++
        if (isEndOfStreamHandled || basePresentationTimeUs == C.TIME_UNSET) {
            isEndOfStreamHandled = false
            basePresentationTimeUs = presentationTimeUs
            startFramesWritten = stream.framesWritten
        }

        val snapshot = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)

        if (currentEncoding == C.ENCODING_PCM_FLOAT) {
            if (inputChannels > 2) {
                val stereo = downmixEngine.downmixFloatToStereo(snapshot, inputChannels)
                thread.enqueue(stereo)
            } else if (inputChannels == 1) {
                val stereo = AntiClippingSurroundDownmixer.duplicateMonoFloat(snapshot)
                thread.enqueue(stereo)
            } else {
                val totalSamples = snapshot.remaining() / 4
                if (totalSamples > 0) {
                    val floatBuf = FloatArray(totalSamples)
                    snapshot.asFloatBuffer().get(floatBuf)
                    thread.enqueue(floatBuf)
                }
            }
        } else {
            val remaining = snapshot.remaining()
            if (remaining > 0) {
                if (inputChannels > 2) {
                    val downmixed =
                        when (currentSourceBitDepth) {
                            16 -> downmixEngine.downmixPcm16ToStereo(snapshot, inputChannels)
                            24 -> downmixEngine.downmixPcm24ToStereo(snapshot, inputChannels)
                            32 -> downmixEngine.downmixPcm32ToStereo(snapshot, inputChannels)
                            else -> downmixEngine.downmixPcm16ToStereo(snapshot, inputChannels)
                        }
                    thread.enqueueRaw(downmixed, currentSourceBitDepth)
                } else if (inputChannels == 1) {
                    val stereo =
                        when (currentSourceBitDepth) {
                            16 -> AntiClippingSurroundDownmixer.duplicateMonoPcm16(snapshot)
                            24 -> AntiClippingSurroundDownmixer.duplicateMonoPcm24(snapshot)
                            32 -> AntiClippingSurroundDownmixer.duplicateMonoPcm32(snapshot)
                            else -> AntiClippingSurroundDownmixer.duplicateMonoPcm16(snapshot)
                        }
                    thread.enqueueRaw(stereo, currentSourceBitDepth)
                } else {
                    val rawBytes = ByteArray(remaining)
                    snapshot.get(rawBytes)
                    thread.enqueueRaw(rawBytes, currentSourceBitDepth)
                }
            }
        }

        buffer.position(buffer.limit())
        return true
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val stream = usbAudioStream ?: return delegate.getCurrentPositionUs(sourceEnded)
        val sampleRate = currentSampleRate
        if (sampleRate <= 0) {
            return 0L
        }
        val baseTimeUs = if (basePresentationTimeUs != C.TIME_UNSET) basePresentationTimeUs else 0L
        val currentFrames = stream.framesWritten
        val playedFrames = (currentFrames - startFramesWritten).coerceAtLeast(0L)
        val playedUs = (playedFrames * 1_000_000L) / sampleRate
        return baseTimeUs + playedUs
    }

    override fun handleDiscontinuity() {
        basePresentationTimeUs = C.TIME_UNSET
        delegate.handleDiscontinuity()
    }

    override fun hasPendingData(): Boolean {
        if (usbAudioStream != null) {
            return usbStreamingThread?.hasPendingData() == true
        }
        return delegate.hasPendingData()
    }

    override fun playToEndOfStream() {
        if (usbAudioStream != null) {
            if (isEndOfStreamHandled) return
            isEndOfStreamHandled = true
        }
        delegate.playToEndOfStream()
    }

    override fun isEnded(): Boolean {
        if (usbAudioStream != null) {
            return isEndOfStreamHandled && (usbStreamingThread?.hasPendingData() != true)
        }
        return delegate.isEnded
    }

    override fun play() {
        applyPendingDelegateResetIfNeeded()
        isMutedOnDetached = false
        isPlaying = true
        delegate.play()
        silentHeartbeat.resume()
        usbStreamingThread?.resumeStreaming()
        if (usbAudioStream != null) {
            org.melodist.playback.PlaybackManager.updateUsbBitPerfectStatus(
                isConnected = true,
                sampleRate = currentSampleRate,
                bitDepth = currentSourceBitDepth,
                isStreaming = true,
            )
        }
    }

    override fun pause() {
        applyPendingDelegateResetIfNeeded()
        isPlaying = false
        delegate.pause()
        silentHeartbeat.pause()
        usbStreamingThread?.pauseStreaming()
        if (usbAudioStream != null) {
            org.melodist.playback.PlaybackManager.updateUsbBitPerfectStatus(
                isConnected = true,
                isStreaming = false,
            )
        }
    }

    override fun flush() {
        applyPendingDelegateResetIfNeeded()
        isEndOfStreamHandled = false
        basePresentationTimeUs = C.TIME_UNSET
        startFramesWritten = 0L
        downmixEngine.reset()
        delegate.flush()
        if (!isPlaying) {
            silentHeartbeat.pause()
        }
        usbStreamingThread?.flush()
        usbAudioStream?.flush()
    }

    override fun reset() {
        pendingDelegateResetOnDetach = false
        isPlaying = false
        isEndOfStreamHandled = false
        basePresentationTimeUs = C.TIME_UNSET
        startFramesWritten = 0L
        downmixEngine.reset()
        delegate.reset()
        tearDownUsbPipeline(isReleasing = false, isDeviceDetached = false)
    }

    override fun release() {
        volumeObserver?.let { observer ->
            try {
                context.contentResolver.unregisterContentObserver(observer)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister volume ContentObserver", e)
            }
            volumeObserver = null
        }
        if (usbAudioDevice.onDeviceDetachedListener === detachedListener) {
            usbAudioDevice.onDeviceDetachedListener = null
        }
        if (org.melodist.data.AppSettingsManager.onUsbVolumeControlChangedListener === volumeControlListener) {
            org.melodist.data.AppSettingsManager.onUsbVolumeControlChangedListener = null
        }
        tearDownUsbPipeline(isReleasing = true)
        super.release()
    }

    private fun handleUnexpectedUsbStreamDeath() {
        Log.w(TAG, "Active USB stream died unexpectedly; muting delegate and pausing playback")
        tearDownUsbPipeline(isReleasing = false, isDeviceDetached = true)
        mainHandler.post {
            org.melodist.playback.PlaybackManager
                .pause()
        }
    }

    /**
     * Called from USB BroadcastReceiver (Main thread): tears down ONLY the native USB pipeline
     * and defers delegate [DefaultAudioSink] mutations to ExoPlayer's playback thread.
     */
    private fun onUsbDeviceDetached() {
        detachGeneration.incrementAndGet()
        val hadUsbPipeline = tearDownUsbNativePipelineOnly()
        if (hadUsbPipeline) {
            isMutedOnDetached = true
            pendingDelegateResetOnDetach = true
        }
        val device = usbAudioDevice.findUsbAudioDevice()
        val hasPerm = device != null && usbAudioDevice.hasPermission(device)
        org.melodist.playback.PlaybackManager.updateUsbBitPerfectStatus(
            isConnected = hasPerm,
            deviceName = if (hasPerm) device.productName else null,
            isStreaming = false,
        )
    }

    private fun applyPendingDelegateResetIfNeeded() {
        if (!pendingDelegateResetOnDetach) return
        pendingDelegateResetOnDetach = false
        clearDelegateDevice()
        delegate.flush()
        delegate.pause()
    }

    private fun tearDownUsbNativePipelineOnly(): Boolean {
        val threadToStop: UsbStreamingThread?
        val streamToRelease: UsbAudioStream?
        val hadUsbPipeline: Boolean
        synchronized(pipelineLock) {
            hadUsbPipeline = usbAudioStream != null
            threadToStop = usbStreamingThread
            streamToRelease = usbAudioStream
            usbStreamingThread = null
            usbAudioStream = null
            isPlaying = false
            usbStreamFailed = false
            basePresentationTimeUs = C.TIME_UNSET
            startFramesWritten = 0L
            currentSampleRate = 0
            currentChannels = 0
            currentEncoding = 0
            handleBufferCallCount = 0L
        }

        silentHeartbeat.stop()
        if (threadToStop != null) {
            threadToStop.stop()
        } else {
            streamToRelease?.stop()
        }
        streamToRelease?.let { stream ->
            stream.drainUrbs()
            stream.release()
        }
        return hadUsbPipeline
    }

    private fun tearDownUsbPipeline(
        isReleasing: Boolean = false,
        isDeviceDetached: Boolean = false,
    ) {
        val hadUsbPipeline = tearDownUsbNativePipelineOnly()

        if (isReleasing) return

        clearDelegateDevice()
        delegate.flush()
        if (isDeviceDetached && hadUsbPipeline) {
            delegate.pause()
            isMutedOnDetached = true
        }
        val device = usbAudioDevice.findUsbAudioDevice()
        val hasPerm = device != null && usbAudioDevice.hasPermission(device)
        org.melodist.playback.PlaybackManager.updateUsbBitPerfectStatus(
            isConnected = hasPerm,
            deviceName = if (hasPerm) device.productName else null,
            isStreaming = false,
        )
    }

    private fun clearDelegateDevice() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            delegate.setPreferredDevice(null)
        }
    }

    private fun routeDelegateToSpeaker() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val speaker =
                devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
            if (speaker != null) {
                delegate.setPreferredDevice(speaker)
                Log.d(TAG, "Routed delegate AudioTrack to built-in speaker")
            }
        }
    }

    private fun updateUsbVolume() {
        val stream = usbAudioStream ?: return
        if (!org.melodist.data.AppSettingsManager.settings.value.enableUsbVolumeControl) {
            stream.setVolume(1.0f)
            return
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val ratio = (current.toFloat() / max.toFloat()).coerceIn(0.0f, 1.0f)
        stream.setVolume(ratio)
    }

    companion object {
        private const val TAG = "UsbAudioSink"
        private const val QUEUE_BACKPRESSURE_THRESHOLD = 96
    }
}
