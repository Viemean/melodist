package org.melodist.playback

import android.content.Context
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import org.melodist.data.AppSettingsManager
import org.melodist.playback.usb.UsbAudioRouter

/**
 * 负责 ExoPlayer 实例的生命周期、USB DAC 独占音频路由与管道重置
 */
class PlaybackExoPlayerPipeline(
    private val getContext: () -> Context?,
    private val usbRouter: UsbAudioRouter,
    private val playerListener: androidx.media3.common.Player.Listener,
    private val onPlayerCreated: (ExoPlayer) -> Unit,
) {
    @Volatile
    private var exoPlayer: ExoPlayer? = null

    val player: ExoPlayer?
        get() = exoPlayer

    private val analyticsListener =
        object : AnalyticsListener {
            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                Log.i(
                    "MelodistPlayback",
                    "AudioTrack initialized: rate=${audioTrackConfig.sampleRate}, enc=${audioTrackConfig.encoding}, ch=${audioTrackConfig.channelConfig}, offload=${audioTrackConfig.offload}",
                )
            }
        }

    fun buildExoPlayer(context: Context): ExoPlayer =
        PlaybackEngineFactory.buildExoPlayer(
            context = context,
            listener = playerListener,
            analyticsListener = analyticsListener,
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
        val p = exoPlayer
        val pos = p?.currentPosition ?: 0L
        val wasPlaying = p?.isPlaying == true
        val item = p?.currentMediaItem

        exoPlayer = null
        p?.release()
        val newPlayer =
            buildExoPlayer(context).apply {
                if (restoreMediaItem && item != null) {
                    setMediaItem(item, pos)
                    prepare()
                    if (wasPlaying) {
                        play()
                    }
                }
            }
        exoPlayer = newPlayer
        onPlayerCreated(newPlayer)
        updateUsbExclusiveRouting()
        Log.i("MelodistPlayback", "Player pipeline reset with updated audio configuration (restoreMediaItem=$restoreMediaItem)")
    }

    fun resetPlayerPipelineWithDeviceCleanup(usbAudioDevice: org.melodist.playback.usb.UsbAudioDevice) {
        val context = getContext() ?: return
        val p = exoPlayer
        val pos = p?.currentPosition ?: 0L
        val wasPlaying = p?.playWhenReady == true
        val item = p?.currentMediaItem

        exoPlayer = null
        p?.release()

        try {
            usbAudioDevice.closeDevice()
        } catch (e: Exception) {
            Log.w("MelodistPlayback", "Failed to close USB device during pipeline reset", e)
        }

        val newPlayer =
            buildExoPlayer(context).apply {
                if (item != null) {
                    setMediaItem(item, pos)
                    prepare()
                    if (wasPlaying) {
                        play()
                    }
                }
            }
        exoPlayer = newPlayer
        onPlayerCreated(newPlayer)
        updateUsbExclusiveRouting()
        Log.i("MelodistPlayback", "Player pipeline reset with device cleanup complete (wasPlaying=$wasPlaying)")
    }

    fun reloadAudioPipeline(forcePause: Boolean = false) {
        val p = exoPlayer ?: return
        val pos = p.currentPosition
        val wasPlaying = !forcePause && p.playWhenReady
        if (!wasPlaying) {
            p.pause()
        }
        val item = p.currentMediaItem ?: return
        p.setMediaItem(item, pos)
        p.prepare()
        if (wasPlaying) {
            p.play()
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
        exoPlayer?.release()
        exoPlayer = null
    }
}
