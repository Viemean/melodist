package org.melodist.playback

import android.media.MediaCodecList
import androidx.annotation.VisibleForTesting
import androidx.media3.common.MimeTypes

object AudioCodecDetector {
    @get:VisibleForTesting
    @set:VisibleForTesting
    var flacSupportedOverride: Boolean? = null

    private val cachedSupportedAudioMimes: Set<String> by lazy {
        val mimes = mutableSetOf<String>()
        mimes.add(MimeTypes.AUDIO_RAW.lowercase())

        var listLoaded = false
        try {
            val codecList = MediaCodecList(MediaCodecList.ALL_CODECS)
            val infos = codecList.codecInfos
            if (infos != null && infos.isNotEmpty()) {
                for (info in infos) {
                    if (info.isEncoder) continue
                    for (type in info.supportedTypes) {
                        if (type.startsWith("audio/", ignoreCase = true)) {
                            mimes.add(type.lowercase())
                        }
                    }
                }
                listLoaded = true
            }
        } catch (_: Throwable) {
            // JVM unit test 或宿主桩环境
        }

        if (!listLoaded) {
            mimes.add(MimeTypes.AUDIO_FLAC.lowercase())
            mimes.add(MimeTypes.AUDIO_MPEG.lowercase())
            mimes.add(MimeTypes.AUDIO_AAC.lowercase())
            mimes.add(MimeTypes.AUDIO_VORBIS.lowercase())
            mimes.add(MimeTypes.AUDIO_OPUS.lowercase())
        }
        mimes
    }

    fun isMimeSupported(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return true
        val normalized = mime.lowercase()
        if (normalized == MimeTypes.AUDIO_RAW.lowercase() ||
            normalized == "audio/wav" ||
            normalized == "audio/x-wav"
        ) {
            return true
        }
        return cachedSupportedAudioMimes.contains(normalized)
    }

    /**
     * 校验 DLNA 音频 MIME 类型是否受当前设备解码器（含 ARM 设备内置 libflac）支持。
     */
    fun isDlnaMimeSupported(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return true
        val clean = mime.substringBefore(';').trim().lowercase()
        if (clean.isEmpty() || clean == "*" || clean == "audio/*") return true
        if (!clean.startsWith("audio/") && clean != "application/ogg") return false

        return when (clean) {
            "audio/flac", "audio/x-flac" -> {
                isFlacSupported
            }

            "audio/mpeg", "audio/mp3" -> {
                isMimeSupported(MimeTypes.AUDIO_MPEG)
            }

            "audio/wav", "audio/x-wav", "audio/raw", "audio/l16", "audio/pcm" -> {
                true
            }

            "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/x-aac" -> {
                isMimeSupported(MimeTypes.AUDIO_AAC) || isMimeSupported("audio/mp4")
            }

            "audio/ogg", "application/ogg" -> {
                isMimeSupported(MimeTypes.AUDIO_VORBIS) || isMimeSupported(MimeTypes.AUDIO_OPUS)
            }

            "audio/opus" -> {
                isMimeSupported(MimeTypes.AUDIO_OPUS)
            }

            "audio/vorbis" -> {
                isMimeSupported(MimeTypes.AUDIO_VORBIS)
            }

            "audio/ac3" -> {
                isMimeSupported(MimeTypes.AUDIO_AC3)
            }

            "audio/eac3", "audio/eac3-joc" -> {
                isMimeSupported(MimeTypes.AUDIO_E_AC3)
            }

            "audio/vnd.dts", "audio/dts" -> {
                isMimeSupported(MimeTypes.AUDIO_DTS)
            }

            "audio/vnd.dts.hd", "audio/dts-hd" -> {
                isMimeSupported(MimeTypes.AUDIO_DTS_HD)
            }

            else -> {
                isMimeSupported(clean)
            }
        }
    }

    /**
     * 生成当前设备支持的 DLNA `ConnectionManager:GetProtocolInfo` Sink 列表。
     */
    fun supportedDlnaProtocolInfo(): String {
        val entries = mutableListOf<String>()
        if (isDlnaMimeSupported("audio/mpeg")) {
            entries.add("http-get:*:audio/mpeg:DLNA.ORG_PN=MP3;DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000")
            entries.add("http-get:*:audio/mp3:*")
        }
        if (isDlnaMimeSupported("audio/flac")) {
            entries.add("http-get:*:audio/flac:*")
            entries.add("http-get:*:audio/x-flac:*")
        }
        entries.add("http-get:*:audio/wav:*")
        entries.add("http-get:*:audio/x-wav:*")
        entries.add("http-get:*:audio/L16;rate=44100;channels=2:*")
        if (isDlnaMimeSupported("audio/aac")) {
            entries.add("http-get:*:audio/mp4:DLNA.ORG_PN=AAC_ISO;DLNA.ORG_OP=01")
            entries.add("http-get:*:audio/m4a:*")
            entries.add("http-get:*:audio/aac:*")
        }
        if (isDlnaMimeSupported("audio/ogg")) {
            entries.add("http-get:*:audio/ogg:*")
            entries.add("http-get:*:application/ogg:*")
        }
        if (isDlnaMimeSupported("audio/opus")) {
            entries.add("http-get:*:audio/opus:*")
        }
        if (isDlnaMimeSupported("audio/ac3")) {
            entries.add("http-get:*:audio/ac3:*")
        }
        if (isDlnaMimeSupported("audio/eac3")) {
            entries.add("http-get:*:audio/eac3:*")
        }
        if (isDlnaMimeSupported("audio/vnd.dts")) {
            entries.add("http-get:*:audio/vnd.dts:*")
        }
        entries.add("http-get:*:audio/*:*")
        return entries.joinToString(",")
    }

    val isFlacSupported: Boolean
        get() = flacSupportedOverride ?: (isMimeSupported(MimeTypes.AUDIO_FLAC) || isFlacExtensionAvailable())

    private fun isFlacExtensionAvailable(): Boolean =
        try {
            androidx.media3.decoder.flac.FlacLibrary
                .isAvailable()
        } catch (_: Throwable) {
            false
        }
}
