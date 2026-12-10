package org.melodist.mobile.ui.stats.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.melodist.model.ListeningCalendarDay
import org.melodist.model.ListeningCalendarMonth
import org.melodist.model.ListeningContinuousDays
import java.time.YearMonth

private val WeekdayHeaders = listOf("一", "二", "三", "四", "五", "六", "日")

private data class CalendarCellData(
    val dayOfMonth: Int,
    val hasListened: Boolean,
    val coverUrl: String,
)

/**
 * 可横向平滑滑动的听歌日历卡片分页器（整个卡片随手势或顶部切换按钮滚动）。
 */
@Composable
internal fun ListeningCalendarPager(
    monthsAscending: List<String>,
    pagerState: PagerState,
    continuousDays: ListeningContinuousDays?,
    calendarMonths: Map<String, ListeningCalendarMonth>,
    loadingMonths: Set<String>,
    modifier: Modifier = Modifier,
) {
    HorizontalPager(
        state = pagerState,
        beyondViewportPageCount = 1,
        pageSpacing = 12.dp,
        verticalAlignment = Alignment.Top,
        modifier = modifier.fillMaxWidth().animateContentSize(),
    ) { page ->
        val month = monthsAscending.getOrNull(page).orEmpty()
        ListeningCalendarCard(
            continuousDays = continuousDays,
            calendarMonth = calendarMonths[month],
            selectedMonth = month,
            isLoading = month in loadingMonths,
        )
    }
}

/**
 * 听歌日历卡片：展示连续听歌/相伴天数、月度封面网格与月内听歌摘要。
 */
@Composable
internal fun ListeningCalendarCard(
    continuousDays: ListeningContinuousDays?,
    calendarMonth: ListeningCalendarMonth?,
    selectedMonth: String,
    isLoading: Boolean,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CalendarHeaderMetrics(continuousDays = continuousDays)

            if (calendarMonth == null && isLoading) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (calendarMonth == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "该月暂无听歌记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                CalendarMonthGrid(
                    month = calendarMonth.month.ifBlank { selectedMonth },
                    days = calendarMonth.days,
                )

                CalendarSummarySection(
                    monthContinuousDays = calendarMonth.monthContinuousDays,
                    tips = calendarMonth.tips,
                )
            }
        }
    }
}

@Composable
private fun CalendarHeaderMetrics(continuousDays: ListeningContinuousDays?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "连续听歌",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = continuousDays?.continuousDays?.toString() ?: "--",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "天",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "与你相伴",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = continuousDays?.totalDays?.toString() ?: "--",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "天",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun CalendarMonthGrid(
    month: String,
    days: List<ListeningCalendarDay>,
) {
    val rows = remember(month, days) { buildCalendarRows(month, days) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WeekdayHeaders.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        rows.forEach { week ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                week.forEach { cell ->
                    if (cell == null) {
                        Spacer(modifier = Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        CalendarDayCell(
                            cell = cell,
                            modifier = Modifier.weight(1f).aspectRatio(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDayCell(
    cell: CalendarCellData,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    if (!cell.hasListened) {
        Box(
            modifier =
                modifier
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)),
        )
        return
    }

    Box(
        modifier =
            modifier
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (cell.coverUrl.isNotBlank()) {
            AsyncImage(
                model = cell.coverUrl,
                contentDescription = "${cell.dayOfMonth}日封面",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun CalendarSummarySection(
    monthContinuousDays: Int,
    tips: List<String>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "· 月内连续听歌${monthContinuousDays}天",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        tips.forEach { tip ->
            Text(
                text = "· $tip",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private fun buildCalendarRows(
    month: String,
    days: List<ListeningCalendarDay>,
): List<List<CalendarCellData?>> {
    val yearMonth =
        runCatching {
            val year = month.substring(0, 4).toInt()
            val m = month.substring(4, 6).toInt()
            YearMonth.of(year, m)
        }.getOrElse { YearMonth.now() }

    val leadingEmpty = yearMonth.atDay(1).dayOfWeek.value - 1
    val daysInMonth = yearMonth.lengthOfMonth()
    val dayMap = days.associateBy { it.dayOfMonth }

    val cells = MutableList<CalendarCellData?>(leadingEmpty) { null }
    for (d in 1..daysInMonth) {
        val info = dayMap[d]
        cells.add(
            CalendarCellData(
                dayOfMonth = d,
                hasListened = info?.hasListened == true,
                coverUrl = info?.coverUrl ?: "",
            ),
        )
    }

    while (cells.size % 7 != 0) {
        cells.add(null)
    }
    return cells.chunked(7)
}
