package org.melodist.model

import kotlinx.serialization.Serializable

object MvFileType {
    const val P360 = 10
    const val P480 = 20
    const val P720 = 30
    const val P1080 = 40
    const val HFHD = 50
    const val P4K = 60
    const val EXC_NORMAL = 70
    const val EXC_HIGH = 80
    const val DOLBY_VISION = 90

    fun labelOf(fileType: Int): String =
        when (fileType) {
            P360 -> "360P"
            P480 -> "480P"
            P720 -> "720P"
            P1080 -> "1080P"
            HFHD -> "1080P 60帧"
            P4K -> "4K"
            EXC_NORMAL -> "臻品视听"
            EXC_HIGH -> "4K HDR10"
            DOLBY_VISION -> "杜比视界"
            else -> "${fileType}P"
        }
}

@Serializable
data class MvStreamOption(
    val fileType: Int,
    val label: String = MvFileType.labelOf(fileType),
    val urls: List<String> = emptyList(),
    val fileSize: Long = 0L,
    val expireSeconds: Long = 0L,
    val format: Int = 264,
) {
    val isHevc: Boolean
        get() = format == 265
}

@Serializable
data class MvUrlsResult(
    val vid: String,
    val streams: List<MvStreamOption> = emptyList(),
    val requiresAuthForHigherQuality: Boolean = false,
) {
    /**
     * 按偏好分辨率选流：精确命中优先，无对应档位时向下降级到最接近的可用分辨率，
     * 若所有可用档位均高于偏好则回退到最低可用档位。
     */
    fun selectStream(preferredFileType: Int): MvStreamOption? {
        val playable = streams.filter { it.urls.isNotEmpty() }
        if (playable.isEmpty()) return null
        playable.firstOrNull { it.fileType == preferredFileType }?.let { return it }
        playable
            .filter { it.fileType < preferredFileType }
            .maxByOrNull { it.fileType }
            ?.let { return it }
        return playable.minByOrNull { it.fileType }
    }
}

@Serializable
data class MvItem(
    val vid: String,
    val mvid: Long = 0L,
    val title: String = "",
    val singer: String = "",
    val coverUrl: String = "",
    val durationSeconds: Int = 0,
    val playCount: Long = 0L,
    val publishTimeSeconds: Long = 0L,
) {
    val durationFormatted: String
        get() {
            val safe = durationSeconds.coerceAtLeast(0)
            val minutes = safe / 60
            val seconds = safe % 60
            return String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }
}

@Serializable
data class MvDetail(
    val vid: String,
    val title: String = "",
    val singer: String = "",
    val desc: String = "",
    val coverUrl: String = "",
    val durationSeconds: Int = 0,
    val playCount: Long = 0L,
    val publishTimeSeconds: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
data class ArtistMvPageResult(
    val mvs: List<MvItem> = emptyList(),
    val hasMore: Boolean = false,
)
