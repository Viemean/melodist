package org.melodist.playback

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaCodecList
import android.os.Build
import org.melodist.api.QualityTierFilter
import org.melodist.model.AudioQualityTier

object DeviceAudioCapability {
    @Volatile
    private var isInitialized = false

    @Volatile
    private var isTelevision = false

    @Volatile
    private var supportsDolby = false

    @Volatile
    private var supportsEac3Joc = false

    @Volatile
    private var supportsAc4 = false

    @Volatile
    private var supportsDts = false

    @Volatile
    private var supportsSurround51 = false

    @Volatile
    private var supportsSurround71 = false

    @Volatile
    var isRemotePlaybackActive: () -> Boolean = { PlaybackManager.isRemoteActive.value }

    fun init(context: Context) {
        if (isInitialized) return
        isInitialized = true

        isTelevision = PlaybackSourceResolver.isTelevision(context)

        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                var maxChannelCount = 2
                for (dev in devices) {
                    val channelMasks = dev.channelIndexMasks
                    for (ch in channelMasks) {
                        val count = Integer.bitCount(ch)
                        if (count > maxChannelCount) maxChannelCount = count
                    }
                    val posMasks = dev.channelMasks
                    for (pos in posMasks) {
                        val count = Integer.bitCount(pos)
                        if (count > maxChannelCount) maxChannelCount = count
                    }
                    // 覆盖无本地解码器但通过 HDMI 等输出设备支持 E-AC-3 JOC / AC-4 源码直通的场景
                    for (encoding in dev.encodings) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && encoding == AudioFormat.ENCODING_E_AC3_JOC) {
                            supportsEac3Joc = true
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && encoding == AudioFormat.ENCODING_AC4) {
                            supportsAc4 = true
                        }
                    }
                }
                supportsSurround51 = maxChannelCount >= 6
                supportsSurround71 = maxChannelCount >= 8
            }

            // 探测系统 MediaCodec 是否支持 E-AC-3 JOC / AC-4 / DTS 音频解码器
            val codecList = MediaCodecList(MediaCodecList.ALL_CODECS)
            val codecInfos = codecList.codecInfos
            for (info in codecInfos) {
                if (info.isEncoder) continue
                for (mime in info.supportedTypes) {
                    val m = mime.lowercase()
                    if (m == "audio/eac3-joc") {
                        supportsEac3Joc = true
                    }
                    if (m == "audio/ac4") {
                        supportsAc4 = true
                    }
                    if (isTelevision && (m == "audio/vnd.dts" || m == "audio/vnd.dts.hd" || m == "audio/vnd.dts.uhd")) {
                        supportsDts = true
                    }
                }
            }
            supportsDolby = supportsEac3Joc || supportsAc4
        } catch (_: Exception) {
            supportsDolby = false
            supportsEac3Joc = false
            supportsAc4 = false
            supportsDts = false
            supportsSurround51 = false
            supportsSurround71 = false
        }

        // 同步通知网关层过滤不支持的音质探测请求
        QualityTierFilter.isTierSupported = { tier ->
            if (isRemotePlaybackActive()) {
                true
            } else {
                isTierSupported(tier)
            }
        }
        QualityTierFilter.dolbyPrefixOrder = {
            resolveDolbyPrefixOrder()
        }
    }

    /**
     * 按端侧形态与解码能力返回杜比前缀探测顺序
     */
    fun resolveDolbyPrefixOrder(): List<String> {
        if (isTelevision || isRemotePlaybackActive()) {
            return QualityTierFilter.EAC3_JOC_DOLBY_PREFIXES
        }
        return when {
            supportsAc4 && supportsEac3Joc -> QualityTierFilter.AC4_FIRST_DOLBY_PREFIXES
            supportsAc4 -> QualityTierFilter.AC4_ONLY_DOLBY_PREFIXES
            else -> QualityTierFilter.EAC3_JOC_DOLBY_PREFIXES
        }
    }

    fun isDolbySupported(): Boolean = supportsDolby

    fun isDtsSupported(): Boolean = isTelevision && supportsDts

    fun isTierSupported(tier: AudioQualityTier): Boolean =
        when (tier) {
            AudioQualityTier.Dolby -> supportsDolby
            AudioQualityTier.DtsX -> isTelevision && supportsDts
            AudioQualityTier.Master, AudioQualityTier.HiRes, AudioQualityTier.SQ -> AudioCodecDetector.isFlacSupported
            else -> true
        }

    /**
     * 判定当前设备硬件与声卡是否支持该音质/声道规格
     * 返回: Pair(是否支持, 不支持原因/说明)
     */
    fun checkDeviceSupport(tier: AudioQualityTier): Pair<Boolean, String?> =
        when (tier) {
            AudioQualityTier.Dolby -> {
                if (supportsDolby) Pair(true, null) else Pair(false, "设备缺少杜比音频硬件解码支持")
            }

            AudioQualityTier.DtsX -> {
                if (!isTelevision) {
                    Pair(false, "移动设备暂不支持 DTS:X 格式")
                } else if (supportsDts) {
                    Pair(true, null)
                } else {
                    Pair(false, "设备缺少 DTS 音频硬件解码支持")
                }
            }

            AudioQualityTier.Master, AudioQualityTier.HiRes, AudioQualityTier.SQ -> {
                if (AudioCodecDetector.isFlacSupported) Pair(true, null) else Pair(false, "设备缺少 FLAC 解码器")
            }

            else -> {
                Pair(true, null)
            }
        }
}
