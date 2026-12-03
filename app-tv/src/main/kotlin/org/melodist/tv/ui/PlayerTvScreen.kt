package org.melodist.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.playback.SleepTimerManager
import org.melodist.tv.ui.components.AudioQualityDialog
import org.melodist.tv.ui.components.BottomPlayerBar
import org.melodist.tv.ui.components.CenterAlignedKaraokeLyricsView
import org.melodist.tv.ui.components.PlayerQueueSidebar
import org.melodist.tv.ui.components.SleepTimerTvDialog
import org.melodist.tv.ui.components.TakeoverGestureCoverCarousel
import org.melodist.tv.ui.components.TvSplitPlaybackScaffold
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MonetColorExtractor
import org.melodist.tv.ui.theme.rememberTvWindowMetrics

@Composable
fun PlayerTvScreen(
    song: Song? = null,
    surfaceColor: Color = MonetColorExtractor.DefaultSurfaceColor,
    onNavigateToArtist: (String, String) -> Unit = { _, _ -> },
    onNavigateToAlbum: (String, String) -> Unit = { _, _ -> },
    onBack: () -> Unit = {},
) {
    var showQueueSidebar by remember { mutableStateOf(false) }
    var isControlsHidden by remember { mutableStateOf(false) }
    var showArtistAlbumDialog by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }
    var lastInteractionTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(isControlsHidden, showQueueSidebar, showQualityDialog, showTimerDialog, showArtistAlbumDialog, lastInteractionTimeMs) {
        if (!isControlsHidden && !showQueueSidebar && !showQualityDialog && !showTimerDialog && !showArtistAlbumDialog) {
            delay(10_000L)
            isControlsHidden = true
        }
    }

    BackHandler(enabled = !showQueueSidebar && !showQualityDialog && !showTimerDialog && !showArtistAlbumDialog) {
        if (isControlsHidden) {
            isControlsHidden = false
            lastInteractionTimeMs = System.currentTimeMillis()
        } else {
            onBack()
        }
    }

    val metrics = rememberTvWindowMetrics()

    val currentSong by PlaybackManager.currentSong.collectAsState()
    val playlist by PlaybackManager.playlist.collectAsState()
    val isPlaying by PlaybackManager.isPlaying.collectAsState()
    val durationMs by PlaybackManager.durationMs.collectAsState()
    val selectedTier by PlaybackManager.currentTier.collectAsState()
    val lyrics by PlaybackManager.lyrics.collectAsState()
    val loopMode by PlaybackManager.loopMode.collectAsState()
    val isLoading by PlaybackManager.isLoading.collectAsState()
    val isTrial by PlaybackManager.isListenTogetherTrialActive.collectAsState()
    val isTimerActive by SleepTimerManager.isTimerActive.collectAsState()
    val errorMessage by PlaybackManager.errorMessage.collectAsState()

    val favoriteSongMids by PlaybackManager.favoriteSongMids.collectAsState()

    LaunchedEffect(song) {
        if (song != null && currentSong?.songMid != song.songMid) {
            PlaybackManager.playSong(song)
        }
    }

    LaunchedEffect(Unit) {
        if (UserSession.isLoggedIn) {
            PlaybackManager.syncFavoriteSongsAsync()
        }
    }

    val activeSong = currentSong ?: song
    val isFavorite = activeSong?.songMid in favoriteSongMids
    val songName = activeSong?.name ?: "未选择曲目"
    val songArtist = activeSong?.singer?.ifBlank { "未知艺术家" } ?: "请从歌单中选择歌曲播放"
    val songAlbum = activeSong?.album.orEmpty()
    val coverUrl = activeSong?.coverUrl ?: ""
    val themeHighlightColor =
        remember(surfaceColor) {
            org.melodist.tv.ui.theme
                .resolveTvHighlightColor(surfaceColor)
        }

    val canFavorite = PlaybackManager.isSongFavoriteSupported(activeSong)
    val totalDurationMs = if (durationMs > 0L) durationMs else (activeSong?.durationSeconds?.toLong()?.times(1000L) ?: 240000L)

    TvSplitPlaybackScaffold(
        surfaceColor = surfaceColor,
        isControlsHidden = isControlsHidden,
        onUserInteraction = { lastInteractionTimeMs = System.currentTimeMillis() },
        leftPanel = { coverSize ->
            TakeoverGestureCoverCarousel(
                currentSong = activeSong,
                coverUrl = coverUrl,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(coverSize),
            )

            Spacer(modifier = Modifier.height(14.dp))

            // +8.dp 微偏移对齐
            Column(modifier = Modifier.offset(x = 8.dp)) {
                Text(
                    text = songName,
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
                    text = songArtist,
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
                if (songAlbum.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = songAlbum,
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
                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = errorMessage ?: "",
                        fontSize = 13.sp,
                        color = Color(0xFFFF6B6B),
                        maxLines = 1,
                    )
                }
            }
        },
        rightContent = {
            if (lyrics.isNotEmpty()) {
                val lyricsCurrentPositionMs by PlaybackManager.currentPositionMs.collectAsState()
                CenterAlignedKaraokeLyricsView(
                    lyrics = lyrics,
                    currentPositionMs = lyricsCurrentPositionMs,
                    highlightColor = themeHighlightColor,
                    songMid = activeSong?.songMid.orEmpty(),
                )
            } else if (isLoading) {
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
        },
        bottomBar = {
            AnimatedVisibility(
                visible = !isControlsHidden,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter =
                    slideInVertically(
                        initialOffsetY = { it },
                        animationSpec = tween(durationMillis = 300),
                    ) + fadeIn(animationSpec = tween(durationMillis = 300)),
                exit =
                    slideOutVertically(
                        targetOffsetY = { it },
                        animationSpec = tween(durationMillis = 300),
                    ) + fadeOut(animationSpec = tween(durationMillis = 300)),
            ) {
                val canChangeQuality = !PlaybackManager.isPureLocalOrWebDavSong(activeSong) && !isTrial
                BottomPlayerBar(
                    modifier = Modifier.fillMaxWidth(),
                    surfaceColor = surfaceColor,
                    accentColor = themeHighlightColor,
                    horizontalPadding = metrics.horizontalSafePadding,
                    progressMsProvider = { PlaybackManager.currentPositionMs.value },
                    durationMs = totalDurationMs,
                    isPlaying = isPlaying,
                    isFavorite = isFavorite,
                    canFavorite = canFavorite,
                    isTimerActive = isTimerActive,
                    onTimerClick = { showTimerDialog = true },
                    loopMode = loopMode.label,
                    qualityLabel = if (isTrial) "试听" else AudioQualityTier.getBadge(selectedTier),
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
                        } else if (isTrial) {
                            PlaybackManager.notifyUser("试听音乐不支持切换音质哦")
                        }
                    },
                    onFullscreenClick = { isControlsHidden = true },
                    onSeekBy = { deltaMs ->
                        val currentPos = PlaybackManager.currentPositionMs.value
                        val targetMs = (currentPos + deltaMs).coerceIn(0L, totalDurationMs)
                        PlaybackManager.seekTo(targetMs)
                    },
                    queueCount = playlist.size,
                    onQueueClick = { showQueueSidebar = true },
                    onDownPress = {
                        if (activeSong?.canShowArtistAlbumDialog == true) {
                            showArtistAlbumDialog = true
                        }
                    },
                )
            }
        },
        overlay = {
            // 全屏模式下全屏挡板：监听任意按键仅用于退出全屏模式，阻止任何原本操作触发
            if (isControlsHidden) {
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
                                if (event.type == KeyEventType.KeyDown) {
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

            // 侧边栏外部空白点击关闭遮罩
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

            PlayerQueueSidebar(
                playlist = playlist,
                currentSong = activeSong,
                surfaceColor = surfaceColor,
                isOpen = showQueueSidebar,
                onSelectSong = { selectedSong ->
                    PlaybackManager.playSong(selectedSong)
                },
                onDismiss = { showQueueSidebar = false },
                modifier = Modifier.align(Alignment.CenterEnd),
            )

            // 浮动音质选择弹窗
            if (showQualityDialog) {
                AudioQualityDialog(
                    selectedTier = selectedTier,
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

            // 浮动歌手/专辑选择弹窗（方向键下呼出）
            if (showArtistAlbumDialog && activeSong != null && activeSong.canShowArtistAlbumDialog) {
                org.melodist.tv.ui.components.SongArtistAlbumDialog(
                    song = activeSong,
                    onDismissRequest = { showArtistAlbumDialog = false },
                    onSelectArtist = { mid, name ->
                        showArtistAlbumDialog = false
                        onNavigateToArtist(mid, name)
                    },
                    onSelectAlbum = { mid, name ->
                        showArtistAlbumDialog = false
                        onNavigateToAlbum(mid, name)
                    },
                )
            }
        },
    )
}
