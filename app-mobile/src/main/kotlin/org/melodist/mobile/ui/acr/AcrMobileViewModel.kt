package org.melodist.mobile.ui.acr

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import org.melodist.data.acr.AudioRecordingManager
import org.melodist.model.Song

sealed interface AcrMobileUiState {
    data object Idle : AcrMobileUiState

    data object PermissionRequired : AcrMobileUiState

    data class Listening(
        val elapsedSeconds: Float,
    ) : AcrMobileUiState

    data class Success(
        val song: Song,
        val offsetSeconds: Double,
        val anchorRealtimeMs: Long = 0L,
        val matchDurationSeconds: Float = 0f,
    ) : AcrMobileUiState

    data class Failed(
        val message: String,
    ) : AcrMobileUiState
}

class AcrMobileViewModel(
    private val recordingManager: AudioRecordingManager = AudioRecordingManager(),
    private val recognizeClient: AcousticRecognizeClient = AcousticRecognizeClient(),
) : ViewModel() {
    private val _uiState = MutableStateFlow<AcrMobileUiState>(AcrMobileUiState.Idle)
    val uiState: StateFlow<AcrMobileUiState> = _uiState.asStateFlow()

    private val _elapsedSeconds = MutableStateFlow(0f)
    val elapsedSeconds: StateFlow<Float> = _elapsedSeconds.asStateFlow()

    val audioEnergy: StateFlow<Float> = recordingManager.audioEnergy

    private var recognitionJob: Job? = null

    // 录音启动时的单调时间戳 (用于锚定云端返回的 offsetSeconds)
    private var recordStartRealtimeMs: Long = 0L

    private companion object {
        private val PROBE_MILESTONES = listOf(3000L, 5500L, 8500L, 12000L)
        private const val MAX_DURATION_MS = 15000L
        private const val MIN_INLIER = 10
        private const val MIN_REQUEST_GAP_MS = 300L
    }

    fun setPermissionRequired() {
        _uiState.value = AcrMobileUiState.PermissionRequired
    }

    fun startRecognition() {
        if (_uiState.value is AcrMobileUiState.Listening) return
        // 新一轮识别开始时清零上一轮的成功数据与锚点时间戳
        recordStartRealtimeMs = 0L

        val started = recordingManager.start()
        if (!started) {
            _uiState.value = AcrMobileUiState.Failed("无法初始化麦克风录音设备")
            return
        }

        // 记录录音启动单调时间戳，精确锚定 PCM 缓冲区的物理时间起点
        recordStartRealtimeMs = android.os.SystemClock.elapsedRealtime()
        _elapsedSeconds.value = 0f
        _uiState.value = AcrMobileUiState.Listening(0f)

        recognitionJob?.cancel()
        recognitionJob =
            viewModelScope.launch {
                val startTime = System.currentTimeMillis()
                val sessionUniqueId = startTime
                var nextProbeIndex = 0

                var isSearching = false
                var lastSearchFinishTime = 0L

                while (isActive) {
                    delay(100)
                    val elapsedMs = System.currentTimeMillis() - startTime
                    val elapsedSeconds = elapsedMs / 1000f

                    if (_uiState.value is AcrMobileUiState.Listening) {
                        _elapsedSeconds.value = elapsedSeconds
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
                            "AcrMobileViewModel",
                            "Probe milestone reached: ${milestone}ms (elapsed: ${elapsedMs}ms)",
                        )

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
                                    android.util.Log.i(
                                        "AcrMobileViewModel",
                                        "Search finished in ${searchRtt}ms, success=${result.success}, inlier=${result.inlier}, title=${result.title}",
                                    )

                                    val matchedSong = result.song
                                    val accepted =
                                        result.success &&
                                            matchedSong != null &&
                                            result.inlier >= MIN_INLIER

                                    if (accepted) {
                                        recordingManager.stop()
                                        val durationSec = (System.currentTimeMillis() - startTime) / 1000f
                                        _uiState.value =
                                            AcrMobileUiState.Success(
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
                        _uiState.value = AcrMobileUiState.Failed("未在录音中识别出匹配曲目，请靠近音源重试")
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
        _uiState.value = AcrMobileUiState.Idle
    }

    override fun onCleared() {
        super.onCleared()
        reset()
    }
}
