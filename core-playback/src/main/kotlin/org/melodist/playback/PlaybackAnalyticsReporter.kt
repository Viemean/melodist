package org.melodist.playback

import android.content.Context
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.PlayReportScene
import org.melodist.api.RecentHistoryType
import org.melodist.api.UserSession
import org.melodist.api.reportListeningStatus
import org.melodist.api.reportPlayStream
import org.melodist.api.reportRecentHistory
import org.melodist.data.AppLifecycleManager
import org.melodist.data.ListeningStatsManager
import org.melodist.data.scrobble.ScrobbleManager
import org.melodist.model.AudioQualityTier
import org.melodist.model.PlaybackSourceContext
import org.melodist.model.ScrobbleTrackEvent
import org.melodist.model.Song

/**
 * 播放统计与历史记录异步上报调度器。
 */
class PlaybackAnalyticsReporter(
    private val scope: CoroutineScope,
    private val apiService: MusicApiService,
    private val getContext: () -> Context?,
    private val getSourceContext: () -> PlaybackSourceContext?,
    private val getCurrentSong: () -> Song?,
    private val getLoopMode: () -> PlaybackLoopMode = { PlaybackLoopMode.ListRepeat },
    private val getPlaySpeed: () -> Float = { 1.0f },
    private val isListenTogetherActive: () -> Boolean = { false },
    private val getCurrentQualityTier: () -> AudioQualityTier? = { null },
    private val isTrialActive: (Song) -> Boolean = { false },
) {
    private var hasReportedCurrentContext: Boolean = false
    private var lastReportedSongId: Long = 0L
    private var consecutiveRepeatCount: Int = 0
    private var scrobbleSongKey: String? = null
    private var scrobbleAccumulatedMs: Long = 0L
    private var scrobbleStartedAtEpochSec: Long = 0L
    private var scrobbleSubmitted: Boolean = false

    /**
     * 重置当前播放上下文上报标志位。
     */
    fun resetContextReportedState() {
        hasReportedCurrentContext = false
    }

    /**
     * 上报单曲播放会话统计。
     *
     * @param song 播放曲目实体
     * @param playedDurationMs 累计播放时长（毫秒）
     */
    fun onSongPlaybackSessionFinished(
        song: Song,
        playedDurationMs: Long,
        qualityTierSnapshot: AudioQualityTier? = null,
        isPauseFlush: Boolean = false,
    ) {
        recordScrobbleSession(
            song = song,
            playedDurationMs = playedDurationMs,
            isPauseFlush = isPauseFlush,
        )
        if (song.isLocal || song.isWebDav || song.songMid.startsWith("local_") || song.songMid.startsWith("webdav_")) {
            return
        }
        if (song.songId <= 0L) {
            return
        }
        if (!UserSession.isLoggedIn) {
            return
        }
        val durationMs = song.durationSeconds.toLong().coerceAtLeast(0L) * 1000L
        val rawPlayMs = playedDurationMs.coerceAtLeast(0L)
        val effectivePlayMs = if (durationMs > 0L) minOf(rawPlayMs, durationMs) else rawPlayMs
        if (effectivePlayMs < 5_000L) {
            return
        }
        val effectivePlaySec = (effectivePlayMs + 500L) / 1000L
        val context = getContext()
        val deviceInfo = DeviceReportHelper.getDeviceInfo(context)
        val screenOn = (context?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        val appIn = AppLifecycleManager.isForeground.value
        val scene =
            PlayReportScene(
                screenOn = screenOn,
                appIn = appIn,
                appTimeSec = if (appIn) effectivePlaySec else 0L,
                playPageTimeSec = 0L,
            )

        ListeningStatsManager.recordPlaybackDelta(song, effectivePlaySec)

        val repeatTimes =
            if (isPauseFlush) {
                consecutiveRepeatCount
            } else if (lastReportedSongId == song.songId) {
                ++consecutiveRepeatCount
            } else {
                lastReportedSongId = song.songId
                consecutiveRepeatCount = 0
                0
            }
        val singerId = song.singerList.firstOrNull { it.id > 0L }?.id ?: 0L
        val coSingers =
            song.singerList
                .map { it.name.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOfNotNull(song.singer.trim().takeIf { it.isNotEmpty() }) }
        val playMode =
            when (getLoopMode()) {
                PlaybackLoopMode.ListRepeat -> 1
                PlaybackLoopMode.Shuffle -> 2
                PlaybackLoopMode.SingleRepeat -> 3
            }
        val playSpeed = getPlaySpeed()
        val listenTogether = isListenTogetherActive()
        val qualityTier = qualityTierSnapshot ?: getCurrentQualityTier() ?: song.currentTier

        scope.launch(Dispatchers.IO) {
            try {
                apiService.reportPlayStream(
                    songId = song.songId,
                    durationMs = durationMs,
                    playTimeMs = effectivePlayMs,
                    deviceInfo = deviceInfo,
                    songMid = song.songMid,
                    singerId = singerId,
                    coSingers = coSingers,
                    playMode = playMode,
                    repeatTimes = repeatTimes,
                    playSpeed = playSpeed,
                    listenTogether = listenTogether,
                    qualityTier = qualityTier,
                    scene = scene,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MelodistPlayback", "Failed to report play stream for song: ${song.songMid}", e)
            }
        }
    }

    private fun recordScrobbleSession(
        song: Song,
        playedDurationMs: Long,
        isPauseFlush: Boolean,
    ) {
        if (isTrialActive(song)) return
        val deltaMs = playedDurationMs.coerceAtLeast(0L)
        if (deltaMs <= 0L) return

        val songKey = song.songMid.ifBlank { "${song.name}|${song.singer}" }
        if (songKey != scrobbleSongKey) {
            scrobbleSongKey = songKey
            scrobbleAccumulatedMs = 0L
            scrobbleStartedAtEpochSec = ((System.currentTimeMillis() - deltaMs).coerceAtLeast(0L)) / 1000L
            scrobbleSubmitted = false
        }
        scrobbleAccumulatedMs += deltaMs

        val durationMs = song.durationSeconds.toLong().coerceAtLeast(0L) * 1000L
        if (!scrobbleSubmitted && ScrobbleTrackEvent.isQualifiedScrobble(durationMs, scrobbleAccumulatedMs)) {
            scrobbleSubmitted = true
            ScrobbleManager.onTrackQualified(
                song = song,
                playedMs = scrobbleAccumulatedMs,
                listenedAtEpochSec = scrobbleStartedAtEpochSec,
            )
        }

        if (!isPauseFlush) {
            scrobbleSongKey = null
            scrobbleAccumulatedMs = 0L
            scrobbleStartedAtEpochSec = 0L
            scrobbleSubmitted = false
        }
    }

    /**
     * 上报当前曲目进入最近播放。
     *
     * @param song 播放曲目实体
     */
    fun onSongActivePlaybackQualified(song: Song) {
        if (!isTrialActive(song)) {
            ScrobbleManager.onNowPlaying(song = song)
        }
        if (song.isLocal || song.isWebDav || song.songMid.startsWith("local_") || song.songMid.startsWith("webdav_")) {
            return
        }
        if (!UserSession.isLoggedIn) {
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val reportId = if (song.songId > 0L) song.songId.toString() else song.songMid
                if (reportId.isNotBlank()) {
                    apiService.reportRecentHistory(
                        id = reportId,
                        type = RecentHistoryType.Song,
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MelodistPlayback", "Failed to report recent history for song: ${song.songMid}", e)
            }
        }
    }

    /**
     * 上报当前歌单或专辑进入最近播放上下文。
     */
    fun onContextActivePlaybackQualified() {
        if (hasReportedCurrentContext) return
        val context = getSourceContext() ?: return
        val currSong = getCurrentSong()
        if (currSong == null || currSong.isLocal || currSong.isWebDav || currSong.songMid.startsWith("local_") || currSong.songMid.startsWith("webdav_")) {
            return
        }
        if (!UserSession.isLoggedIn) {
            return
        }
        hasReportedCurrentContext = true
        scope.launch(Dispatchers.IO) {
            try {
                when (context) {
                    is PlaybackSourceContext.Album -> {
                        val id = if (context.albumId > 0L) context.albumId.toString() else context.albumMid
                        if (id.isNotBlank() && !id.startsWith("local_") && !id.startsWith("webdav_")) {
                            apiService.reportRecentHistory(id = id, type = RecentHistoryType.Album)
                        }
                    }

                    is PlaybackSourceContext.Playlist -> {
                        val id = context.id
                        if (id.isNotBlank() && !id.startsWith("local_") && !id.startsWith("webdav_")) {
                            apiService.reportRecentHistory(id = id, type = RecentHistoryType.Playlist)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MelodistPlayback", "Failed to report recent context: $context", e)
            }
        }
    }

    /**
     * 上报当前在线曲目的播放/暂停状态至 QQ 音乐「正在听」服务。
     */
    fun reportQqListeningStatus(
        song: Song,
        pauseFlag: Boolean,
        positionMs: Long,
        durationMs: Long,
        forceWhenDisabled: Boolean = false,
    ) {
        if (!forceWhenDisabled && !ScrobbleManager.state.value.qqListeningStatusEnabled) {
            return
        }
        if (song.isLocal || song.isWebDav || song.songMid.startsWith("local_") || song.songMid.startsWith("webdav_")) {
            return
        }
        if (song.songId <= 0L || song.songMid.isBlank() || isTrialActive(song) || !UserSession.isLoggedIn) {
            return
        }
        val effectiveDurationMs =
            if (durationMs > 0L) {
                durationMs
            } else {
                song.durationSeconds.toLong().coerceAtLeast(0L) * 1000L
            }
        val safePositionMs = positionMs.coerceAtLeast(0L)
        val remainingMs = (effectiveDurationMs - safePositionMs).coerceAtLeast(0L)
        val playSpeed = getPlaySpeed()

        scope.launch(Dispatchers.IO) {
            try {
                apiService.reportListeningStatus(
                    songId = song.songId,
                    songMid = song.songMid,
                    pauseFlag = pauseFlag,
                    songPlayTimeMs = effectiveDurationMs,
                    remainingTimeMs = remainingMs,
                    speed = playSpeed,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MelodistPlayback", "Failed to report QQ listening status for song: ${song.songMid}", e)
            }
        }
    }
}
