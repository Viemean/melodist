package org.melodist.mobile.ui.stats.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.melodist.model.ListeningAiSummary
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

private val TrackLinkRegex = Regex("""<qmtrack-link\s+[^>]*text="([^"]+)"[^>]*/?>""")

private data class AiSummarySection(
    val title: String,
    val icon: ImageVector,
    val paragraphs: List<String>,
)

/**
 * 听歌日历 AI 听歌画像总结卡片（默认折叠展示前几行，点击可展开全文）。
 */
@Composable
internal fun ListeningAiSummaryCard(
    summary: ListeningAiSummary,
    modifier: Modifier = Modifier,
) {
    val sections = remember(summary.text) { parseAiSummarySections(summary.text) }
    if (sections.isEmpty()) return

    var expanded by rememberSaveable { mutableStateOf(false) }
    val highlightColor = MaterialTheme.colorScheme.primary

    Card(
        shape = RoundedCornerShape(20.dp),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            ),
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .clickable { expanded = !expanded }
                .animateContentSize(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!expanded) {
                val first = sections.first()
                if (first.title.isNotBlank()) {
                    AiSummarySectionHeader(title = first.title, icon = first.icon)
                }
                val previewText = first.paragraphs.joinToString("\n")
                if (previewText.isNotBlank()) {
                    Text(
                        text = buildTrackHighlightedText(previewText, highlightColor),
                        style = MaterialTheme.typography.bodyMedium,
                        lineHeight = 22.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                sections.forEachIndexed { index, section ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                    if (section.title.isNotBlank()) {
                        AiSummarySectionHeader(title = section.title, icon = section.icon)
                    }
                    section.paragraphs.forEach { paragraph ->
                        Text(
                            text = buildTrackHighlightedText(paragraph, highlightColor),
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 22.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (expanded) "收起" else "展开全文",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    imageVector =
                        if (expanded) {
                            Icons.Rounded.KeyboardArrowUp
                        } else {
                            Icons.Rounded.KeyboardArrowDown
                        },
                    contentDescription = if (expanded) "收起" else "展开全文",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun AiSummarySectionHeader(
    title: String,
    icon: ImageVector,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun parseAiSummarySections(rawText: String): List<AiSummarySection> {
    val result = mutableListOf<AiSummarySection>()
    var currentTitle = ""
    var currentIcon: ImageVector = Icons.Rounded.AutoAwesome
    val currentParagraphs = mutableListOf<String>()

    rawText.lines().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty()) return@forEach
        if (line.startsWith("#")) {
            if (currentTitle.isNotBlank() || currentParagraphs.isNotEmpty()) {
                result.add(AiSummarySection(currentTitle, currentIcon, currentParagraphs.toList()))
                currentParagraphs.clear()
            }
            val rawHeading = line.trimStart('#').trim()
            val (icon, cleanTitle) = extractSectionIconAndTitle(rawHeading)
            currentIcon = icon
            currentTitle = cleanTitle
        } else {
            currentParagraphs.add(line)
        }
    }
    if (currentTitle.isNotBlank() || currentParagraphs.isNotEmpty()) {
        result.add(AiSummarySection(currentTitle, currentIcon, currentParagraphs.toList()))
    }
    return result
}

private fun extractSectionIconAndTitle(rawHeading: String): Pair<ImageVector, String> {
    val icon =
        when {
            rawHeading.contains("🎵") || rawHeading.contains("🎶") || rawHeading.contains("🎧") -> Icons.Rounded.MusicNote
            rawHeading.contains("🔎") || rawHeading.contains("🔍") -> Icons.Rounded.Search
            rawHeading.contains("💡") -> Icons.Rounded.Lightbulb
            else -> Icons.Rounded.AutoAwesome
        }
    val cleanTitle =
        rawHeading
            .replace(Regex("""^[\p{So}\p{Cs}\uFE0F\u200D\s]+"""), "")
            .trim()
    return icon to cleanTitle
}

private fun buildTrackHighlightedText(
    raw: String,
    highlightColor: Color,
): AnnotatedString =
    buildAnnotatedString {
        var lastIndex = 0
        TrackLinkRegex.findAll(raw).forEach { match ->
            if (match.range.first > lastIndex) {
                append(raw.substring(lastIndex, match.range.first))
            }
            val songTitle = match.groupValues[1]
            withStyle(
                SpanStyle(
                    color = highlightColor,
                    fontWeight = FontWeight.Medium,
                ),
            ) {
                append(songTitle)
            }
            lastIndex = match.range.last + 1
        }
        if (lastIndex < raw.length) {
            append(raw.substring(lastIndex))
        }
    }
