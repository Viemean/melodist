package org.melodist.playback

import android.content.Context
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.data.AppSettingsManager
import org.melodist.playback.usb.UsbAudioDevice
import org.melodist.playback.usb.UsbAudioRouter
import java.util.concurrent.atomic.AtomicLong

internal enum class PipelineReloadAction {
    SKIP,
    RELOAD_MEDIA_ITEM,
    RESET_PLAYER_PIPELINE,
}

internal data class UsbPipelineState(
    val hasUsbAudioSink: Boolean = false,
    val activeUsbDeviceId: Int? = null,
)

/**
 * 负责 ExoPlayer 实例的生命周期、USB DAC 独占音频路由与管道重置
 */
class PlaybackExoPlayerPipeline(
    private val getContext: () -> Context?,
    private val usbRouter: UsbAudioRouter,
    private val playerListener: androidx.media3.common.Player.Listener,
    private val onPlayerCreated: (ExoPlayer) -> Unit,
    private val onRestoreCurrentPlayback: (seekToMs: Long, playWhenReady: Boolean) -> Boolean,
) {
    @Volatile
    private var exoPlayer: ExoPlayer? = null

    @Volatile
    var isResetting: Boolean = false
        private set

    @Volatile
    private var usbPipelineState: UsbPipelineState = UsbPipelineState()

    private val resetGeneration = AtomicLong(0L)

    val player: ExoPlayer?
        get() = exoPlayer

    val hasUsbAudioSink: Boolean
        get() = usbPipelineState.hasUsbAudioSink

    internal val diagnosticAnalyticsListener = DiagnosticAnalyticsListener()

    fun markUsbSinkActive(deviceId: Int) {
        val current = usbPipelineState
        if (current.hasUsbAudioSink) {
            usbPipelineState = current.copy(activeUsbDeviceId = deviceId)
        }
    }

    private fun resolveDesiredUsbDeviceId(context: Context): Int? {
        if (!AppSettingsManager.settings.value.enableUsbBitPerfect) return null
        val usbAudio = UsbAudioDevice.getInstance(context)
        return if (usbAudio.isOpened) usbAudio.activeDevice?.deviceId else null
    }

    fun buildExoPlayer(context: Context): ExoPlayer =
        PlaybackEngineFactory.buildExoPlayer(
            context = context,
            listener = playerListener,
            analyticsListener = diagnosticAnalyticsListener,
        )

    fun getOrCreatePlayer(context: Context): ExoPlayer =
        exoPlayer ?: synchronized(this) {
            exoPlayer ?: buildExoPlayer(context).also {
                val hasUsbSink = AppSettingsManager.settings.value.enableUsbBitPerfect
                exoPlayer = it
                usbPipelineState = UsbPipelineState(hasUsbAudioSink = hasUsbSink, activeUsbDeviceId = null)
                onPlayerCreated(it)
                updateUsbExclusiveRouting()
            }
        }

    fun resetPlayerPipeline(restoreMediaItem: Boolean = true) {
        val context = getContext() ?: return
        resetGeneration.incrementAndGet()
        isResetting = false
        val p = exoPlayer
        val pos = p?.currentPosition ?: 0L
        val wasPlaying = p?.playWhenReady == true
        val item = p?.currentMediaItem

        exoPlayer = null
        p?.release()
        val hasUsbSink = AppSettingsManager.settings.value.enableUsbBitPerfect
        val desiredUsbDeviceId = if (restoreMediaItem && item != null) resolveDesiredUsbDeviceId(context) else null
        val newPlayer = buildExoPlayer(context)
        exoPlayer = newPlayer
        usbPipelineState = UsbPipelineState(hasUsbAudioSink = hasUsbSink, activeUsbDeviceId = desiredUsbDeviceId)
        onPlayerCreated(newPlayer)
        updateUsbExclusiveRouting()
        if (restoreMediaItem && item != null) {
            if (!onRestoreCurrentPlayback(pos, wasPlaying)) {
                newPlayer.setMediaItem(item, pos)
                newPlayer.prepare()
                if (wasPlaying) {
                    newPlayer.play()
                }
            }
        }
        Log.i(
            "MelodistPlayback",
            "Player pipeline reset with updated audio configuration (restoreMediaItem=$restoreMediaItem, usbDeviceId=$desiredUsbDeviceId)",
        )
    }

    suspend fun resetPlayerPipelineWithDeviceCleanup(usbAudioDevice: UsbAudioDevice) {
        val context = getContext() ?: return
        val myGen = resetGeneration.incrementAndGet()
        val p = exoPlayer
        val pos = p?.currentPosition ?: 0L
        val wasPlaying = p?.playWhenReady == true
        val item = p?.currentMediaItem

        isResetting = true
        exoPlayer = null
        usbPipelineState = UsbPipelineState()
        p?.release()

        try {
            withContext(Dispatchers.IO) {
                try {
                    usbAudioDevice.closeDevice()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("MelodistPlayback", "Failed to close USB device during pipeline reset", e)
                }
            }

            if (resetGeneration.get() != myGen) return

            val hasUsbSink = AppSettingsManager.settings.value.enableUsbBitPerfect
            val desiredUsbDeviceId = if (item != null) resolveDesiredUsbDeviceId(context) else null
            val newPlayer = buildExoPlayer(context)
            exoPlayer = newPlayer
            usbPipelineState = UsbPipelineState(hasUsbAudioSink = hasUsbSink, activeUsbDeviceId = desiredUsbDeviceId)
            onPlayerCreated(newPlayer)
            updateUsbExclusiveRouting()
            if (item != null) {
                if (!onRestoreCurrentPlayback(pos, wasPlaying)) {
                    newPlayer.setMediaItem(item, pos)
                    newPlayer.prepare()
                    if (wasPlaying) {
                        newPlayer.play()
                    }
                }
            }
            Log.i("MelodistPlayback", "Player pipeline reset with device cleanup complete (wasPlaying=$wasPlaying)")
        } finally {
            if (resetGeneration.get() == myGen) {
                isResetting = false
            }
        }
    }

    fun reloadAudioPipeline(forcePause: Boolean = false) {
        val context = getContext() ?: return
        val p = exoPlayer ?: return
        val desiredUsbDeviceId = resolveDesiredUsbDeviceId(context)
        val current = usbPipelineState
        when (decideReloadAction(current, desiredUsbDeviceId)) {
            PipelineReloadAction.SKIP -> {
                return
            }

            PipelineReloadAction.RESET_PLAYER_PIPELINE -> {
                if (forcePause) {
                    p.pause()
                }
                resetPlayerPipeline(restoreMediaItem = p.currentMediaItem != null)
                return
            }

            PipelineReloadAction.RELOAD_MEDIA_ITEM -> {
                val pos = p.currentPosition
                val wasPlaying = !forcePause && p.playWhenReady
                if (!wasPlaying) {
                    p.pause()
                }
                val item = p.currentMediaItem
                if (item == null) {
                    if (desiredUsbDeviceId == null) {
                        usbPipelineState = current.copy(activeUsbDeviceId = null)
                    }
                    return
                }
                usbPipelineState = current.copy(activeUsbDeviceId = desiredUsbDeviceId)
                if (!onRestoreCurrentPlayback(pos, wasPlaying)) {
                    p.setMediaItem(item, pos)
                    p.prepare()
                    if (wasPlaying) {
                        p.play()
                    }
                }
                Log.i(
                    "MelodistPlayback",
                    "Audio pipeline reloaded at position: $pos ms (playing: $wasPlaying, usbDeviceId: $desiredUsbDeviceId)",
                )
            }
        }
    }

    fun updateUsbExclusiveRouting() {
        usbRouter.updateUsbExclusiveRouting(
            context = getContext(),
            player = exoPlayer,
            isUsbExclusive = AppSettingsManager.settings.value.enableUsbBitPerfect,
        )
    }

    fun release() {
        resetGeneration.incrementAndGet()
        isResetting = false
        usbPipelineState = UsbPipelineState()
        exoPlayer?.release()
        exoPlayer = null
    }

    internal companion object {
        internal fun decideReloadAction(
            current: UsbPipelineState,
            desiredUsbDeviceId: Int?,
        ): PipelineReloadAction =
            when {
                desiredUsbDeviceId != null && !current.hasUsbAudioSink -> PipelineReloadAction.RESET_PLAYER_PIPELINE
                current.activeUsbDeviceId == desiredUsbDeviceId -> PipelineReloadAction.SKIP
                else -> PipelineReloadAction.RELOAD_MEDIA_ITEM
            }
    }
}
