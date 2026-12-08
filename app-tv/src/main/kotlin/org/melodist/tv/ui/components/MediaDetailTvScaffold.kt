package org.melodist.tv.ui.components

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import org.melodist.tv.ui.theme.rememberIsLowPerformanceTv
import org.melodist.tv.ui.theme.rememberTvWindowMetrics
import android.view.KeyEvent as AndroidKeyEvent

enum class MediaDetailScreenMode {
    Detail,
    Player,
}

/**
 * 电视端通用媒体详情骨架屏（专辑 / 歌手通用）
 * 基于 TvSplitPlaybackScaffold 分栏底座，支持双模态播放展开与返回
 */
@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun MediaDetailTvScaffold(
    surfaceColor: Color,
    headerImageUrl: String,
    headerImageShape: Shape = RoundedCornerShape(6.dp),
    isHeaderImageCircle: Boolean = false,
    albumMid: String = "",
    artistMid: String = "",
    title: String,
    subtitle: String = "",
    metaInfo: String = "",
    description: String = "",
    songs: List<Song>,
    isLoading: Boolean = false,
    emptyMessage: String = "暂无相关曲目",
    isReturningFromPlayer: Boolean = false,
    onBack: (() -> Unit)? = null,
    onPlayAll: () -> Unit = {},
    onSongClick: (Song) -> Unit = {},
    onSongLongClick: (Song) -> Unit = {},
    onNavigateToPlayer: (() -> Unit)? = null,
    onNavigateToArtist: ((artistMid: String, artistName: String) -> Unit)? = null,
    onNavigateToAlbum: ((albumMid: String, albumName: String) -> Unit)? = null,
    onLoadMore: (() -> Unit)? = null,
    isLoadingMore: Boolean = false,
    customRightFocusRequester: FocusRequester? = null,
    playAllTrailingContent: (@Composable RowScope.(rightFocusRequester: FocusRequester?) -> Unit)? = null,
    bottomContent: (@Composable (rightFocusRequester: FocusRequester?) -> Unit)? = null,
    rightContent: (@Composable () -> Unit)? = null,
) {
    val metrics = rememberTvWindowMetrics()
    val isLowPerformanceTv = rememberIsLowPerformanceTv()
    val listState = rememberLazyListState()

    // 屏幕模式与播放态
    var screenMode by rememberSaveable { mutableStateOf(MediaDetailScreenMode.Detail) }
    var hasEverBeenInPlayerMode by rememberSaveable { mutableStateOf(false) }
    var dynamicReturnTargetIndex by remember { mutableIntStateOf(-1) }
    var isControlsHidden by remember { mutableStateOf(false) }
    var showQueueSidebar by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }
    var showArtistAlbumDialog by remember { mutableStateOf(false) }
    var lastInteractionTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val currentPlayingSong by PlaybackManager.currentSong.collectAsState()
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

    val shouldLoadMore =
        remember {
            derivedStateOf {
                val totalItems = listState.layoutInfo.totalItemsCount
                val lastVisibleItem =
                    listState.layoutInfo.visibleItemsInfo
                        .lastOrNull()
                        ?.index ?: 0
                totalItems > 0 && lastVisibleItem >= totalItems - 5
            }
        }

    LaunchedEffect(shouldLoadMore.value) {
        if (shouldLoadMore.value && !isLoadingMore && !isLoading) {
            onLoadMore?.invoke()
        }
    }

    val displayImageUrl =
        headerImageUrl.ifBlank {
            songs.firstOrNull()?.coverUrl.orEmpty()
        }
    val displayAlbumMid = albumMid
    val displayArtistMid = artistMid

    // 左右焦点导航
    val playAllFocusRequester = remember { FocusRequester() }
    val firstSongFocusRequester = remember { FocusRequester() }
    val returnSongFocusRequester = remember { FocusRequester() }
    var pageTargetFocusIndex by remember { mutableStateOf<Int?>(null) }
    val pageFocusRequester = remember { FocusRequester() }
    var isPlayAllFocused by remember { mutableStateOf(true) }
    var lastBackHandledTime by remember { mutableLongStateOf(0L) }

    val scaffoldCoroutineScope = rememberCoroutineScope()
    val returnToPlayAll: () -> Unit = {
        val now = System.currentTimeMillis()
        lastBackHandledTime = now
        isPlayAllFocused = true
        scaffoldCoroutineScope.launch {
            try {
                playAllFocusRequester.requestFocus()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MediaDetailScreenMode", "Operation failed", e)
            }
        }
    }

    LaunchedEffect(screenMode, isControlsHidden, showQueueSidebar, showQualityDialog, showTimerDialog, showArtistAlbumDialog, lastInteractionTimeMs) {
        if (screenMode == MediaDetailScreenMode.Player && !isControlsHidden && !showQueueSidebar && !showQualityDialog && !showTimerDialog &&
            !showArtistAlbumDialog
        ) {
            kotlinx.coroutines.delay(10_000L)
            isControlsHidden = true
        }
    }

    BackHandler(enabled = screenMode == MediaDetailScreenMode.Player) {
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
            screenMode = MediaDetailScreenMode.Detail
        }
    }

    // 从 Player 模式返回 Detail 模式时的焦点吸附还原
    LaunchedEffect(screenMode) {
        if (screenMode == MediaDetailScreenMode.Player) {
            hasEverBeenInPlayerMode = true
        } else if (screenMode == MediaDetailScreenMode.Detail && hasEverBeenInPlayerMode && songs.isNotEmpty()) {
            val playingIndex =
                songs.indexOfFirst {
                    (it.songMid.isNotBlank() && it.songMid == currentPlayingSong?.songMid) ||
                        (it.songId != 0L && it.songId == currentPlayingSong?.songId)
                }
            val target = if (playingIndex in songs.indices) playingIndex else 0
            dynamicReturnTargetIndex = target
            listState.scrollToItem((target - 1).coerceAtLeast(0))
            kotlinx.coroutines.delay(60)
            try {
                returnSongFocusRequester.requestFocus()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MediaDetailScreenMode", "Operation failed", e)
            }
        }
    }

    // 首次进入默认聚焦播放全部按钮
    LaunchedEffect(Unit) {
        if (!isReturningFromPlayer && screenMode == MediaDetailScreenMode.Detail) {
            kotlinx.coroutines.delay(80)
            try {
                playAllFocusRequester.requestFocus()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MediaDetailScreenMode", "Operation failed", e)
            }
        }
    }

    // 详情态下按返回键的逻辑
    if (onBack != null && screenMode == MediaDetailScreenMode.Detail) {
        BackHandler {
            val now = System.currentTimeMillis()
            if (now - lastBackHandledTime < 500L) {
                return@BackHandler
            }
            lastBackHandledTime = now
            if (!isPlayAllFocused) {
                returnToPlayAll()
            } else {
                onBack()
            }
        }
    }

    LaunchedEffect(pageTargetFocusIndex) {
        val target = pageTargetFocusIndex
        if (target != null) {
            kotlinx.coroutines.delay(60)
            try {
                pageFocusRequester.requestFocus()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MediaDetailScreenMode", "Operation failed", e)
            }
            pageTargetFocusIndex = null
        }
    }

    TvSplitPlaybackScaffold(
        surfaceColor = surfaceColor,
        isControlsHidden = (screenMode == MediaDetailScreenMode.Player && isControlsHidden),
        controlsBottomPadding =
            if (screenMode == MediaDetailScreenMode.Player) {
                100.dp
            } else {
                metrics.verticalSafePadding
            },
        leftScrollEnabled = (screenMode == MediaDetailScreenMode.Detail && bottomContent != null),
        onUserInteraction = { lastInteractionTimeMs = System.currentTimeMillis() },
        leftPanel = { coverSize ->
            val isPlayerMode = (screenMode == MediaDetailScreenMode.Player)
            val activePlayingSong = currentPlayingSong
            val effectiveCoverUrl =
                if (isPlayerMode && activePlayingSong != null && activePlayingSong.coverUrl.isNotBlank()) {
                    activePlayingSong.coverUrl
                } else {
                    displayImageUrl
                }
            val effectiveAlbumMid =
                if (isPlayerMode && activePlayingSong != null && activePlayingSong.albumMid.isNotBlank()) {
                    activePlayingSong.albumMid
                } else {
                    displayAlbumMid
                }
            val effectiveArtistMid =
                if (isPlayerMode) "" else displayArtistMid

            val isArtistScreen = isHeaderImageCircle || effectiveArtistMid.isNotBlank()

            // 统一大屏大封面展示 (320dp 居中)
            if (effectiveCoverUrl.isNotEmpty() || effectiveAlbumMid.isNotEmpty() || effectiveArtistMid.isNotEmpty()) {
                MelodistElevatedCover(
                    coverUrl = effectiveCoverUrl,
                    albumMid = effectiveAlbumMid,
                    artistMid = effectiveArtistMid,
                    visualMid = if (isPlayerMode) activePlayingSong?.visualMid.orEmpty() else "",
                    songMid = if (isPlayerMode) activePlayingSong?.songMid.orEmpty() else "",
                    contentDescription = if (isPlayerMode) activePlayingSong?.name.orEmpty() else title,
                    shape = if (isPlayerMode) RoundedCornerShape(6.dp) else headerImageShape,
                    isCircle = if (isPlayerMode) false else isHeaderImageCircle,
                    modifier = Modifier.size(coverSize),
                    errorContent = {
                        val iconVector = if (isArtistScreen && !isPlayerMode) Icons.Filled.Person else Icons.Filled.Album
                        Icon(
                            imageVector = iconVector,
                            contentDescription = if (isPlayerMode) activePlayingSong?.name.orEmpty() else title,
                            tint = Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.size(coverSize * 0.40f),
                        )
                    },
                )
            } else {
                Box(
                    modifier =
                        Modifier
                            .size(coverSize)
                            .clip(if (!isPlayerMode && isHeaderImageCircle) CircleShape else headerImageShape)
                            .background(MelodistColors.ContainerDarkSecondary),
                    contentAlignment = Alignment.Center,
                ) {
                    val iconVector = if (isArtistScreen && !isPlayerMode) Icons.Filled.Person else Icons.Filled.Album
                    Icon(
                        imageVector = iconVector,
                        contentDescription = if (isPlayerMode) activePlayingSong?.name.orEmpty() else title,
                        tint = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.size(coverSize * 0.40f),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            AnimatedContent(
                targetState = isPlayerMode,
                transitionSpec = {
                    fadeIn(animationSpec = tween(durationMillis = 180, delayMillis = 50)) togetherWith
                        fadeOut(animationSpec = tween(durationMillis = 50))
                },
                label = "MediaDetailLeftPanelTransition",
            ) { inPlayer ->
                if (inPlayer) {
                    Column(modifier = Modifier.offset(x = 8.dp)) {
                        Text(
                            text = activePlayingSong?.name?.ifBlank { "未选择曲目" } ?: "正在载入曲目...",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            color = MelodistColors.TextPrimary,
                            style =
                                androidx.compose.ui.text.TextStyle(
                                    platformStyle =
                                        androidx.compose.ui.text
                                            .PlatformTextStyle(includeFontPadding = false),
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = activePlayingSong?.singer?.ifBlank { "未知艺术家" } ?: "正在同步曲目信息...",
                            fontSize = 16.sp,
                            color = MelodistColors.TextPrimary.copy(alpha = 0.82f),
                            style =
                                androidx.compose.ui.text.TextStyle(
                                    platformStyle =
                                        androidx.compose.ui.text
                                            .PlatformTextStyle(includeFontPadding = false),
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val albumName = activePlayingSong?.album.orEmpty()
                        if (albumName.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = albumName,
                                fontSize = 14.sp,
                                color = MelodistColors.TextPrimary.copy(alpha = 0.70f),
                                style =
                                    androidx.compose.ui.text.TextStyle(
                                        platformStyle =
                                            androidx.compose.ui.text
                                                .PlatformTextStyle(includeFontPadding = false),
                                    ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (playbackErrorMessage != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = playbackErrorMessage ?: "",
                                fontSize = 13.sp,
                                color = Color(0xFFFF6B6B),
                                maxLines = 1,
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.width(coverSize),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = title,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                                color = MelodistColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )

                            val subText =
                                when {
                                    subtitle.isNotBlank() && metaInfo.isNotBlank() -> "$subtitle · $metaInfo"
                                    subtitle.isNotBlank() -> subtitle
                                    metaInfo.isNotBlank() -> metaInfo
                                    description.isNotBlank() -> description
                                    else -> ""
                                }
                            if (subText.isNotBlank()) {
                                Text(
                                    text = subText,
                                    fontSize = 13.sp,
                                    color = MelodistColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        val activeRightFocusRequester =
                            when {
                                rightContent != null -> customRightFocusRequester
                                songs.isNotEmpty() -> firstSongFocusRequester
                                else -> null
                            }
                        val playAllButtonModifier =
                            Modifier
                                .height(42.dp)
                                .focusRequester(playAllFocusRequester)
                                .then(
                                    if (playAllTrailingContent == null) {
                                        Modifier
                                            .fillMaxWidth()
                                            .focusProperties {
                                                if (activeRightFocusRequester != null) {
                                                    right = activeRightFocusRequester
                                                }
                                            }
                                    } else {
                                        Modifier
                                    },
                                ).onFocusChanged {
                                    isPlayAllFocused = it.isFocused
                                }

                        @Composable
                        fun PlayAllButton(modifier: Modifier) {
                            Button(
                                onClick = {
                                    onPlayAll()
                                    if (isLowPerformanceTv && onNavigateToPlayer != null) {
                                        onNavigateToPlayer()
                                    } else {
                                        isControlsHidden = false
                                        lastInteractionTimeMs = System.currentTimeMillis()
                                        screenMode = MediaDetailScreenMode.Player
                                    }
                                },
                                modifier = modifier,
                                shape =
                                    ButtonDefaults.shape(
                                        shape = RoundedCornerShape(8.dp),
                                        focusedShape = RoundedCornerShape(8.dp),
                                    ),
                                colors =
                                    ButtonDefaults.colors(
                                        containerColor = Color.White.copy(alpha = 0.08f),
                                        focusedContainerColor = MelodistColors.AccentGreen,
                                        contentColor = Color.White,
                                        focusedContentColor = Color.Black,
                                    ),
                                border =
                                    ButtonDefaults.border(
                                        border =
                                            Border(
                                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.15f)),
                                                shape = RoundedCornerShape(8.dp),
                                            ),
                                        focusedBorder =
                                            Border(
                                                border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                                                shape = RoundedCornerShape(8.dp),
                                            ),
                                    ),
                                scale = ButtonDefaults.scale(focusedScale = 1.0f),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxHeight(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "播放全部",
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            text = "播放全部",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }

                        if (playAllTrailingContent != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PlayAllButton(modifier = playAllButtonModifier.weight(1.75f))
                                playAllTrailingContent(activeRightFocusRequester)
                            }
                        } else {
                            PlayAllButton(modifier = playAllButtonModifier)
                        }

                        if (bottomContent != null) {
                            bottomContent(activeRightFocusRequester)
                        }
                    }
                }
            }
        },
        rightContent = {
            // 模式 1：详情内容（外部自定义如选专辑网格，或默认曲目列表）
            val isDetailVisible = (screenMode == MediaDetailScreenMode.Detail)
            val detailProgress by animateFloatAsState(
                targetValue = if (isDetailVisible) 1f else 0f,
                animationSpec = tween(durationMillis = if (isDetailVisible) 250 else 200),
                label = "MediaDetailListTransition",
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {
                                if (isDetailVisible || detailProgress > 0f) {
                                    placeable.place(0, 0)
                                }
                            }
                        }.graphicsLayer {
                            alpha = detailProgress
                            translationX = -30f * (1f - detailProgress)
                        }.focusProperties {
                            canFocus = isDetailVisible
                            onEnter = { if (!isDetailVisible) cancelFocusChange() }
                        }.focusGroup(),
            ) {
                if (rightContent != null) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        rightContent()
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // 表头
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "#",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(44.dp),
                            )
                            Text(
                                text = "歌曲",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(0.45f),
                            )
                            Text(
                                text = "歌手",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(0.28f),
                            )
                            Text(
                                text = "专辑",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(0.27f),
                            )
                        }

                        Box(modifier = Modifier.fillMaxSize()) {
                            if (isLoading) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(text = "正在载入曲目...", color = Color.White, fontSize = 16.sp)
                                }
                            } else if (songs.isEmpty()) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(text = emptyMessage, color = Color.White, fontSize = 16.sp)
                                }
                            } else {
                                val coroutineScope = rememberCoroutineScope()
                                val rightEntrySongIndex by remember(songs.size) {
                                    derivedStateOf {
                                        val visibleItems = listState.layoutInfo.visibleItemsInfo
                                        if (visibleItems.isEmpty()) {
                                            0
                                        } else {
                                            val firstFullyVisible = visibleItems.firstOrNull { it.offset >= 0 }
                                            (firstFullyVisible ?: visibleItems.first())
                                                .index
                                                .coerceIn(0, (songs.size - 1).coerceAtLeast(0))
                                        }
                                    }
                                }

                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    contentPadding = PaddingValues(bottom = 32.dp),
                                ) {
                                    itemsIndexed(
                                        items = songs,
                                        key = { _, song -> song.songMid.ifBlank { song.songId.toString() } },
                                    ) { index, itemSong ->
                                        val isRightEntryTarget = index == rightEntrySongIndex
                                        val isTarget = index == pageTargetFocusIndex
                                        val isReturnTarget = dynamicReturnTargetIndex >= 0 && index == dynamicReturnTargetIndex
                                        val isPlaying =
                                            (currentPlayingSong?.songMid == itemSong.songMid && itemSong.songMid.isNotBlank()) ||
                                                (itemSong.songId != 0L && currentPlayingSong?.songId == itemSong.songId)
                                        TvPlaylistSongItem(
                                            index = index + 1,
                                            song = itemSong,
                                            isPlaying = isPlaying,
                                            leftFocusTarget = playAllFocusRequester,
                                            modifier =
                                                Modifier
                                                    .then(
                                                        if (isReturnTarget) {
                                                            Modifier.focusRequester(returnSongFocusRequester)
                                                        } else {
                                                            Modifier
                                                        },
                                                    ).then(
                                                        if (isTarget) {
                                                            Modifier.focusRequester(pageFocusRequester)
                                                        } else {
                                                            Modifier
                                                        },
                                                    ).then(
                                                        if (isRightEntryTarget) {
                                                            Modifier.focusRequester(firstSongFocusRequester)
                                                        } else {
                                                            Modifier
                                                        },
                                                    ).onPreviewKeyEvent { event ->
                                                        if (event.key == Key.Back || event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_BACK) {
                                                            if (event.type == KeyEventType.KeyDown) {
                                                                returnToPlayAll()
                                                            }
                                                            true
                                                        } else if (event.type == KeyEventType.KeyDown) {
                                                            when (event.key) {
                                                                Key.DirectionRight -> {
                                                                    val targetIndex = (index + 8).coerceAtMost(songs.size - 1)
                                                                    if (targetIndex > index) {
                                                                        pageTargetFocusIndex = targetIndex
                                                                        coroutineScope.launch {
                                                                            listState.animateScrollToItem(targetIndex)
                                                                        }
                                                                        true
                                                                    } else {
                                                                        false
                                                                    }
                                                                }

                                                                Key.DirectionLeft -> {
                                                                    if (index >= 8) {
                                                                        val targetIndex = (index - 8).coerceAtLeast(0)
                                                                        pageTargetFocusIndex = targetIndex
                                                                        coroutineScope.launch {
                                                                            listState.animateScrollToItem(targetIndex)
                                                                        }
                                                                        true
                                                                    } else {
                                                                        false
                                                                    }
                                                                }

                                                                else -> {
                                                                    false
                                                                }
                                                            }
                                                        } else {
                                                            false
                                                        }
                                                    },
                                            onClick = {
                                                onSongClick(itemSong)
                                                if (isLowPerformanceTv && onNavigateToPlayer != null) {
                                                    onNavigateToPlayer()
                                                } else {
                                                    isControlsHidden = false
                                                    lastInteractionTimeMs = System.currentTimeMillis()
                                                    screenMode = MediaDetailScreenMode.Player
                                                }
                                            },
                                            onLongClick = { onSongLongClick(itemSong) },
                                        )
                                    }

                                    if (isLoadingMore) {
                                        item {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 16.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "正在载入更多曲目...",
                                                    color = MelodistColors.TextMuted,
                                                    fontSize = 14.sp,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 模式 2：双语逐字歌词流
            val isPlayerVisible = (screenMode == MediaDetailScreenMode.Player)
            val lyricsProgress by animateFloatAsState(
                targetValue = if (isPlayerVisible) 1f else 0f,
                animationSpec = tween(durationMillis = if (isPlayerVisible) 300 else 200),
                label = "MediaDetailLyricsTransition",
            )
            val lyrics by PlaybackManager.lyrics.collectAsState()
            val isPlaybackLoading by PlaybackManager.isLoading.collectAsState()
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {
                                if (isPlayerVisible || lyricsProgress > 0f) {
                                    placeable.place(0, 0)
                                }
                            }
                        }.graphicsLayer {
                            alpha = lyricsProgress
                            translationX = 30f * (1f - lyricsProgress)
                        }.focusProperties {
                            canFocus = isPlayerVisible
                            onEnter = { if (!isPlayerVisible) cancelFocusChange() }
                        }.focusGroup(),
                contentAlignment = Alignment.Center,
            ) {
                if (lyrics.isNotEmpty()) {
                    val lyricsCurrentPositionMs =
                        if (isPlayerVisible) {
                            PlaybackManager.currentPositionMs.collectAsState().value
                        } else {
                            0L
                        }
                    CenterAlignedKaraokeLyricsView(
                        lyrics = lyrics,
                        currentPositionMs = lyricsCurrentPositionMs,
                        highlightColor = themeHighlightColor,
                    )
                } else if (isPlaybackLoading) {
                    Text(
                        text = "正在拉取直链与同步歌词...",
                        color = MelodistColors.TextSecondary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                    )
                } else {
                    Text(
                        text = "暂无同步歌词",
                        color = MelodistColors.TextMuted,
                        fontSize = 18.sp,
                    )
                }
            }
        },
        bottomBar = {
            val isBarVisible = (screenMode == MediaDetailScreenMode.Player && !isControlsHidden)
            val barAlpha by animateFloatAsState(
                targetValue = if (isBarVisible) 1f else 0f,
                animationSpec = tween(durationMillis = 150),
                label = "MediaDetailBottomBarAlpha",
            )
            Box(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {
                                if (isBarVisible || barAlpha > 0f) {
                                    placeable.place(0, 0)
                                }
                            }
                        }.graphicsLayer {
                            alpha = barAlpha
                        }.focusProperties {
                            canFocus = isBarVisible
                            onEnter = { if (!isBarVisible) cancelFocusChange() }
                        },
            ) {
                val durationMs by PlaybackManager.durationMs.collectAsState()
                val isPlaying by PlaybackManager.isPlaying.collectAsState()
                val favoriteSongMids by PlaybackManager.favoriteSongMids.collectAsState()
                val loopMode by PlaybackManager.loopMode.collectAsState()
                val selectedTier by PlaybackManager.currentTier.collectAsState()
                val playlist by PlaybackManager.playlist.collectAsState()
                val isTimerActive by org.melodist.playback.SleepTimerManager.isTimerActive
                    .collectAsState()
                val activePlayingSong = currentPlayingSong
                val canFavorite = PlaybackManager.isSongFavoriteSupported(activePlayingSong)
                val totalDurationMs =
                    if (durationMs > 0L) {
                        durationMs
                    } else {
                        activePlayingSong?.durationSeconds?.toLong()?.times(1000L) ?: 240000L
                    }

                val canChangeQuality = !PlaybackManager.isPureLocalOrWebDavSong(activePlayingSong)
                BottomPlayerBar(
                    modifier = Modifier.fillMaxWidth(),
                    surfaceColor = surfaceColor,
                    accentColor = themeHighlightColor,
                    horizontalPadding = metrics.horizontalSafePadding,
                    progressMsProvider = { PlaybackManager.currentPositionMs.value },
                    durationMs = totalDurationMs,
                    isPlaying = isPlaying,
                    isFavorite = activePlayingSong?.songMid in favoriteSongMids,
                    canFavorite = canFavorite,
                    isTimerActive = isTimerActive,
                    onTimerClick = { showTimerDialog = true },
                    loopMode = loopMode.label,
                    qualityLabel = AudioQualityTier.getBadge(selectedTier),
                    canChangeQuality = canChangeQuality,
                    onFavoriteClick = {
                        PlaybackManager.toggleCurrentSongFavorite()
                    },
                    onPrevClick = { PlaybackManager.playPrevious() },
                    onPlayPauseClick = { PlaybackManager.togglePlayPause() },
                    onNextClick = { PlaybackManager.playNext() },
                    onLoopClick = { PlaybackManager.cycleLoopMode() },
                    onQualityClick = {
                        if (canChangeQuality) {
                            showQualityDialog = true
                        }
                    },
                    onFullscreenClick = { isControlsHidden = true },
                    onSeekBy = { deltaMs ->
                        val currentPos = PlaybackManager.currentPositionMs.value
                        val targetMs = (currentPos + deltaMs).coerceIn(0L, totalDurationMs)
                        PlaybackManager.seekTo(targetMs)
                    },
                    autoRequestFocus = isBarVisible,
                    queueCount = playlist.size,
                    onQueueClick = { showQueueSidebar = true },
                    onDownPress = {
                        if (activePlayingSong?.canShowArtistAlbumDialog == true) {
                            showArtistAlbumDialog = true
                        }
                    },
                )
            }
        },
        overlay = {
            // 全屏模式下全屏挡板：监听任意按键退出全屏模式
            if (screenMode == MediaDetailScreenMode.Player && isControlsHidden) {
                val restoreRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    restoreRequester.requestFocus()
                }
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .focusRequester(restoreRequester)
                            .focusable()
                            .onPreviewKeyEvent { event ->
                                if (event.key == Key.Back || event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_BACK) {
                                    false
                                } else if (event.type == KeyEventType.KeyDown) {
                                    isControlsHidden = false
                                    lastInteractionTimeMs = System.currentTimeMillis()
                                    true
                                } else {
                                    true
                                }
                            }.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                isControlsHidden = false
                                lastInteractionTimeMs = System.currentTimeMillis()
                            },
                )
            }

            // 侧边栏遮罩
            if (showQueueSidebar) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { showQueueSidebar = false },
                )
            }

            val dialogPlaylist by PlaybackManager.playlist.collectAsState()
            PlayerQueueSidebar(
                playlist = dialogPlaylist,
                currentSong = currentPlayingSong,
                surfaceColor = surfaceColor,
                isOpen = showQueueSidebar,
                onSelectSong = { selectedSong ->
                    PlaybackManager.playSong(selectedSong)
                },
                onDismiss = { showQueueSidebar = false },
                modifier = Modifier.align(Alignment.CenterEnd),
            )

            // 音质切换弹窗
            if (showQualityDialog) {
                val dialogSelectedTier by PlaybackManager.currentTier.collectAsState()
                AudioQualityDialog(
                    selectedTier = dialogSelectedTier,
                    onSelectTier = {
                        PlaybackManager.switchTier(it)
                    },
                    onDismiss = { showQualityDialog = false },
                )
            }

            // 定时关闭弹窗
            if (showTimerDialog) {
                SleepTimerTvDialog(
                    accentColor = themeHighlightColor,
                    onDismiss = { showTimerDialog = false },
                )
            }

            // 歌手/专辑弹窗（播放态下按方向键下）
            val activeSong = currentPlayingSong
            if (showArtistAlbumDialog && activeSong != null && activeSong.canShowArtistAlbumDialog) {
                SongArtistAlbumDialog(
                    song = activeSong,
                    onDismissRequest = { showArtistAlbumDialog = false },
                    onSelectArtist = { mid, name ->
                        showArtistAlbumDialog = false
                        onNavigateToArtist?.invoke(mid, name)
                    },
                    onSelectAlbum = { mid, name ->
                        showArtistAlbumDialog = false
                        onNavigateToAlbum?.invoke(mid, name)
                    },
                )
            }
        },
    )
}

/**
 * 电视端媒体详情单曲项组件
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvPlaylistSongItem(
    index: Int,
    song: Song,
    isPlaying: Boolean,
    leftFocusTarget: FocusRequester? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    Card(
        onClick = onClick,
        onLongClick = if (song.canShowArtistAlbumDialog) onLongClick else null,
        modifier =
            modifier
                .fillMaxWidth()
                .height(68.dp)
                .then(
                    if (leftFocusTarget != null) {
                        Modifier.focusProperties {
                            left = leftFocusTarget
                        }
                    } else {
                        Modifier
                    },
                ),
        shape =
            CardDefaults.shape(
                shape = MelodistShapes.ButtonCorner,
                focusedShape = MelodistShapes.ButtonCorner,
            ),
        colors =
            CardDefaults.colors(
                containerColor = Color.Transparent,
                focusedContainerColor = Color.White,
                contentColor = if (isPlaying) MelodistColors.AccentGreen else Color.White,
                focusedContentColor = Color.Black,
            ),
        border =
            CardDefaults.border(
                border =
                    Border(
                        border = BorderStroke(0.dp, Color.Transparent),
                        shape = MelodistShapes.ButtonCorner,
                    ),
                focusedBorder =
                    Border(
                        border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                        shape = MelodistShapes.ButtonCorner,
                    ),
            ),
        scale =
            CardDefaults.scale(
                focusedScale = 1.02f,
            ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val rowTextColor =
                when {
                    isPlaying -> MelodistColors.AccentGreen
                    song.isUnavailable -> LocalContentColor.current.copy(alpha = 0.45f)
                    else -> LocalContentColor.current
                }

            // 序号 (44.dp)
            Text(
                text = String.format("%02d", index),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = rowTextColor,
                modifier = Modifier.width(44.dp),
            )

            // 歌曲 (45%)
            Text(
                text = if (song.isUnavailable) "${song.name} (已下架)" else song.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = rowTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(0.45f)
                        .padding(end = 12.dp),
            )

            // 歌手 (28%)
            Text(
                text = song.singer.ifBlank { "群星" },
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = rowTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(0.28f)
                        .padding(end = 12.dp),
            )

            // 专辑 (27%)
            Text(
                text = song.album.ifBlank { "单曲" },
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = rowTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.27f),
            )
        }
    }
}
