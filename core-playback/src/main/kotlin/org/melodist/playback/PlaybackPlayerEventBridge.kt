package org.melodist.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.HttpDataSource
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
import java.io.IOException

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
    private val elapsedRealtimeProvider: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var currentSongRetryCount = 0
    private var consecutiveErrorCount = 0
    private var audioTrackRetryCount = 0
    private var dummyUriRetryCount = 0
    private var networkRetryCount = 0
    private var isWaitingForNetworkRecovery = false
    private var bufferingStallSinceMs = 0L

    fun resetCurrentSongRetries() {
        currentSongRetryCount = 0
        audioTrackRetryCount = 0
        dummyUriRetryCount = 0
        networkRetryCount = 0
        isWaitingForNetworkRecovery = false
        bufferingStallSinceMs = 0L
    }

    fun resetConsecutiveErrors() {
        consecutiveErrorCount = 0
    }

    fun resetAllRetries() {
        currentSongRetryCount = 0
        audioTrackRetryCount = 0
        dummyUriRetryCount = 0
        consecutiveErrorCount = 0
        networkRetryCount = 0
        isWaitingForNetworkRecovery = false
        bufferingStallSinceMs = 0L
    }

    fun clearNetworkRecoveryState(preserveBufferingStall: Boolean = false) {
        getRetryJob()?.cancel()
        setRetryJob(null)
        networkRetryCount = 0
        isWaitingForNetworkRecovery = false
        if (!preserveBufferingStall) {
            bufferingStallSinceMs = 0L
        }
    }

    fun shouldReconnectOnManualPlay(): Boolean {
        if (isWaitingForNetworkRecovery) return true
        val player = getPlayer() ?: return false
        if (player.playbackState == Player.STATE_BUFFERING && bufferingStallSinceMs > 0L) {
            return elapsedRealtimeProvider() - bufferingStallSinceMs >= BUFFERING_STALL_RECONNECT_MS
        }
        return false
    }

    private fun isPureLocalSong(song: Song): Boolean {
        val isWebDav = song.isWebDav || song.songMid.startsWith("webdav_")
        if (isWebDav) return false
        val isHttpStream = song.mediaMid.startsWith("http://") || song.mediaMid.startsWith("https://")
        if (isHttpStream) return false
        return song.isLocal ||
            song.songMid.startsWith("local_") ||
            song.songMid.startsWith("pc_local_") ||
            !song.localFilePath.isNullOrBlank()
    }

    fun onNetworkAvailable() {
        if (remoteStateHolder.isRemoteActive.value) return
        val curr = getCurrentSong() ?: return
        if (isPureLocalSong(curr)) return

        if (isWaitingForNetworkRecovery) {
            Log.i(TAG, "Network recovered while waiting for retry, reconnecting ${curr.name}")
            getRetryJob()?.cancel()
            setRetryJob(null)
            networkRetryCount = 0
            reconnectCurrentSong(curr)
            return
        }

        val player = getPlayer() ?: return
        if (player.playbackState == Player.STATE_BUFFERING &&
            player.playWhenReady &&
            bufferingStallSinceMs > 0L &&
            elapsedRealtimeProvider() - bufferingStallSinceMs >= BUFFERING_STALL_RECONNECT_MS
        ) {
            Log.i(TAG, "Network changed while buffering stalled for ${curr.name}, reconnecting")
            bufferingStallSinceMs = elapsedRealtimeProvider()
            reconnectCurrentSong(curr)
        }
    }

    fun handleNetworkPlaybackFailure(errorMsg: String) {
        setIsLoading(false)
        setIsTransitioning(false)
        val curr = getCurrentSong() ?: return
        if (remoteStateHolder.isRemoteActive.value) {
            Log.w(TAG, "Remote playback is active, skip local network recovery.")
            return
        }

        isWaitingForNetworkRecovery = true
        networkRetryCount++
        getRetryJob()?.cancel()

        if (networkRetryCount <= MAX_NETWORK_BACKOFF_RETRIES) {
            val delayMs =
                when (networkRetryCount) {
                    1 -> 3_000L
                    2 -> 6_000L
                    3 -> 10_000L
                    else -> 15_000L
                }
            Log.w(TAG, "Network playback failure for ${curr.name} (attempt $networkRetryCount/$MAX_NETWORK_BACKOFF_RETRIES, retry in ${delayMs}ms): $errorMsg")
            setErrorMessage("网络连接不稳定，正在重新连接...")
            setIsLoading(true)
            val job =
                scope.launch {
                    delay(delayMs)
                    val targetSong = getCurrentSong()
                    if (isWaitingForNetworkRecovery && targetSong?.songMid == curr.songMid) {
                        reconnectCurrentSong(curr)
                    }
                }
            setRetryJob(job)
        } else {
            setRetryJob(null)
            Log.w(TAG, "Network retries exhausted for ${curr.name}, waiting for system network recovery.")
            setErrorMessage("网络已断开，恢复后将自动续播")
            setIsPlaying(false)
        }
    }

    private fun reconnectCurrentSong(song: Song) {
        val resumePos =
            maxOf(
                getCurrentPositionMs(),
                getPlayer()?.currentPosition?.coerceAtLeast(0L) ?: 0L,
            )
        val custom = getLastCustomStreamArgs()
        if (custom != null && custom.first.songMid == song.songMid) {
            onPlayCustomStream(custom.first, custom.second, custom.third, resumePos)
        } else {
            onPlaySong(song, getCurrentTier(), resumePos)
        }
    }

    private fun isNetworkIoError(error: PlaybackException): Boolean =
        when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            -> {
                true
            }

            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
                val httpError = error.cause as? HttpDataSource.InvalidResponseCodeException
                val code = httpError?.responseCode
                // 403/410 常见于断网期间 CDN 签名链接过期，原地重拉直链即可恢复
                code == 403 || code == 410 || (code != null && code >= 500)
            }

            PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> {
                val cause = error.cause
                if (cause is HttpDataSource.InvalidResponseCodeException) {
                    cause.responseCode == 403 || cause.responseCode == 410 || cause.responseCode >= 500
                } else {
                    cause is HttpDataSource.HttpDataSourceException || cause is IOException
                }
            }

            else -> {
                false
            }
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
            val failedSongMid = curr?.songMid
            getRetryJob()?.cancel()
            val job =
                scope.launch {
                    delay(3000L)
                    if (getCurrentSong()?.songMid == failedSongMid) {
                        onPlayNext()
                    }
                }
            setRetryJob(job)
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
                        bufferingStallSinceMs = 0L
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
                        bufferingStallSinceMs = 0L
                        setSwitchingQuality(false)
                        onSongEnded()
                    }

                    Player.STATE_BUFFERING -> {
                        if (bufferingStallSinceMs == 0L) {
                            bufferingStallSinceMs = elapsedRealtimeProvider()
                        }
                        if (!isSwitchingQuality()) {
                            setIsLoading(true)
                        }
                    }

                    Player.STATE_IDLE -> {
                        bufferingStallSinceMs = 0L
                        setSwitchingQuality(false)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val current = getCurrentSong()
                val playerMediaId = getPlayer()?.currentMediaItem?.mediaId
                if (current != null && !playerMediaId.isNullOrBlank() && playerMediaId != current.songMid) {
                    Log.i(TAG, "Ignoring stale error for previous track mediaId=$playerMediaId (current=${current.songMid})")
                    return
                }
                setSwitchingQuality(false)
                setIsLoading(false)
                Log.e(TAG, "ExoPlayer playback error: ${error.errorCodeName}, cause: ${error.cause?.message}", error)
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
                    getRetryJob()?.cancel()
                    val job =
                        scope.launch {
                            delay(300L)
                            if (current != null && getCurrentSong()?.songMid != current.songMid) {
                                return@launch
                            }
                            onResetPlayerPipeline()
                            if (current != null && getCurrentSong()?.songMid == current.songMid) {
                                val custom = getLastCustomStreamArgs()
                                if (custom != null && custom.first.songMid == current.songMid) {
                                    onPlayCustomStream(custom.first, custom.second, custom.third, getCurrentPositionMs())
                                } else {
                                    onPlaySong(current, curTier, getCurrentPositionMs())
                                }
                            }
                        }
                    setRetryJob(job)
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
                val hasCorruptCacheCandidate =
                    current != null &&
                        !isPureLocalSong(current) &&
                        !PlaybackSourceResolver.isPureLocalOrWebDav(current) &&
                        !isNetworkIoError(error) &&
                        (
                            isDummyUriFailure ||
                                MediaCacheManager.isSongTierCached(current.songMid, curTier)
                        )
                if (hasCorruptCacheCandidate && dummyUriRetryCount < 1) {
                    dummyUriRetryCount++
                    Log.w(TAG, "Cached playback failed for ${current.name}, evicting cache and retrying from network")
                    getRetryJob()?.cancel()
                    val job =
                        scope.launch {
                            MediaCacheManager.evictIncompleteCache(current.songMid, curTier, forceEvictActive = true)
                            delay(200L)
                            if (getCurrentSong()?.songMid == current.songMid) {
                                onPlaySong(current, curTier, getCurrentPositionMs())
                            }
                        }
                    setRetryJob(job)
                    return
                }

                if (current != null && !isPureLocalSong(current) && isNetworkIoError(error)) {
                    handleNetworkPlaybackFailure("网络加载失败: ${error.errorCodeName}")
                    return
                }

                if (current != null && fallback != null && !PlaybackSourceResolver.isPureLocalOrWebDav(current)) {
                    Log.w(TAG, "Playback failed at tier $curTier, falling back to $fallback")
                    qualityCoordinator.recordTierFailureForSong(current.songMid, curTier)
                    setErrorMessage("当前音质播放失败，已自动降级为 ${AudioQualityTier.getBadge(fallback)}")
                    getRetryJob()?.cancel()
                    val job =
                        scope.launch {
                            delay(500L)
                            if (getCurrentSong()?.songMid == current.songMid) {
                                onSwitchTier(fallback, true)
                            }
                        }
                    setRetryJob(job)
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
        private const val MAX_NETWORK_BACKOFF_RETRIES = 8
        private const val BUFFERING_STALL_RECONNECT_MS = 3_000L
    }
}
