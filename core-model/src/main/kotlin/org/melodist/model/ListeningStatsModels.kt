package org.melodist.model

import kotlinx.serialization.Serializable

/**
 * 听歌统计周期枚举。
 */
@Serializable
enum class ListeningReportPeriod(
    val typeCode: Int,
    val label: String,
) {
    Day(1, "日"),
    Week(2, "周"),
    Month(3, "月"),
    Year(4, "年"),
    ;

    companion object {
        fun fromTypeCode(code: Int): ListeningReportPeriod = entries.firstOrNull { it.typeCode == code } ?: Day
    }
}

/**
 * 常听歌手统计项。
 */
@Serializable
data class ListeningSingerStat(
    val singerId: Long,
    val singerName: String,
    val singerCoverUrl: String = "",
    val listenTimeSec: Long = 0L,
    val rank: Int = 0,
)

/**
 * 时间刻度图表点位数据。
 */
@Serializable
data class ListeningChartPoint(
    val slot: String,
    val value: Long = 0L,
    val avgValue: Long = 0L,
    val text: String = "",
    val avatarUrl: String = "",
)

/**
 * 高光时刻统计项。
 */
@Serializable
data class ListeningHighlightItem(
    val type: Int = 0,
    val title: String = "",
    val subtitle: String = "",
    val tips: String = "",
    val coverUrl: String = "",
    val repeatCnt: Int = 0,
    val iconUrls: List<String> = emptyList(),
    val jumpUrl: String = "",
)

/**
 * 音乐基因深度解读文本。
 */
@Serializable
data class ListeningTextBlock(
    val text: String = "",
    val colorWords: List<String> = emptyList(),
)

/**
 * 歌曲收听排行项。
 */
@Serializable
data class ListeningRankItem(
    val song: Song,
    val rankNo: Int,
    val listenCnt: Int = 0,
)

/**
 * 每月最爱歌曲项。
 */
@Serializable
data class ListeningMonthlySongItem(
    val month: Int = 0,
    val song: Song? = null,
    val songMid: String = "",
    val songName: String = "",
    val singerName: String = "",
    val coverUrl: String = "",
)

/**
 * 综合听歌报告统计数据对象。
 */
@Serializable
data class ListeningReportData(
    val period: ListeningReportPeriod = ListeningReportPeriod.Day,
    val dateKey: String = "",
    val title: String = "",
    val listenTimeSec: Long = 0L,
    val listenCnt: Int = 0,
    val activeHour: Int = 0,
    val percent: Float = 0f,
    val upOrDown: Int = 0,
    val chartPoints: List<ListeningChartPoint> = emptyList(),
    val topSingers: List<ListeningSingerStat> = emptyList(),
    val rankSongs: List<ListeningRankItem> = emptyList(),
    val availableDates: List<String> = emptyList(),
    val highlights: List<ListeningHighlightItem> = emptyList(),
    val textBlock: ListeningTextBlock? = null,
    val monthlyTopSongs: List<ListeningMonthlySongItem> = emptyList(),
)

/**
 * 连续听歌与相伴天数概览。
 */
@Serializable
data class ListeningContinuousDays(
    val continuousDays: Int = 0,
    val totalDays: Int = 0,
)

/**
 * 听歌日历单日记录。
 *
 * @property dayOfMonth 当月第几天（1..31）
 * @property hasListened 当日是否有听歌记录
 * @property coverUrl 当日代表歌曲/专辑封面链接
 */
@Serializable
data class ListeningCalendarDay(
    val dayOfMonth: Int = 1,
    val hasListened: Boolean = false,
    val coverUrl: String = "",
)

/**
 * 指定月份的听歌日历详情。
 */
@Serializable
data class ListeningCalendarMonth(
    val month: String = "",
    val monthContinuousDays: Int = 0,
    val tips: List<String> = emptyList(),
    val days: List<ListeningCalendarDay> = emptyList(),
)

/**
 * 听歌日历 AI 听歌画像总结文本。
 */
@Serializable
data class ListeningAiSummary(
    val text: String = "",
    val finished: Boolean = false,
)

/**
 * 官方动态下发的年度听歌报告入口配置。
 */
@Serializable
data class AnnualReportEntry(
    val cid: String = "",
    val title: String = "",
    val url: String = "",
    val titleImageUrl: String = "",
    val reportYear: String = "",
    val endTimeMs: Long = 0L,
) {
    /**
     * 判断当前年度报告活动是否已超过官方结束时间。
     */
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = endTimeMs > 0L && nowMs >= endTimeMs
}
