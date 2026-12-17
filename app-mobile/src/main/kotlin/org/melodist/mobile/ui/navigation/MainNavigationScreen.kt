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
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.refreshCurrentUserProfile
import org.melodist.data.update.UpdateChecker
import org.melodist.data.update.UpdateResult
import org.melodist.mobile.BuildConfig
import org.melodist.mobile.ui.acr.AcrMobileUiState
import org.melodist.mobile.ui.acr.AcrMobileViewModel
import org.melodist.mobile.ui.acr.AcrPillBar
import org.melodist.mobile.ui.acr.AcrRecognitionController
import org.melodist.mobile.ui.acr.AcrResultCard
import org.melodist.mobile.ui.album.AlbumDetailScreen
import org.melodist.mobile.ui.album.FavoriteAlbumsScreen
import org.melodist.mobile.ui.artist.ArtistDetailScreen
import org.melodist.mobile.ui.auth.LoginMobileDialog
import org.melodist.mobile.ui.components.RotatingCardCoordinator
import org.melodist.mobile.ui.connect.RemoteControlMobileScreen
import org.melodist.mobile.ui.discover.DiscoverScreen
import org.melodist.mobile.ui.download.DownloadMobileScreen
import org.melodist.mobile.ui.library.LibraryScreen
import org.melodist.mobile.ui.local.LocalMusicMobileScreen
import org.melodist.mobile.ui.mv.MvPlayerLaunchArgs
import org.melodist.mobile.ui.mv.MvPlayerScreen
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
import org.melodist.mobile.ui.settings.SettingsMobileScreen
import org.melodist.mobile.ui.stats.ListeningStatsScreen
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.mobile.ui.webdav.WebDavMobileScreen
import org.melodist.model.Playlist
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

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
    var restoreMessageCenterDepth by remember { mutableStateOf<Int?>(null) }
    var isPageBackActive by remember { mutableStateOf(false) }
    var pendingReturnToMessageCenter by remember { mutableStateOf(false) }
    var activeMvArgs by remember { mutableStateOf<MvPlayerLaunchArgs?>(null) }
    var renderedMvArgs by remember { mutableStateOf<MvPlayerLaunchArgs?>(null) }
    var isMvFullscreen by remember { mutableStateOf(false) }
    val mvBackAnimatable = remember { Animatable(0f) }
    var isMvPredictiveBackCommit by remember { mutableStateOf(false) }
    val isMvBackDragging by remember {
        derivedStateOf { mvBackAnimatable.value > 0f && mvBackAnimatable.value < 1f }
    }

    fun cleanupDestinationState(destination: ScreenDestination) {
        when (destination) {
            is ScreenDestination.PlaylistDetail -> {
                RotatingCardCoordinator.removeLazyListState(
                    "playlist_${destination.playlist.ownerUin}_${destination.playlist.dirId}_${destination.playlist.tid}",
                )
            }

            is ScreenDestination.AlbumDetail -> {
                RotatingCardCoordinator.removeLazyListState("album_${destination.albumMid}")
            }

            is ScreenDestination.FavoriteAlbums -> {
                RotatingCardCoordinator.removeLazyListState("favorite_albums_list")
            }

            is ScreenDestination.RecentAlbums -> {
                RotatingCardCoordinator.removeLazyListState("recent_albums_list")
            }

            is ScreenDestination.RecentPlaylists -> {
                RotatingCardCoordinator.removeLazyListState("recent_playlists_list")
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

                override fun navigateToMv(
                    vid: String,
                    title: String,
                    artist: String,
                    coverUrl: String,
                ) {
                    if (vid.isNotBlank()) {
                        val launch = MvPlayerLaunchArgs(vid = vid, title = title, artist = artist, coverUrl = coverUrl)
                        renderedMvArgs = launch
                        activeMvArgs = launch
                    }
                }

                override fun navigateBack(): Boolean =
                    if (screenStack.isNotEmpty()) {
                        val targetDepth = restoreMessageCenterDepth
                        if (targetDepth != null && screenStack.size == targetDepth + 1 && !isPageBackActive) {
                            pendingReturnToMessageCenter = true
                            true
                        } else {
                            val poppedIndex = screenStack.size - 1
                            val popped = screenStack.removeAt(poppedIndex)
                            val baseDepth = if (isSearching) 1 else 0
                            saveableStateHolder.removeState("screen_detail_${baseDepth + poppedIndex + 1}_$popped")
                            cleanupDestinationState(popped)
                            true
                        }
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
    var isFullPlayerSheetVisible by remember { mutableStateOf(false) }
    var showSettingsScreen by remember { mutableStateOf(false) }
    var showMessageCenter by remember { mutableStateOf(false) }
    var newVersionDialogResult by remember { mutableStateOf<UpdateResult.NewVersion?>(null) }

    LaunchedEffect(screenStack.size, restoreMessageCenterDepth) {
        val targetDepth = restoreMessageCenterDepth
        if (targetDepth != null && screenStack.size <= targetDepth) {
            restoreMessageCenterDepth = null
        }
    }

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
    val acrViewModel = remember { AcrMobileViewModel() }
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

    val incomingListenTogetherInvite by org.melodist.mobile.notification.DirectMessageNotifier.incomingListenTogetherInvite
        .collectAsState()
    var showListenTogetherPill by remember { mutableStateOf(false) }
    var showListenTogetherCard by remember { mutableStateOf(false) }
    var isListenTogetherCardInteracting by remember { mutableStateOf(false) }
    var revealedInviteId by remember { mutableStateOf<String?>(null) }

    val isAtHomeForInvite =
        screenStack.isEmpty() && !showSettingsScreen && !isFullPlayerExpanded && !isSearching
    val isAcrOccupyingPill =
        isAcrControllerActive || acrUiState !is AcrMobileUiState.Idle || acrSuccessData != null

    // 仅在主页或返回主页后两段式弹出：先展开胶囊，再展开卡片
    LaunchedEffect(incomingListenTogetherInvite?.id, isAtHomeForInvite, isAcrOccupyingPill) {
        val invite = incomingListenTogetherInvite
        if (invite == null) {
            showListenTogetherPill = false
            showListenTogetherCard = false
            isListenTogetherCardInteracting = false
            revealedInviteId = null
            return@LaunchedEffect
        }
        val isExpired = System.currentTimeMillis() - invite.receivedAtMs > 10 * 60 * 1000L
        if (isExpired) {
            org.melodist.mobile.notification.DirectMessageNotifier
                .dismissIncomingListenTogetherInvite(invite)
            return@LaunchedEffect
        }
        if (isAtHomeForInvite && !isAcrOccupyingPill && revealedInviteId != invite.id) {
            delay(250L)
            showListenTogetherPill = true
            delay(150L)
            showListenTogetherCard = true
            revealedInviteId = invite.id
        }
    }

    // 卡片展开后 12 秒自动收起，顶部保留封面+提示胶囊
    LaunchedEffect(showListenTogetherCard, incomingListenTogetherInvite?.id, isListenTogetherCardInteracting) {
        if (showListenTogetherCard && incomingListenTogetherInvite != null && !isListenTogetherCardInteracting) {
            delay(12000L)
            showListenTogetherCard = false
        }
    }

    var lastPreparedInviteId by remember { mutableStateOf<String?>(null) }

    val prepareJoinListenTogetherInvite: () -> Unit = {
        val invite = incomingListenTogetherInvite
        if (invite != null && lastPreparedInviteId != invite.id) {
            lastPreparedInviteId = invite.id
            coroutineScope.launch {
                QqMusicLinkNavigator.openLink(
                    rawInput = invite.shareUrl,
                    context = context,
                    apiService = MusicApiService(),
                    callbacks = QqMusicLinkCallbacks(),
                )
            }
        }
    }

    val joinListenTogetherInvite: () -> Unit = {
        val invite = incomingListenTogetherInvite
        if (invite != null) {
            showListenTogetherCard = false
            showListenTogetherPill = false
            org.melodist.mobile.notification.DirectMessageNotifier
                .dismissIncomingListenTogetherInvite(invite)
            if (lastPreparedInviteId != invite.id) {
                lastPreparedInviteId = invite.id
                coroutineScope.launch {
                    QqMusicLinkNavigator.openLink(
                        rawInput = invite.shareUrl,
                        context = context,
                        apiService = MusicApiService(),
                        callbacks = QqMusicLinkCallbacks(onOpenPlayer = { isFullPlayerExpanded = true }),
                    )
                }
            } else {
                isFullPlayerExpanded = true
            }
        }
    }
    val closeListenTogetherInvite: () -> Unit = {
        val invite = incomingListenTogetherInvite
        showListenTogetherCard = false
        showListenTogetherPill = false
        isListenTogetherCardInteracting = false
        if (invite != null) {
            org.melodist.mobile.notification.DirectMessageNotifier
                .dismissIncomingListenTogetherInvite(invite)
        }
    }

    val pendingDirectChat by org.melodist.mobile.notification.DirectMessageNotifier.pendingOpenChat
        .collectAsState()
    LaunchedEffect(pendingDirectChat) {
        if (pendingDirectChat != null) {
            isFullPlayerExpanded = false
            restoreMessageCenterDepth = null
            showSettingsScreen = true
            showMessageCenter = true
        }
    }

    val pendingShortcut by org.melodist.mobile.AppShortcuts.pendingActionFlow
        .collectAsState()
    LaunchedEffect(pendingShortcut) {
        val action = pendingShortcut ?: return@LaunchedEffect
        org.melodist.mobile.AppShortcuts
            .consume(action)
        // 使用不会随 pendingShortcut 置空而取消的 coroutineScope 执行异步加载与播放
        coroutineScope.launch {
            restoreMessageCenterDepth = null
            showMessageCenter = false
            showSettingsScreen = false
            when (action) {
                org.melodist.mobile.AppShortcutAction.RECOGNIZE -> {
                    isFullPlayerExpanded = false
                    while (navController.navigateBack()) {
                        // 清空详情返回栈回到首页
                    }
                    pagerState.scrollToPage(HomeFilter.Discover.ordinal)
                    isAcrControllerActive = true
                }

                org.melodist.mobile.AppShortcutAction.FAVORITES -> {
                    isFullPlayerExpanded = false
                    navController.navigateToPlaylist(
                        Playlist(
                            dirId = 201L,
                            name = "我喜欢的音乐",
                            songCount = 0,
                            isFav = true,
                        ),
                        clearStack = true,
                    )
                    val favSongs =
                        org.melodist.data.UserLibraryCacheManager.favoriteSongsFlow.value
                            .ifEmpty {
                                withContext(Dispatchers.IO) {
                                    org.melodist.data.UserLibraryCacheManager
                                        .loadFavoriteSongs(MusicApiService(), forceRefresh = false)
                                }
                            }
                    if (favSongs.isNotEmpty()) {
                        PlaybackManager.setPlaylist(songs = favSongs, startIndex = 0)
                    }
                }

                org.melodist.mobile.AppShortcutAction.GUESS -> {
                    isFullPlayerExpanded = true
                    val cached =
                        org.melodist.data.GuessRecommendCacheManager.songsFlow.value
                    if (cached.isNotEmpty()) {
                        PlaybackManager.setPlaylist(songs = cached, startIndex = 0, isRadio = true)
                    } else {
                        withContext(Dispatchers.IO) {
                            org.melodist.data.GuessRecommendCacheManager
                                .refresh(forceRefresh = true)
                        }
                        val fresh =
                            org.melodist.data.GuessRecommendCacheManager.songsFlow.value
                        if (fresh.isNotEmpty()) {
                            PlaybackManager.setPlaylist(songs = fresh, startIndex = 0, isRadio = true)
                        }
                    }
                }

                org.melodist.mobile.AppShortcutAction.RESUME -> {
                    val hasActiveQueue =
                        PlaybackManager.currentSong.value != null ||
                            PlaybackManager.playlist.value.isNotEmpty()
                    if (hasActiveQueue) {
                        PlaybackManager.play()
                        isFullPlayerExpanded = true
                    } else {
                        val recentSongs =
                            withContext(Dispatchers.IO) {
                                org.melodist.data.RecentPlaybackManager
                                    .getRecentSongEntries()
                                    .map { it.song }
                            }
                        if (recentSongs.isNotEmpty()) {
                            PlaybackManager.setPlaylist(songs = recentSongs, startIndex = 0)
                            isFullPlayerExpanded = true
                        }
                    }
                }
            }
        }
    }

    val sessionProfile by UserSession.profileFlow.collectAsState()
    val isLoggedIn =
        remember(sessionProfile) {
            UserSession.isLoggedIn
        }

    LaunchedEffect(isLoggedIn, sessionProfile.uin) {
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
            is AcrMobileUiState.Success -> {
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

            is AcrMobileUiState.Failed -> {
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
    var isPredictiveBackCommit by remember { mutableStateOf(false) }
    var backSwipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val settingsBackAnimatable = remember { Animatable(0f) }
    var isSettingsPredictiveBackCommit by remember { mutableStateOf(false) }
    val isSettingsBackDragging by remember {
        derivedStateOf { settingsBackAnimatable.value > 0f && settingsBackAnimatable.value < 1f }
    }

    LaunchedEffect(pendingReturnToMessageCenter) {
        if (!pendingReturnToMessageCenter) return@LaunchedEffect
        try {
            isPageBackActive = true
            isPredictiveBackCommit = true
            pageBackAnimatable.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            navController.navigateBack()
        } finally {
            pageBackAnimatable.snapTo(0f)
            isPageBackActive = false
            pendingReturnToMessageCenter = false
        }
    }

    LaunchedEffect(showSettingsScreen) {
        if (!showSettingsScreen) {
            isSettingsPredictiveBackCommit = false
            settingsBackAnimatable.snapTo(0f)
        }
    }

    LaunchedEffect(activeMvArgs) {
        if (activeMvArgs == null) {
            isMvFullscreen = false
            isMvPredictiveBackCommit = false
            mvBackAnimatable.snapTo(0f)
        }
    }

    val isMessageCenterUnderDetail =
        showSettingsScreen &&
            showMessageCenter &&
            restoreMessageCenterDepth != null &&
            screenStack.size > restoreMessageCenterDepth!!
    val isFullPlayerActive = isFullPlayerExpanded || isFullPlayerSheetVisible
    val isPlayerContainerOnTop = isMessageCenterUnderDetail || isFullPlayerActive
    val hidePlayerBackdrop =
        showSettingsScreen &&
            showMessageCenter &&
            !isMessageCenterUnderDetail &&
            isFullPlayerActive
    val isReturningToMessageCenter =
        isPageBackActive &&
            isMessageCenterUnderDetail &&
            screenStack.size == restoreMessageCenterDepth!! + 1

    PredictiveBackHandler(enabled = activeMvArgs == null && showSettingsScreen && !isPlayerContainerOnTop) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                val dragRatio = FastOutSlowInEasing.transform(backEvent.progress) * 0.60f
                settingsBackAnimatable.snapTo(dragRatio)
            }
            isSettingsPredictiveBackCommit = true
            settingsBackAnimatable.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            showSettingsScreen = false
        } catch (_: CancellationException) {
            isSettingsPredictiveBackCommit = false
            withContext(NonCancellable) {
                settingsBackAnimatable.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            }
        }
    }

    val isAcrActiveOrVisible =
        isAcrControllerActive ||
            acrUiState !is AcrMobileUiState.Idle ||
            acrSuccessData != null

    BackHandler(enabled = activeMvArgs == null && (!showSettingsScreen || isMessageCenterUnderDetail) && isAcrActiveOrVisible) {
        isAcrControllerActive = false
        acrSuccessData = null
        showAcrResultCard = false
        isAcrCardInteracting = false
        acrViewModel.reset()
    }

    PredictiveBackHandler(
        enabled =
            activeMvArgs == null &&
                (!showSettingsScreen || isMessageCenterUnderDetail) &&
                !isAcrActiveOrVisible &&
                (screenStack.isNotEmpty() || isSearching),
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
            withContext(NonCancellable) {
                pageBackAnimatable.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            }
        } finally {
            isPageBackActive = false
            withContext(NonCancellable) {
                pageBackAnimatable.snapTo(0f)
            }
        }
    }

    PredictiveBackHandler(enabled = activeMvArgs != null && !isMvFullscreen) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                val dragRatio = FastOutSlowInEasing.transform(backEvent.progress) * 0.60f
                mvBackAnimatable.snapTo(dragRatio)
            }
            isMvPredictiveBackCommit = true
            mvBackAnimatable.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            activeMvArgs = null
        } catch (_: CancellationException) {
            isMvPredictiveBackCommit = false
            withContext(NonCancellable) {
                mvBackAnimatable.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            }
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
                modifier =
                    Modifier
                        .fillMaxSize()
                        .zIndex(if (isPlayerContainerOnTop) 1f else 0f)
                        .graphicsLayer {
                            val progress = pageBackAnimatable.value
                            val settingsProgress = settingsBackAnimatable.value
                            if (isReturningToMessageCenter && progress > 0f) {
                                translationX = size.width * progress
                                val cornerFactor = (progress / 0.60f).coerceIn(0f, 1f)
                                shape = RoundedCornerShape((cornerFactor * 24).dp)
                                clip = true
                                shadowElevation = (cornerFactor * 16).dp.toPx()
                            } else if (showSettingsScreen && !isPlayerContainerOnTop && settingsProgress > 0f) {
                                translationX = -size.width * 0.28f * (1f - settingsProgress)
                            }
                        },
                isFullPlayerExpanded = isFullPlayerExpanded,
                onFullPlayerExpandChange = { isFullPlayerExpanded = it },
                onFullPlayerSheetVisibleChange = { isFullPlayerSheetVisible = it },
                containerColor = if (isReturningToMessageCenter) Color.Transparent else MaterialTheme.colorScheme.background,
                hideBackdropContent = hidePlayerBackdrop,
                isBackHandlerEnabled = activeMvArgs == null,
            ) { innerPadding ->
                Box(modifier = Modifier.fillMaxSize()) {
                    // 预测返回手势底层预览（返回消息中心时直接透出底层存活的消息中心，不渲染主页）
                    if (isPageBackActive && previousScreen != null && !isReturningToMessageCenter) {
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
                                listenTogetherInvite = incomingListenTogetherInvite,
                                showListenTogetherPill = showListenTogetherPill,
                                showListenTogetherCard = showListenTogetherCard,
                                onJoinListenTogether = joinListenTogetherInvite,
                                onPrepareJoinListenTogether = prepareJoinListenTogetherInvite,
                                onCloseListenTogether = closeListenTogetherInvite,
                                onCollapseListenTogetherCard = { showListenTogetherCard = false },
                                onListenTogetherCardInteractionChange = { isListenTogetherCardInteracting = it },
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

                    // 顶层页面跟随手势向右视差滑开（返回消息中心时由外层 PlayerContainer 整体承载滑动）
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val progress = pageBackAnimatable.value
                                    if (isPageBackActive && !isReturningToMessageCenter && progress > 0f) {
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
                                                animationSpec = AppMotion.pageSlideSpec(),
                                            ) + fadeIn(animationSpec = AppMotion.pageFadeInSpec())
                                        ) togetherWith
                                            (
                                                slideOutHorizontally(
                                                    targetOffsetX = { fullWidth -> -fullWidth / 3 },
                                                    animationSpec = AppMotion.pageSlideSpec(),
                                                ) + fadeOut(animationSpec = AppMotion.pageFadeOutSpec())
                                            )
                                    } else {
                                        (
                                            slideInHorizontally(
                                                initialOffsetX = { fullWidth -> -fullWidth / 3 },
                                                animationSpec = AppMotion.pageSlideSpec(),
                                            ) + fadeIn(animationSpec = AppMotion.pageFadeInSpec())
                                        ) togetherWith
                                            (
                                                slideOutHorizontally(
                                                    targetOffsetX = { fullWidth -> fullWidth },
                                                    animationSpec = AppMotion.pageSlideSpec(),
                                                ) + fadeOut(animationSpec = AppMotion.pageFadeOutSpec())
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
                                    listenTogetherInvite = incomingListenTogetherInvite,
                                    showListenTogetherPill = showListenTogetherPill,
                                    showListenTogetherCard = showListenTogetherCard,
                                    onJoinListenTogether = joinListenTogetherInvite,
                                    onPrepareJoinListenTogether = prepareJoinListenTogetherInvite,
                                    onCloseListenTogether = closeListenTogetherInvite,
                                    onCollapseListenTogetherCard = { showListenTogetherCard = false },
                                    onListenTogetherCardInteractionChange = { isListenTogetherCardInteracting = it },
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
                LoginMobileDialog(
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

            if (showSettingsScreen && !isPlayerContainerOnTop && isSettingsBackDragging) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .zIndex(0.5f)
                            .graphicsLayer {
                                alpha = 0.22f * (1f - settingsBackAnimatable.value)
                            }.background(Color.Black),
                )
            }

            AnimatedVisibility(
                visible = showSettingsScreen,
                enter =
                    slideInHorizontally(
                        initialOffsetX = { it },
                        animationSpec = AppMotion.pageSlideSpec(),
                    ),
                exit =
                    if (isSettingsPredictiveBackCommit) {
                        ExitTransition.None
                    } else {
                        slideOutHorizontally(
                            targetOffsetX = { it },
                            animationSpec = AppMotion.pageSlideSpec(),
                        )
                    },
                modifier =
                    Modifier
                        .fillMaxSize()
                        .zIndex(if (isPlayerContainerOnTop) 0f else 1f)
                        .graphicsLayer {
                            val settingsProgress = settingsBackAnimatable.value
                            if (settingsProgress > 0f) {
                                translationX = size.width * settingsProgress
                                val cornerFactor = (settingsProgress / 0.60f).coerceIn(0f, 1f)
                                shape = RoundedCornerShape((cornerFactor * 24).dp)
                                clip = true
                                shadowElevation = (cornerFactor * 16).dp.toPx()
                            } else if (isReturningToMessageCenter) {
                                val backProgress = pageBackAnimatable.value
                                translationX = -size.width * 0.28f * (1f - backProgress)
                            }
                        },
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    SettingsMobileScreen(
                        onBack = {
                            restoreMessageCenterDepth = null
                            showMessageCenter = false
                            showSettingsScreen = false
                        },
                        onOpenLogin = { showLoginDialog = true },
                        showMessageCenter = showMessageCenter,
                        onShowMessageCenterChange = { showMessageCenter = it },
                        isBackHandlerEnabled = !isPlayerContainerOnTop && activeMvArgs == null,
                        linkCallbacks =
                            QqMusicLinkCallbacks(
                                onOpenPlaylist = { playlist ->
                                    restoreMessageCenterDepth = screenStack.size
                                    navController.navigateToPlaylist(playlist)
                                },
                                onOpenAlbum = { albumMid, albumName ->
                                    restoreMessageCenterDepth = screenStack.size
                                    navController.navigateToAlbum(albumMid, albumName)
                                },
                                onOpenArtist = { artistMid, artistName ->
                                    restoreMessageCenterDepth = screenStack.size
                                    navController.navigateToArtist(artistMid, artistName)
                                },
                                onOpenPlayer = {
                                    isFullPlayerExpanded = true
                                },
                            ),
                    )
                    if (isReturningToMessageCenter && pageBackAnimatable.value < 1f) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.22f * (1f - pageBackAnimatable.value))),
                        )
                    }
                }
            }

            if (activeMvArgs != null && isMvBackDragging) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .zIndex(2.5f)
                            .graphicsLayer {
                                alpha = 0.22f * (1f - mvBackAnimatable.value)
                            }.background(Color.Black),
                )
            }

            AnimatedVisibility(
                visible = activeMvArgs != null,
                enter =
                    slideInHorizontally(
                        initialOffsetX = { it },
                        animationSpec = AppMotion.pageSlideSpec(),
                    ) + fadeIn(animationSpec = tween(180)),
                exit =
                    if (isMvPredictiveBackCommit) {
                        ExitTransition.None
                    } else {
                        slideOutHorizontally(
                            targetOffsetX = { it },
                            animationSpec = AppMotion.pageSlideSpec(),
                        ) + fadeOut(animationSpec = tween(180))
                    },
                modifier =
                    Modifier
                        .fillMaxSize()
                        .zIndex(3f)
                        .graphicsLayer {
                            val progress = mvBackAnimatable.value
                            if (progress > 0f) {
                                translationX = size.width * progress
                                val cornerFactor = (progress / 0.60f).coerceIn(0f, 1f)
                                shape = RoundedCornerShape((cornerFactor * 24).dp)
                                clip = true
                                shadowElevation = (cornerFactor * 16).dp.toPx()
                            }
                        },
            ) {
                renderedMvArgs?.let { mvArgs ->
                    MvPlayerScreen(
                        args = mvArgs,
                        onBack = { activeMvArgs = null },
                        onFullscreenChange = { isMvFullscreen = it },
                        isClosing = isMvPredictiveBackCommit || activeMvArgs == null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
