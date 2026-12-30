package org.melodist.playback

import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import org.melodist.data.diag.DiagnosticLogHub

/**
 * 轻量 Media3 诊断事件监听器，仅记录音频解码器、AudioTrack 与播放状态变更等低频事件。
 */
internal class DiagnosticAnalyticsListener : AnalyticsListener {
    @Volatile
    var lastAudioDecoderName: String = ""
        private set

    @Volatile
    var lastAudioFormatSummary: String = ""
        private set

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        lastAudioDecoderName = decoderName
        DiagnosticLogHub.record(
            category = "DECODER",
            event = "AUDIO_DECODER_INIT",
            detail = "name=$decoderName initMs=$initializationDurationMs",
        )
    }

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) {
        val summary =
            "mime=${format.sampleMimeType} sr=${format.sampleRate} ch=${format.channelCount} br=${format.bitrate}"
        lastAudioFormatSummary = summary
        DiagnosticLogHub.record(
            category = "DECODER",
            event = "AUDIO_FORMAT",
            detail = summary,
        )
    }

    override fun onAudioTrackInitialized(
        eventTime: AnalyticsListener.EventTime,
        audioTrackConfig: AudioSink.AudioTrackConfig,
    ) {
        Log.i(
            "MelodistPlayback",
            "AudioTrack initialized: rate=${audioTrackConfig.sampleRate}, enc=${audioTrackConfig.encoding}, ch=${audioTrackConfig.channelConfig}, offload=${audioTrackConfig.offload}",
        )
        DiagnosticLogHub.record(
            category = "AUDIO",
            event = "AUDIO_TRACK_INIT",
            detail =
                "sr=${audioTrackConfig.sampleRate} enc=${audioTrackConfig.encoding} " +
                    "ch=${audioTrackConfig.channelConfig} buf=${audioTrackConfig.bufferSize} " +
                    "offload=${audioTrackConfig.offload} tunnel=${audioTrackConfig.tunneling}",
        )
    }

    override fun onAudioTrackReleased(
        eventTime: AnalyticsListener.EventTime,
        audioTrackConfig: AudioSink.AudioTrackConfig,
    ) {
        DiagnosticLogHub.record(
            category = "AUDIO",
            event = "AUDIO_TRACK_RELEASE",
            detail = "sr=${audioTrackConfig.sampleRate} enc=${audioTrackConfig.encoding}",
        )
    }

    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long,
    ) {
        DiagnosticLogHub.record(
            category = "AUDIO",
            event = "AUDIO_UNDERRUN",
            detail = "buf=$bufferSize bufMs=$bufferSizeMs elapsedSinceFeedMs=$elapsedSinceLastFeedMs",
        )
    }

    override fun onAudioCodecError(
        eventTime: AnalyticsListener.EventTime,
        audioCodecError: Exception,
    ) {
        DiagnosticLogHub.record(
            category = "DECODER",
            event = "AUDIO_CODEC_ERROR",
            detail = "${audioCodecError.javaClass.simpleName}: ${audioCodecError.message.orEmpty()}",
        )
    }

    override fun onAudioSinkError(
        eventTime: AnalyticsListener.EventTime,
        audioSinkError: Exception,
    ) {
        DiagnosticLogHub.record(
            category = "AUDIO",
            event = "AUDIO_SINK_ERROR",
            detail = "${audioSinkError.javaClass.simpleName}: ${audioSinkError.message.orEmpty()}",
        )
    }

    override fun onPlayerError(
        eventTime: AnalyticsListener.EventTime,
        error: PlaybackException,
    ) {
        DiagnosticLogHub.record(
            category = "PLAYBACK",
            event = "PLAYER_ERROR",
            detail =
                "code=${error.errorCodeName} pos=${eventTime.eventPlaybackPositionMs} " +
                    "cause=${error.cause?.javaClass?.simpleName ?: error.javaClass.simpleName}",
        )
    }

    override fun onPlaybackStateChanged(
        eventTime: AnalyticsListener.EventTime,
        state: Int,
    ) {
        DiagnosticLogHub.record(
            category = "PLAYBACK",
            event = "STATE_CHANGED",
            detail = "state=${stateLabel(state)} pos=${eventTime.eventPlaybackPositionMs}",
        )
    }

    override fun onIsPlayingChanged(
        eventTime: AnalyticsListener.EventTime,
        isPlaying: Boolean,
    ) {
        DiagnosticLogHub.record(
            category = "PLAYBACK",
            event = "IS_PLAYING_CHANGED",
            detail = "isPlaying=$isPlaying pos=${eventTime.eventPlaybackPositionMs}",
        )
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
            DiagnosticLogHub.record(
                category = "PLAYBACK",
                event = "POSITION_DISCONTINUITY",
                detail = "reason=$reason from=${oldPosition.positionMs} to=${newPosition.positionMs}",
            )
        }
    }

    private fun stateLabel(state: Int): String =
        when (state) {
            Player.STATE_IDLE -> "IDLE"
            Player.STATE_BUFFERING -> "BUFFERING"
            Player.STATE_READY -> "READY"
            Player.STATE_ENDED -> "ENDED"
            else -> "STATE_$state"
        }
}
