package org.melodist.playback

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.melodist.data.LyricCacheManager
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song

class PlaybackRemoteStateHolder {
    private val _isRemoteActive = MutableStateFlow(false)
    val isRemoteActive: StateFlow<Boolean> = _isRemoteActive.asStateFlow()

    private val _remoteDeviceName = MutableStateFlow<String?>(null)
    val remoteDeviceName: StateFlow<String?> = _remoteDeviceName.asStateFlow()

    private val _remotePrevSong = MutableStateFlow<Song?>(null)
    val remotePrevSong: StateFlow<Song?> = _remotePrevSong.asStateFlow()

    private val _remoteNextSong = MutableStateFlow<Song?>(null)
    val remoteNextSong: StateFlow<Song?> = _remoteNextSong.asStateFlow()

    @Volatile
    private var syncBasePositionMs: Long = 0L

    @Volatile
    private var syncBaseElapsedRealtimeMs: Long = 0L

    @Volatile
    private var syncIsPlaying: Boolean = false

    private fun currentMonotonicMs(): Long = System.nanoTime() / 1_000_000L

    fun setRemoteActive(
        active: Boolean,
        deviceName: String? = null,
    ) {
        _isRemoteActive.value = active
        _remoteDeviceName.value = deviceName
        if (!active) {
            syncIsPlaying = false
        }
    }

    fun updateSyncTimeline(
        positionMs: Long,
        isPlaying: Boolean,
    ) {
        syncBasePositionMs = positionMs
        syncBaseElapsedRealtimeMs = currentMonotonicMs()
        syncIsPlaying = isPlaying
    }

    fun getEstimatedPositionMs(durationMs: Long = 0L): Long? {
        if (!_isRemoteActive.value) return null
        if (!syncIsPlaying) return syncBasePositionMs
        val now = currentMonotonicMs()
        val elapsed = (now - syncBaseElapsedRealtimeMs).coerceAtLeast(0L)
        val estimated = syncBasePositionMs + elapsed
        return if (durationMs > 0L) estimated.coerceAtMost(durationMs) else estimated
    }

    fun setRemotePrevSong(song: Song?) {
        _remotePrevSong.value = song
    }

    fun setRemoteNextSong(song: Song?) {
        _remoteNextSong.value = song
    }

    fun clearRemotePlayback() {
        if (!_isRemoteActive.value) return
        _isRemoteActive.value = false
        _remoteDeviceName.value = null
        _remotePrevSong.value = null
        _remoteNextSong.value = null
        syncBasePositionMs = 0L
        syncBaseElapsedRealtimeMs = 0L
        syncIsPlaying = false
    }

    fun syncPlaybackState(
        song: Song?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        currentIndex: Int,
        loopModeName: String?,
        prevSong: Song?,
        nextSong: Song?,
        currentTier: AudioQualityTier?,
        availableTiers: Set<AudioQualityTier>,
        isRadioMode: Boolean,
        lyricOffsetMs: Long,
        queueManager: PlaybackQueueManager,
        qualityCoordinator: AudioQualityCoordinator,
        getCurrentSong: () -> Song?,
        setCurrentSong: (Song) -> Unit,
        setLyricOffsetMs: (Long) -> Unit,
        setCurrentTier: (AudioQualityTier) -> Unit,
        setIsPlaying: (Boolean) -> Unit,
        setCurrentPositionMs: (Long) -> Unit,
        setDurationMs: (Long) -> Unit,
        onLoadLyrics: (Song) -> Unit,
    ) {
        val prevLocalSong = getCurrentSong()
        if (song != null) {
            setCurrentSong(song)
            if (lyricOffsetMs != 0L) {
                setLyricOffsetMs(lyricOffsetMs)
            } else if (LyricCacheManager.hasLyricOffsetRecord(song.songMid)) {
                setLyricOffsetMs(LyricCacheManager.getLyricOffsetMs(song.songMid))
            }
            if (prevLocalSong?.songMid != song.songMid) {
                onLoadLyrics(song)
            }
            if (currentIndex >= 0 && currentIndex < queueManager.playlist.value.size) {
                queueManager.setCurrentIndex(currentIndex)
            } else {
                val idx = queueManager.playlist.value.indexOfFirst { it.songMid == song.songMid }
                if (idx >= 0) {
                    queueManager.setCurrentIndex(idx)
                }
            }
        }
        setRemotePrevSong(prevSong)
        setRemoteNextSong(nextSong)
        queueManager.setRadioMode(isRadioMode)
        if (currentTier != null) {
            setCurrentTier(currentTier)
        }
        if (availableTiers.isNotEmpty()) {
            qualityCoordinator.updateAvailableTiers(availableTiers)
        }
        if (!loopModeName.isNullOrBlank()) {
            try {
                queueManager.setLoopMode(PlaybackLoopMode.valueOf(loopModeName))
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                Log.w("PlaybackLoopMode", "Operation failed", e)
            }
        }
        if (song != null) {
            setIsPlaying(isPlaying)
            setCurrentPositionMs(positionMs)
            updateSyncTimeline(positionMs, isPlaying)
            if (durationMs > 0L) {
                setDurationMs(durationMs)
            }
        }
    }

    fun optimisticSwitchTrack(
        targetSong: Song,
        isNext: Boolean,
        queueManager: PlaybackQueueManager,
        getCurrentSong: () -> Song?,
        setCurrentSong: (Song) -> Unit,
        setCurrentPositionMs: (Long) -> Unit,
        setDurationMs: (Long) -> Unit,
        onLoadLyrics: (Song) -> Unit,
    ) {
        if (!_isRemoteActive.value) return
        val current = getCurrentSong()
        setCurrentSong(targetSong)
        setCurrentPositionMs(0L)
        setDurationMs(0L)
        onLoadLyrics(targetSong)
        val list = queueManager.playlist.value
        val idx = list.indexOfFirst { it.songMid == targetSong.songMid }
        if (idx >= 0) {
            queueManager.setCurrentIndex(idx)
            val newPrev = if (isNext) current else (if (idx - 1 in list.indices) list[idx - 1] else null)
            val newNext = if (!isNext) current else (if (idx + 1 in list.indices) list[idx + 1] else null)
            setRemotePrevSong(newPrev)
            setRemoteNextSong(newNext)
        } else {
            if (isNext) {
                setRemotePrevSong(current)
                setRemoteNextSong(null)
            } else {
                setRemotePrevSong(null)
                setRemoteNextSong(current)
            }
        }
    }
}
