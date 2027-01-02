package org.melodist.mobile.ui.player

import android.app.Activity
import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.getSongCommentCount
import org.melodist.mobile.ui.components.AudioQualityBottomSheet
import org.melodist.mobile.ui.components.FullScreenCoverViewer
import org.melodist.mobile.ui.components.ListenTogetherBottomSheet
import org.melodist.mobile.ui.components.ListenTogetherChatSheet
import org.melodist.mobile.ui.components.SongActionBottomSheet
import org.melodist.mobile.ui.lyrics.LyricsMobileView
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.mobile.ui.player.components.PlayerControlBar
import org.melodist.mobile.ui.player.components.PlayerCoverCarousel
import org.melodist.mobile.ui.player.components.PlayerMonetCacheManager
import org.melodist.mobile.ui.player.components.PlayerMonetColors
import org.melodist.mobile.ui.player.components.PlayerProgressSlider
import org.melodist.mobile.ui.player.components.PlayerSongInfoSection
import org.melodist.mobile.ui.theme.isAppInAmoledDark
import org.melodist.mobile.ui.theme.isAppInDarkTheme
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.ListenTogetherManager
import org.melodist.playback.PlaybackLoopMode
import org.melodist.playback.PlaybackManager
import kotlin.math.abs
import kotlin.math.roundToInt

enum class PlayerDisplayMode {
    Cover,
    Lyrics,
}

@Composable
fun FullPlayerSheet(
    song: Song?,
    isPlaying: Boolean,
    loopMode: PlaybackLoopMode,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    onCollapseAndNavigate: ((() -> Unit) -> Unit)? = null,
    onTogglePlayPause: () -> Unit = { PlaybackManager.togglePlayPause() },
    onPlayNext: () -> Unit = { PlaybackManager.playNext() },
    onPlayPrevious: () -> Unit = { PlaybackManager.playPrevious() },
    onSeekTo: (Long) -> Unit = { PlaybackManager.seekTo(it) },
    onToggleLoopMode: () -> Unit = { PlaybackManager.cycleLoopMode() },
    onDragStart: (() -> Unit)? = null,
    onDragDown: ((Float) -> Unit)? = null,
    onDragDownEnd: ((Float) -> Unit)? = null,
    onDragDownCancel: (() -> Unit)? = null,
    isFullyExpanded: Boolean = true,
) {
    val context = LocalContext.current
    val navController = LocalAppNavigation.current
    val lyrics by PlaybackManager.lyrics.collectAsState()
    val durationMs by PlaybackManager.durationMs.collectAsState()
    val playlist by PlaybackManager.playlist.collectAsState()
    val currentIndex by PlaybackManager.currentIndex.collectAsState()
    val isRadioMode by PlaybackManager.isRadioMode.collectAsState()
    val isMuted by PlaybackManager.isMuted.collectAsState()
    var displayMode by remember { mutableStateOf(PlayerDisplayMode.Cover) }

    val isFavSupported = remember(song) { PlaybackManager.isSongFavoriteSupported(song) }
    val isFavorite =
        PlaybackManager.favoriteSongMids
            .collectAsState()
            .value
            .contains(song?.songMid)

    val remotePrevSong by PlaybackManager.remotePrevSong.collectAsState()
    val remoteNextSong by PlaybackManager.remoteNextSong.collectAsState()
    val isRemoteActive by PlaybackManager.isRemoteActive.collectAsState()

    LaunchedEffect(song?.songId) {
        val songId = song?.songId ?: 0L
        if (songId > 0L && song?.isLocal != true && song?.isWebDav != true) {
            MusicApiService.shared.getSongCommentCount(songId)
        }
    }

    val isBothVip by ListenTogetherManager.isBothVip.collectAsState()
    val currentRoom by ListenTogetherManager.currentRoom.collectAsState()
    val effectiveVipTier by org.melodist.api.PlaybackCredentialsManager.effectiveVipTierFlow
        .collectAsState()

    val prevSong =
        remember(playlist, currentIndex, loopMode, song?.songMid, isRemoteActive, remotePrevSong, isBothVip, currentRoom, effectiveVipTier) {
            PlaybackManager.getPreviousSong()
        }
    val nextSong =
        remember(playlist, currentIndex, loopMode, song?.songMid, isRemoteActive, remoteNextSong, isBothVip, currentRoom, effectiveVipTier) {
            PlaybackManager.getNextSong()
        }

    val cachedColors =
        remember(song?.songMid) {
            song?.songMid?.let { PlayerMonetCacheManager.get(it) }
        }
    val primaryColor = MaterialTheme.colorScheme.primary
    val defaultMonetColors =
        remember(primaryColor) {
            PlayerMonetColors(
                accentColor = primaryColor,
                highlightColor = primaryColor,
            )
        }
    var monetColors by remember(song?.songMid) {
        mutableStateOf<PlayerMonetColors>(cachedColors ?: defaultMonetColors)
    }

    LaunchedEffect(song?.songMid, song?.coverUrl) {
        if (song == null) {
            monetColors = defaultMonetColors
            return@LaunchedEffect
        }
        val cached = PlayerMonetCacheManager.get(song.songMid)
        if (cached != null) {
            monetColors = cached
            return@LaunchedEffect
        }
        val extracted = PlayerMonetCacheManager.extractAndCache(context, song)
        if (extracted != null) {
            monetColors = extracted
        }
    }

    val isDark = isAppInDarkTheme()
    val isAmoled = isAppInAmoledDark()

    val animatedAccentColor by animateColorAsState(
        targetValue = monetColors.getAccentColor(isDark),
        animationSpec = tween(650),
        label = "monet_accent_color",
    )
    val animatedHighlightColor by animateColorAsState(
        targetValue = monetColors.getHighlightColor(isDark),
        animationSpec = tween(650),
        label = "monet_highlight_color",
    )

    val view = LocalView.current
    val window = (context as? Activity)?.window
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val shouldHideStatusBar = isLandscape && isFullyExpanded

    DisposableEffect(window, view, isDark, shouldHideStatusBar) {
        if (window != null && !view.isInEditMode) {
            val controller = WindowInsetsControllerCompat(window, view)
            val originalStatus = controller.isAppearanceLightStatusBars
            val originalNav = controller.isAppearanceLightNavigationBars
            val originalBehavior = controller.systemBarsBehavior
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
            if (shouldHideStatusBar) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.statusBars())
            }
            onDispose {
                controller.isAppearanceLightStatusBars = originalStatus
                controller.isAppearanceLightNavigationBars = originalNav
                if (shouldHideStatusBar) {
                    controller.systemBarsBehavior = originalBehavior
                    controller.show(WindowInsetsCompat.Type.statusBars())
                }
            }
        } else {
            onDispose {}
        }
    }

    val targetBgColor = monetColors.getBackgroundColor(isDark = isDark, isAmoled = isAmoled)
    val animatedBgColor by animateColorAsState(
        targetValue = targetBgColor,
        animationSpec = tween(650),
        label = "monet_bg_color",
    )
    val solidBgColor = animatedBgColor
    val menuContainerColor = if (isDark && isAmoled) lerp(solidBgColor, Color.White, 0.08f) else solidBgColor
    val contentPrimary = if (isDark) MaterialTheme.colorScheme.onSurface else Color(0xFF1C1B1F)
    val contentSecondary = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF49454F)
    val contentTertiary = if (isDark) MaterialTheme.colorScheme.outline else Color(0xFF79747E)
    val controlContainerColor = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)

    val currentTier by PlaybackManager.currentTier.collectAsState()
    val isCurrentTrackFromCache by PlaybackManager.isCurrentTrackFromCache.collectAsState()
    val availableTiers by PlaybackManager.availableTiers.collectAsState()
    val currentTrackSpec by PlaybackManager.currentTrackSpec.collectAsState()
    val probedQualityOptions by PlaybackManager.probedQualityOptions.collectAsState()
    val isProbingQuality by PlaybackManager.isProbingQuality.collectAsState()
    val isListenTogetherTrial by PlaybackManager.isListenTogetherTrialActive.collectAsState()
    var showQualitySheet by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showListenTogetherChatSheet by remember { mutableStateOf(false) }
    var showListenTogetherRoomSheet by remember { mutableStateOf(false) }
    LaunchedEffect(currentRoom) {
        if (currentRoom == null) {
            showListenTogetherChatSheet = false
        }
    }
    val requestOpenQueue by PlaybackManager.showQueueSheetFlow.collectAsState()
    LaunchedEffect(requestOpenQueue) {
        if (requestOpenQueue) {
            showQueueSheet = true
            PlaybackManager.consumeOpenQueueSheet()
        }
    }
    var actionTargetSong by remember { mutableStateOf<Song?>(null) }
    var coverTargetSong by remember { mutableStateOf<Song?>(null) }

    val coroutineScope = rememberCoroutineScope()
    val internalSheetOffsetY = remember { Animatable(0f) }
    val verticalVelocityTracker = remember { VelocityTracker() }
    var accumulatedDragY by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current

    val verticalDismissModifier: (Boolean) -> Modifier = { enabled ->
        Modifier.pointerInput(displayMode, enabled) {
            if (enabled) {
                detectVerticalDragGestures(
                    onDragStart = {
                        accumulatedDragY = 0f
                        verticalVelocityTracker.resetTracking()
                        onDragStart?.invoke()
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        accumulatedDragY += dragAmount
                        verticalVelocityTracker.addPosition(change.uptimeMillis, Offset(0f, accumulatedDragY))
                        if (onDragDown != null) {
                            onDragDown(dragAmount)
                        } else {
                            coroutineScope.launch {
                                internalSheetOffsetY.snapTo((internalSheetOffsetY.value + dragAmount).coerceAtLeast(0f))
                            }
                        }
                    },
                    onDragEnd = {
                        val velocityY = verticalVelocityTracker.calculateVelocity().y
                        if (onDragDownEnd != null) {
                            onDragDownEnd(velocityY)
                        } else {
                            val currentOffset = internalSheetOffsetY.value
                            val dismissThreshold = (size.height * 0.32f).coerceAtLeast(with(density) { 72.dp.toPx() })
                            val shouldDismiss =
                                when {
                                    velocityY > 500f -> true
                                    velocityY < -400f -> false
                                    else -> currentOffset > dismissThreshold
                                }
                            if (shouldDismiss) {
                                coroutineScope.launch {
                                    internalSheetOffsetY.animateTo(size.height.toFloat(), tween(200, easing = FastOutSlowInEasing))
                                    onCollapse()
                                    internalSheetOffsetY.snapTo(0f)
                                }
                            } else {
                                coroutineScope.launch {
                                    internalSheetOffsetY.animateTo(0f, spring(dampingRatio = Spring.DampingRatioLowBouncy))
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        if (onDragDownCancel != null) {
                            onDragDownCancel()
                        } else {
                            coroutineScope.launch {
                                internalSheetOffsetY.animateTo(0f)
                            }
                        }
                    },
                )
            }
        }
    }

    val handleTogglePlayPause: () -> Unit = {
        if (isMuted) {
            PlaybackManager.setMuted(false)
            val preferred = PlaybackManager.preferredTier.value
            if (PlaybackManager.currentTier.value != preferred) {
                PlaybackManager.switchTier(preferred)
            } else if (!isPlaying) {
                onTogglePlayPause()
            }
        } else {
            onTogglePlayPause()
        }
    }

    val openQualitySheetAction: () -> Unit = {
        if (isListenTogetherTrial) {
            PlaybackManager.notifyUser("试听音乐不支持切换音质哦")
        } else if (!PlaybackManager.isPureLocalOrWebDavSong(song)) {
            PlaybackManager.ensureQualityProbed()
            showQualitySheet = true
        }
    }

    fun performPlayerNavigation(navigateAction: () -> Unit) {
        if (onCollapseAndNavigate != null) {
            onCollapseAndNavigate(navigateAction)
        } else {
            onCollapse()
            navigateAction()
        }
    }
    val onNavigateToArtist: (String, String) -> Unit = { artistMid, artistName ->
        performPlayerNavigation {
            navController.navigateToArtist(artistMid, artistName)
        }
    }
    val onNavigateToAlbum: (String, String) -> Unit = { albumMid, albumName ->
        performPlayerNavigation {
            navController.navigateToAlbum(albumMid, albumName)
        }
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .offset {
                    if (onDragDown == null) {
                        IntOffset(0, internalSheetOffsetY.value.roundToInt().coerceAtLeast(0))
                    } else {
                        IntOffset.Zero
                    }
                }.background(solidBgColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ).then(verticalDismissModifier(displayMode == PlayerDisplayMode.Cover)),
    ) {
        if (isLandscape) {
            FullPlayerLandscapeLayout(
                song = song,
                prevSong = prevSong,
                nextSong = nextSong,
                lyrics = lyrics,
                durationMs = durationMs,
                isPlaying = isPlaying,
                isMuted = isMuted,
                loopMode = loopMode,
                isRadioMode = isRadioMode,
                isFavorite = isFavorite,
                isFavSupported = isFavSupported,
                currentTier = currentTier,
                isListenTogetherTrial = isListenTogetherTrial,
                monetColors = monetColors,
                isDark = isDark,
                animatedAccentColor = animatedAccentColor,
                animatedHighlightColor = animatedHighlightColor,
                contentPrimary = contentPrimary,
                contentSecondary = contentSecondary,
                menuContainerColor = menuContainerColor,
                onPlayNext = onPlayNext,
                onPlayPrevious = onPlayPrevious,
                onSeekTo = onSeekTo,
                onTogglePlayPause = handleTogglePlayPause,
                onToggleLoopMode = onToggleLoopMode,
                onOpenQualitySheet = openQualitySheetAction,
                onOpenQueueSheet = { showQueueSheet = true },
                onLongClickCover = { actionTargetSong = it },
                onNavigateToArtist = onNavigateToArtist,
                onNavigateToAlbum = onNavigateToAlbum,
                currentRoom = currentRoom,
                onOpenListenTogetherChat = { showListenTogetherChatSheet = true },
                onOpenListenTogetherRoom = { showListenTogetherRoomSheet = true },
            )
        } else {
            FullPlayerPortraitLayout(
                displayMode = displayMode,
                onDisplayModeChange = { displayMode = it },
                song = song,
                prevSong = prevSong,
                nextSong = nextSong,
                lyrics = lyrics,
                durationMs = durationMs,
                isPlaying = isPlaying,
                isMuted = isMuted,
                loopMode = loopMode,
                isRadioMode = isRadioMode,
                isFavorite = isFavorite,
                isFavSupported = isFavSupported,
                currentTier = currentTier,
                isCurrentTrackFromCache = isCurrentTrackFromCache,
                monetColors = monetColors,
                isDark = isDark,
                animatedAccentColor = animatedAccentColor,
                animatedHighlightColor = animatedHighlightColor,
                controlContainerColor = controlContainerColor,
                contentPrimary = contentPrimary,
                contentSecondary = contentSecondary,
                contentTertiary = contentTertiary,
                menuContainerColor = menuContainerColor,
                lyricsDismissModifier = verticalDismissModifier(displayMode == PlayerDisplayMode.Lyrics),
                onCollapse = onCollapse,
                onPlayNext = onPlayNext,
                onPlayPrevious = onPlayPrevious,
                onSeekTo = onSeekTo,
                onTogglePlayPause = handleTogglePlayPause,
                onToggleLoopMode = onToggleLoopMode,
                onOpenQualitySheet = openQualitySheetAction,
                onOpenQueueSheet = { showQueueSheet = true },
                onLongClickCover = { actionTargetSong = it },
                onNavigateToArtist = onNavigateToArtist,
                onNavigateToAlbum = onNavigateToAlbum,
                currentRoom = currentRoom,
                onOpenListenTogetherChat = { showListenTogetherChatSheet = true },
                onOpenListenTogetherRoom = { showListenTogetherRoomSheet = true },
            )
        }

        // 音质选择弹窗
        if (showQualitySheet) {
            AudioQualityBottomSheet(
                currentTier = currentTier,
                availableTiers = availableTiers,
                currentTrackSpec = currentTrackSpec,
                probedQualityOptions = probedQualityOptions,
                songDurationSec = song?.durationSeconds ?: 0,
                isProbing = isProbingQuality,
                enforceCellularRestriction = !isRemoteActive,
                bypassHardwareCapabilityCheck = isRemoteActive,
                onSelectTier = { tier -> PlaybackManager.switchTier(tier) },
                onDismissRequest = { showQualitySheet = false },
            )
        }

        if (showQueueSheet) {
            PlayerQueueBottomSheet(
                onDismissRequest = { showQueueSheet = false },
                onNavigate = { navigateAction ->
                    showQueueSheet = false
                    if (onCollapseAndNavigate != null) {
                        onCollapseAndNavigate(navigateAction)
                    } else {
                        onCollapse()
                        navigateAction()
                    }
                },
            )
        }

        // 歌曲更多操作弹窗
        actionTargetSong?.let { targetSong ->
            SongActionBottomSheet(
                song = targetSong,
                onDismissRequest = { actionTargetSong = null },
                showNextPlay = false,
                showFavorite = false,
                isFromPlayer = true,
                showArtistAndAlbum = false,
                onViewCover = { coverTargetSong = targetSong },
                onNavigate = { navigateAction ->
                    actionTargetSong = null
                    if (onCollapseAndNavigate != null) {
                        onCollapseAndNavigate(navigateAction)
                    } else {
                        onCollapse()
                        navigateAction()
                    }
                },
            )
        }

        // 封面全屏大图预览
        coverTargetSong?.let { targetSong ->
            FullScreenCoverViewer(
                song = targetSong,
                onDismissRequest = { coverTargetSong = null },
            )
        }

        if (showListenTogetherChatSheet && currentRoom != null) {
            ListenTogetherChatSheet(
                onDismissRequest = { showListenTogetherChatSheet = false },
                onOpenRoomSheet = {
                    showListenTogetherChatSheet = false
                    showListenTogetherRoomSheet = true
                },
            )
        }

        if (showListenTogetherRoomSheet) {
            song?.let { currentSong ->
                ListenTogetherBottomSheet(
                    song = currentSong,
                    onDismissRequest = { showListenTogetherRoomSheet = false },
                )
            }
        }
    }
}
