package org.melodist.mobile.ui.stats

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.melodist.api.UserSession
import org.melodist.data.ListeningStatsManager
import org.melodist.mobile.ui.components.InAppWebViewActivity
import org.melodist.mobile.ui.components.MusicPreferenceBottomSheet
import org.melodist.mobile.ui.stats.components.*
import org.melodist.model.ListeningReportPeriod
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.core.ui.R as CoreUiR

private enum class StatsViewTab(
    val label: String,
    val period: ListeningReportPeriod?,
) {
    Day("日", ListeningReportPeriod.Day),
    Week("周", ListeningReportPeriod.Week),
    Month("月", ListeningReportPeriod.Month),
    Year("年", ListeningReportPeriod.Year),
    Calendar("日历", null),
}

/**
 * 用户听歌数据报告与周期足迹全屏展示界面。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListeningStatsScreen(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onPlayPlaylist: (songs: List<Song>, startIndex: Int) -> Unit = { songs, startIndex ->
        if (songs.isNotEmpty()) {
            PlaybackManager.setPlaylist(songs, startIndex = startIndex)
        }
    },
) {
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val statsData by ListeningStatsManager.currentStats.collectAsState()
    val isLoading by ListeningStatsManager.isLoading.collectAsState()
    val selectedPeriod by ListeningStatsManager.selectedPeriod.collectAsState()
    val selectedDate by ListeningStatsManager.selectedDate.collectAsState()
    val continuousDays by ListeningStatsManager.continuousDays.collectAsState()
    val calendarMonths by ListeningStatsManager.calendarMonths.collectAsState()
    val loadingCalendarMonths by ListeningStatsManager.loadingCalendarMonths.collectAsState()
    val selectedCalendarMonth by ListeningStatsManager.selectedCalendarMonth.collectAsState()
    val annualReportEntry by ListeningStatsManager.annualReportEntry.collectAsState()
    val isAnnualReportBannerDismissed by ListeningStatsManager.isAnnualReportBannerDismissed.collectAsState()
    val availableCalendarMonths = remember { ListeningStatsManager.getAvailableCalendarMonths() }
    val calendarMonthsAscending = remember(availableCalendarMonths) { availableCalendarMonths.reversed() }
    val initialCalendarPage =
        remember(calendarMonthsAscending) {
            calendarMonthsAscending
                .indexOf(selectedCalendarMonth)
                .takeIf { it >= 0 } ?: (calendarMonthsAscending.size - 1).coerceAtLeast(0)
        }
    val calendarPagerState =
        rememberPagerState(
            initialPage = initialCalendarPage,
            pageCount = { calendarMonthsAscending.size },
        )
    var isCalendarMode by rememberSaveable { mutableStateOf(false) }
    val activeCalendarMonth =
        calendarMonthsAscending.getOrElse(calendarPagerState.currentPage) { selectedCalendarMonth }
    val selectedTab =
        if (isCalendarMode) {
            StatsViewTab.Calendar
        } else {
            StatsViewTab.entries.firstOrNull { it.period == selectedPeriod } ?: StatsViewTab.Day
        }
    val isLoggedIn = UserSession.isLoggedIn
    var showPreferenceSheet by remember { mutableStateOf(false) }

    LaunchedEffect(isLoggedIn) {
        if (isLoggedIn) {
            if (statsData == null) {
                ListeningStatsManager.refresh(force = false)
            }
            ListeningStatsManager.refreshAnnualReportEntry(force = false)
        }
    }

    LaunchedEffect(isCalendarMode, calendarPagerState, isLoggedIn) {
        if (!isCalendarMode || !isLoggedIn) return@LaunchedEffect
        snapshotFlow { calendarPagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val month = calendarMonthsAscending.getOrNull(page) ?: return@collect
                ListeningStatsManager.loadCalendar(month)
            }
    }

    if (!isLoggedIn) {
        Box(
            modifier = modifier.fillMaxSize().padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "登录账号后即可同步查看云端听歌数据与足迹",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    PullToRefreshBox(
        isRefreshing = isLoading,
        onRefresh = {
            coroutineScope.launch {
                if (isCalendarMode) {
                    ListeningStatsManager.loadCalendar(activeCalendarMonth, force = true)
                } else {
                    ListeningStatsManager.refresh(force = true)
                }
                ListeningStatsManager.refreshAnnualReportEntry(force = true)
            }
        },
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = contentPadding.calculateBottomPadding() + 16.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "stats_top_header") {
                val bannerEntry = annualReportEntry
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (bannerEntry != null && !isAnnualReportBannerDismissed) {
                        AnnualReportBannerCard(
                            entry = bannerEntry,
                            onOpen = {
                                context.startActivity(
                                    InAppWebViewActivity.createIntent(
                                        context = context,
                                        url = bannerEntry.url,
                                    ),
                                )
                            },
                            onDismiss = {
                                ListeningStatsManager.dismissAnnualReportBanner(bannerEntry.cid)
                            },
                        )
                    }

                    PeriodSegmentedTabs(
                        selectedTab = selectedTab,
                        onTabSelect = { tab ->
                            coroutineScope.launch {
                                val targetPeriod = tab.period
                                if (targetPeriod == null) {
                                    isCalendarMode = true
                                } else {
                                    val wasCalendar = isCalendarMode
                                    isCalendarMode = false
                                    if (wasCalendar && selectedPeriod == targetPeriod) {
                                        ListeningStatsManager.setDate("")
                                        ListeningStatsManager.refresh(force = false)
                                    } else {
                                        ListeningStatsManager.setPeriod(targetPeriod)
                                    }
                                }
                            }
                        },
                    )
                }
            }

            if (isCalendarMode) {
                item(key = "calendar_date_navigator") {
                    DateNavigatorBar(
                        currentDate = activeCalendarMonth,
                        availableDates = availableCalendarMonths,
                        period = ListeningReportPeriod.Month,
                        onDateSelect = { newMonth ->
                            val targetPage = calendarMonthsAscending.indexOf(newMonth)
                            if (targetPage >= 0) {
                                coroutineScope.launch {
                                    calendarPagerState.animateScrollToPage(targetPage)
                                }
                            }
                        },
                        onOpenPreference = { showPreferenceSheet = true },
                    )
                }
            } else {
                statsData?.let { report ->
                    if (report.availableDates.isNotEmpty()) {
                        item(key = "date_navigator") {
                            DateNavigatorBar(
                                currentDate = selectedDate ?: report.dateKey,
                                availableDates = report.availableDates,
                                period = selectedPeriod,
                                onDateSelect = { newDate ->
                                    coroutineScope.launch {
                                        ListeningStatsManager.setDate(newDate)
                                    }
                                },
                                onOpenPreference = { showPreferenceSheet = true },
                            )
                        }
                    }
                }
            }

            item(key = "stats_hero_card") {
                if (isCalendarMode) {
                    ListeningCalendarPager(
                        monthsAscending = calendarMonthsAscending,
                        pagerState = calendarPagerState,
                        continuousDays = continuousDays,
                        calendarMonths = calendarMonths,
                        loadingMonths = loadingCalendarMonths,
                    )
                } else {
                    statsData?.let { report ->
                        ListeningOverviewCard(
                            report = report,
                            selectedSlot = selectedDate ?: report.dateKey,
                            onSelectSlot = { newSlot ->
                                coroutineScope.launch {
                                    ListeningStatsManager.setDate(newSlot)
                                }
                            },
                        )
                    } ?: run {
                        if (isLoading) {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(180.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        } else {
                            EmptyStatsCard()
                        }
                    }
                }
            }

            if (!isCalendarMode) {
                statsData?.let { report ->
                    val currentYear = (selectedDate ?: report.dateKey).take(4)
                    val latestAvailableYear =
                        report.availableDates
                            .firstOrNull()
                            ?.take(4)
                            .orEmpty()
                    val activeEntry = annualReportEntry
                    val hasMatchingReportYear =
                        activeEntry != null &&
                            report.availableDates.any { it.take(4) == activeEntry.reportYear }
                    val shouldShowYearEntry =
                        selectedPeriod == ListeningReportPeriod.Year &&
                            activeEntry != null &&
                            (
                                activeEntry.reportYear.isBlank() ||
                                    currentYear == activeEntry.reportYear ||
                                    (!hasMatchingReportYear && currentYear == latestAvailableYear)
                            )
                    if (shouldShowYearEntry) {
                        val entry = activeEntry
                        item(key = "annual_report_year_entry_${entry.cid}") {
                            AnnualReportYearEntryCard(
                                entry = entry,
                                onOpen = {
                                    context.startActivity(
                                        InAppWebViewActivity.createIntent(
                                            context = context,
                                            url = entry.url,
                                        ),
                                    )
                                },
                            )
                        }
                    }

                    if (selectedPeriod == ListeningReportPeriod.Year && report.monthlyTopSongs.isNotEmpty()) {
                        item(key = "monthly_top_songs_section") {
                            MonthlyTopSongsCard(
                                monthlySongs = report.monthlyTopSongs,
                                onPlayPlaylist = onPlayPlaylist,
                            )
                        }
                    }
                }
            }

            statsData?.let { report ->
                if (report.rankSongs.isNotEmpty()) {
                    val rankLabel = if (isCalendarMode) ListeningReportPeriod.Month.label else selectedPeriod.label
                    item(key = "rank_section_header") {
                        Text(
                            text = "本${rankLabel}听歌排行",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                        )
                    }

                    val playlistSongs = report.rankSongs.map { it.song }

                    itemsIndexed(
                        items = report.rankSongs,
                        key = { _, item -> "${item.song.songId}_${item.rankNo}" },
                    ) { index, rankItem ->
                        ListeningRankSongRow(
                            item = rankItem,
                            onClick = { onPlayPlaylist(playlistSongs, index) },
                        )
                    }
                }
            }
        }
    }

    if (showPreferenceSheet) {
        MusicPreferenceBottomSheet(
            onDismissRequest = { showPreferenceSheet = false },
        )
    }
}

/**
 * 听歌统计周期分段切换器视图（日 / 周 / 月 / 年 / 日历）。
 */
@Composable
private fun PeriodSegmentedTabs(
    selectedTab: StatsViewTab,
    onTabSelect: (StatsViewTab) -> Unit,
) {
    val entries = remember { StatsViewTab.entries }
    val selectedIndex = entries.indexOf(selectedTab).coerceAtLeast(0)

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth().height(44.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier.padding(4.dp).fillMaxSize(),
        ) {
            val count = entries.size
            val spacing = 4.dp
            val totalSpacing = spacing * (count - 1)
            val tabWidth = (maxWidth - totalSpacing) / count

            val animatedIndex by animateFloatAsState(
                targetValue = selectedIndex.toFloat(),
                animationSpec =
                    spring(
                        dampingRatio = 0.82f,
                        stiffness = 380f,
                    ),
                label = "segmented_indicator_index",
            )

            // 单滑块指示器胶囊
            Box(
                modifier =
                    Modifier
                        .offset(x = (tabWidth + spacing) * animatedIndex)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.primary),
            )

            // 选项文本与点击响应
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                entries.forEach { tab ->
                    val selected = tab == selectedTab
                    val textColor by animateColorAsState(
                        targetValue =
                            if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        animationSpec = tween(durationMillis = 200),
                        label = "segmented_text_color",
                    )

                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { onTabSelect(tab) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = textColor,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 听歌周期日期翻页导航条及偏好调节按钮视图。
 *
 * @param currentDate 当前选中的日期槽位字符串
 * @param availableDates 可选的有效日期槽位列表
 * @param period 当前统计周期类型
 * @param onDateSelect 日期槽位切换回调
 * @param onOpenPreference 点击偏好调节按钮时的回调
 */
@Composable
private fun DateNavigatorBar(
    currentDate: String,
    availableDates: List<String>,
    period: ListeningReportPeriod,
    onDateSelect: (String) -> Unit,
    onOpenPreference: () -> Unit,
) {
    val currentIndex = availableDates.indexOf(currentDate).takeIf { it >= 0 } ?: 0
    val hasPrev = currentIndex < availableDates.size - 1
    val hasNext = currentIndex > 0

    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (hasPrev) onDateSelect(availableDates[currentIndex + 1])
                },
                enabled = hasPrev,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_left),
                    contentDescription = "前一周期",
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = formatDateLabel(currentDate, period),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Spacer(modifier = Modifier.width(8.dp))

            IconButton(
                onClick = {
                    if (hasNext) onDateSelect(availableDates[currentIndex - 1])
                },
                enabled = hasNext,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_right),
                    contentDescription = "后一周期",
                )
            }
        }

        IconButton(
            onClick = onOpenPreference,
            modifier = Modifier.align(Alignment.CenterEnd).size(36.dp),
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tune),
                contentDescription = "调节听歌偏好",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 将原始日期槽位字符串转换为周期标签展示文本。
 *
 * @param date 原始日期槽位字符串
 * @param period 统计周期类型
 * @return 格式化后的展示标签字符串
 */
private fun formatDateLabel(
    date: String,
    period: ListeningReportPeriod,
): String {
    if (date.isBlank()) return "最新"
    return when (period) {
        ListeningReportPeriod.Day -> {
            if (date.length == 8) {
                "${date.substring(4, 6)}月${date.substring(6, 8)}日"
            } else {
                date
            }
        }

        ListeningReportPeriod.Month -> {
            if (date.length >= 6) {
                "${date.substring(0, 4)}年${date.substring(4, 6)}月"
            } else {
                date
            }
        }

        ListeningReportPeriod.Year -> {
            "${date.take(4)}年"
        }

        ListeningReportPeriod.Week -> {
            if (date.length == 8) {
                "${date.substring(4, 6)}月${date.substring(6, 8)}日当周"
            } else {
                date
            }
        }
    }
}
