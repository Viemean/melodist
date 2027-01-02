package org.melodist.mobile.ui.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.melodist.api.DailyRecommendHistoryDate
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.data.DailyRecommendCacheManager
import org.melodist.data.GuessRecommendCacheManager
import org.melodist.data.MillionRecommendCacheManager
import org.melodist.data.RecommendFeedCacheManager
import org.melodist.mobile.ui.components.AdaptiveHeroCardRow
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.mobile.ui.components.RotatingCardCoordinator
import org.melodist.playback.PlaybackManager
import org.melodist.core.ui.R as CoreUiR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    contentPadding: PaddingValues,
    onRequireLogin: () -> Unit,
    onOpenPlayer: () -> Unit = {},
    isPageVisible: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val apiService = remember { MusicApiService.shared }
    val userProfile by UserSession.profileFlow.collectAsState()
    val isLoggedIn = UserSession.isLoggedIn

    val recommendData by DailyRecommendCacheManager.recommendFlow.collectAsState()
    val isDailyLoading by DailyRecommendCacheManager.isLoadingFlow.collectAsState()
    val historyCache by DailyRecommendCacheManager.historyFlow.collectAsState()
    val isHistoryLoading by DailyRecommendCacheManager.isHistoryLoadingFlow.collectAsState()
    val shelves by RecommendFeedCacheManager.shelvesFlow.collectAsState()
    val todaySongs = recommendData.songs
    val officialDesc = recommendData.description

    var showHistorySheet by remember { mutableStateOf(false) }
    var selectedHistoryDate by remember { mutableStateOf<DailyRecommendHistoryDate?>(null) }
    var historyJob by remember { mutableStateOf<Job?>(null) }

    val historyDates = historyCache.dates
    val historySongs = selectedHistoryDate?.let { historyCache.songsByDate[it.fullDateLabel] }.orEmpty()
    val displaySongs = if (selectedHistoryDate != null) historySongs else todaySongs

    var isRefreshing by remember { mutableStateOf(false) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }

    val loadHistory: (DailyRecommendHistoryDate?) -> Unit = { targetDate ->
        historyJob?.cancel()
        refreshJob?.cancel()
        if (targetDate != null) {
            selectedHistoryDate = targetDate
        }
        historyJob =
            scope.launch {
                DailyRecommendCacheManager.loadHistory(
                    apiService = apiService,
                    date = targetDate,
                    forceRefresh = false,
                )
            }
    }

    val onRefresh: () -> Unit = {
        refreshJob?.cancel()
        isRefreshing = true
        refreshJob =
            scope.launch {
                try {
                    val activeHistory = selectedHistoryDate
                    if (activeHistory != null) {
                        DailyRecommendCacheManager.loadHistory(
                            apiService = apiService,
                            date = activeHistory,
                            forceRefresh = true,
                        )
                    } else {
                        DailyRecommendCacheManager.loadRecommendSongs(apiService, forceRefresh = true)
                        GuessRecommendCacheManager.refresh(apiService, forceRefresh = true)
                        RecommendFeedCacheManager.refresh(apiService, forceRefresh = true)
                        MillionRecommendCacheManager.refresh(apiService, forceRefresh = true)
                    }
                } finally {
                    isRefreshing = false
                }
            }
    }

    LaunchedEffect(userProfile.uin, isLoggedIn) {
        selectedHistoryDate = null
        DailyRecommendCacheManager.loadRecommendSongs(apiService, forceRefresh = false)
        RecommendFeedCacheManager.refresh(apiService, forceRefresh = false)
        MillionRecommendCacheManager.refresh(apiService, forceRefresh = false)
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
    ) {
        if (isDailyLoading && todaySongs.isEmpty() && shelves.isEmpty() && !isRefreshing) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            val listState = remember { RotatingCardCoordinator.getOrCreateLazyListState("discover_song_list") }
            CommonSongList(
                songs = displaySongs,
                state = listState,
                contentPadding =
                    PaddingValues(
                        top = 2.dp,
                        bottom = contentPadding.calculateBottomPadding() + 16.dp,
                    ),
                headerItems = {
                    item(key = "discover_hero_carousel") {
                        AdaptiveHeroCardRow(
                            scrollKey = "discover_hero_carousel",
                            firstKey = "hero_guess_card",
                            secondKey = "hero_million_card",
                            firstCard = { cardModifier ->
                                GuessRecommendCard(
                                    onOpenPlayer = onOpenPlayer,
                                    isPageVisible = isPageVisible,
                                    modifier = cardModifier,
                                )
                            },
                            secondCard = { cardModifier ->
                                MillionRecommendCard(
                                    onRequireLogin = onRequireLogin,
                                    onOpenPlayer = onOpenPlayer,
                                    isPageVisible = isPageVisible,
                                    modifier = cardModifier,
                                )
                            },
                        )
                    }

                    if (shelves.isNotEmpty()) {
                        item(key = "discover_recommend_shelves") {
                            RecommendShelfSection(
                                shelves = shelves,
                                onSongClick = { song, shelfSongs ->
                                    val index =
                                        shelfSongs
                                            .indexOfFirst {
                                                (it.songId > 0 && it.songId == song.songId) ||
                                                    (it.songMid.isNotBlank() && it.songMid == song.songMid)
                                            }.coerceAtLeast(0)
                                    PlaybackManager.setPlaylist(
                                        songs = shelfSongs,
                                        startIndex = index,
                                    )
                                    onOpenPlayer()
                                },
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            )
                        }
                    }

                    if (officialDesc.isNotBlank() || isLoggedIn) {
                        item(key = "discover_header_desc") {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val activeHistory = selectedHistoryDate
                                Text(
                                    text =
                                        if (activeHistory != null) {
                                            "往期每日 30 首 · ${activeHistory.fullDateLabel}"
                                        } else {
                                            officialDesc.ifBlank { "每日 06:00 自动更新专属推荐" }
                                        },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )

                                if (isLoggedIn) {
                                    if (activeHistory != null) {
                                        Surface(
                                            onClick = {
                                                historyJob?.cancel()
                                                refreshJob?.cancel()
                                                selectedHistoryDate = null
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                        ) {
                                            Text(
                                                text = "今天",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            )
                                        }
                                    }
                                    Surface(
                                        onClick = {
                                            showHistorySheet = true
                                            if (historyDates.isEmpty() && !isHistoryLoading) {
                                                loadHistory(null)
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        color =
                                            if (activeHistory != null) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainerHigh
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_history),
                                                contentDescription = "往期回顾",
                                                tint =
                                                    if (activeHistory != null) {
                                                        MaterialTheme.colorScheme.onPrimaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = activeHistory?.label ?: "往期",
                                                style = MaterialTheme.typography.labelSmall,
                                                color =
                                                    if (activeHistory != null) {
                                                        MaterialTheme.colorScheme.onPrimaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (selectedHistoryDate != null && isHistoryLoading && historySongs.isEmpty()) {
                        item(key = "discover_history_loading") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                            }
                        }
                    }

                    if (!isLoggedIn) {
                        item(key = "discover_login_prompt") {
                            ElevatedCard(
                                onClick = onRequireLogin,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "扫码登录解锁专属推荐与收藏",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "同步微信 / QQ 音乐资产与高品质歌曲",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    FilledTonalButton(onClick = onRequireLogin) {
                                        Text("去登录")
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
    }

    if (showHistorySheet) {
        DailyRecommendHistoryBottomSheet(
            dates = historyDates,
            selectedDate = selectedHistoryDate,
            isLoading = isHistoryLoading,
            onSelectToday = {
                historyJob?.cancel()
                refreshJob?.cancel()
                selectedHistoryDate = null
                showHistorySheet = false
            },
            onSelectDate = { date ->
                showHistorySheet = false
                loadHistory(date)
            },
            onDismiss = { showHistorySheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DailyRecommendHistoryBottomSheet(
    dates: List<DailyRecommendHistoryDate>,
    selectedDate: DailyRecommendHistoryDate?,
    isLoading: Boolean,
    onSelectToday: () -> Unit,
    onSelectDate: (DailyRecommendHistoryDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "每日 30 首 · 往期回顾",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (selectedDate != null) {
                    TextButton(onClick = onSelectToday) {
                        Text("回到今天")
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            when {
                isLoading && dates.isEmpty() -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                }

                dates.isEmpty() -> {
                    Text(
                        text = "暂无可回顾的往期推荐记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }

                else -> {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = selectedDate == null,
                            onClick = onSelectToday,
                            label = { Text("今天") },
                        )
                        dates.forEach { item ->
                            val isSelected =
                                selectedDate != null &&
                                    selectedDate.year == item.year &&
                                    selectedDate.month == item.month &&
                                    selectedDate.day == item.day
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectDate(item) },
                                label = { Text(item.fullDateLabel) },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
