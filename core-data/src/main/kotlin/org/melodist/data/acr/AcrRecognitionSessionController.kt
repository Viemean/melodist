package org.melodist.data.acr

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.acr.AcousticFingerprintExtractor
import org.melodist.api.acr.AcousticRecognizeClient
import org.melodist.model.Song

/**
 * 跨端共享的听歌识曲（ACR）录音与分段探测会话状态。
 */
sealed interface AcrSessionState {
    data object Idle : AcrSessionState

    data object PermissionRequired : AcrSessionState

    data class Listening(
        val elapsedSeconds: Float,
    ) : AcrSessionState

    data class Success(
        val song: Song,
        val offsetSeconds: Double,
        val anchorRealtimeMs: Long,
        val matchDurationSeconds: Float,
    ) : AcrSessionState

    data class Failed(
        val message: String,
    ) : AcrSessionState
}

/**
 * 跨端共享的听歌识曲会话控制器，封装录音采集、时间锚点与分段指纹探测循环。
 */
class AcrRecognitionSessionController(
    private val scope: CoroutineScope,
    private val recordingManager: AudioRecordingManager = AudioRecordingManager(),
    private val recognizeClient: AcousticRecognizeClient = AcousticRecognizeClient(),
    private val logTag: String = "AcrSession",
    private val timeoutMessage: String = "未在录音中识别出匹配曲目，请靠近音源重试",
) {
    private val _state = MutableStateFlow<AcrSessionState>(AcrSessionState.Idle)
    val state: StateFlow<AcrSessionState> = _state.asStateFlow()

    private val _elapsedSeconds = MutableStateFlow(0f)
    val elapsedSeconds: StateFlow<Float> = _elapsedSeconds.asStateFlow()

    val audioEnergy: StateFlow<Float> = recordingManager.audioEnergy

    private var recognitionJob: Job? = null
    private var recordStartRealtimeMs: Long = 0L

    fun setPermissionRequired() {
        _state.value = AcrSessionState.PermissionRequired
    }

    fun startRecognition() {
        if (_state.value is AcrSessionState.Listening) return
        recordStartRealtimeMs = 0L

        if (!recordingManager.start()) {
            _state.value = AcrSessionState.Failed("无法初始化麦克风录音设备")
            return
        }

        recordStartRealtimeMs = SystemClock.elapsedRealtime()
        _elapsedSeconds.value = 0f
        _state.value = AcrSessionState.Listening(0f)

        recognitionJob?.cancel()
        recognitionJob =
            scope.launch {
                val startTime = System.currentTimeMillis()
                val sessionUniqueId = startTime
                var nextProbeIndex = 0
                var isSearching = false
                var lastSearchFinishTime = 0L

                while (isActive) {
                    delay(POLL_INTERVAL_MS)
                    val elapsedMs = System.currentTimeMillis() - startTime
                    val elapsedSec = elapsedMs / 1000f

                    if (_state.value is AcrSessionState.Listening) {
                        _elapsedSeconds.value = elapsedSec
                        _state.value = AcrSessionState.Listening(elapsedSec)
                    }

                    val canLaunchProbe =
                        !isSearching &&
                            nextProbeIndex < PROBE_MILESTONES.size &&
                            elapsedMs >= PROBE_MILESTONES[nextProbeIndex] &&
                            (System.currentTimeMillis() - lastSearchFinishTime >= MIN_REQUEST_GAP_MS)

                    if (canLaunchProbe) {
                        val milestone = PROBE_MILESTONES[nextProbeIndex]
                        nextProbeIndex++
                        isSearching = true
                        Log.i(logTag, "Probe milestone reached: ${milestone}ms (elapsed: ${elapsedMs}ms)")

                        launch {
                            try {
                                val t0 = System.currentTimeMillis()
                                val raw = withContext(Dispatchers.Default) { recordingManager.getRawSnapshotSamples() }
                                val result =
                                    if (raw.isEmpty()) {
                                        null
                                    } else {
                                        val pcm8k =
                                            withContext(Dispatchers.Default) {
                                                AcousticFingerprintExtractor.downsample16kTo8k(raw)
                                            }
                                        withContext(Dispatchers.IO) { recognizeClient.searchPcm(pcm8k, sessionUniqueId) }
                                    }

                                if (result != null) {
                                    val searchRtt = System.currentTimeMillis() - t0
                                    Log.i(
                                        logTag,
                                        "Search finished in ${searchRtt}ms, success=${result.success}, inlier=${result.inlier}, title=${result.title}",
                                    )

                                    val matchedSong = result.song
                                    if (result.success && matchedSong != null && result.inlier >= MIN_INLIER) {
                                        recordingManager.stop()
                                        val durationSec = (System.currentTimeMillis() - startTime) / 1000f
                                        _state.value =
                                            AcrSessionState.Success(
                                                song = matchedSong,
                                                offsetSeconds = result.offsetSeconds,
                                                anchorRealtimeMs = recordStartRealtimeMs,
                                                matchDurationSeconds = durationSec,
                                            )
                                        recognitionJob?.cancel()
                                        return@launch
                                    }
                                }
                            } finally {
                                lastSearchFinishTime = System.currentTimeMillis()
                                isSearching = false
                            }
                        }
                    }

                    if (elapsedMs >= MAX_DURATION_MS) {
                        recordingManager.stop()
                        _state.value = AcrSessionState.Failed(timeoutMessage)
                        recognitionJob?.cancel()
                        return@launch
                    }
                }
            }
    }

    fun reset() {
        recognitionJob?.cancel()
        recognitionJob = null
        recordingManager.stop()
        recordStartRealtimeMs = 0L
        _elapsedSeconds.value = 0f
        _state.value = AcrSessionState.Idle
    }

    private companion object {
        private val PROBE_MILESTONES = listOf(3000L, 5500L, 8500L, 12000L)
        private const val POLL_INTERVAL_MS = 100L
        private const val MAX_DURATION_MS = 15000L
        private const val MIN_INLIER = 10
        private const val MIN_REQUEST_GAP_MS = 300L
    }
}
