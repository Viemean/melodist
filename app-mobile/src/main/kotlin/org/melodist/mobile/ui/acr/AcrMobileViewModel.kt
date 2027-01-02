package org.melodist.mobile.ui.acr

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.melodist.api.acr.AcousticRecognizeClient
import org.melodist.data.acr.AcrRecognitionSessionController
import org.melodist.data.acr.AcrSessionState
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
    recordingManager: AudioRecordingManager = AudioRecordingManager(),
    recognizeClient: AcousticRecognizeClient = AcousticRecognizeClient(),
) : ViewModel() {
    private val controller =
        AcrRecognitionSessionController(
            scope = viewModelScope,
            recordingManager = recordingManager,
            recognizeClient = recognizeClient,
            logTag = "AcrMobileViewModel",
            timeoutMessage = "未在录音中识别出匹配曲目，请靠近音源重试",
        )

    val uiState: StateFlow<AcrMobileUiState> =
        controller.state
            .map { state ->
                when (state) {
                    AcrSessionState.Idle -> AcrMobileUiState.Idle
                    AcrSessionState.PermissionRequired -> AcrMobileUiState.PermissionRequired
                    is AcrSessionState.Listening -> AcrMobileUiState.Listening(state.elapsedSeconds)
                    is AcrSessionState.Success ->
                        AcrMobileUiState.Success(
                            song = state.song,
                            offsetSeconds = state.offsetSeconds,
                            anchorRealtimeMs = state.anchorRealtimeMs,
                            matchDurationSeconds = state.matchDurationSeconds,
                        )
                    is AcrSessionState.Failed -> AcrMobileUiState.Failed(state.message)
                }
            }.stateIn(viewModelScope, SharingStarted.Eagerly, AcrMobileUiState.Idle)

    val elapsedSeconds: StateFlow<Float> = controller.elapsedSeconds
    val audioEnergy: StateFlow<Float> = controller.audioEnergy

    fun setPermissionRequired() = controller.setPermissionRequired()

    fun startRecognition() = controller.startRecognition()

    fun reset() = controller.reset()

    override fun onCleared() {
        super.onCleared()
        controller.reset()
    }
}
