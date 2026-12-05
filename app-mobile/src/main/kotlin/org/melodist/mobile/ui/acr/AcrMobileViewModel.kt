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

    val audioEnergy: StateFlow<Float> = recordingManager.audioEnergy

    private var recognitionJob: Job? = null

    // 录音启动时的单调时间戳 (用于锚定云端返回的 offsetSeconds)
    private var recordStartRealtimeMs: Long = 0L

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
        _uiState.value = AcrMobileUiState.Listening(0f)

        recognitionJob?.cancel()
        recognitionJob =
            viewModelScope.launch {
                val startTime = System.currentTimeMillis()
                val sessionUniqueId = startTime
                // 探测时间窗口梯度列表
                val probeMilestones = listOf(3000L, 4200L, 5600L, 7200L, 9000L, 11200L, 13800L, 16600L, 19500L)
                var nextProbeIndex = 0
                val maxDurationMs = 20000L

                var isSearching = false
                var lastSearchFinishTime = 0L

                while (isActive) {
                    delay(100)
                    val elapsedMs = System.currentTimeMillis() - startTime
                    val elapsedSeconds = elapsedMs / 1000f

                    if (!isSearching && _uiState.value !is AcrMobileUiState.Success) {
                        _uiState.value = AcrMobileUiState.Listening(elapsedSeconds)
                    }

                    val canLaunchProbe =
                        !isSearching &&
                            nextProbeIndex < probeMilestones.size &&
                            elapsedMs >= probeMilestones[nextProbeIndex] &&
                            (System.currentTimeMillis() - lastSearchFinishTime >= 200L)

                    if (canLaunchProbe) {
                        val milestone = probeMilestones[nextProbeIndex]
                        nextProbeIndex++
                        isSearching = true

                        val samples =
                            withContext(Dispatchers.Default) {
                                recordingManager.getProcessedSnapshotSamples()
                            }

                        val sampleDurationSec = samples.size / 16000.0
                        android.util.Log.i(
                            "AcrMobileViewModel",
                            "Probe milestone reached: ${milestone}ms (elapsed: ${elapsedMs}ms, pcmSamples: ${samples.size}, duration: %.2fs)".format(
                                sampleDurationSec,
                            ),
                        )

                        if (samples.isNotEmpty()) {
                            val feature =
                                withContext(Dispatchers.Default) {
                                    val pcm8k = AcousticFingerprintExtractor.downsample16kTo8k(samples)
                                    AcousticFingerprintExtractor.extract(pcm8k)
                                }

                            if (feature != null) {
                                val t0 = System.currentTimeMillis()
                                val result =
                                    withContext(Dispatchers.IO) {
                                        recognizeClient.search(feature, sessionUniqueId)
                                    }
                                val searchRtt = System.currentTimeMillis() - t0

                                android.util.Log.i(
                                    "AcrMobileViewModel",
                                    "Search finished in ${searchRtt}ms, success=${result.success}, title=${result.title}, offset=${result.offsetSeconds}",
                                )

                                val matchedSong = result.song
                                if (result.success && matchedSong != null) {
                                    recordingManager.stop()
                                    val durationSec = (System.currentTimeMillis() - startTime) / 1000f
                                    _uiState.value =
                                        AcrMobileUiState.Success(
                                            song = matchedSong,
                                            offsetSeconds = result.offsetSeconds,
                                            anchorRealtimeMs = recordStartRealtimeMs,
                                            matchDurationSeconds = durationSec,
                                        )
                                    return@launch
                                }
                            }
                        }

                        lastSearchFinishTime = System.currentTimeMillis()
                        isSearching = false
                    }

                    if (elapsedMs >= maxDurationMs) {
                        recordingManager.stop()
                        _uiState.value = AcrMobileUiState.Failed("未在录音中识别出匹配曲目，请靠近音源重试")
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
        _uiState.value = AcrMobileUiState.Idle
    }

    override fun onCleared() {
        super.onCleared()
        reset()
    }
}
