package org.melodist.mobile.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import org.melodist.mobile.ui.components.ListenTogetherPreviewPill
import org.melodist.mobile.ui.lyrics.LyricsMobileView
import org.melodist.mobile.ui.player.components.PlayerControlBar
import org.melodist.mobile.ui.player.components.PlayerCoverCarousel
import org.melodist.mobile.ui.player.components.PlayerMonetColors
import org.melodist.mobile.ui.player.components.PlayerProgressSlider
import org.melodist.mobile.ui.player.components.PlayerSongInfoSection
import org.melodist.mobile.ui.player.components.rememberStartedPositionMs
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.model.AudioQualityTier
import org.melodist.model.ListenTogetherRoomInfo
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.playback.PlaybackLoopMode
import org.melodist.playback.PlaybackManager
import kotlin.math.abs

@Composable
internal fun FullPlayerPortraitLayout(
    displayMode: PlayerDisplayMode,
    onDisplayModeChange: (PlayerDisplayMode) -> Unit,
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
    isCurrentTrackFromCache: Boolean,
    monetColors: PlayerMonetColors,
    isDark: Boolean,
    animatedAccentColor: Color,
    animatedHighlightColor: Color,
    controlContainerColor: Color,
    contentPrimary: Color,
    contentSecondary: Color,
    contentTertiary: Color,
    menuContainerColor: Color,
    onCollapse: () -> Unit,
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
    modifier: Modifier = Modifier,
    lyricsDismissModifier: Modifier = Modifier,
    currentRoom: ListenTogetherRoomInfo? = null,
    onOpenListenTogetherChat: () -> Unit = {},
    onOpenListenTogetherRoom: () -> Unit = {},
) {
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxSize()
                .displayCutoutPadding()
                .systemBarsPadding(),
    ) {
        val isCompact = maxHeight < 580.dp
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = 16.dp,
                        vertical = if (isCompact) 2.dp else 4.dp,
                    ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(if (isCompact) 24.dp else 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(width = 38.dp, height = 4.5.dp)
                            .background(contentTertiary.copy(alpha = 0.35f), CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onCollapse,
                            ),
                )
            }

            AnimatedVisibility(
                visible = currentRoom != null,
                enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
            ) {
                currentRoom?.let { activeRoom ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = if (isCompact) 2.dp else 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        ListenTogetherPreviewPill(
                            room = activeRoom,
                            contentPrimary = contentPrimary,
                            contentSecondary = contentSecondary,
                            accentColor = animatedAccentColor,
                            onOpenChatSheet = onOpenListenTogetherChat,
                            onOpenRoomSheet = onOpenListenTogetherRoom,
                            compact = isCompact,
                            maxWidth = 260.dp,
                        )
                    }
                }
            }

            // 封面与歌词区域
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = displayMode,
                    transitionSpec = {
                        if (targetState == PlayerDisplayMode.Lyrics) {
                            (
                                fadeIn(animationSpec = AppMotion.containerEnterSpec()) +
                                    scaleIn(initialScale = 0.94f, animationSpec = AppMotion.containerEnterSpec())
                            ).togetherWith(
                                fadeOut(animationSpec = AppMotion.containerExitSpec()) +
                                    scaleOut(targetScale = 1.04f, animationSpec = AppMotion.containerExitSpec()),
                            )
                        } else {
                            (
                                fadeIn(animationSpec = AppMotion.containerEnterSpec()) +
                                    scaleIn(initialScale = 1.04f, animationSpec = AppMotion.containerEnterSpec())
                            ).togetherWith(
                                fadeOut(animationSpec = AppMotion.containerExitSpec()) +
                                    scaleOut(targetScale = 0.94f, animationSpec = AppMotion.containerExitSpec()),
                            )
                        }
                    },
                    label = "PlayerCoverLyricsTransition",
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) { currentMode ->
                    if (currentMode == PlayerDisplayMode.Cover) {
                        PlayerCoverCarousel(
                            currentSong = song,
                            prevSong = prevSong,
                            nextSong = nextSong,
                            onPlayNext = onPlayNext,
                            onPlayPrevious = onPlayPrevious,
                            onClick = { onDisplayModeChange(PlayerDisplayMode.Lyrics) },
                            onLongClick = { onLongClickCover(song) },
                            shadowTint = monetColors.shadowTint,
                            isDark = isDark,
                        )
                    } else {
                        var lyricDragX by remember { mutableFloatStateOf(0f) }
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .pointerInput(Unit) {
                                        detectHorizontalDragGestures(
                                            onDragStart = { lyricDragX = 0f },
                                            onHorizontalDrag = { _, dragAmount -> lyricDragX += dragAmount },
                                            onDragEnd = {
                                                if (abs(lyricDragX) > 70f) {
                                                    onDisplayModeChange(PlayerDisplayMode.Cover)
                                                }
                                                lyricDragX = 0f
                                            },
                                            onDragCancel = { lyricDragX = 0f },
                                        )
                                    },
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
                }
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .then(lyricsDismissModifier),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(if (isCompact) 6.dp else 16.dp))

                // 歌曲信息
                PlayerSongInfoSection(
                    song = song,
                    isFavorite = isFavorite,
                    isFavSupported = isFavSupported,
                    currentTier = currentTier,
                    isFromCache = isCurrentTrackFromCache,
                    animatedAccentColor = animatedAccentColor,
                    controlContainerColor = controlContainerColor,
                    contentPrimary = contentPrimary,
                    contentSecondary = contentSecondary,
                    contentTertiary = contentTertiary,
                    onSongInfoClick = {
                        if (displayMode == PlayerDisplayMode.Lyrics) {
                            onDisplayModeChange(PlayerDisplayMode.Cover)
                        }
                    },
                    onToggleFavorite = { PlaybackManager.toggleCurrentSongFavorite() },
                    onOpenQualitySheet = onOpenQualitySheet,
                    onNavigateToArtist = onNavigateToArtist,
                    onNavigateToAlbum = onNavigateToAlbum,
                    menuContainerColor = menuContainerColor,
                    isDark = isDark,
                    isLandscape = false,
                )

                Spacer(modifier = Modifier.height(if (isCompact) 6.dp else 14.dp))

                // 进度滑块
                PlayerProgressSlider(
                    durationMs = durationMs,
                    accentColor = animatedAccentColor,
                    onSeekTo = onSeekTo,
                    textColor = contentSecondary,
                )

                Spacer(modifier = Modifier.height(if (isCompact) 6.dp else 12.dp))

                // 控制按钮栏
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
                )
            }
        }
    }
}
