package org.melodist.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.melodist.data.scrobble.ScrobbleManager
import org.melodist.model.Song

/**
 * 监听播放状态与“正在听”开关变化，按状态边沿向 QQ 音乐上报正在听状态。
 */
internal class QqListeningStatusObserver(
    private val scope: CoroutineScope,
    private val currentSongFlow: StateFlow<Song?>,
    private val isPlayingFlow: StateFlow<Boolean>,
    private val positionMsProvider: () -> Long,
    private val durationMsProvider: () -> Long,
    private val analyticsReporter: PlaybackAnalyticsReporter,
) {
    private var observerJob: Job? = null

    fun start() {
        if (observerJob?.isActive == true) return
        observerJob =
            scope.launch {
                var prevEnabled = ScrobbleManager.state.value.qqListeningStatusEnabled
                var lastReportedMid: String? = null
                var lastReportedPlaying: Boolean? = null
                combine(
                    currentSongFlow,
                    isPlayingFlow,
                    ScrobbleManager.state.map { it.qqListeningStatusEnabled }.distinctUntilChanged(),
                ) { song, isPlaying, enabled ->
                    Triple(song, isPlaying, enabled)
                }.collect { (song, isPlaying, enabled) ->
                    if (!enabled) {
                        if (prevEnabled && song != null && lastReportedPlaying == true) {
                            analyticsReporter.reportQqListeningStatus(
                                song = song,
                                pauseFlag = true,
                                positionMs = positionMsProvider(),
                                durationMs = durationMsProvider(),
                                forceWhenDisabled = true,
                            )
                        }
                        prevEnabled = false
                        lastReportedMid = null
                        lastReportedPlaying = null
                        return@collect
                    }
                    prevEnabled = true
                    if (song == null) {
                        lastReportedMid = null
                        lastReportedPlaying = null
                        return@collect
                    }
                    if (song.songMid != lastReportedMid || isPlaying != lastReportedPlaying) {
                        val wasPlaying = lastReportedPlaying == true
                        lastReportedMid = song.songMid
                        lastReportedPlaying = isPlaying
                        if (isPlaying || wasPlaying) {
                            analyticsReporter.reportQqListeningStatus(
                                song = song,
                                pauseFlag = !isPlaying,
                                positionMs = positionMsProvider(),
                                durationMs = durationMsProvider(),
                            )
                        }
                    }
                }
            }
    }

    fun stop() {
        observerJob?.cancel()
        observerJob = null
    }
}
