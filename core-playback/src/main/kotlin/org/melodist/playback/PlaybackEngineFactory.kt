package org.melodist.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import org.melodist.data.AppSettingsManager

object PlaybackEngineFactory {
    const val STREAM_CONNECT_TIMEOUT_MS = 10_000
    const val STREAM_READ_TIMEOUT_MS = 12_000
    const val STREAM_MIN_LOADABLE_RETRY_COUNT = 3

    val loudnessProcessor = LoudnessNormalizationAudioProcessor()
    val surroundDownmixer = AntiClippingSurroundDownmixer()
    val defaultAudioAttributes: AudioAttributes =
        AudioAttributes
            .Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build()

    fun createRenderersFactory(context: Context): DefaultRenderersFactory {
        return object : DefaultRenderersFactory(context.applicationContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink? {
                val settings = AppSettingsManager.settings.value
                val isBitPerfect = settings.enableUsbBitPerfect
                val isPassthrough = settings.enableAudioPassthrough || isBitPerfect

                @Suppress("DEPRECATION")
                val audioCapabilities =
                    if (isPassthrough) {
                        AudioCapabilities.getCapabilities(context)
                    } else {
                        AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES
                    }

                val audioProcessors =
                    if (!settings.enableAudioPassthrough) {
                        arrayOf(surroundDownmixer, loudnessProcessor)
                    } else {
                        arrayOf(loudnessProcessor)
                    }

                @Suppress("DEPRECATION")
                val builder =
                    DefaultAudioSink
                        .Builder(context)
                        .setAudioCapabilities(audioCapabilities)
                        .setAudioOutputProvider(PassthroughAudioOutputProvider(context))
                        .setAudioProcessors(audioProcessors)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(if (isBitPerfect) false else enableAudioTrackPlaybackParams)
                val defaultSink = builder.build()
                return if (isBitPerfect) {
                    org.melodist.playback.usb.UsbAudioSink(
                        defaultSink,
                        context,
                        org.melodist.playback.usb
                            .UsbAudioSinkConfig(bitPerfectEnabled = true),
                    )
                } else {
                    defaultSink
                }
            }
        }.apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        }
    }

    /**
     * 构造装配了容错同步与帧对齐能力的全局 ExtractorsFactory。
     */
    fun createExtractorsFactory(): androidx.media3.extractor.ExtractorsFactory =
        androidx.media3.extractor.ExtractorsFactory {
            androidx.media3.extractor
                .DefaultExtractorsFactory()
                .createExtractors()
                .map { extractor ->
                    if (extractor is androidx.media3.extractor.flac.FlacExtractor) {
                        ResilientFlacExtractor(extractor)
                    } else {
                        extractor
                    }
                }.toTypedArray()
        }

    fun buildExoPlayer(
        context: Context,
        listener: Player.Listener,
        analyticsListener: AnalyticsListener? = null,
    ): ExoPlayer {
        val allowSimultaneous = AppSettingsManager.settings.value.allowSimultaneousPlayback
        val isUsbTakenOver =
            org.melodist.playback.usb.UsbAudioDevice
                .getInstance(context.applicationContext)
                .isOpened
        val handleAudioFocus = !allowSimultaneous || isUsbTakenOver

        val httpDataSourceFactory =
            DefaultHttpDataSource
                .Factory()
                .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(STREAM_CONNECT_TIMEOUT_MS)
                .setReadTimeoutMs(STREAM_READ_TIMEOUT_MS)

        val defaultDataSourceFactory = DefaultDataSource.Factory(context.applicationContext, httpDataSourceFactory)
        val cachedDataSourceFactory =
            MediaCacheManager.buildCacheDataSourceFactory(context.applicationContext, defaultDataSourceFactory)

        val mediaSourceFactory =
            DefaultMediaSourceFactory(context.applicationContext, createExtractorsFactory())
                .setDataSourceFactory(cachedDataSourceFactory)
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(STREAM_MIN_LOADABLE_RETRY_COUNT))

        val profile = PlaybackProfile.detect(context)
        val loadControl =
            DefaultLoadControl
                .Builder()
                .setBufferDurationsMs(
                    profile.minBufferMs,
                    profile.maxBufferMs,
                    500,
                    1_000,
                ).setTargetBufferBytes(profile.targetBufferBytes)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()

        return ExoPlayer
            .Builder(context.applicationContext, createRenderersFactory(context))
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(defaultAudioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply {
                addListener(listener)
                analyticsListener?.let { addAnalyticsListener(it) }
            }
    }
}
