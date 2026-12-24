package org.melodist.tv.acr

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.acr.AcousticFingerprintExtractor
import org.melodist.api.acr.AcousticRecognizeClient
import org.melodist.data.acr.AudioRecordingManager
import org.melodist.model.Song

sealed interface AcrUiState {
    data object Idle : AcrUiState

    data object PermissionRequired : AcrUiState

    data class Listening(
        val recordedSeconds: Float,
    ) : AcrUiState

    data object Recognizing : AcrUiState

    data class Success(
        val song: Song,
        val offsetSeconds: Double,
        val anchorRealtimeMs: Long = 0L,
    ) : AcrUiState

    data class Failed(
        val message: String,
    ) : AcrUiState
}

class AcrTvViewModel(
    private val recordingManager: AudioRecordingManager = AudioRecordingManager(),
    private val recognizeClient: AcousticRecognizeClient = AcousticRecognizeClient(),
) : ViewModel() {
    private val _uiState = MutableStateFlow<AcrUiState>(AcrUiState.Idle)
    val uiState: StateFlow<AcrUiState> = _uiState.asStateFlow()

    val audioEnergy: StateFlow<Float> = recordingManager.audioEnergy

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recognitionJob: Job? = null
    private var recordStartRealtimeMs: Long = 0L

    private companion object {
        private val PROBE_MILESTONES = listOf(3000L, 5500L, 8500L, 12000L)
        private const val MAX_DURATION_MS = 15000L
        private const val MIN_INLIER = 10
        private const val MIN_REQUEST_GAP_MS = 300L
    }

    fun setPermissionRequired() {
        _uiState.value = AcrUiState.PermissionRequired
    }

    /**
     * 开始听歌识曲会话
     */
    fun startRecognition() {
        if (_uiState.value is AcrUiState.Listening || _uiState.value is AcrUiState.Recognizing) {
            return
        }

        val started = recordingManager.start()
        if (!started) {
            _uiState.value = AcrUiState.Failed("无法初始化麦克风录音设备")
            return
        }

        recordStartRealtimeMs = android.os.SystemClock.elapsedRealtime()
        _uiState.value = AcrUiState.Listening(0f)

        recognitionJob?.cancel()
        recognitionJob =
            scope.launch {
                val startTime = System.currentTimeMillis()
                val sessionUniqueId = startTime
                var nextProbeIndex = 0

                var isSearching = false
                var lastSearchFinishTime = 0L

                while (isActive) {
                    delay(100)
                    val elapsedMs = System.currentTimeMillis() - startTime
                    val elapsedSeconds = elapsedMs / 1000f

                    if (_uiState.value is AcrUiState.Listening) {
                        _uiState.value = AcrUiState.Listening(elapsedSeconds)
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
                        android.util.Log.i(
                            "AcrTvViewModel",
                            "Probe milestone reached: ${milestone}ms (elapsed: ${elapsedMs}ms, sessionId: $sessionUniqueId)",
                        )

                        launch {
                            try {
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
                                    android.util.Log.i(
                                        "AcrTvViewModel",
                                        "Search result: success=${result.success}, inlier=${result.inlier}, title=${result.title}, artist=${result.artist}, error=${result.errorMessage}",
                                    )

                                    val matchedSong = result.song
                                    val accepted =
                                        result.success &&
                                            matchedSong != null &&
                                            result.inlier >= MIN_INLIER

                                    if (accepted) {
                                        recordingManager.stop()
                                        _uiState.value =
                                            AcrUiState.Success(
                                                song = matchedSong,
                                                offsetSeconds = result.offsetSeconds,
                                                anchorRealtimeMs = recordStartRealtimeMs,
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

                    // 超时终止
                    if (elapsedMs >= MAX_DURATION_MS) {
                        recordingManager.stop()
                        _uiState.value = AcrUiState.Failed("未在当前环境录音中识别出匹配曲目，请靠近音源重试")
                        recognitionJob?.cancel()
                        return@launch
                    }
                }
            }
    }

    /**
     * 重置并准备下一次识别
     */
    fun reset() {
        recognitionJob?.cancel()
        recognitionJob = null
        recordingManager.stop()
        _uiState.value = AcrUiState.Idle
    }

    fun dispose() {
        recognitionJob?.cancel()
        recognitionJob = null
        recordingManager.stop()
        scope.cancel()
    }

    override fun onCleared() {
        super.onCleared()
        dispose()
    }
}
