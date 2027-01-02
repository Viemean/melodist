package org.melodist.tv.acr

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.melodist.api.acr.AcousticRecognizeClient
import org.melodist.data.acr.AcrRecognitionSessionController
import org.melodist.data.acr.AcrSessionState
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
    recordingManager: AudioRecordingManager = AudioRecordingManager(),
    recognizeClient: AcousticRecognizeClient = AcousticRecognizeClient(),
) : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller =
        AcrRecognitionSessionController(
            scope = scope,
            recordingManager = recordingManager,
            recognizeClient = recognizeClient,
            logTag = "AcrTvViewModel",
            timeoutMessage = "未在当前环境录音中识别出匹配曲目，请靠近音源重试",
        )

    val uiState: StateFlow<AcrUiState> =
        controller.state
            .map { state ->
                when (state) {
                    AcrSessionState.Idle -> AcrUiState.Idle
                    AcrSessionState.PermissionRequired -> AcrUiState.PermissionRequired
                    is AcrSessionState.Listening -> AcrUiState.Listening(state.elapsedSeconds)
                    is AcrSessionState.Success ->
                        AcrUiState.Success(
                            song = state.song,
                            offsetSeconds = state.offsetSeconds,
                            anchorRealtimeMs = state.anchorRealtimeMs,
                        )
                    is AcrSessionState.Failed -> AcrUiState.Failed(state.message)
                }
            }.stateIn(scope, SharingStarted.Eagerly, AcrUiState.Idle)

    val audioEnergy: StateFlow<Float> = controller.audioEnergy

    fun setPermissionRequired() = controller.setPermissionRequired()

    fun startRecognition() = controller.startRecognition()

    fun reset() = controller.reset()

    fun dispose() {
        controller.reset()
        scope.cancel()
    }

    override fun onCleared() {
        super.onCleared()
        dispose()
    }
}
