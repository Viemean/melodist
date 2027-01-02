package org.melodist.tv.ui

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getAlbumSongs
import org.melodist.api.getFavoriteAlbums
import org.melodist.api.getFavoriteSongsDetail
import org.melodist.api.getGuessRecommendSongs
import org.melodist.api.getPlaylistSongs
import org.melodist.api.getPlaylists
import org.melodist.data.DailyRecommendCacheManager
import org.melodist.data.UserLibraryCacheManager
import org.melodist.model.Album
import org.melodist.model.AudioQualityTier
import org.melodist.model.PlaybackSourceContext
import org.melodist.model.Playlist
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.components.TvSplitPlaybackScaffold
import org.melodist.tv.ui.playlist.*
import org.melodist.tv.ui.theme.MonetColorExtractor
import org.melodist.tv.ui.theme.rememberIsLowPerformanceTv
import org.melodist.tv.ui.theme.rememberTvWindowMetrics

typealias PlaylistScreenCache = org.melodist.tv.ui.playlist.PlaylistScreenCache

enum class PlaylistScreenMode {
    List,
    Player,
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PlaylistTvScreen(
    surfaceColor: Color = MonetColorExtractor.DefaultSurfaceColor,
    categoryId: String = "favorites",
    title: String = "我喜欢的音乐",
    subtitle: String = "已收藏单曲列表",
    coverUrl: String = "",
    dirId: Long = 0L,
    tid: Long = 0L,
    isFav: Boolean = false,
    albumMid: String = "",
    isFavoritePlaylist: Boolean = (categoryId == "favorites"),
    isReturningFromPlayer: Boolean = false,
    isReturningFromSubScreen: Boolean = false,
    songs: List<Song> = emptyList(),
    onPlayAll: () -> Unit = {},
    onSongClick: (Song) -> Unit = {},
    onNavigateToPlayer: () -> Unit = {},
    onNavigateToArtist: (String, String) -> Unit = { _, _ -> },
    onNavigateToAlbum: (String, String) -> Unit = { _, _ -> },
    onNavigateToSettings: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    val playAllRequester = remember { FocusRequester() }
    val firstSongRequester = remember { FocusRequester() }
    val returnSongRequester = remember { FocusRequester() }
    var isPlayAllFocused by remember { mutableStateOf(true) }
    var lastBackHandledTime by remember { mutableLongStateOf(0L) }
    var actionSong by remember { mutableStateOf<Song?>(null) }

    BackHandler {
        val now = System.currentTimeMillis()
        if (now - lastBackHandledTime < 450L) {
            return@BackHandler
        }
        lastBackHandledTime = now
        if (!isPlayAllFocused) {
            if (playAllRequester.requestFocusSafely(logFailure = false)) {
                isPlayAllFocused = true
            } else {
                onBack()
            }
        } else {
            onBack()
        }
    }

    val coroutineScope = rememberCoroutineScope()
    val metrics = rememberTvWindowMetrics()
    val isLowPerformanceTv = rememberIsLowPerformanceTv()
    val apiService = remember { MusicApiService.shared }

    val cacheKey = "${categoryId}_${dirId}_${tid}_$albumMid"
    val hasValidCache = PlaylistScreenCache.matches(cacheKey)

    val tvSourceContext =
        remember(categoryId, dirId, tid, albumMid) {
            when {
                albumMid.isNotBlank() -> PlaybackSourceContext.Album(albumMid = albumMid)
                categoryId == "radar" || categoryId == "favorites" -> null
                tid > 0L -> PlaybackSourceContext.Playlist(tid.toString())
                dirId > 0L && dirId != 201L -> PlaybackSourceContext.Playlist(dirId.toString())
                else -> null
            }
        }

    val dataController =
        remember(cacheKey) {
            PlaylistTvDataController(
                cacheKey = cacheKey,
                categoryId = categoryId,
                dirId = dirId,
                tid = tid,
                isFav = isFav,
                albumMid = albumMid,
                initialCoverUrl = coverUrl,
                initialSongs = songs,
                hasValidCache = hasValidCache,
                apiService = apiService,
                coroutineScope = coroutineScope,
            )
        }
    val playlistSongs by dataController::playlistSongs
    val userPlaylists by dataController::userPlaylists
    var selectedPlaylistIndex by remember { mutableIntStateOf(0) }
    val userAlbums by dataController::userAlbums
    var selectedAlbumIndex by remember { mutableIntStateOf(0) }

    val totalCount by dataController::totalCount
    val hasMore by dataController::hasMore
    val isLoading by dataController::isLoading
    val isLoadingMore by dataController::isLoadingMore
    val loadError by dataController::loadError
    var focusedSongIndex by remember { mutableStateOf<Int?>(null) }
    val currentSong by PlaybackManager.currentSong.collectAsState()
    val userProfile by UserSession.profileFlow.collectAsState()

    val lockedCoverUrl by dataController::lockedCoverUrl
    val lockedAlbumMid by dataController::lockedAlbumMid

    LaunchedEffect(isFavoritePlaylist) {
        if (!isFavoritePlaylist) return@LaunchedEffect
        PlaybackManager.songFavoriteToggledEvent.collect { (song, isFav) ->
            dataController.onFavoriteToggled(song, isFav)
        }
    }

    fun syncFullPlaylistToPlayback() = dataController.syncFullPlaylistToPlayback(selectedPlaylistIndex)

    fun loadMoreSongs() = dataController.loadMoreSongs(selectedPlaylistIndex)

    val listState = rememberLazyListState()
    val coverSize = (metrics.screenHeightDp * 0.42f).coerceIn(180.dp, 260.dp)

    // 数据加载生命周期
    LaunchedEffect(categoryId, dirId, tid, isFav, albumMid, userProfile, selectedPlaylistIndex, selectedAlbumIndex) {
        dataController.loadInitialCategory(
            effectScope = this,
            initialSongs = songs,
            isReturning = isReturningFromPlayer || isReturningFromSubScreen,
            selectedPlaylistIndex = selectedPlaylistIndex,
            selectedAlbumIndex = selectedAlbumIndex,
        )
    }

    // 动态计算激活项与展示标题/副标题
    // 绑定当前歌单首首曲目信息
    val activePlaylist = userPlaylists.getOrNull(selectedPlaylistIndex)
    val activeAlbum = userAlbums.getOrNull(selectedAlbumIndex)

    val resolvedTitle =
        when {
            title.isNotBlank() && title != "我喜欢的音乐" && title != "自建歌单" && title != "我的收藏" -> title
            categoryId in listOf("playlists", "playlist_detail") && activePlaylist != null -> activePlaylist.name
            categoryId in listOf("collections", "album_detail") && activeAlbum != null -> activeAlbum.title
            else -> title
        }

    val displaySubtitle =
        when (categoryId) {
            "favorites" -> {
                if (UserSession.isLoggedIn) {
                    if (isLoading) {
                        "正在同步云端收藏曲目..."
                    } else if (totalCount > 0) {
                        "云端收藏共 $totalCount 首单曲"
                    } else {
                        "已同步云端收藏 ${playlistSongs.size} 首单曲"
                    }
                } else {
                    "未登录账号 · 前往设置扫码可同步 QQ 音乐云端资产"
                }
            }

            "daily" -> {
                if (UserSession.isLoggedIn) {
                    if (isLoading) {
                        "正在拉取今日推荐..."
                    } else {
                        val updateTimeStr =
                            org.melodist.data.DailyRecommendCacheManager
                                .getFormattedLocalDailyRecommendUpdateTime()
                        "今日 30 首专属推荐 · 每日 $updateTimeStr 更新"
                    }
                } else {
                    "未登录账号 · 前往设置扫码可获取个性化推荐"
                }
            }

            "radar" -> {
                if (UserSession.isLoggedIn) {
                    if (isLoading) {
                        "正在推演雷达曲目..."
                    } else {
                        "基于偏好实时推演 · 共 ${playlistSongs.size} 首"
                    }
                } else {
                    "未登录账号 · 前往设置扫码可获取雷达推荐"
                }
            }

            "million" -> {
                if (UserSession.isLoggedIn) {
                    if (isLoading) {
                        "正在拉取百万推荐..."
                    } else {
                        "官方精选高赞专栏 · 共 ${playlistSongs.size} 首"
                    }
                } else {
                    "未登录账号 · 前往设置扫码可获取百万推荐"
                }
            }

            "recent" -> {
                if (isLoading) {
                    "正在同步最近播放记录..."
                } else if (playlistSongs.isNotEmpty()) {
                    "最近收听足迹 · 共 ${playlistSongs.size} 首"
                } else {
                    "暂无最近播放记录"
                }
            }

            "playlists" -> {
                if (UserSession.isLoggedIn) {
                    if (isLoading) {
                        "正在加载歌单曲目..."
                    } else if (activePlaylist != null) {
                        "${activePlaylist.name} · 共 ${playlistSongs.size} 首"
                    } else {
                        subtitle
                    }
                } else {
                    "未登录账号 · 前往设置扫码可同步自建歌单"
                }
            }

            "collections" -> {
                if (UserSession.isLoggedIn) {
                    if (isLoading) {
                        "正在加载专辑曲目..."
                    } else if (activeAlbum != null) {
                        "${activeAlbum.artist} · 共 ${playlistSongs.size} 首"
                    } else {
                        subtitle
                    }
                } else {
                    "未登录账号 · 前往设置扫码可同步收藏专辑"
                }
            }

            else -> {
                subtitle
            }
        }

    val isReturning = isReturningFromPlayer || isReturningFromSubScreen

    val returnTargetIndex =
        remember(playlistSongs, isReturning) {
            if (!isReturning || playlistSongs.isEmpty()) {
                -1
            } else {
                // 恢复记录的目标歌曲滚动锚点
                val actionSongIndex =
                    if (!PlaylistScreenCache.targetReturnSongMid.isNullOrBlank() || (PlaylistScreenCache.targetReturnSongId ?: 0L) != 0L) {
                        playlistSongs.indexOfFirst { song ->
                            (!PlaylistScreenCache.targetReturnSongMid.isNullOrBlank() && song.songMid == PlaylistScreenCache.targetReturnSongMid) ||
                                ((PlaylistScreenCache.targetReturnSongId ?: 0L) != 0L && song.songId == PlaylistScreenCache.targetReturnSongId)
                        }
                    } else {
                        -1
                    }
                val cachedActionIndex = PlaylistScreenCache.targetReturnIndex

                // 如果是从全屏播放器返回且没有明确的长按目标歌曲，尝试定位当前正在播放的曲目
                val playingIndex =
                    if (isReturningFromPlayer && actionSongIndex < 0 && cachedActionIndex !in playlistSongs.indices) {
                        playlistSongs.indexOfFirst {
                            (it.songMid.isNotBlank() && it.songMid == currentSong?.songMid) ||
                                (it.songId != 0L && it.songId == currentSong?.songId)
                        }
                    } else {
                        -1
                    }

                when {
                    actionSongIndex >= 0 -> actionSongIndex
                    cachedActionIndex in playlistSongs.indices -> cachedActionIndex
                    playingIndex >= 0 -> playingIndex
                    PlaylistScreenCache.lastFocusedIndex in playlistSongs.indices -> PlaylistScreenCache.lastFocusedIndex
                    else -> PlaylistScreenCache.lastPlayedIndex.coerceIn(0, playlistSongs.size - 1)
                }
            }
        }

    val effectiveFocusSongIndex =
        focusedSongIndex ?: if (isReturning && returnTargetIndex in playlistSongs.indices) {
            returnTargetIndex
        } else {
            null
        }

    val activeCoverSong =
        if (effectiveFocusSongIndex != null) {
            playlistSongs.getOrNull(effectiveFocusSongIndex)
        } else {
            null
        }

    val displayAlbumMid =
        when {
            activeCoverSong != null && activeCoverSong.albumMid.isNotBlank() -> activeCoverSong.albumMid
            lockedAlbumMid.isNotBlank() -> lockedAlbumMid
            categoryId in listOf("collections", "album_detail") && !activeAlbum?.mid.isNullOrEmpty() -> activeAlbum.mid
            playlistSongs.firstOrNull()?.albumMid?.isNotBlank() == true -> playlistSongs.first().albumMid
            else -> ""
        }

    val displayCoverUrl =
        when {
            activeCoverSong != null && activeCoverSong.coverUrl.isNotBlank() -> activeCoverSong.coverUrl
            activeCoverSong != null && displayAlbumMid.isNotBlank() -> MusicApiService.getAlbumCoverUrl(displayAlbumMid)
            lockedCoverUrl.isNotBlank() -> lockedCoverUrl
            categoryId in listOf("playlists", "playlist_detail") && !activePlaylist?.picUrl.isNullOrEmpty() -> activePlaylist.picUrl
            categoryId in listOf("collections", "album_detail") && !activeAlbum?.coverUrl.isNullOrEmpty() -> activeAlbum.coverUrl
            playlistSongs.firstOrNull()?.coverUrl?.isNotBlank() == true -> playlistSongs.first().coverUrl
            displayAlbumMid.isNotBlank() -> MusicApiService.getAlbumCoverUrl(displayAlbumMid)
            else -> ""
        }

    var screenMode by rememberSaveable { mutableStateOf(PlaylistScreenMode.List) }
    var hasEverBeenInPlayerMode by rememberSaveable { mutableStateOf(false) }
    var dynamicReturnTargetIndex by remember { mutableIntStateOf(-1) }
    var isControlsHidden by remember { mutableStateOf(false) }
    var showQueueSidebar by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }
    var showArtistAlbumDialog by remember { mutableStateOf(false) }
    var lastInteractionTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val playbackErrorMessage by PlaybackManager.errorMessage.collectAsState()

    val themeHighlightColor =
        remember(surfaceColor) {
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(surfaceColor.toArgb(), hsv)
            val hue = hsv[0]
            val rawSat = hsv[1]
            val sat = (rawSat * 1.15f).coerceIn(0.40f, 0.68f)
            val value = 0.94f
            Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value)))
        }

    LaunchedEffect(screenMode, isControlsHidden, showQueueSidebar, showQualityDialog, showTimerDialog, showArtistAlbumDialog, lastInteractionTimeMs) {
        if (screenMode == PlaylistScreenMode.Player && !isControlsHidden && !showQueueSidebar && !showQualityDialog && !showTimerDialog &&
            !showArtistAlbumDialog
        ) {
            kotlinx.coroutines.delay(10_000L)
            isControlsHidden = true
        }
    }

    BackHandler(enabled = screenMode == PlaylistScreenMode.Player) {
        if (showArtistAlbumDialog) {
            showArtistAlbumDialog = false
        } else if (showQualityDialog) {
            showQualityDialog = false
        } else if (showTimerDialog) {
            showTimerDialog = false
        } else if (showQueueSidebar) {
            showQueueSidebar = false
        } else if (isControlsHidden) {
            isControlsHidden = false
            lastInteractionTimeMs = System.currentTimeMillis()
        } else {
            screenMode = PlaylistScreenMode.List
        }
    }

    // 切回歌单态时的焦点还原
    LaunchedEffect(screenMode) {
        if (screenMode == PlaylistScreenMode.Player) {
            hasEverBeenInPlayerMode = true
        } else if (screenMode == PlaylistScreenMode.List && hasEverBeenInPlayerMode && playlistSongs.isNotEmpty()) {
            val playingIndex =
                playlistSongs.indexOfFirst {
                    (it.songMid.isNotBlank() && it.songMid == currentSong?.songMid) ||
                        (it.songId != 0L && it.songId == currentSong?.songId)
                }
            val target =
                when {
                    playingIndex in playlistSongs.indices -> playingIndex
                    PlaylistScreenCache.lastFocusedIndex in playlistSongs.indices -> PlaylistScreenCache.lastFocusedIndex
                    else -> PlaylistScreenCache.lastPlayedIndex.coerceIn(0, playlistSongs.size - 1)
                }
            dynamicReturnTargetIndex = target
            var focused = false
            for (attempt in 0..5) {
                kotlinx.coroutines.delay(if (attempt == 0) 80L else 50L)
                if (returnSongRequester.requestFocusSafely(logFailure = false)) {
                    focused = true
                    break
                }
                if (attempt == 1) {
                    val isVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == target }
                    if (!isVisible) {
                        listState.scrollToItem((target - 2).coerceAtLeast(0))
                    }
                }
            }
            if (!focused) {
                playAllRequester.requestFocusSafely()
            }
        }
    }

    // 焦点与滚动生命周期：首次进入默认选中“播放全部”按钮；播放后或二级页面返回时定位并聚焦到记忆曲目
    LaunchedEffect(isReturning, playlistSongs.size) {
        if (isReturning && returnTargetIndex >= 0 && playlistSongs.isNotEmpty()) {
            dynamicReturnTargetIndex = returnTargetIndex
            isPlayAllFocused = false
            var focused = false
            for (attempt in 0..7) {
                kotlinx.coroutines.delay(if (attempt == 0) 80L else 50L)
                if (returnSongRequester.requestFocusSafely(logFailure = false)) {
                    focused = true
                    break
                }
                if (attempt == 1) {
                    val isVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == returnTargetIndex }
                    if (!isVisible) {
                        listState.scrollToItem((returnTargetIndex - 2).coerceAtLeast(0))
                    }
                }
            }
            if (!focused) {
                playAllRequester.requestFocusSafely()
            } else {
                PlaylistScreenCache.clearTargetReturnSong()
            }
        }
    }

    LaunchedEffect(isReturning) {
        if (!isReturning && screenMode == PlaylistScreenMode.List) {
            for (attempt in 0..9) {
                kotlinx.coroutines.delay(if (attempt == 0) 50L else 50L)
                if (playAllRequester.requestFocusSafely(logFailure = false)) {
                    break
                }
            }
        }
    }

    TvSplitPlaybackScaffold(
        surfaceColor = surfaceColor,
        isControlsHidden = (screenMode == PlaylistScreenMode.Player && isControlsHidden),
        controlsBottomPadding =
            if (screenMode == PlaylistScreenMode.Player) 100.dp else metrics.verticalSafePadding,
        onUserInteraction = { lastInteractionTimeMs = System.currentTimeMillis() },
        leftPanel = { coverSize ->
            PlaylistTvLeftPanel(
                coverSize = coverSize,
                isPlayerMode = (screenMode == PlaylistScreenMode.Player),
                activePlayingSong = currentSong,
                displayCoverUrl = displayCoverUrl,
                displayAlbumMid = displayAlbumMid,
                resolvedTitle = resolvedTitle,
                displaySubtitle = displaySubtitle,
                categoryId = categoryId,
                playbackErrorMessage = playbackErrorMessage,
                hasSongs = playlistSongs.isNotEmpty(),
                playAllRequester = playAllRequester,
                firstSongRequester = firstSongRequester,
                onPlayAllClick = {
                    if (playlistSongs.isNotEmpty()) {
                        val isSamePlaylist = (PlaybackManager.queueTag.value == cacheKey)
                        val curQueue = PlaybackManager.playlist.value
                        if (isSamePlaylist && curQueue.size > playlistSongs.size && curQueue.firstOrNull()?.songMid == playlistSongs.first().songMid) {
                            PlaybackManager.playSong(playlistSongs.first())
                        } else {
                            PlaybackManager.setPlaylist(
                                playlistSongs,
                                0,
                                isRadio = (categoryId == "radar"),
                                queueTag = cacheKey,
                                sourceContext = tvSourceContext,
                            )
                        }
                        syncFullPlaylistToPlayback()
                        if (isLowPerformanceTv) {
                            onNavigateToPlayer()
                        } else {
                            isControlsHidden = false
                            lastInteractionTimeMs = System.currentTimeMillis()
                            screenMode = PlaylistScreenMode.Player
                        }
                    }
                    onPlayAll()
                },
                onPlayAllFocusChanged = { focused ->
                    isPlayAllFocused = focused
                    if (focused) focusedSongIndex = null
                },
            )
        },
        rightContent = {
            // 模式 1：歌单单曲列表
            PlaylistTvTrackList(
                visible = (screenMode == PlaylistScreenMode.List),
                categoryId = categoryId,
                userPlaylists = userPlaylists,
                selectedPlaylistIndex = selectedPlaylistIndex,
                onSelectPlaylistIndex = { selectedPlaylistIndex = it },
                userAlbums = userAlbums,
                selectedAlbumIndex = selectedAlbumIndex,
                onSelectAlbumIndex = { selectedAlbumIndex = it },
                isLoading = isLoading,
                playlistSongs = playlistSongs,
                listState = listState,
                currentSong = currentSong,
                dynamicReturnTargetIndex = dynamicReturnTargetIndex,
                returnTargetIndex = returnTargetIndex,
                returnSongRequester = returnSongRequester,
                firstSongRequester = firstSongRequester,
                playAllRequester = playAllRequester,
                hasMore = hasMore,
                isLoadingMore = isLoadingMore,
                onLoadMore = { loadMoreSongs() },
                onFocusSongChanged = { focusedSongIndex = it },
                onSongClick = { song, index ->
                    PlaylistScreenCache.lastPlayedIndex = index
                    val isSamePlaylist = (PlaybackManager.queueTag.value == cacheKey)
                    val curQueue = PlaybackManager.playlist.value
                    if (isSamePlaylist && curQueue.size > playlistSongs.size && curQueue.any { it.songMid == song.songMid }) {
                        PlaybackManager.playSong(song)
                    } else {
                        PlaybackManager.setPlaylist(
                            playlistSongs,
                            index,
                            isRadio = (categoryId == "radar"),
                            queueTag = cacheKey,
                            sourceContext = tvSourceContext,
                        )
                    }
                    syncFullPlaylistToPlayback()
                    if (isLowPerformanceTv) {
                        onNavigateToPlayer()
                    } else {
                        isControlsHidden = false
                        lastInteractionTimeMs = System.currentTimeMillis()
                        screenMode = PlaylistScreenMode.Player
                    }
                    onSongClick(song)
                },
                onSongLongClick = { song ->
                    if (song.canShowArtistAlbumDialog) {
                        val index =
                            playlistSongs.indexOfFirst {
                                (it.songMid.isNotBlank() && it.songMid == song.songMid) ||
                                    (it.songId != 0L && it.songId == song.songId)
                            }
                        PlaylistScreenCache.setTargetReturnSong(song, index)
                        actionSong = song
                    }
                },
                onNavigateToSettings = onNavigateToSettings,
            )

            // 模式 2：双语逐字歌词流
            PlaylistTvLyricsOverlay(
                visible = (screenMode == PlaylistScreenMode.Player),
                themeHighlightColor = themeHighlightColor,
            )
        },
        bottomBar = {
            PlaylistTvBottomBar(
                visible = (screenMode == PlaylistScreenMode.Player && !isControlsHidden),
                surfaceColor = surfaceColor,
                accentColor = themeHighlightColor,
                horizontalSafePadding = metrics.horizontalSafePadding,
                activePlayingSong = currentSong,
                onTimerClick = { showTimerDialog = true },
                onFavoriteClick = { PlaybackManager.toggleCurrentSongFavorite() },
                onPrevClick = { PlaybackManager.playPrevious() },
                onPlayPauseClick = { PlaybackManager.togglePlayPause() },
                onNextClick = { PlaybackManager.playNext() },
                onLoopClick = { PlaybackManager.cycleLoopMode() },
                onQualityClick = {
                    if (!PlaybackManager.isLocalOrWebDavSong(currentSong)) {
                        showQualityDialog = true
                    }
                },
                onFullscreenClick = { isControlsHidden = true },
                onSeekBy = { deltaMs ->
                    val currentDurationMs = PlaybackManager.durationMs.value
                    val totalDurationMs =
                        if (currentDurationMs > 0L) {
                            currentDurationMs
                        } else {
                            currentSong?.durationSeconds?.toLong()?.times(1000L) ?: 240000L
                        }
                    val currentPos = PlaybackManager.currentPositionMs.value
                    val targetMs = (currentPos + deltaMs).coerceIn(0L, totalDurationMs)
                    PlaybackManager.seekTo(targetMs)
                },
                onQueueClick = { showQueueSidebar = true },
                onDownPress = {
                    if (currentSong?.canShowArtistAlbumDialog == true) {
                        showArtistAlbumDialog = true
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        },
        overlay = {
            PlaylistTvFullscreenRestoreOverlay(
                visible = (screenMode == PlaylistScreenMode.Player && isControlsHidden),
                onWakeControls = {
                    isControlsHidden = false
                    lastInteractionTimeMs = System.currentTimeMillis()
                },
            )

            val dialogPlaylist by PlaybackManager.playlist.collectAsState()
            val dialogSelectedTier by PlaybackManager.currentTier.collectAsState()
            PlaylistTvDialogs(
                showQueueSidebar = showQueueSidebar,
                onDismissQueueSidebar = { showQueueSidebar = false },
                playlist = dialogPlaylist,
                currentSong = currentSong,
                surfaceColor = surfaceColor,
                onSelectQueueSong = { selectedSong -> PlaybackManager.playSong(selectedSong) },
                showQualityDialog = showQualityDialog,
                selectedTier = dialogSelectedTier,
                onSelectTier = { PlaybackManager.switchTier(it) },
                onDismissQualityDialog = { showQualityDialog = false },
                showTimerDialog = showTimerDialog,
                onDismissTimerDialog = { showTimerDialog = false },
                accentColor = themeHighlightColor,
                showArtistAlbumDialog = showArtistAlbumDialog,
                onDismissArtistAlbumDialog = { showArtistAlbumDialog = false },
                actionSong = actionSong,
                onDismissActionSongDialog = {
                    val songToRestore = actionSong
                    actionSong = null
                    if (songToRestore != null) {
                        val index =
                            playlistSongs.indexOfFirst {
                                (it.songMid.isNotBlank() && it.songMid == songToRestore.songMid) ||
                                    (it.songId != 0L && it.songId == songToRestore.songId)
                            }
                        if (index >= 0) {
                            dynamicReturnTargetIndex = index
                            isPlayAllFocused = false
                            coroutineScope.launch {
                                for (attempt in 0..3) {
                                    kotlinx.coroutines.delay(if (attempt == 0) 50L else 40L)
                                    if (returnSongRequester.requestFocusSafely()) {
                                        break
                                    }
                                }
                            }
                        }
                    }
                },
                onNavigateToArtist = { mid, name ->
                    actionSong?.let { song ->
                        val index =
                            playlistSongs.indexOfFirst {
                                (it.songMid.isNotBlank() && it.songMid == song.songMid) ||
                                    (it.songId != 0L && it.songId == song.songId)
                            }
                        PlaylistScreenCache.setTargetReturnSong(song, index)
                    }
                    actionSong = null
                    onNavigateToArtist(mid, name)
                },
                onNavigateToAlbum = { mid, name ->
                    actionSong?.let { song ->
                        val index =
                            playlistSongs.indexOfFirst {
                                (it.songMid.isNotBlank() && it.songMid == song.songMid) ||
                                    (it.songId != 0L && it.songId == song.songId)
                            }
                        PlaylistScreenCache.setTargetReturnSong(song, index)
                    }
                    actionSong = null
                    onNavigateToAlbum(mid, name)
                },
            )
        },
    )
}

private fun FocusRequester.requestFocusSafely(logFailure: Boolean = true): Boolean =
    try {
        requestFocus()
        true
    } catch (e: Exception) {
        if (logFailure) {
            Log.w("PlaylistScreenMode", "Focus request failed", e)
        }
        false
    }
