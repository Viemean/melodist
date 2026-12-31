package org.melodist.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.api.MusicApiService
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import java.lang.reflect.Proxy

class PlaybackPlayerEventBridgeTest {
    private class FakePlayerState(
        var playbackState: Int = Player.STATE_READY,
        var isPlaying: Boolean = true,
        var playWhenReady: Boolean = true,
        var currentPosition: Long = 62_000L,
        var duration: Long = 152_000L,
        var currentMediaItem: MediaItem? = null,
    )

    private fun defaultValueForReturnType(returnType: Class<*>): Any? =
        when (returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            else -> null
        }

    private fun createFakePlayer(state: FakePlayerState): ExoPlayer =
        Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> state.playbackState
                "isPlaying" -> state.isPlaying
                "getPlayWhenReady" -> state.playWhenReady
                "getCurrentPosition" -> state.currentPosition
                "getDuration" -> state.duration
                "getCurrentMediaItem" -> state.currentMediaItem
                else -> defaultValueForReturnType(method.returnType)
            }
        } as ExoPlayer

    private fun createBridge(
        playerState: FakePlayerState,
        clockMs: () -> Long,
        onIsPlayingSet: (Boolean) -> Unit = {},
        onIsLoadingSet: (Boolean) -> Unit = {},
        isSwitchingQuality: () -> Boolean = { false },
        onSwitchingQualitySet: (Boolean) -> Unit = {},
        onReconnectPlaySong: (Song, AudioQualityTier, Long) -> Unit = { _, _, _ -> },
    ): PlaybackPlayerEventBridge {
        val fakePlayer = createFakePlayer(playerState)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val apiService = MusicApiService()
        var currentSong: Song? =
            Song(
                songId = 1L,
                songMid = "001IGe9H11UXeG",
                name = "My Jealousy (Original ver)",
                singer = "3rd Coast",
            )
        var currentTier = AudioQualityTier.SQ
        var retryJob: Job? = null

        return PlaybackPlayerEventBridge(
            scope = scope,
            queueManager =
                PlaybackQueueManager(
                    scope = scope,
                    apiService = apiService,
                    onStateChanged = {},
                    onPlaySongRequest = { _, _, _ -> },
                    onStopPlaybackRequest = {},
                ),
            qualityCoordinator = AudioQualityCoordinator(scope, apiService),
            lyricsCoordinator =
                PlaybackLyricsCoordinator(
                    scope = scope,
                    apiService = apiService,
                    currentSongProvider = { currentSong },
                    onLyricsUpdated = {},
                    onOffsetCalibrated = {},
                    onLyricsLoadedBroadcast = {},
                ),
            remoteStateHolder = PlaybackRemoteStateHolder(),
            audioTrackResolver = PlaybackAudioTrackResolver(),
            getPlayer = { fakePlayer },
            getCurrentSong = { currentSong },
            setCurrentSong = { currentSong = it },
            getCurrentTier = { currentTier },
            setCurrentTier = { currentTier = it },
            getCurrentPositionMs = { playerState.currentPosition },
            getDurationMs = { playerState.duration },
            setDurationMs = {},
            setIsPlaying = onIsPlayingSet,
            setIsLoading = onIsLoadingSet,
            setIsTransitioning = {},
            isSwitchingQuality = isSwitchingQuality,
            setSwitchingQuality = onSwitchingQualitySet,
            setErrorMessage = {},
            setCurrentTrackSpec = {},
            getLyrics = { emptyList() },
            getProbedQualityOptions = { emptyList() },
            isSilentKeepAlive = { false },
            getLastCustomStreamArgs = { null },
            onFlushActivePlaybackSession = {},
            onSavePlaybackProgress = {},
            onSavePlaybackState = {},
            onUpdateMediaMetadata = {},
            onLegacyMetadataSync = { _, _ -> },
            onResetPlayerPipeline = {},
            onPlayCustomStream = { _, _, _, _ -> },
            onPlaySong = onReconnectPlaySong,
            onSwitchTier = { _, _ -> },
            onPlayNext = {},
            onSongEnded = {},
            getRetryJob = { retryJob },
            setRetryJob = { retryJob = it },
            elapsedRealtimeProvider = clockMs,
        )
    }

    @Test
    fun `pause preserves buffering stall timestamp so manual play still triggers reconnect`() {
        var nowMs = 1_000L
        val state = FakePlayerState(playbackState = Player.STATE_BUFFERING, isPlaying = false, playWhenReady = true)
        val bridge = createBridge(state, clockMs = { nowMs })

        bridge.listener.onPlaybackStateChanged(Player.STATE_BUFFERING)
        assertFalse(bridge.shouldReconnectOnManualPlay())

        nowMs = 5_000L
        assertTrue(bridge.shouldReconnectOnManualPlay())

        bridge.clearNetworkRecoveryState(preserveBufferingStall = true)
        assertTrue(bridge.shouldReconnectOnManualPlay())

        bridge.clearNetworkRecoveryState(preserveBufferingStall = false)
        assertFalse(bridge.shouldReconnectOnManualPlay())
    }

    @Test
    fun `network recovery triggers reconnect when stalled in STATE_BUFFERING`() {
        var nowMs = 1_000L
        val state = FakePlayerState(playbackState = Player.STATE_BUFFERING, isPlaying = false, playWhenReady = true, currentPosition = 62_000L)
        var reconnectedPos: Long? = null
        val bridge =
            createBridge(
                state,
                clockMs = { nowMs },
                onReconnectPlaySong = { _, _, pos -> reconnectedPos = pos },
            )

        bridge.listener.onPlaybackStateChanged(Player.STATE_BUFFERING)
        nowMs = 4_500L
        bridge.onNetworkAvailable()

        assertEquals(62_000L, reconnectedPos)
    }

    @Test
    fun `quality switch ignores brief buffering pause and resets on STATE_READY`() {
        val state = FakePlayerState(playbackState = Player.STATE_BUFFERING, isPlaying = false, playWhenReady = true)
        var uiIsPlaying = true
        var switching = true
        val bridge =
            createBridge(
                state,
                clockMs = { 1_000L },
                onIsPlayingSet = { uiIsPlaying = it },
                isSwitchingQuality = { switching },
                onSwitchingQualitySet = { switching = it },
            )

        bridge.listener.onIsPlayingChanged(false)
        assertTrue(uiIsPlaying)

        state.playbackState = Player.STATE_READY
        state.isPlaying = true
        bridge.listener.onPlaybackStateChanged(Player.STATE_READY)
        assertFalse(switching)
        assertTrue(uiIsPlaying)
    }

    @Test
    fun `onPlayerError ignores stale error from previous media item during track transition`() {
        val state =
            FakePlayerState(
                currentMediaItem = MediaItem.Builder().setMediaId("prev_song_mid").build(),
            )
        var switching = true
        val bridge =
            createBridge(
                state,
                clockMs = { 1_000L },
                isSwitchingQuality = { switching },
                onSwitchingQualitySet = { switching = it },
            )

        val err = PlaybackException("stale", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        bridge.listener.onPlayerError(err)

        assertTrue(switching, "Stale error for previous track must not alter current track state")
    }

    @Test
    fun `onPlayerError clears switching quality flag for current track`() {
        val state =
            FakePlayerState(
                currentMediaItem = MediaItem.Builder().setMediaId("001IGe9H11UXeG").build(),
            )
        var switching = true
        val bridge =
            createBridge(
                state,
                clockMs = { 1_000L },
                isSwitchingQuality = { switching },
                onSwitchingQualitySet = { switching = it },
            )

        val err = PlaybackException("decode error", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        bridge.listener.onPlayerError(err)

        assertFalse(switching)
    }

    @Test
    fun `matchesSongCacheKey avoids substring collisions`() {
        assertTrue(MediaCacheManager.matchesSongCacheKey("melodist_123_SQ", "123"))
        assertTrue(MediaCacheManager.matchesSongCacheKey("melodist_123", "123"))
        assertFalse(MediaCacheManager.matchesSongCacheKey("melodist_1234_SQ", "123"))
        assertFalse(MediaCacheManager.matchesSongCacheKey("melodist_00123_SQ", "123"))
    }
}
