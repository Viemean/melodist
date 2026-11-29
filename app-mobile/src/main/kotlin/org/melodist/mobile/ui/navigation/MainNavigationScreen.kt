package org.melodist.mobile.ui.navigation

import android.content.res.Configuration
import android.util.Log
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.refreshCurrentUserProfile
import org.melodist.data.update.UpdateChecker
import org.melodist.data.update.UpdateResult
import org.melodist.mobile.BuildConfig
import org.melodist.mobile.ui.acr.AcrPillBar
import org.melodist.mobile.ui.acr.AcrRecognitionController
import org.melodist.mobile.ui.acr.AcrResultCard
import org.melodist.mobile.ui.acr.MobileAcrUiState
import org.melodist.mobile.ui.acr.MobileAcrViewModel
import org.melodist.mobile.ui.album.AlbumDetailScreen
import org.melodist.mobile.ui.album.FavoriteAlbumsScreen
import org.melodist.mobile.ui.artist.ArtistDetailScreen
import org.melodist.mobile.ui.auth.MobileLoginDialog
import org.melodist.mobile.ui.components.RotatingCardCoordinator
import org.melodist.mobile.ui.connect.RemoteControlMobileScreen
import org.melodist.mobile.ui.discover.DiscoverScreen
import org.melodist.mobile.ui.download.DownloadMobileScreen
import org.melodist.mobile.ui.library.LibraryScreen
import org.melodist.mobile.ui.local.LocalMusicMobileScreen
import org.melodist.mobile.ui.navigation.AppNavigationController
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.mobile.ui.navigation.ScreenDestination
import org.melodist.mobile.ui.player.PlayerContainer
import org.melodist.mobile.ui.player.PlayerQueueBottomSheet
import org.melodist.mobile.ui.playlist.PlaylistDetailScreen
import org.melodist.mobile.ui.recent.RecentAlbumsScreen
import org.melodist.mobile.ui.recent.RecentPlaybackScreen
import org.melodist.mobile.ui.recent.RecentPlaylistsScreen
import org.melodist.mobile.ui.search.SearchScreen
import org.melodist.mobile.ui.search.SearchScreenState
import org.melodist.mobile.ui.settings.MobileSettingsScreen
import org.melodist.mobile.ui.stats.ListeningStatsScreen
import org.melodist.mobile.ui.webdav.WebDavMobileScreen
import org.melodist.model.Playlist
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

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

private sealed interface AppScreen {
    val depth: Int
    val saveableKey: String

    data object Home : AppScreen {
        override val depth: Int = 0
        override val saveableKey: String = "screen_home"
    }

    data object Search : AppScreen {
        override val depth: Int = 1
        override val saveableKey: String = "screen_search"
    }

    data class Detail(
        val destination: ScreenDestination,
        override val depth: Int,
    ) : AppScreen {
        override val saveableKey: String
            get() = "screen_detail_${depth}_$destination"
    }
}

data class MobileAcrSuccessData(
    val song: Song,
    val offsetSeconds: Double,
    val anchorRealtimeMs: Long,
    val durationText: String,
)

private const val MAX_BACK_DEPTH = 3

@Composable
fun MainNavigationScreen(modifier: Modifier = Modifier) {
    val saveableStateHolder = rememberSaveableStateHolder()
    val screenStack = remember { mutableStateListOf<ScreenDestination>() }
    var isSearching by remember { mutableStateOf(false) }

    fun cleanupDestinationState(destination: ScreenDestination) {
        when (destination) {
            is ScreenDestination.PlaylistDetail -> {
                RotatingCardCoordinator.removeLazyListState("playlist_${destination.playlist.dirId}_${destination.playlist.tid}")
            }

            is ScreenDestination.AlbumDetail -> {
                RotatingCardCoordinator.removeLazyListState("album_${destination.albumMid}")
            }

            else -> {}
        }
    }

    fun pushDestination(
        destination: ScreenDestination,
        clearStack: Boolean,
    ) {
        val baseDepth = if (isSearching) 1 else 0
        if (clearStack) {
            isSearching = false
            screenStack.forEachIndexed { index, dest ->
                saveableStateHolder.removeState("screen_detail_${baseDepth + index + 1}_$dest")
                cleanupDestinationState(dest)
            }
            screenStack.clear()
            screenStack.add(destination)
        } else {
            while (screenStack.size >= MAX_BACK_DEPTH) {
                val removed = screenStack.removeAt(0)
                saveableStateHolder.removeState("screen_detail_${baseDepth + 1}_$removed")
                cleanupDestinationState(removed)
            }
            screenStack.add(destination)
        }
    }

    val navController =
        remember {
            object : AppNavigationController {
                override fun navigateToPlaylist(
                    playlist: Playlist,
                    clearStack: Boolean,
                ) {
                    pushDestination(ScreenDestination.PlaylistDetail(playlist), clearStack)
                }

                override fun navigateToArtist(
                    artistMid: String,
                    artistName: String,
                    clearStack: Boolean,
                ) {
                    pushDestination(ScreenDestination.ArtistDetail(artistMid, artistName), clearStack)
                }

                override fun navigateToAlbum(
                    albumMid: String,
                    albumName: String,
                    clearStack: Boolean,
                ) {
                    pushDestination(ScreenDestination.AlbumDetail(albumMid, albumName), clearStack)
                }

                override fun navigateToFavoriteAlbums(clearStack: Boolean) {
                    pushDestination(ScreenDestination.FavoriteAlbums, clearStack)
                }

                override fun navigateToRecentAlbums(clearStack: Boolean) {
                    pushDestination(ScreenDestination.RecentAlbums, clearStack)
                }

                override fun navigateToRecentPlaylists(clearStack: Boolean) {
                    pushDestination(ScreenDestination.RecentPlaylists, clearStack)
                }

                override fun navigateBack(): Boolean =
                    if (screenStack.isNotEmpty()) {
                        val poppedIndex = screenStack.size - 1
                        val popped = screenStack.removeAt(poppedIndex)
                        val baseDepth = if (isSearching) 1 else 0
                        saveableStateHolder.removeState("screen_detail_${baseDepth + poppedIndex + 1}_$popped")
                        cleanupDestinationState(popped)
                        true
                    } else if (isSearching) {
                        isSearching = false
                        true
                    } else {
                        false
                    }

                override val currentDestination: ScreenDestination?
                    get() = screenStack.lastOrNull()
            }
        }

    val pagerState =
        rememberPagerState(
            initialPage = 0,
            pageCount = { HomeFilter.entries.size },
        )
    val coroutineScope = rememberCoroutineScope()
    val chipScrollState = rememberScrollState()

    var showLoginDialog by remember { mutableStateOf(false) }
    var isFullPlayerExpanded by remember { mutableStateOf(false) }
    var showSettingsScreen by remember { mutableStateOf(false) }
    var newVersionDialogResult by remember { mutableStateOf<UpdateResult.NewVersion?>(null) }

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(Unit) {
        // 延迟执行初始化任务
        delay(2500)
        withContext(Dispatchers.IO) {
            val targetKw = if (context.packageName == "com.tencent.qqmusic") "originos" else "mobile"
            val result =
                UpdateChecker.checkUpdateDaily(
                    context = context,
                    currentVersion = BuildConfig.MELODIST_VERSION_NAME,
                    targetKeyword = targetKw,
                    force = false,
                )
            if (result is UpdateResult.NewVersion) {
                withContext(Dispatchers.Main) {
                    newVersionDialogResult = result
                }
            }
        }
    }

    // ACR 识曲 ViewModel
    val acrViewModel = remember { MobileAcrViewModel() }
    val acrUiState by acrViewModel.uiState.collectAsState()
    // 搜索状态持有者（跨详情页导航保留搜索关键词与滚动位置）
    val searchScreenState = remember { SearchScreenState() }
    // 识曲结果缓存
    var acrSuccessData by remember { mutableStateOf<MobileAcrSuccessData?>(null) }
    // 识别成功卡片展示状态
    var showAcrResultCard by remember { mutableStateOf(false) }
    var isAcrCardInteracting by remember { mutableStateOf(false) }
    // 是否正在挂载无 UI 识别控制器
    var isAcrControllerActive by remember { mutableStateOf(false) }

    val isLoggedIn = UserSession.isLoggedIn

    LaunchedEffect(isLoggedIn) {
        if (isLoggedIn) {
            withContext(Dispatchers.IO) {
                try {
                    MusicApiService().refreshCurrentUserProfile()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("HomeFilter", "Operation failed", e)
                }
            }
        }
    }

    // 识别结果处理
    LaunchedEffect(acrUiState) {
        val state = acrUiState
        when (state) {
            is MobileAcrUiState.Success -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                isAcrControllerActive = false
                val durationSec = state.matchDurationSeconds
                val durationText =
                    if (durationSec <= 0.1f) {
                        "3秒识别成功"
                    } else {
                        val secText = "%.1f".format(Locale.CHINA, durationSec).removeSuffix(".0")
                        "${secText}秒识别成功"
                    }
                acrSuccessData =
                    MobileAcrSuccessData(
                        song = state.song,
                        offsetSeconds = state.offsetSeconds,
                        anchorRealtimeMs = state.anchorRealtimeMs,
                        durationText = durationText,
                    )
            }

            is MobileAcrUiState.Failed -> {
                isAcrControllerActive = false
                showAcrResultCard = false
                isAcrCardInteracting = false
                delay(2000L)
                acrViewModel.reset()
            }

            else -> {}
        }
    }

    // 结果卡片定时收起
    LaunchedEffect(acrSuccessData, isAcrCardInteracting) {
        if (acrSuccessData != null) {
            showAcrResultCard = true
            if (!isAcrCardInteracting) {
                delay(8000L)
                showAcrResultCard = false
            }
        } else {
            showAcrResultCard = false
        }
    }

    val pageBackAnimatable = remember { Animatable(0f) }
    var isPageBackActive by remember { mutableStateOf(false) }
    var isPredictiveBackCommit by remember { mutableStateOf(false) }
    var backSwipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val settingsBackAnimatable = remember { Animatable(0f) }
    var isSettingsPredictiveBackCommit by remember { mutableStateOf(false) }

    LaunchedEffect(showSettingsScreen) {
        if (!showSettingsScreen && isSettingsPredictiveBackCommit) {
            isSettingsPredictiveBackCommit = false
            settingsBackAnimatable.snapTo(0f)
        }
    }

    PredictiveBackHandler(enabled = showSettingsScreen) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                val dragRatio = FastOutSlowInEasing.transform(backEvent.progress) * 0.38f
                settingsBackAnimatable.snapTo(dragRatio)
            }
            isSettingsPredictiveBackCommit = true
            settingsBackAnimatable.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            showSettingsScreen = false
        } catch (_: CancellationException) {
            isSettingsPredictiveBackCommit = false
            settingsBackAnimatable.animateTo(0f, spring(dampingRatio = Spring.DampingRatioLowBouncy))
        }
    }

    BackHandler(enabled = !showSettingsScreen && acrSuccessData != null) {
        acrSuccessData = null
        showAcrResultCard = false
        acrViewModel.reset()
    }

    PredictiveBackHandler(
        enabled = !showSettingsScreen && acrSuccessData == null && (screenStack.isNotEmpty() || isSearching),
    ) { progressFlow ->
        try {
            isPageBackActive = true
            progressFlow.collect { backEvent ->
                val dragRatio = FastOutSlowInEasing.transform(backEvent.progress) * 0.60f
                pageBackAnimatable.snapTo(dragRatio)
                backSwipeEdge = backEvent.swipeEdge
            }
            isPredictiveBackCommit = true
            pageBackAnimatable.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            navController.navigateBack()
        } catch (_: CancellationException) {
            isPredictiveBackCommit = false
            pageBackAnimatable.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
        } finally {
            pageBackAnimatable.snapTo(0f)
            isPageBackActive = false
        }
    }

    val activeScreen: AppScreen =
        when {
            screenStack.isNotEmpty() -> {
                val baseDepth = if (isSearching) 1 else 0
                AppScreen.Detail(
                    destination = screenStack.last(),
                    depth = baseDepth + screenStack.size,
                )
            }

            isSearching -> {
                AppScreen.Search
            }

            else -> {
                AppScreen.Home
            }
        }

    val previousScreen: AppScreen? =
        when {
            screenStack.size > 1 -> {
                val baseDepth = if (isSearching) 1 else 0
                AppScreen.Detail(
                    destination = screenStack[screenStack.size - 2],
                    depth = baseDepth + screenStack.size - 1,
                )
            }

            screenStack.size == 1 -> {
                if (isSearching) AppScreen.Search else AppScreen.Home
            }

            isSearching -> {
                AppScreen.Home
            }

            else -> {
                null
            }
        }

    LaunchedEffect(activeScreen) {
        if (isPredictiveBackCommit) {
            isPredictiveBackCommit = false
        }
    }

    CompositionLocalProvider(LocalAppNavigation provides navController) {
        Box(modifier = modifier.fillMaxSize()) {
            PlayerContainer(
                modifier = Modifier.fillMaxSize(),
                isFullPlayerExpanded = isFullPlayerExpanded,
                onFullPlayerExpandChange = { isFullPlayerExpanded = it },
            ) { innerPadding ->
                Box(modifier = Modifier.fillMaxSize()) {
                    // 预测返回手势底层预览
                    if (isPageBackActive && previousScreen != null) {
                        val progress = pageBackAnimatable.value
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        translationX = -size.width * 0.28f * (1f - progress)
                                        alpha = 1f
                                    },
                        ) {
                            RenderAppScreen(
                                screen = previousScreen,
                                innerPadding = innerPadding,
                                navController = navController,
                                onSearchClick = {
                                    searchScreenState.focusAndSelectOnEntry = true
                                    isSearching = true
                                },
                                onBackFromSearch = {
                                    isSearching = false
                                    searchScreenState.reset()
                                },
                                searchState = searchScreenState,
                                onOpenSettings = { showSettingsScreen = true },
                                onOpenLogin = { showLoginDialog = true },
                                onOpenPlayer = { isFullPlayerExpanded = true },
                                acrViewModel = acrViewModel,
                                acrUiState = acrUiState,
                                acrSuccessData = acrSuccessData,
                                onActivateAcr = { isAcrControllerActive = true },
                                onCancelAcr = {
                                    isAcrControllerActive = false
                                    acrViewModel.reset()
                                },
                                onCloseAcr = {
                                    acrSuccessData = null
                                    showAcrResultCard = false
                                    isAcrCardInteracting = false
                                    acrViewModel.reset()
                                },
                                onExpandAcr = {
                                    val data = acrSuccessData
                                    if (data != null) {
                                        val elapsedRealtimeMs = android.os.SystemClock.elapsedRealtime() - data.anchorRealtimeMs
                                        val prepLatencyMs = 850L
                                        val seekMs =
                                            ((data.offsetSeconds * 1000).toLong() + elapsedRealtimeMs + prepLatencyMs)
                                                .coerceAtLeast(0L)
                                        PlaybackManager.insertAndPlay(
                                            song = data.song,
                                            seekToMs = seekMs,
                                        )
                                        showAcrResultCard = false
                                    }
                                    isFullPlayerExpanded = true
                                },
                                onPlayAcrCard = {
                                    val data = acrSuccessData
                                    if (data != null) {
                                        val elapsedRealtimeMs = android.os.SystemClock.elapsedRealtime() - data.anchorRealtimeMs
                                        val prepLatencyMs = 850L
                                        val seekMs =
                                            ((data.offsetSeconds * 1000).toLong() + elapsedRealtimeMs + prepLatencyMs)
                                                .coerceAtLeast(0L)
                                        PlaybackManager.insertAndPlay(
                                            song = data.song,
                                            seekToMs = seekMs,
                                        )
                                        showAcrResultCard = false
                                    }
                                },
                                onCollapseAcrCard = { showAcrResultCard = false },
                                onAcrCardInteractionChange = { isAcrCardInteracting = it },
                                showAcrResultCard = showAcrResultCard,
                                pagerState = pagerState,
                                chipScrollState = chipScrollState,
                                coroutineScope = coroutineScope,
                            )
                            if (progress < 1f) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.22f * (1f - progress))),
                                )
                            }
                        }
                    }

                    // 顶层页面跟随手势向右视差滑开
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val progress = pageBackAnimatable.value
                                    if (isPageBackActive && progress > 0f) {
                                        translationX = size.width * progress
                                        val cornerFactor = (progress / 0.60f).coerceIn(0f, 1f)
                                        shape = RoundedCornerShape((cornerFactor * 24).dp)
                                        clip = true
                                        shadowElevation = (cornerFactor * 16).dp.toPx()
                                    }
                                }.background(MaterialTheme.colorScheme.background),
                    ) {
                        AnimatedContent(
                            targetState = activeScreen,
                            transitionSpec = {
                                if (isPredictiveBackCommit) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    val isForward = targetState.depth >= initialState.depth
                                    if (isForward) {
                                        (
                                            slideInHorizontally(
                                                initialOffsetX = { fullWidth -> fullWidth },
                                                animationSpec = tween(300, easing = FastOutSlowInEasing),
                                            ) + fadeIn(animationSpec = tween(300, easing = FastOutSlowInEasing))
                                        ) togetherWith
                                            (
                                                slideOutHorizontally(
                                                    targetOffsetX = { fullWidth -> -fullWidth / 3 },
                                                    animationSpec = tween(300, easing = FastOutSlowInEasing),
                                                ) + fadeOut(animationSpec = tween(200, easing = FastOutSlowInEasing))
                                            )
                                    } else {
                                        (
                                            slideInHorizontally(
                                                initialOffsetX = { fullWidth -> -fullWidth / 3 },
                                                animationSpec = tween(300, easing = FastOutSlowInEasing),
                                            ) + fadeIn(animationSpec = tween(300, easing = FastOutSlowInEasing))
                                        ) togetherWith
                                            (
                                                slideOutHorizontally(
                                                    targetOffsetX = { fullWidth -> fullWidth },
                                                    animationSpec = tween(300, easing = FastOutSlowInEasing),
                                                ) + fadeOut(animationSpec = tween(200, easing = FastOutSlowInEasing))
                                            )
                                    }
                                }
                            },
                            label = "main_screen_transition",
                            modifier = Modifier.fillMaxSize(),
                        ) { targetScreen ->
                            saveableStateHolder.SaveableStateProvider(key = targetScreen.saveableKey) {
                                RenderAppScreen(
                                    screen = targetScreen,
                                    innerPadding = innerPadding,
                                    navController = navController,
                                    onSearchClick = {
                                        searchScreenState.focusAndSelectOnEntry = true
                                        isSearching = true
                                    },
                                    onBackFromSearch = {
                                        isSearching = false
                                        searchScreenState.reset()
                                    },
                                    searchState = searchScreenState,
                                    onOpenSettings = { showSettingsScreen = true },
                                    onOpenLogin = { showLoginDialog = true },
                                    onOpenPlayer = { isFullPlayerExpanded = true },
                                    acrViewModel = acrViewModel,
                                    acrUiState = acrUiState,
                                    acrSuccessData = acrSuccessData,
                                    onActivateAcr = { isAcrControllerActive = true },
                                    onCancelAcr = {
                                        isAcrControllerActive = false
                                        acrViewModel.reset()
                                    },
                                    onCloseAcr = {
                                        acrSuccessData = null
                                        showAcrResultCard = false
                                        isAcrCardInteracting = false
                                        acrViewModel.reset()
                                    },
                                    onExpandAcr = {
                                        val data = acrSuccessData
                                        if (data != null) {
                                            val elapsedRealtimeMs = android.os.SystemClock.elapsedRealtime() - data.anchorRealtimeMs
                                            val prepLatencyMs = 850L
                                            val seekMs =
                                                ((data.offsetSeconds * 1000).toLong() + elapsedRealtimeMs + prepLatencyMs)
                                                    .coerceAtLeast(0L)
                                            PlaybackManager.insertAndPlay(
                                                song = data.song,
                                                seekToMs = seekMs,
                                            )
                                            showAcrResultCard = false
                                        }
                                        isFullPlayerExpanded = true
                                    },
                                    onPlayAcrCard = {
                                        val data = acrSuccessData
                                        if (data != null) {
                                            val elapsedRealtimeMs = android.os.SystemClock.elapsedRealtime() - data.anchorRealtimeMs
                                            val prepLatencyMs = 850L
                                            val seekMs =
                                                ((data.offsetSeconds * 1000).toLong() + elapsedRealtimeMs + prepLatencyMs)
                                                    .coerceAtLeast(0L)
                                            PlaybackManager.insertAndPlay(
                                                song = data.song,
                                                seekToMs = seekMs,
                                            )
                                            showAcrResultCard = false
                                        }
                                    },
                                    onCollapseAcrCard = { showAcrResultCard = false },
                                    onAcrCardInteractionChange = { isAcrCardInteracting = it },
                                    showAcrResultCard = showAcrResultCard,
                                    pagerState = pagerState,
                                    chipScrollState = chipScrollState,
                                    coroutineScope = coroutineScope,
                                )
                            }
                        }
                    }
                }
            }

            if (showLoginDialog) {
                MobileLoginDialog(
                    onDismissRequest = { showLoginDialog = false },
                    onLoginSuccess = { showLoginDialog = false },
                )
            }

            newVersionDialogResult?.let { newVersion ->
                org.melodist.mobile.ui.components.NewVersionDialog(
                    newVersion = newVersion,
                    onDismissRequest = { newVersionDialogResult = null },
                )
            }

            val requestOpenQueue by PlaybackManager.showQueueSheetFlow.collectAsState()
            if (requestOpenQueue && !isFullPlayerExpanded) {
                PlayerQueueBottomSheet(
                    onDismissRequest = { PlaybackManager.consumeOpenQueueSheet() },
                )
            }

            // 识曲控制器
            if (isAcrControllerActive) {
                AcrRecognitionController(
                    viewModel = acrViewModel,
                    onDismiss = { isAcrControllerActive = false },
                )
            }

            AnimatedVisibility(
                visible = showSettingsScreen,
                enter =
                    slideInVertically(
                        initialOffsetY = { it },
                        animationSpec = tween(300, easing = FastOutSlowInEasing),
                    ),
                exit =
                    if (isSettingsPredictiveBackCommit) {
                        ExitTransition.None
                    } else {
                        slideOutVertically(
                            targetOffsetY = { it },
                            animationSpec = tween(250, easing = FastOutSlowInEasing),
                        )
                    },
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val progress = settingsBackAnimatable.value
                            if (progress > 0f) {
                                translationY = size.height * progress
                            }
                        },
            ) {
                MobileSettingsScreen(
                    onBack = { showSettingsScreen = false },
                    onOpenLogin = { showLoginDialog = true },
                )
            }
        }
    }
}

@Composable
private fun RenderAppScreen(
    screen: AppScreen,
    innerPadding: PaddingValues,
    navController: AppNavigationController,
    onSearchClick: () -> Unit,
    onBackFromSearch: () -> Unit,
    searchState: SearchScreenState,
    onOpenSettings: () -> Unit,
    onOpenLogin: () -> Unit,
    onOpenPlayer: () -> Unit,
    acrViewModel: MobileAcrViewModel,
    acrUiState: MobileAcrUiState,
    acrSuccessData: MobileAcrSuccessData?,
    onActivateAcr: () -> Unit,
    onCancelAcr: () -> Unit,
    onCloseAcr: () -> Unit,
    onExpandAcr: () -> Unit,
    onPlayAcrCard: () -> Unit,
    onCollapseAcrCard: () -> Unit,
    onAcrCardInteractionChange: (Boolean) -> Unit,
    showAcrResultCard: Boolean,
    pagerState: androidx.compose.foundation.pager.PagerState,
    chipScrollState: androidx.compose.foundation.ScrollState,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        when (screen) {
            is AppScreen.Home -> {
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
                                    if (kotlin.math.abs(available.y) > kotlin.math.abs(available.x) * 1.5f) {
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
                                animationSpec = tween(220, easing = FastOutSlowInEasing),
                            ) + fadeIn(animationSpec = tween(180)),
                        exit =
                            shrinkVertically(
                                animationSpec = tween(200, easing = FastOutSlowInEasing),
                            ) + fadeOut(animationSpec = tween(150)),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val isAcrActive =
                                    acrUiState is MobileAcrUiState.Listening ||
                                        acrSuccessData != null

                                AnimatedContent(
                                    targetState = isAcrActive,
                                    transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) },
                                    label = "search_bar_morph",
                                    modifier = if (isAcrActive) Modifier else Modifier.weight(1f),
                                ) { acrActive ->
                                    if (acrActive) {
                                        Surface(
                                            onClick = onSearchClick,
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier.size(44.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Search,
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
                                                androidx.compose.foundation.BorderStroke(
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
                                                    imageVector = Icons.Rounded.Search,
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

                                AnimatedContent(
                                    targetState = isAcrActive,
                                    transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) },
                                    label = "acr_button_morph",
                                    modifier = if (isAcrActive) Modifier.weight(1f) else Modifier,
                                ) { acrActive ->
                                    if (acrActive) {
                                        val pillUiState =
                                            if (acrSuccessData != null) {
                                                MobileAcrUiState.Success(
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
                                            showBriefSuccess = showAcrResultCard,
                                            briefSuccessText = acrSuccessData?.durationText ?: "识别成功",
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    } else {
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
                                                imageVector = Icons.Rounded.GraphicEq,
                                                contentDescription = "听歌识曲",
                                                modifier = Modifier.size(22.dp),
                                            )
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
                                        imageVector = Icons.Rounded.Settings,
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
                                        animationSpec = tween(380, easing = FastOutSlowInEasing),
                                    ) +
                                        scaleIn(
                                            initialScale = 0.88f,
                                            transformOrigin = TransformOrigin(0.5f, 0f),
                                            animationSpec = tween(380, easing = FastOutSlowInEasing),
                                        ) + fadeIn(tween(280)),
                                exit =
                                    slideOutVertically(
                                        targetOffsetY = { -it },
                                        animationSpec = tween(380, easing = FastOutSlowInEasing),
                                    ) +
                                        scaleOut(
                                            targetScale = 0.88f,
                                            transformOrigin = TransformOrigin(0.5f, 0f),
                                            animationSpec = tween(380, easing = FastOutSlowInEasing),
                                        ) + fadeOut(tween(240)),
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
                        when (HomeFilter.entries[page]) {
                            HomeFilter.Discover -> {
                                DiscoverScreen(
                                    contentPadding = innerPadding,
                                    onRequireLogin = onOpenLogin,
                                    onOpenPlayer = onOpenPlayer,
                                )
                            }

                            HomeFilter.Library -> {
                                LibraryScreen(
                                    contentPadding = innerPadding,
                                    onOpenPlaylist = { playlist -> navController.navigateToPlaylist(playlist) },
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

            is AppScreen.Search -> {
                SearchScreen(
                    contentPadding = innerPadding,
                    onBack = onBackFromSearch,
                    searchState = searchState,
                    onOpenPlayer = onOpenPlayer,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                )
            }

            is AppScreen.Detail -> {
                when (val currentScreen = screen.destination) {
                    is ScreenDestination.PlaylistDetail -> {
                        PlaylistDetailScreen(
                            playlist = currentScreen.playlist,
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                        )
                    }

                    is ScreenDestination.ArtistDetail -> {
                        ArtistDetailScreen(
                            artistMid = currentScreen.artistMid,
                            artistName = currentScreen.artistName,
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                        )
                    }

                    is ScreenDestination.AlbumDetail -> {
                        AlbumDetailScreen(
                            albumMid = currentScreen.albumMid,
                            albumName = currentScreen.albumName,
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                        )
                    }

                    is ScreenDestination.FavoriteAlbums -> {
                        FavoriteAlbumsScreen(
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                            onAlbumClick = { album ->
                                navController.navigateToAlbum(album.mid, album.name)
                            },
                        )
                    }

                    is ScreenDestination.RecentAlbums -> {
                        RecentAlbumsScreen(
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                            onAlbumClick = { albumMid, albumName ->
                                navController.navigateToAlbum(albumMid, albumName)
                            },
                        )
                    }

                    is ScreenDestination.RecentPlaylists -> {
                        RecentPlaylistsScreen(
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                            onPlaylistClick = { playlist ->
                                navController.navigateToPlaylist(playlist)
                            },
                        )
                    }
                }
            }
        }
    }
}
