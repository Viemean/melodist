package org.melodist.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.melodist.data.RecentPlaybackManager
import org.melodist.model.AudioQualityTier
import org.melodist.model.LyricLine
import org.melodist.model.QualityOption
import org.melodist.model.Song

internal class PlaybackPlayerEventBridge(
    private val scope: CoroutineScope,
    private val queueManager: PlaybackQueueManager,
    private val qualityCoordinator: AudioQualityCoordinator,
    private val lyricsCoordinator: PlaybackLyricsCoordinator,
    private val remoteStateHolder: PlaybackRemoteStateHolder,
    private val audioTrackResolver: PlaybackAudioTrackResolver,
    private val getPlayer: () -> ExoPlayer?,
    private val getCurrentSong: () -> Song?,
    private val setCurrentSong: (Song) -> Unit,
    private val getCurrentTier: () -> AudioQualityTier,
    private val setCurrentTier: (AudioQualityTier) -> Unit,
    private val getCurrentPositionMs: () -> Long,
    private val getDurationMs: () -> Long,
    private val setDurationMs: (Long) -> Unit,
    private val setIsPlaying: (Boolean) -> Unit,
    private val setIsLoading: (Boolean) -> Unit,
    private val setIsTransitioning: (Boolean) -> Unit,
    private val isSwitchingQuality: () -> Boolean,
    private val setSwitchingQuality: (Boolean) -> Unit,
    private val setErrorMessage: (String?) -> Unit,
    private val setCurrentTrackSpec: (AudioTrackSpec?) -> Unit,
    private val getLyrics: () -> List<LyricLine>,
    private val getProbedQualityOptions: () -> List<QualityOption>,
    private val isSilentKeepAlive: () -> Boolean,
    private val getLastCustomStreamArgs: () -> Triple<Song, String, Map<String, String>>?,
    private val onFlushActivePlaybackSession: () -> Unit,
    private val onSavePlaybackProgress: (Long) -> Unit,
    private val onSavePlaybackState: () -> Unit,
    private val onUpdateMediaMetadata: (Song) -> Unit,
    private val onLegacyMetadataSync: (Song, List<LyricLine>) -> Unit,
    private val onResetPlayerPipeline: () -> Unit,
    private val onPlayCustomStream: (Song, String, Map<String, String>, Long) -> Unit,
    private val onPlaySong: (Song, AudioQualityTier, Long) -> Unit,
    private val onSwitchTier: (AudioQualityTier, Boolean) -> Unit,
    private val onPlayNext: () -> Unit,
    private val onSongEnded: () -> Unit,
    private val getRetryJob: () -> Job?,
    private val setRetryJob: (Job?) -> Unit,
) {
    private var currentSongRetryCount = 0
    private var consecutiveErrorCount = 0
    private var audioTrackRetryCount = 0

    fun resetCurrentSongRetries() {
        currentSongRetryCount = 0
        audioTrackRetryCount = 0
    }

    fun resetConsecutiveErrors() {
        consecutiveErrorCount = 0
    }

    fun resetAllRetries() {
        currentSongRetryCount = 0
        audioTrackRetryCount = 0
        consecutiveErrorCount = 0
    }

    fun handlePlaybackFailure(
        errorMsg: String,
        allowCurrentSongRetry: Boolean = true,
    ) {
        setIsLoading(false)
        setIsTransitioning(false)
        val curr = getCurrentSong()

        if (allowCurrentSongRetry && curr != null && currentSongRetryCount < 2) {
            currentSongRetryCount++
            Log.w(TAG, "Playback failure for ${curr.name} (retry $currentSongRetryCount/2): $errorMsg")
            setErrorMessage("网络加载波动，正在等待重试 ($currentSongRetryCount/2)...")
            setIsLoading(true)
            getRetryJob()?.cancel()
            val job =
                scope.launch {
                    delay(3000L)
                    val targetSong = getCurrentSong()
                    if (targetSong?.songMid == curr.songMid) {
                        val custom = getLastCustomStreamArgs()
                        if (custom != null && custom.first.songMid == curr.songMid) {
                            onPlayCustomStream(custom.first, custom.second, custom.third, getCurrentPositionMs())
                        } else {
                            onPlaySong(curr, getCurrentTier(), getCurrentPositionMs())
                        }
                    }
                }
            setRetryJob(job)
            return
        }

        currentSongRetryCount = 0
        audioTrackRetryCount = 0
        consecutiveErrorCount++
        if (consecutiveErrorCount >= 3) {
            Log.w(TAG, "Continuous playback failure reached limit (3), stopping playback.")
            setErrorMessage("$errorMsg (多次尝试失败已停止)")
            setIsPlaying(false)
            getPlayer()?.stop()
            consecutiveErrorCount = 0
        } else {
            setErrorMessage("$errorMsg (即将尝试下一首 $consecutiveErrorCount/3)")
            if (remoteStateHolder.isRemoteActive.value) {
                Log.w(TAG, "Remote playback is active, skip local error auto-advance.")
                return
            }
            if (ListenTogetherManager.isInRoom) {
                Log.w(TAG, "In listen together room, skip local error auto-advance.")
                return
            }
            scope.launch {
                delay(3000L)
                onPlayNext()
            }
        }
    }

    val listener: Player.Listener =
        object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                // 音质切换期间，忽略 ExoPlayer 内部重新加载媒体源引起的短暂 isPlaying=false 状态
                val player = getPlayer()
                if (isSwitchingQuality() && !playing && player?.playWhenReady == true) {
                    return
                }
                setIsPlaying(playing)
                if (playing) {
                    resetAllRetries()
                } else {
                    onFlushActivePlaybackSession()
                    onSavePlaybackProgress(player?.currentPosition?.coerceAtLeast(0L) ?: 0L)
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                try {
                    val current = getCurrentSong() ?: return
                    val enriched = PlaybackMetadataCoordinator.enrichFromExoMetadata(current, mediaMetadata) ?: return

                    Log.i(TAG, "Enriched metadata from ExoPlayer: ${enriched.name} - ${enriched.singer} (${enriched.album})")
                    setCurrentSong(enriched)
                    queueManager.updateSongInPlaylist(enriched)
                    onUpdateMediaMetadata(enriched)
                    RecentPlaybackManager.recordSong(enriched)
                    onSavePlaybackState()

                    if (enriched.name != current.name || enriched.singer != current.singer) {
                        lyricsCoordinator.loadLyricsForSong(enriched)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to apply enriched metadata from ExoPlayer", e)
                }
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    getPlayer()?.repeatMode = Player.REPEAT_MODE_OFF
                    if (queueManager.loopMode.value != PlaybackLoopMode.SingleRepeat) {
                        onSongEnded()
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val player = getPlayer()
                when (playbackState) {
                    Player.STATE_READY -> {
                        setIsLoading(false)
                        val duration = player?.duration?.coerceAtLeast(0L) ?: 0L
                        setDurationMs(duration)
                        val currentLyrics = getLyrics()
                        if (currentLyrics.isNotEmpty()) {
                            getCurrentSong()?.let { current ->
                                onLegacyMetadataSync(current, currentLyrics)
                            }
                        }
                        if (player?.isPlaying == true) {
                            resetAllRetries()
                        }
                        if (isSwitchingQuality()) {
                            setSwitchingQuality(false)
                            setIsPlaying(player?.isPlaying == true)
                        }
                        if (remoteStateHolder.isRemoteActive.value && !isSilentKeepAlive()) {
                            val estimatedTvPos = remoteStateHolder.getEstimatedPositionMs(getDurationMs())
                            val playerPos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                            if (estimatedTvPos != null && estimatedTvPos > 250L && kotlin.math.abs(estimatedTvPos - playerPos) > 250L) {
                                player?.seekTo(estimatedTvPos)
                            }
                        }
                    }

                    Player.STATE_ENDED -> {
                        setSwitchingQuality(false)
                        onSongEnded()
                    }

                    Player.STATE_BUFFERING -> {
                        if (!isSwitchingQuality()) {
                            setIsLoading(true)
                        }
                    }

                    Player.STATE_IDLE -> {
                        setSwitchingQuality(false)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                setIsLoading(false)
                Log.e(TAG, "ExoPlayer playback error: ${error.errorCodeName}, cause: ${error.cause?.message}", error)
                val current = getCurrentSong()
                val curTier = getCurrentTier()
                val fallback = PlaybackSourceResolver.getFallbackTier(curTier)

                val isAudioTrackError =
                    error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
                        error.cause is AudioSink.InitializationException ||
                        error.cause is AudioSink.WriteException

                if (isAudioTrackError && audioTrackRetryCount < 1) {
                    audioTrackRetryCount++
                    Log.w(TAG, "AudioTrack/AudioSink error encountered (${error.errorCodeName}). Resetting audio pipeline and retrying...")
                    setErrorMessage("音频驱动重置中，正在重试播放...")
                    scope.launch {
                        delay(300L)
                        onResetPlayerPipeline()
                        if (current != null) {
                            val custom = getLastCustomStreamArgs()
                            if (custom != null && custom.first.songMid == current.songMid) {
                                onPlayCustomStream(custom.first, custom.second, custom.third, getCurrentPositionMs())
                            } else {
                                onPlaySong(current, curTier, getCurrentPositionMs())
                            }
                        }
                    }
                    return
                }

                val isDummyUriFailure =
                    current != null &&
                        (
                            getPlayer()
                                ?.currentMediaItem
                                ?.localConfiguration
                                ?.uri
                                ?.host == "cache.melodist.internal"
                        )
                if (isDummyUriFailure) {
                    Log.w(TAG, "Local cache playback failed for ${current.name}, evicting cache and falling back to network")
                    MelodistCacheManager.evictIncompleteCacheAsync(current.songMid, curTier)
                    scope.launch {
                        delay(200L)
                        onPlaySong(current, curTier, getCurrentPositionMs())
                    }
                    return
                }

                if (current != null && fallback != null && !PlaybackManager.isLocalOrWebDavSong(current)) {
                    Log.w(TAG, "Playback failed at tier $curTier, falling back to $fallback")
                    qualityCoordinator.recordTierFailureForSong(current.songMid, curTier)
                    setErrorMessage("当前音质播放失败，已自动降级为 ${AudioQualityTier.getBadge(fallback)}")
                    scope.launch {
                        delay(500L)
                        onSwitchTier(fallback, true)
                    }
                } else {
                    handlePlaybackFailure("播放失败: ${error.errorCodeName}")
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.containsType(C.TRACK_TYPE_AUDIO) &&
                    !tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                ) {
                    Log.w(TAG, "onTracksChanged: Audio track exists but none selected (missing decoder)")
                    handlePlaybackFailure("播放失败：当前设备缺少该音频格式解码器")
                    return
                }

                val resolved =
                    audioTrackResolver.resolveSelectedAudioTrack(
                        tracks = tracks,
                        currentSong = getCurrentSong(),
                        currentTier = getCurrentTier(),
                        probedOptions = getProbedQualityOptions(),
                    ) ?: return

                setCurrentTrackSpec(resolved.trackSpec)
                if (resolved.shouldApplyTierToSong) {
                    val currentSong = getCurrentSong()
                    Log.i(
                        TAG,
                        "onTracksChanged auto-detected tier: ${resolved.detectedTier}",
                    )
                    setCurrentTier(resolved.detectedTier)
                    if (currentSong != null) {
                        setCurrentSong(currentSong.copy(currentTier = resolved.detectedTier))
                    }
                }
            }
        }

    companion object {
        private const val TAG = "MelodistPlayback"
    }
}
