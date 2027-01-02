package org.melodist.mobile.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.delay
import org.melodist.mobile.ui.components.ListenTogetherPreviewPill
import org.melodist.mobile.ui.lyrics.LyricsMobileView
import org.melodist.mobile.ui.player.components.PlayerArtistAlbumMenuBox
import org.melodist.mobile.ui.player.components.PlayerControlBar
import org.melodist.mobile.ui.player.components.PlayerCoverCarousel
import org.melodist.mobile.ui.player.components.PlayerMonetColors
import org.melodist.mobile.ui.player.components.PlayerProgressSlider
import org.melodist.mobile.ui.player.components.rememberStartedPositionMs
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.model.AudioQualityTier
import org.melodist.model.ListenTogetherRoomInfo
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.playback.PlaybackLoopMode
import org.melodist.playback.PlaybackManager
import org.melodist.core.ui.R as CoreUiR

@Composable
internal fun FullPlayerLandscapeLayout(
    song: Song?,
    prevSong: Song?,
    nextSong: Song?,
    lyrics: List<LyricLine>,
    durationMs: Long,
    isPlaying: Boolean,
    isMuted: Boolean,
    loopMode: PlaybackLoopMode,
    isRadioMode: Boolean,
    isFavorite: Boolean,
    isFavSupported: Boolean,
    currentTier: AudioQualityTier,
    isListenTogetherTrial: Boolean,
    monetColors: PlayerMonetColors,
    isDark: Boolean,
    animatedAccentColor: Color,
    animatedHighlightColor: Color,
    contentPrimary: Color,
    contentSecondary: Color,
    menuContainerColor: Color,
    onPlayNext: () -> Unit,
    onPlayPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleLoopMode: () -> Unit,
    onOpenQualitySheet: () -> Unit,
    onOpenQueueSheet: () -> Unit,
    onLongClickCover: (Song?) -> Unit,
    onNavigateToArtist: (String, String) -> Unit,
    onNavigateToAlbum: (String, String) -> Unit,
    currentRoom: ListenTogetherRoomInfo? = null,
    onOpenListenTogetherChat: () -> Unit = {},
    onOpenListenTogetherRoom: () -> Unit = {},
) {
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .displayCutoutPadding()
                .navigationBarsPadding(),
    ) {
        val isLargeLandscape = maxWidth >= 840.dp && maxHeight >= 480.dp
        val badgeText =
            if (isListenTogetherTrial) {
                "试听"
            } else {
                AudioQualityTier.getBadge(currentTier)
            }

        if (isLargeLandscape) {
            val effectiveWidth = minOf(maxWidth, 1440.dp)
            val horizontalPadding = (effectiveWidth * 0.05f).coerceIn(32.dp, 64.dp)
            val verticalPadding = (maxHeight * 0.04f).coerceIn(16.dp, 32.dp)
            val columnGap = (effectiveWidth * 0.045f).coerceIn(28.dp, 60.dp)
            val availableHeight = maxHeight - verticalPadding * 2
            val maxCoverSize = (availableHeight - 216.dp).coerceAtLeast(220.dp)
            val coverBoxSize = minOf(effectiveWidth * 0.34f, maxCoverSize).coerceIn(220.dp, 396.dp)
            val contentWidth = maxOf(coverBoxSize * 0.92f, 268.dp)
            val leftColumnWidth = maxOf(coverBoxSize, contentWidth)
            val isLocalOrWebDav =
                song?.songMid?.startsWith("webdav_") == true ||
                    song?.songMid?.startsWith("local_") == true ||
                    !song?.localFilePath.isNullOrBlank()

            // 大屏横屏两栏布局：超宽屏限宽居中，左侧封面 + 音质/收藏 + 进度/5键控制，右侧歌名 + 歌词
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier =
                        Modifier
                            .widthIn(max = 1440.dp)
                            .fillMaxSize()
                            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.width(leftColumnWidth).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f, fill = false)
                                    .sizeIn(maxWidth = coverBoxSize, maxHeight = coverBoxSize)
                                    .aspectRatio(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            PlayerCoverCarousel(
                                currentSong = song,
                                prevSong = prevSong,
                                nextSong = nextSong,
                                onPlayNext = onPlayNext,
                                onPlayPrevious = onPlayPrevious,
                                onClick = {},
                                onLongClick = { onLongClickCover(song) },
                                shadowTint = monetColors.shadowTint,
                                isDark = isDark,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Column(
                            modifier = Modifier.width(contentWidth),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            LargeLandscapeActionRow(
                                badgeText = badgeText,
                                isLocalOrWebDav = isLocalOrWebDav,
                                isListenTogetherTrial = isListenTogetherTrial,
                                isFavorite = isFavorite,
                                isFavSupported = isFavSupported,
                                animatedAccentColor = animatedAccentColor,
                                contentPrimary = contentPrimary,
                                isDark = isDark,
                                onOpenQualitySheet = onOpenQualitySheet,
                                onToggleFavorite = { PlaybackManager.toggleCurrentSongFavorite() },
                            )

                            Spacer(modifier = Modifier.height(6.dp))

                            PlayerProgressSlider(
                                durationMs = durationMs,
                                accentColor = animatedAccentColor,
                                onSeekTo = onSeekTo,
                                textColor = contentSecondary,
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            PlayerControlBar(
                                isPlaying = isPlaying,
                                loopMode = loopMode,
                                isRadioMode = isRadioMode,
                                animatedAccentColor = animatedAccentColor,
                                contentPrimary = contentPrimary,
                                isMuted = isMuted,
                                onTogglePlayPause = onTogglePlayPause,
                                onToggleLoopMode = onToggleLoopMode,
                                onOpenQueue = onOpenQueueSheet,
                                isLandscape = false,
                                showSkipButtons = true,
                                onPlayPrevious = onPlayPrevious,
                                onPlayNext = onPlayNext,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(columnGap))

                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top,
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .widthIn(max = 640.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = song?.name ?: "未在播放",
                                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                                fontWeight = FontWeight.Bold,
                                color = contentPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.basicMarquee(),
                            )

                            Spacer(modifier = Modifier.height(2.dp))

                            PlayerArtistAlbumMenuBox(
                                song = song,
                                menuContainerColor = menuContainerColor,
                                contentPrimary = contentPrimary,
                                contentSecondary = contentSecondary,
                                isDark = isDark,
                                onNavigateToArtist = onNavigateToArtist,
                                onNavigateToAlbum = onNavigateToAlbum,
                            ) {
                                Text(
                                    text = song?.singer?.ifBlank { "未知歌手" } ?: "未知歌手",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = contentSecondary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                )
                            }

                            AnimatedVisibility(
                                visible = currentRoom != null,
                                enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
                            ) {
                                currentRoom?.let { activeRoom ->
                                    Box(
                                        modifier = Modifier.padding(top = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        ListenTogetherPreviewPill(
                                            room = activeRoom,
                                            contentPrimary = contentPrimary,
                                            contentSecondary = contentSecondary,
                                            accentColor = animatedAccentColor,
                                            onOpenChatSheet = onOpenListenTogetherChat,
                                            onOpenRoomSheet = onOpenListenTogetherRoom,
                                            compact = false,
                                            maxWidth = 320.dp,
                                        )
                                    }
                                }
                            }
                        }

                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            val lyricPositionState = rememberStartedPositionMs()
                            LyricsMobileView(
                                lyrics = lyrics,
                                currentPositionMsProvider = { lyricPositionState.value },
                                onSeekTo = onSeekTo,
                                highlightColor = animatedHighlightColor,
                                textColor = contentPrimary.copy(alpha = 0.72f),
                                transColor = contentPrimary.copy(alpha = 0.55f),
                                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                            )
                        }
                    }
                }
            }
        } else {
            // 手机紧凑横屏三栏布局：播放中 5 秒无操作自动收起右侧控制栏
            var areControlsVisible by remember { mutableStateOf(true) }
            var interactionTick by remember { mutableIntStateOf(0) }
            val isActuallyPlaying = isPlaying && !isMuted

            LaunchedEffect(isActuallyPlaying) {
                if (!isActuallyPlaying) {
                    delay(800L)
                    areControlsVisible = true
                }
            }

            LaunchedEffect(areControlsVisible, isActuallyPlaying, interactionTick) {
                if (areControlsVisible && isActuallyPlaying) {
                    delay(5000L)
                    areControlsVisible = false
                }
            }

            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (!areControlsVisible) {
                                    var movedBeyondSlop = false
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            if (!movedBeyondSlop) {
                                                change.consume()
                                                areControlsVisible = true
                                                interactionTick++
                                            }
                                            break
                                        }
                                        if ((change.position - down.position).getDistance() > touchSlop) {
                                            movedBeyondSlop = true
                                            break
                                        }
                                    }
                                } else {
                                    interactionTick++
                                }
                            }
                        },
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.width(260.dp).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier.size(240.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            PlayerCoverCarousel(
                                currentSong = song,
                                prevSong = prevSong,
                                nextSong = nextSong,
                                onPlayNext = onPlayNext,
                                onPlayPrevious = onPlayPrevious,
                                onClick = {},
                                onLongClick = { onLongClickCover(song) },
                                shadowTint = monetColors.shadowTint,
                                isDark = isDark,
                                bottomOverlay = {
                                    CoverCornerOverlay(
                                        badgeText = badgeText,
                                        isFavorite = isFavorite,
                                        isFavSupported = isFavSupported,
                                        animatedAccentColor = animatedAccentColor,
                                        onOpenQualitySheet = onOpenQualitySheet,
                                        onToggleFavorite = { PlaybackManager.toggleCurrentSongFavorite() },
                                        modifier = Modifier.align(Alignment.BottomCenter),
                                    )
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        PlayerProgressSlider(
                            durationMs = durationMs,
                            accentColor = animatedAccentColor,
                            onSeekTo = onSeekTo,
                            textColor = contentSecondary,
                            modifier = Modifier.width(240.dp * 0.92f),
                        )
                    }

                    Spacer(modifier = Modifier.width(20.dp))

                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top,
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp)
                                    .padding(top = 2.dp, bottom = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = song?.name ?: "未在播放",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = contentPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.basicMarquee(),
                            )

                            Spacer(modifier = Modifier.height(2.dp))

                            PlayerArtistAlbumMenuBox(
                                song = song,
                                menuContainerColor = menuContainerColor,
                                contentPrimary = contentPrimary,
                                contentSecondary = contentSecondary,
                                isDark = isDark,
                                onNavigateToArtist = onNavigateToArtist,
                                onNavigateToAlbum = onNavigateToAlbum,
                            ) {
                                Text(
                                    text = song?.singer?.ifBlank { "未知歌手" } ?: "未知歌手",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = contentSecondary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                )
                            }

                            AnimatedVisibility(
                                visible = currentRoom != null,
                                enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
                            ) {
                                currentRoom?.let { activeRoom ->
                                    Box(
                                        modifier = Modifier.padding(top = 4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        ListenTogetherPreviewPill(
                                            room = activeRoom,
                                            contentPrimary = contentPrimary,
                                            contentSecondary = contentSecondary,
                                            accentColor = animatedAccentColor,
                                            onOpenChatSheet = onOpenListenTogetherChat,
                                            onOpenRoomSheet = onOpenListenTogetherRoom,
                                            compact = true,
                                            maxWidth = 240.dp,
                                        )
                                    }
                                }
                            }
                        }

                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 2.dp),
                        ) {
                            val lyricPositionState = rememberStartedPositionMs()
                            LyricsMobileView(
                                lyrics = lyrics,
                                currentPositionMsProvider = { lyricPositionState.value },
                                onSeekTo = onSeekTo,
                                highlightColor = animatedHighlightColor,
                                textColor = contentPrimary.copy(alpha = 0.72f),
                                transColor = contentPrimary.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = areControlsVisible,
                        enter = fadeIn(tween(220)) + expandHorizontally(expandFrom = Alignment.End, animationSpec = tween(260)),
                        exit = fadeOut(tween(200)) + shrinkHorizontally(shrinkTowards = Alignment.End, animationSpec = tween(240)),
                    ) {
                        Row(modifier = Modifier.fillMaxHeight()) {
                            Spacer(modifier = Modifier.width(16.dp))

                            val auxButtonShape = RoundedCornerShape(16.dp)
                            val auxButtonBgColor =
                                if (isDark) {
                                    Color.White.copy(alpha = 0.08f)
                                } else {
                                    Color.Black.copy(alpha = 0.05f)
                                }

                            val queueInteractionSource = remember { MutableInteractionSource() }
                            val isQueuePressed by queueInteractionSource.collectIsPressedAsState()
                            val queueScale by animateFloatAsState(
                                targetValue = if (isQueuePressed) 0.86f else 1f,
                                animationSpec =
                                    spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                label = "queue_scale",
                            )

                            val playPauseInteractionSource = remember { MutableInteractionSource() }
                            val isPlayPausePressed by playPauseInteractionSource.collectIsPressedAsState()
                            val playPauseScale by animateFloatAsState(
                                targetValue = if (isPlayPausePressed) 0.88f else 1f,
                                animationSpec =
                                    spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                label = "play_pause_scale",
                            )

                            val loopInteractionSource = remember { MutableInteractionSource() }
                            val isLoopPressed by loopInteractionSource.collectIsPressedAsState()
                            val loopScale by animateFloatAsState(
                                targetValue = if (isLoopPressed) 0.86f else 1f,
                                animationSpec =
                                    spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                label = "loop_scale",
                            )

                            Column(
                                modifier = Modifier.width(60.dp).fillMaxHeight(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.SpaceEvenly,
                            ) {
                                FilledTonalIconButton(
                                    onClick = onOpenQueueSheet,
                                    interactionSource = queueInteractionSource,
                                    modifier =
                                        Modifier
                                            .size(48.dp)
                                            .graphicsLayer {
                                                scaleX = queueScale
                                                scaleY = queueScale
                                            },
                                    shape = auxButtonShape,
                                    colors =
                                        IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = auxButtonBgColor,
                                            contentColor = contentPrimary.copy(alpha = 0.85f),
                                        ),
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_queue_music),
                                        contentDescription = "播放队列",
                                        tint = contentPrimary.copy(alpha = 0.85f),
                                        modifier = Modifier.size(24.dp),
                                    )
                                }

                                val playPauseContentColor =
                                    if (ColorUtils.calculateLuminance(animatedAccentColor.toArgb()) < 0.45) {
                                        Color.White
                                    } else {
                                        Color(0xFF1C1B1F)
                                    }
                                FilledIconButton(
                                    onClick = onTogglePlayPause,
                                    interactionSource = playPauseInteractionSource,
                                    modifier =
                                        Modifier
                                            .size(58.dp)
                                            .graphicsLayer {
                                                scaleX = playPauseScale
                                                scaleY = playPauseScale
                                            }.shadow(
                                                elevation = 4.dp,
                                                shape = RoundedCornerShape(22.dp),
                                                spotColor = animatedAccentColor.copy(alpha = if (isDark) 0.38f else 0.22f),
                                                ambientColor = animatedAccentColor.copy(alpha = 0.08f),
                                                clip = false,
                                            ),
                                    shape = RoundedCornerShape(22.dp),
                                    colors =
                                        IconButtonDefaults.filledIconButtonColors(
                                            containerColor = animatedAccentColor,
                                            contentColor = playPauseContentColor,
                                        ),
                                ) {
                                    AnimatedContent(
                                        targetState = isPlaying && !isMuted,
                                        transitionSpec = {
                                            (
                                                fadeIn(
                                                    animationSpec =
                                                        AppMotion
                                                            .microEnterSpec(),
                                                ) +
                                                    scaleIn(
                                                        initialScale = 0.75f,
                                                        animationSpec =
                                                            AppMotion
                                                                .microEnterSpec(),
                                                    )
                                            ).togetherWith(
                                                fadeOut(
                                                    animationSpec =
                                                        AppMotion
                                                            .microExitSpec(),
                                                ) +
                                                    scaleOut(
                                                        targetScale = 0.75f,
                                                        animationSpec =
                                                            AppMotion
                                                                .microExitSpec(),
                                                    ),
                                            )
                                        },
                                        label = "PlayPauseLandscapeIconTransition",
                                    ) { playing ->
                                        Icon(
                                            imageVector =
                                                if (playing) {
                                                    ImageVector.vectorResource(
                                                        CoreUiR.drawable.ic_rounded_pause,
                                                    )
                                                } else {
                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow)
                                                },
                                            contentDescription = if (playing) "暂停" else "播放",
                                            modifier = Modifier.size(32.dp),
                                        )
                                    }
                                }

                                val isLoopHighlighted = loopMode == PlaybackLoopMode.SingleRepeat
                                FilledTonalIconButton(
                                    onClick = onToggleLoopMode,
                                    interactionSource = loopInteractionSource,
                                    modifier =
                                        Modifier
                                            .size(48.dp)
                                            .graphicsLayer {
                                                scaleX = loopScale
                                                scaleY = loopScale
                                            },
                                    shape = auxButtonShape,
                                    colors =
                                        IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = if (isLoopHighlighted) animatedAccentColor.copy(alpha = 0.20f) else auxButtonBgColor,
                                            contentColor = if (isLoopHighlighted) animatedAccentColor else contentPrimary.copy(alpha = 0.85f),
                                        ),
                                ) {
                                    AnimatedContent(
                                        targetState = loopMode,
                                        transitionSpec = {
                                            (
                                                fadeIn(
                                                    animationSpec =
                                                        AppMotion
                                                            .microEnterSpec(),
                                                ) +
                                                    scaleIn(
                                                        initialScale = 0.78f,
                                                        animationSpec =
                                                            AppMotion
                                                                .microEnterSpec(),
                                                    )
                                            ).togetherWith(
                                                fadeOut(
                                                    animationSpec =
                                                        AppMotion
                                                            .microExitSpec(),
                                                ) +
                                                    scaleOut(
                                                        targetScale = 0.78f,
                                                        animationSpec =
                                                            AppMotion
                                                                .microExitSpec(),
                                                    ),
                                            )
                                        },
                                        label = "LoopModeLandscapeIconTransition",
                                    ) { mode ->
                                        val loopIcon =
                                            when (mode) {
                                                PlaybackLoopMode.ListRepeat -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_repeat)
                                                PlaybackLoopMode.SingleRepeat -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_repeat_one)
                                                PlaybackLoopMode.Shuffle -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_shuffle)
                                            }
                                        Icon(
                                            imageVector = loopIcon,
                                            contentDescription = "播放模式",
                                            tint = if (isLoopHighlighted) animatedAccentColor else contentPrimary.copy(alpha = 0.85f),
                                            modifier = Modifier.size(24.dp),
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
}

@Composable
private fun LargeLandscapeActionRow(
    badgeText: String,
    isLocalOrWebDav: Boolean,
    isListenTogetherTrial: Boolean,
    isFavorite: Boolean,
    isFavSupported: Boolean,
    animatedAccentColor: Color,
    contentPrimary: Color,
    isDark: Boolean,
    onOpenQualitySheet: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val favContainerColor =
        if (isDark) {
            Color.White.copy(alpha = 0.08f)
        } else {
            Color.Black.copy(alpha = 0.05f)
        }
    val favTint = if (isFavorite) MaterialTheme.colorScheme.error else contentPrimary.copy(alpha = 0.85f)

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val badgeColor = animatedAccentColor.copy(alpha = 0.12f)
        val badgeBorder = BorderStroke(1.dp, animatedAccentColor.copy(alpha = 0.32f))

        if (isLocalOrWebDav) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeColor,
                border = badgeBorder,
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = animatedAccentColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        } else {
            Surface(
                onClick = {
                    if (isListenTogetherTrial) {
                        PlaybackManager.notifyUser("试听音乐不支持切换音质哦")
                    } else {
                        onOpenQualitySheet()
                    }
                },
                shape = RoundedCornerShape(8.dp),
                color = badgeColor,
                border = badgeBorder,
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = animatedAccentColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        if (isFavSupported) {
            FilledTonalIconButton(
                onClick = onToggleFavorite,
                modifier = Modifier.size(36.dp),
                colors =
                    IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = favContainerColor,
                        contentColor = favTint,
                    ),
            ) {
                Icon(
                    imageVector =
                        if (isFavorite) {
                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_favorite)
                        } else {
                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_favorite_border)
                        },
                    contentDescription = "收藏",
                    tint = favTint,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun CoverCornerOverlay(
    badgeText: String,
    isFavorite: Boolean,
    isFavSupported: Boolean,
    animatedAccentColor: Color,
    onOpenQualitySheet: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val favContainerColor = Color(0xFF18181C).copy(alpha = 0.24f)
    val favColor = if (isFavorite) Color(0xFFFF5252) else Color.White.copy(alpha = 0.88f)

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onOpenQualitySheet,
            shape = RoundedCornerShape(4.dp),
            color = animatedAccentColor.copy(alpha = 0.14f),
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = animatedAccentColor,
                modifier = Modifier.padding(horizontal = 4.5.dp, vertical = 1.dp),
            )
        }

        if (isFavSupported) {
            Surface(
                onClick = onToggleFavorite,
                shape = CircleShape,
                color = favContainerColor,
                modifier = Modifier.size(28.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector =
                            if (isFavorite) {
                                ImageVector.vectorResource(
                                    CoreUiR.drawable.ic_rounded_favorite,
                                )
                            } else {
                                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_favorite_border)
                            },
                        contentDescription = "收藏",
                        tint = favColor,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}
