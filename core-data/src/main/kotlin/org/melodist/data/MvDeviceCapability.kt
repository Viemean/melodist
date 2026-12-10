package org.melodist.data

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Display

/**
 * 探测当前设备是否具备 HEVC 与 Dolby Vision 硬件解码能力。
 */
object MvDeviceCapability {
    private val capabilities: Pair<Boolean, Boolean> by lazy {
        detectVideoCapabilities()
    }

    val supportsHevc: Boolean
        get() = capabilities.first

    val supportsDolbyVision: Boolean
        get() = capabilities.second

    fun resolveSupportsDolbyVision(context: Context): Boolean {
        if (!supportsDolbyVision) return false
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
            val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
            val hdrTypes =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    display.mode.supportedHdrTypes
                } else {
                    @Suppress("DEPRECATION")
                    display.hdrCapabilities?.supportedHdrTypes
                } ?: return false
            hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
        } catch (e: Exception) {
            Log.w("MvDeviceCapability", "Failed to query display HDR capabilities", e)
            false
        }
    }

    private fun detectVideoCapabilities(): Pair<Boolean, Boolean> {
        var hevc = false
        var dolbyVision = false
        try {
            val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in codecInfos) {
                if (info.isEncoder) continue
                if (!isHardwareDecoder(info)) continue
                if (info.name.lowercase().endsWith(".secure")) continue
                for (type in info.supportedTypes) {
                    if (isSecureOnlyDecoder(info, type)) continue
                    if (type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)) {
                        hevc = true
                    } else if (type.equals(MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION, ignoreCase = true)) {
                        dolbyVision = true
                    }
                }
                if (hevc && dolbyVision) break
            }
        } catch (e: Exception) {
            Log.w("MvDeviceCapability", "Failed to query MediaCodecList, falling back to H.264", e)
        }
        return hevc to (hevc && dolbyVision)
    }

    private fun isSecureOnlyDecoder(
        info: MediaCodecInfo,
        mimeType: String,
    ): Boolean =
        try {
            info.getCapabilitiesForType(mimeType).isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)
        } catch (_: Exception) {
            false
        }

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        val lower = info.name.lowercase()
        if (lower.startsWith("c2.goldfish.") || lower.startsWith("omx.google.") || lower.startsWith("c2.android.") || lower.contains(".sw.")) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated
        }
        return true
    }
}
