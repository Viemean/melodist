package org.melodist.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.data.AppSettingsManager
import org.melodist.playback.usb.UsbAudioRouter
import java.util.concurrent.atomic.AtomicLong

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

    private val resetGeneration = AtomicLong(0L)
    private var lastReloadElapsedMs: Long = 0L
    private var lastReloadForcePause: Boolean = false

    val player: ExoPlayer?
        get() = exoPlayer

    internal val diagnosticAnalyticsListener = DiagnosticAnalyticsListener()

    fun buildExoPlayer(context: Context): ExoPlayer =
        PlaybackEngineFactory.buildExoPlayer(
            context = context,
            listener = playerListener,
            analyticsListener = diagnosticAnalyticsListener,
        )

    fun getOrCreatePlayer(context: Context): ExoPlayer =
        exoPlayer ?: synchronized(this) {
            exoPlayer ?: buildExoPlayer(context).also {
                exoPlayer = it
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
        val newPlayer = buildExoPlayer(context)
        exoPlayer = newPlayer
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
        Log.i("MelodistPlayback", "Player pipeline reset with updated audio configuration (restoreMediaItem=$restoreMediaItem)")
    }

    suspend fun resetPlayerPipelineWithDeviceCleanup(usbAudioDevice: org.melodist.playback.usb.UsbAudioDevice) {
        val context = getContext() ?: return
        val myGen = resetGeneration.incrementAndGet()
        val p = exoPlayer
        val pos = p?.currentPosition ?: 0L
        val wasPlaying = p?.playWhenReady == true
        val item = p?.currentMediaItem

        isResetting = true
        exoPlayer = null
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

            val newPlayer = buildExoPlayer(context)
            exoPlayer = newPlayer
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
        val p = exoPlayer ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastReloadElapsedMs < RELOAD_DEBOUNCE_MS && lastReloadForcePause == forcePause) {
            return
        }
        lastReloadElapsedMs = now
        lastReloadForcePause = forcePause
        val pos = p.currentPosition
        val wasPlaying = !forcePause && p.playWhenReady
        if (!wasPlaying) {
            p.pause()
        }
        val item = p.currentMediaItem ?: return
        if (!onRestoreCurrentPlayback(pos, wasPlaying)) {
            p.setMediaItem(item, pos)
            p.prepare()
            if (wasPlaying) {
                p.play()
            }
        }
        Log.i("MelodistPlayback", "Audio pipeline reloaded at position: $pos ms (playing: $wasPlaying)")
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
        exoPlayer?.release()
        exoPlayer = null
    }

    private companion object {
        const val RELOAD_DEBOUNCE_MS = 300L
    }
}
