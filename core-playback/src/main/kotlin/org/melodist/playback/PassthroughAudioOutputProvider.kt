package org.melodist.playback

import android.content.Context
import android.media.AudioTrack
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider

/**
 * 包装 [AudioTrackAudioOutputProvider]，串行化非 PCM 直通音轨的异步释放与重建并清零残留播放头。
 */
@UnstableApi
internal class PassthroughAudioOutputProvider(
    context: Context,
) : AudioOutputProvider {
    private val delegate: AudioTrackAudioOutputProvider =
        AudioTrackAudioOutputProvider.Builder(context).build()

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport = delegate.getFormatSupport(formatConfig)

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig = delegate.getOutputConfig(formatConfig)

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val isDirect = !Util.isEncodingLinearPcm(config.encoding)
        if (isDirect && delegate.hasPendingReleases()) {
            val startNs = System.nanoTime()
            while (delegate.hasPendingReleases() && (System.nanoTime() - startNs) < DIRECT_RELEASE_WAIT_NS) {
                try {
                    Thread.sleep(RELEASE_POLL_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }

        val output = delegate.getAudioOutput(config)
        val audioTrack = output.getAudioTrack()
        if (isDirect &&
            !config.isOffload &&
            !config.isTunneling &&
            audioTrack.playState == AudioTrack.PLAYSTATE_STOPPED &&
            audioTrack.playbackHeadPosition != 0
        ) {
            audioTrack.flush()
        }
        return output
    }

    override fun addListener(listener: AudioOutputProvider.Listener) = delegate.addListener(listener)

    override fun removeListener(listener: AudioOutputProvider.Listener) = delegate.removeListener(listener)

    override fun setClock(clock: Clock) = delegate.setClock(clock)

    override fun hasPendingReleases(): Boolean = delegate.hasPendingReleases()

    override fun release() {
        delegate.release()
    }

    private companion object {
        private const val DIRECT_RELEASE_WAIT_NS = 500_000_000L
        private const val RELEASE_POLL_INTERVAL_MS = 10L
    }
}
