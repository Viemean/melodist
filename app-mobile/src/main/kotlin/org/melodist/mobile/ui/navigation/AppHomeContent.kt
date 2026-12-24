package org.melodist.mobile.ui.navigation

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.melodist.mobile.ui.acr.AcrMobileUiState
import org.melodist.mobile.ui.acr.AcrPillBar
import org.melodist.mobile.ui.acr.AcrResultCard
import org.melodist.mobile.ui.connect.RemoteControlMobileScreen
import org.melodist.mobile.ui.discover.DiscoverScreen
import org.melodist.mobile.ui.download.DownloadMobileScreen
import org.melodist.mobile.ui.library.LibraryScreen
import org.melodist.mobile.ui.local.LocalMusicMobileScreen
import org.melodist.mobile.ui.recent.RecentPlaybackScreen
import org.melodist.mobile.ui.stats.ListeningStatsScreen
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.mobile.ui.webdav.WebDavMobileScreen
import org.melodist.playback.PlaybackManager
import kotlin.math.abs
import kotlin.math.roundToInt
import org.melodist.core.ui.R as CoreUiR

enum class HomeFilter(
    val title: String,
) {
    Discover("每日推荐"),
    Library("我的收藏"),
    Recent("最近播放"),
    Stats("听歌足迹"),
    Download("下载管理"),
    WebDav("WebDAV"),
    Local("本地音乐"),
    Remote("远程控制"),
}

@Composable
internal fun AppHomeContent(
    innerPadding: PaddingValues,
    navController: AppNavigationController,
    onSearchClick: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogin: () -> Unit,
    onOpenPlayer: () -> Unit,
    acrUiState: AcrMobileUiState,
    acrElapsedSecondsFlow: StateFlow<Float>? = null,
    acrSuccessData: MobileAcrSuccessData?,
    onActivateAcr: () -> Unit,
    onCancelAcr: () -> Unit,
    onCloseAcr: () -> Unit,
    onExpandAcr: () -> Unit,
    onPlayAcrCard: () -> Unit,
    onCollapseAcrCard: () -> Unit,
    onAcrCardInteractionChange: (Boolean) -> Unit,
    showAcrResultCard: Boolean,
    listenTogetherInvite: org.melodist.mobile.notification.IncomingListenTogetherInvite? = null,
    showListenTogetherPill: Boolean = false,
    showListenTogetherCard: Boolean = false,
    onJoinListenTogether: () -> Unit = {},
    onPrepareJoinListenTogether: () -> Unit = {},
    onCloseListenTogether: () -> Unit = {},
    onCollapseListenTogetherCard: () -> Unit = {},
    onListenTogetherCardInteractionChange: (Boolean) -> Unit = {},
    pagerState: PagerState,
    chipScrollState: ScrollState,
    coroutineScope: CoroutineScope,
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    var isTabVisible by rememberSaveable { mutableStateOf(true) }
    val chipCenters = remember { mutableStateMapOf<Int, Float>() }
    var chipViewportWidthPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(pagerState, chipViewportWidthPx, chipCenters.size) {
        snapshotFlow {
            pagerState.currentPage + pagerState.currentPageOffsetFraction
        }.collect { pageProgress ->
            if (chipCenters.isEmpty() || chipViewportWidthPx <= 0) return@collect

            val pageCount = HomeFilter.entries.size
            val baseIndex = pageProgress.toInt().coerceIn(0, pageCount - 1)
            val fraction = pageProgress - baseIndex
            val nextIndex = (baseIndex + 1).coerceIn(0, pageCount - 1)

            val currentCenter = chipCenters[baseIndex] ?: return@collect
            val nextCenter = chipCenters[nextIndex] ?: currentCenter
            val interpolatedCenter = currentCenter + (nextCenter - currentCenter) * fraction

            val targetScroll =
                (interpolatedCenter - chipViewportWidthPx / 2f).coerceIn(
                    0f,
                    chipScrollState.maxValue.toFloat(),
                )
            chipScrollState.scrollTo(targetScroll.roundToInt())
        }
    }

    LaunchedEffect(isLandscape) {
        if (!isLandscape) {
            isTabVisible = true
        }
    }

    val homeNestedScrollConnection =
        remember(isLandscape) {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (isLandscape) {
                        // 垂直滑动手势判定
                        if (abs(available.y) > abs(available.x) * 1.5f) {
                            if (available.y < -12f) {
                                isTabVisible = false
                            } else if (available.y > 12f) {
                                isTabVisible = true
                            }
                        }
                    }
                    return Offset.Zero
                }
            }
        }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .nestedScroll(homeNestedScrollConnection),
    ) {
        AnimatedVisibility(
            visible = !isLandscape || isTabVisible,
            enter =
                expandVertically(
                    animationSpec = AppMotion.containerEnterSpec(),
                ) + fadeIn(animationSpec = AppMotion.containerEnterSpec()),
            exit =
                shrinkVertically(
                    animationSpec = AppMotion.containerExitSpec(),
                ) + fadeOut(animationSpec = AppMotion.containerExitSpec()),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                val isAcrActive =
                    acrUiState is AcrMobileUiState.Listening ||
                        acrSuccessData != null
                val isListenTogetherPillActive =
                    !isAcrActive && showListenTogetherPill && listenTogetherInvite != null
                val isTopPillActive = isAcrActive || isListenTogetherPillActive

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AnimatedContent(
                        targetState = isTopPillActive,
                        transitionSpec = { fadeIn(AppMotion.containerEnterSpec()) togetherWith fadeOut(AppMotion.containerExitSpec()) },
                        label = "search_bar_morph",
                        modifier = if (isTopPillActive) Modifier else Modifier.weight(1f),
                    ) { pillActive ->
                        if (pillActive) {
                            Surface(
                                onClick = onSearchClick,
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.size(44.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_search),
                                        contentDescription = "搜索",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        } else {
                            Surface(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .clip(RoundedCornerShape(22.dp))
                                        .clickable { onSearchClick() },
                                shape = RoundedCornerShape(22.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border =
                                    BorderStroke(
                                        0.5.dp,
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    ),
                            ) {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_search),
                                        contentDescription = "搜索",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "搜索歌曲、歌手或专辑...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                    )
                                }
                            }
                        }
                    }

                    val topPillMode =
                        when {
                            isAcrActive -> 1
                            isListenTogetherPillActive -> 2
                            else -> 0
                        }
                    AnimatedContent(
                        targetState = topPillMode,
                        transitionSpec = { fadeIn(AppMotion.containerEnterSpec()) togetherWith fadeOut(AppMotion.containerExitSpec()) },
                        label = "acr_button_morph",
                        modifier = if (isTopPillActive) Modifier.weight(1f) else Modifier,
                    ) { pillMode ->
                        when (pillMode) {
                            1 -> {
                                val pillUiState =
                                    if (acrSuccessData != null) {
                                        AcrMobileUiState.Success(
                                            song = acrSuccessData.song,
                                            offsetSeconds = acrSuccessData.offsetSeconds,
                                            anchorRealtimeMs = acrSuccessData.anchorRealtimeMs,
                                        )
                                    } else {
                                        acrUiState
                                    }
                                AcrPillBar(
                                    uiState = pillUiState,
                                    onCancel = onCancelAcr,
                                    onExpand = onExpandAcr,
                                    onClose = onCloseAcr,
                                    elapsedSecondsFlow = acrElapsedSecondsFlow,
                                    showBriefSuccess = showAcrResultCard,
                                    briefSuccessText = acrSuccessData?.durationText ?: "识别成功",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            2 -> {
                                listenTogetherInvite?.let { invite ->
                                    org.melodist.mobile.ui.components.ListenTogetherInvitePillBar(
                                        invite = invite,
                                        showBriefInvite = showListenTogetherCard,
                                        onJoin = onJoinListenTogether,
                                        onClose = onCloseListenTogether,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            else -> {
                                FilledTonalIconButton(
                                    onClick = onActivateAcr,
                                    modifier = Modifier.size(44.dp),
                                    colors =
                                        IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            contentColor = MaterialTheme.colorScheme.primary,
                                        ),
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_graphic_eq),
                                        contentDescription = "听歌识曲",
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                        }
                    }

                    FilledTonalIconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(44.dp),
                        colors =
                            IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_settings),
                            contentDescription = "设置",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                // 识曲成功结果卡片
                AnimatedVisibility(
                    visible = showAcrResultCard && acrSuccessData != null,
                    enter =
                        slideInVertically(
                            initialOffsetY = { -it },
                            animationSpec = AppMotion.pageSlideSpec(),
                        ) +
                            scaleIn(
                                initialScale = 0.88f,
                                transformOrigin = TransformOrigin(0.5f, 0f),
                                animationSpec = AppMotion.pageSlideSpec(),
                            ) + fadeIn(AppMotion.pageFadeInSpec()),
                    exit =
                        slideOutVertically(
                            targetOffsetY = { -it },
                            animationSpec = AppMotion.pageSlideSpec(),
                        ) +
                            scaleOut(
                                targetScale = 0.88f,
                                transformOrigin = TransformOrigin(0.5f, 0f),
                                animationSpec = AppMotion.pageSlideSpec(),
                            ) + fadeOut(AppMotion.pageFadeOutSpec()),
                ) {
                    val song = acrSuccessData?.song
                    if (song != null) {
                        val currentPlayingSong by PlaybackManager.currentSong.collectAsState()
                        val isPlaying by PlaybackManager.isPlaying.collectAsState()
                        val isThisSongPlaying = currentPlayingSong?.songMid == song.songMid && isPlaying

                        AcrResultCard(
                            song = song,
                            isPlaying = isThisSongPlaying,
                            onPlayClick = onPlayAcrCard,
                            onCollapse = onCollapseAcrCard,
                            onInteractionStateChange = onAcrCardInteractionChange,
                            onPrepareSong = {
                                val data = acrSuccessData
                                val elapsedRealtimeMs = android.os.SystemClock.elapsedRealtime() - data.anchorRealtimeMs
                                val prepLatencyMs = 850L
                                val seekMs =
                                    ((data.offsetSeconds * 1000).toLong() + elapsedRealtimeMs + prepLatencyMs)
                                        .coerceAtLeast(0L)
                                PlaybackManager.insertAndPlay(
                                    song = data.song,
                                    seekToMs = seekMs,
                                )
                            },
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                }

                // 一起听邀请结果卡片（复用首页顶部槽位，柔和垂直展开）
                AnimatedVisibility(
                    visible = isListenTogetherPillActive && showListenTogetherCard,
                    enter =
                        expandVertically(
                            expandFrom = Alignment.Top,
                            animationSpec = AppMotion.containerEnterSpec(),
                        ) + fadeIn(AppMotion.pageFadeInSpec()),
                    exit =
                        shrinkVertically(
                            shrinkTowards = Alignment.Top,
                            animationSpec = AppMotion.containerExitSpec(),
                        ) + fadeOut(AppMotion.pageFadeOutSpec()),
                ) {
                    listenTogetherInvite?.let { invite ->
                        org.melodist.mobile.ui.components.ListenTogetherInviteBanner(
                            invite = invite,
                            onJoin = onJoinListenTogether,
                            onPrepareJoin = onPrepareJoinListenTogether,
                            onCompleteDragJoin = onCloseListenTogether,
                            onDismiss = onCollapseListenTogetherCard,
                            onInteractionChange = onListenTogetherCardInteractionChange,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                        )
                    }
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .onSizeChanged { chipViewportWidthPx = it.width }
                            .horizontalScroll(chipScrollState)
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeFilter.entries.forEachIndexed { index, filter ->
                        FilterChip(
                            selected = pagerState.currentPage == index,
                            onClick = {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(index)
                                }
                            },
                            label = { Text(filter.title) },
                            shape = RoundedCornerShape(8.dp),
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                            modifier =
                                Modifier.onGloballyPositioned { coordinates ->
                                    val pos = coordinates.positionInParent()
                                    chipCenters[index] = pos.x + coordinates.size.width / 2f
                                },
                        )
                    }
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
        ) { page ->
            val isPageVisible = pagerState.currentPage == page
            when (HomeFilter.entries[page]) {
                HomeFilter.Discover -> {
                    DiscoverScreen(
                        contentPadding = innerPadding,
                        onRequireLogin = onOpenLogin,
                        onOpenPlayer = onOpenPlayer,
                        isPageVisible = isPageVisible,
                    )
                }

                HomeFilter.Library -> {
                    LibraryScreen(
                        contentPadding = innerPadding,
                        onOpenPlaylist = { playlist -> navController.navigateToPlaylist(playlist) },
                        onOpenPlayer = onOpenPlayer,
                        isPageVisible = isPageVisible,
                    )
                }

                HomeFilter.Recent -> {
                    RecentPlaybackScreen(
                        contentPadding = innerPadding,
                    )
                }

                HomeFilter.Stats -> {
                    ListeningStatsScreen(
                        contentPadding = innerPadding,
                        onPlayPlaylist = { songs, startIndex ->
                            if (songs.isNotEmpty()) {
                                PlaybackManager.setPlaylist(songs, startIndex = startIndex)
                            }
                        },
                    )
                }

                HomeFilter.Download -> {
                    DownloadMobileScreen(
                        contentPadding = innerPadding,
                    )
                }

                HomeFilter.WebDav -> {
                    WebDavMobileScreen(
                        contentPadding = innerPadding,
                    )
                }

                HomeFilter.Local -> {
                    LocalMusicMobileScreen(
                        contentPadding = innerPadding,
                    )
                }

                HomeFilter.Remote -> {
                    RemoteControlMobileScreen(
                        contentPadding = innerPadding,
                    )
                }
            }
        }
    }
}
