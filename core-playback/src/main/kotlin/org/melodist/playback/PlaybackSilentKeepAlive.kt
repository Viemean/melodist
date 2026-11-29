package org.melodist.playback

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class PlaybackSilentKeepAlive {
    private val _isSilentKeepAlive = MutableStateFlow(false)
    val isSilentKeepAlive: StateFlow<Boolean> = _isSilentKeepAlive.asStateFlow()

    fun start(player: ExoPlayer?) {
        if (player == null) return
        if (_isSilentKeepAlive.value && player.isPlaying) {
            return
        }
        _isSilentKeepAlive.value = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        val silenceSource = SilenceMediaSource(SILENCE_DURATION_US)
        player.setMediaSource(silenceSource)
        player.prepare()
        player.play()
    }

    fun pause(player: ExoPlayer?) {
        if (!_isSilentKeepAlive.value) return
        player?.pause()
    }

    fun stop(
        player: ExoPlayer?,
        onResetPlaybackSpeed: () -> Unit,
    ) {
        if (!_isSilentKeepAlive.value) {
            player?.repeatMode = Player.REPEAT_MODE_OFF
            return
        }
        _isSilentKeepAlive.value = false
        if (player == null) return
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.stop()
        player.clearMediaItems()
        onResetPlaybackSpeed()
    }

    companion object {
        private const val SILENCE_DURATION_US = 86_400_000_000L
    }
}
