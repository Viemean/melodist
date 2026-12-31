package org.melodist.playback

import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song

/**
 * 播放进度轮询、缓存计算与预拉取管理。
 */
class PlaybackProgressTracker(
    private val scope: CoroutineScope,
    private val getPlayer: () -> ExoPlayer?,
    private val isRemoteActive: () -> Boolean,
    private val getEstimatedRemotePositionMs: (durationMs: Long) -> Long?,
    private val getCurrentSong: () -> Song?,
    private val getCurrentTier: () -> AudioQualityTier,
    private val isCurrentTrackFromCache: () -> Boolean,
    private val isTransitioning: () -> Boolean,
    private val getDurationMs: () -> Long,
    private val isSongFavorite: (songMid: String) -> Boolean,
    private val onPositionUpdated: (positionMs: Long) -> Unit,
    private val onDurationUpdated: (durationMs: Long) -> Unit,
    private val onBufferedPositionUpdated: (bufferedMs: Long) -> Unit,
    private val onFileCacheFractionUpdated: (fraction: Float) -> Unit,
    private val onTrackFromCacheConfirmed: () -> Unit,
    private val onSavePlaybackProgressRequest: (posMs: Long) -> Unit,
    private val onTriggerPrefetchNextSongRequest: () -> Unit,
    private val onSongActivePlaybackQualified: ((Song) -> Unit)? = null,
    private val onContextActivePlaybackQualified: (() -> Unit)? = null,
    private val onSongPlaybackSessionFinished: ((song: Song, playedDurationMs: Long) -> Unit)? = null,
    private val onSongPlaybackSessionFinishedWithMeta: ((song: Song, playedDurationMs: Long, tier: AudioQualityTier?, isPauseFlush: Boolean) -> Unit)? = null,
) {
    private var progressJob: Job? = null
    private var trackedSong: Song? = null
    private var trackedTier: AudioQualityTier? = null
    private var activePlayDurationMs: Long = 0L

    /**
     * 结算并触发当前正在追踪的曲目播放有效时长，重置累计计时器。
     */
    fun flushActivePlaybackSession(isPauseFlush: Boolean = false) {
        val song = trackedSong
        val tier = trackedTier
        val durationMs = activePlayDurationMs
        trackedSong = null
        trackedTier = null
        activePlayDurationMs = 0L
        if (song != null && durationMs > 0L) {
            onSongPlaybackSessionFinishedWithMeta?.invoke(song, durationMs, tier, isPauseFlush)
            onSongPlaybackSessionFinished?.invoke(song, durationMs)
        }
    }

    fun start() {
        progressJob?.cancel()
        progressJob =
            scope.launch {
                var saveCounter = 0
                var prefetchCounter = 0
                var lastTrackedSongMid: String? = null
                var lastCacheCheckedSongMid: String? = null
                var lastCacheCheckedTier: AudioQualityTier? = null
                var lastCacheCheckElapsedMs = 0L
                var lastFileCacheFraction = 0f
                var lastRetentionConfirmedSongMid: String? = null
                var lastRetentionConfirmedTier: AudioQualityTier? = null
                var lastTickTime = android.os.SystemClock.elapsedRealtime()
                var hasReportedCurrentSong = false

                while (isActive) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val elapsedDelta = (now - lastTickTime).coerceAtLeast(0L)
                    lastTickTime = now

                    if (isRemoteActive()) {
                        val estimated = getEstimatedRemotePositionMs(getDurationMs())
                        if (estimated != null) {
                            onPositionUpdated(estimated)
                        }
                        delay(50L)
                        continue
                    }
                    getPlayer()?.let { player ->
                        if (isTransitioning()) {
                            delay(50L)
                            continue
                        }
                        val currentBuf = player.bufferedPosition.coerceAtLeast(0L)
                        onBufferedPositionUpdated(currentBuf)

                        val currSong = getCurrentSong()
                        val mid = currSong?.songMid
                        if (mid != lastTrackedSongMid) {
                            val prevSong = trackedSong
                            val prevTier = trackedTier
                            val prevDuration = activePlayDurationMs
                            if (prevSong != null && prevDuration > 0L) {
                                onSongPlaybackSessionFinishedWithMeta?.invoke(prevSong, prevDuration, prevTier, false)
                                onSongPlaybackSessionFinished?.invoke(prevSong, prevDuration)
                            }

                            lastTrackedSongMid = mid
                            trackedSong = currSong
                            trackedTier = if (currSong != null) getCurrentTier() else null
                            activePlayDurationMs = 0L
                            hasReportedCurrentSong = false
                        } else if (trackedSong == null && currSong != null) {
                            trackedSong = currSong
                            trackedTier = getCurrentTier()
                        } else if (currSong != null) {
                            trackedTier = getCurrentTier()
                        }

                        if (!mid.isNullOrBlank()) {
                            val curTier = getCurrentTier()
                            val isLocal = currSong.isLocal || mid.startsWith("local_") || !currSong.localFilePath.isNullOrBlank()
                            if (isLocal || isCurrentTrackFromCache()) {
                                onFileCacheFractionUpdated(1f)
                            } else if (mid.startsWith("webdav_") || currSong.isWebDav) {
                                val dur = player.duration.takeIf { it > 0L } ?: getDurationMs()
                                val streamBufFraction = if (dur > 0L) (currentBuf.toFloat() / dur).coerceIn(0f, 1f) else 0f
                                onFileCacheFractionUpdated(streamBufFraction)
                            } else {
                                val dur = player.duration.takeIf { it > 0L } ?: getDurationMs()
                                val streamBufFraction = if (dur > 0L) (currentBuf.toFloat() / dur).coerceIn(0f, 1f) else 0f
                                val shouldCheckDiskCache =
                                    mid != lastCacheCheckedSongMid ||
                                        curTier != lastCacheCheckedTier ||
                                        (now - lastCacheCheckElapsedMs) >= 1000L
                                if (shouldCheckDiskCache) {
                                    lastCacheCheckedSongMid = mid
                                    lastCacheCheckedTier = curTier
                                    lastCacheCheckElapsedMs = now
                                    val fileProgress = MediaCacheManager.getSongFileCacheProgress(mid, curTier)
                                    lastFileCacheFraction = fileProgress.fraction
                                    if (fileProgress.isFullyCached) {
                                        lastFileCacheFraction = 1f
                                        onFileCacheFractionUpdated(1f)
                                        onTrackFromCacheConfirmed()
                                        MediaCacheManager.confirmCacheRetention(mid, curTier)
                                    } else {
                                        onFileCacheFractionUpdated(maxOf(lastFileCacheFraction, streamBufFraction))
                                    }
                                } else {
                                    onFileCacheFractionUpdated(maxOf(lastFileCacheFraction, streamBufFraction))
                                }
                            }
                        }

                        if (player.isPlaying) {
                            activePlayDurationMs += elapsedDelta
                            if (activePlayDurationMs >= 5000L && !hasReportedCurrentSong) {
                                hasReportedCurrentSong = true
                                currSong?.let { onSongActivePlaybackQualified?.invoke(it) }
                            }
                            if (activePlayDurationMs >= 15000L) {
                                onContextActivePlaybackQualified?.invoke()
                            }

                            val pos = player.currentPosition.coerceAtLeast(0L)
                            val dur = player.duration
                            onPositionUpdated(pos)
                            if (dur > 0L) {
                                onDurationUpdated(dur)
                                if (!mid.isNullOrBlank()) {
                                    MediaCacheManager.recordPlayProgress(mid, pos, dur)
                                    val curTier = getCurrentTier()
                                    if (!isCurrentTrackFromCache()) {
                                        val isFav = isSongFavorite(mid)
                                        if (MediaCacheManager.shouldCacheSong(mid, isFav, curTier)) {
                                            val thresholdMs = MediaCacheManager.currentProfile.getTrialThresholdMs(dur)
                                            if (pos >= thresholdMs &&
                                                (mid != lastRetentionConfirmedSongMid || curTier != lastRetentionConfirmedTier)
                                            ) {
                                                lastRetentionConfirmedSongMid = mid
                                                lastRetentionConfirmedTier = curTier
                                                MediaCacheManager.confirmCacheRetention(mid, curTier)
                                            }
                                        }
                                    }
                                }
                            }
                            saveCounter++
                            if (saveCounter >= 250) {
                                saveCounter = 0
                                onSavePlaybackProgressRequest(pos)
                            }
                            prefetchCounter++
                            if (prefetchCounter >= 16) {
                                prefetchCounter = 0
                                if (PlaybackSourceResolver.shouldTriggerPrefetch(dur, pos)) {
                                    onTriggerPrefetchNextSongRequest()
                                }
                            }
                        }
                    }
                    delay(60L)
                }
            }
    }

    fun stop() {
        flushActivePlaybackSession()
        progressJob?.cancel()
        progressJob = null
    }
}
