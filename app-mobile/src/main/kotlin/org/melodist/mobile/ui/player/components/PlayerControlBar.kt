package org.melodist.mobile.ui.player.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.mobile.ui.theme.isAppInDarkTheme
import org.melodist.playback.PlaybackLoopMode
import org.melodist.core.ui.R as CoreUiR

@Composable
fun PlayerControlBar(
    isPlaying: Boolean,
    loopMode: PlaybackLoopMode,
    isRadioMode: Boolean,
    animatedAccentColor: Color,
    contentPrimary: Color,
    onTogglePlayPause: () -> Unit,
    onToggleLoopMode: () -> Unit,
    onOpenQueue: () -> Unit,
    isMuted: Boolean = false,
    isLandscape: Boolean = false,
    showSkipButtons: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val isDark = isAppInDarkTheme()

    val playPauseContainerColor = animatedAccentColor
    val playPauseContentColor =
        if (ColorUtils.calculateLuminance(animatedAccentColor.toArgb()) < 0.45) {
            Color.White
        } else {
            Color(0xFF1C1B1F)
        }

    // 横竖屏过渡动画参数
    val animSpec =
        tween<androidx.compose.ui.unit.Dp>(
            durationMillis = 180,
            easing = androidx.compose.animation.core.FastOutSlowInEasing,
        )
    val playPauseSize by animateDpAsState(
        targetValue =
            when {
                showSkipButtons -> 54.dp
                isLandscape -> 46.dp
                else -> 68.dp
            },
        animationSpec = animSpec,
        label = "pp_size",
    )
    val playPauseCorner by animateDpAsState(
        targetValue =
            when {
                showSkipButtons -> 16.dp
                isLandscape -> 23.dp
                else -> 24.dp
            },
        animationSpec = animSpec,
        label = "pp_corner",
    )
    val playPauseIconSize by animateDpAsState(
        targetValue =
            when {
                showSkipButtons -> 30.dp
                isLandscape -> 26.dp
                else -> 38.dp
            },
        animationSpec = animSpec,
        label = "pp_icon_size",
    )

    val auxBtnSize by animateDpAsState(
        targetValue =
            when {
                showSkipButtons -> 36.dp
                isLandscape -> 38.dp
                else -> 48.dp
            },
        animationSpec = animSpec,
        label = "aux_size",
    )
    val auxBtnCorner by animateDpAsState(targetValue = if (isLandscape) 19.dp else 16.dp, animationSpec = animSpec, label = "aux_corner")
    val auxIconSize by animateDpAsState(
        targetValue =
            when {
                showSkipButtons -> 20.dp
                isLandscape -> 20.dp
                else -> 24.dp
            },
        animationSpec = animSpec,
        label = "aux_icon_size",
    )

    val padHorizontal by animateDpAsState(
        targetValue =
            when {
                showSkipButtons -> 0.dp
                isLandscape -> 12.dp
                else -> 32.dp
            },
        animationSpec = animSpec,
        label = "pad_h",
    )
    val padBottom by animateDpAsState(
        targetValue = if (isLandscape || showSkipButtons) 0.dp else 16.dp,
        animationSpec = animSpec,
        label = "pad_b",
    )

    val safeAuxBtnCorner = auxBtnCorner.coerceAtLeast(0.dp)
    val safePlayPauseCorner = playPauseCorner.coerceAtLeast(0.dp)
    val safePadH = padHorizontal.coerceAtLeast(0.dp)
    val safePadB = padBottom.coerceAtLeast(0.dp)

    val auxButtonShape = RoundedCornerShape(safeAuxBtnCorner)
    val auxButtonBgColor =
        if (isDark) {
            Color.White.copy(alpha = if (isLandscape) 0.08f else 0.06f)
        } else {
            Color.Black.copy(alpha = if (isLandscape) 0.05f else 0.04f)
        }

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

    val prevInteractionSource = remember { MutableInteractionSource() }
    val isPrevPressed by prevInteractionSource.collectIsPressedAsState()
    val prevScale by animateFloatAsState(
        targetValue = if (isPrevPressed) 0.86f else 1f,
        animationSpec =
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        label = "prev_scale",
    )

    val nextInteractionSource = remember { MutableInteractionSource() }
    val isNextPressed by nextInteractionSource.collectIsPressedAsState()
    val nextScale by animateFloatAsState(
        targetValue = if (isNextPressed) 0.86f else 1f,
        animationSpec =
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        label = "next_scale",
    )

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = safePadH)
                .padding(bottom = safePadB),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (isLandscape && !showSkipButtons) Arrangement.SpaceEvenly else Arrangement.SpaceBetween,
    ) {
        // 循环模式按键
        val loopIconContent: @Composable () -> Unit = {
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
                label = "LoopModeIconTransition",
            ) { mode ->
                val isSingleRepeat = showSkipButtons && mode == PlaybackLoopMode.SingleRepeat
                Icon(
                    imageVector =
                        when (mode) {
                            PlaybackLoopMode.ListRepeat -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_repeat)
                            PlaybackLoopMode.SingleRepeat -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_repeat_one)
                            PlaybackLoopMode.Shuffle -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_shuffle)
                        },
                    contentDescription = loopMode.label,
                    tint =
                        if (isSingleRepeat) {
                            animatedAccentColor
                        } else {
                            contentPrimary.copy(alpha = if (showSkipButtons) 0.72f else 0.85f)
                        },
                    modifier = Modifier.size(auxIconSize.coerceAtLeast(1.dp)),
                )
            }
        }

        if (showSkipButtons) {
            IconButton(
                onClick = onToggleLoopMode,
                interactionSource = loopInteractionSource,
                modifier =
                    Modifier
                        .size(auxBtnSize.coerceAtLeast(1.dp))
                        .graphicsLayer {
                            scaleX = loopScale
                            scaleY = loopScale
                        },
                content = loopIconContent,
            )
        } else {
            FilledTonalIconButton(
                onClick = onToggleLoopMode,
                enabled = true,
                interactionSource = loopInteractionSource,
                shape = auxButtonShape,
                colors =
                    IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = auxButtonBgColor,
                        contentColor = contentPrimary,
                    ),
                modifier =
                    Modifier
                        .size(auxBtnSize.coerceAtLeast(1.dp))
                        .graphicsLayer {
                            scaleX = loopScale
                            scaleY = loopScale
                        },
                content = loopIconContent,
            )
        }

        if (showSkipButtons && onPlayPrevious != null) {
            IconButton(
                onClick = onPlayPrevious,
                interactionSource = prevInteractionSource,
                modifier =
                    Modifier
                        .size(42.dp)
                        .graphicsLayer {
                            scaleX = prevScale
                            scaleY = prevScale
                        },
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_skip_previous),
                    contentDescription = "上一曲",
                    tint = contentPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        FilledIconButton(
            onClick = onTogglePlayPause,
            interactionSource = playPauseInteractionSource,
            modifier =
                Modifier
                    .size(playPauseSize.coerceAtLeast(1.dp))
                    .graphicsLayer {
                        scaleX = playPauseScale
                        scaleY = playPauseScale
                    }.shadow(
                        elevation = 4.dp,
                        shape = RoundedCornerShape(safePlayPauseCorner),
                        spotColor = animatedAccentColor.copy(alpha = if (isDark) 0.38f else 0.22f),
                        ambientColor = animatedAccentColor.copy(alpha = 0.08f),
                        clip = false,
                    ),
            shape = RoundedCornerShape(safePlayPauseCorner),
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = playPauseContainerColor,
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
                label = "PlayPauseIconTransition",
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
                    modifier = Modifier.size(playPauseIconSize.coerceAtLeast(1.dp)),
                )
            }
        }

        if (showSkipButtons && onPlayNext != null) {
            IconButton(
                onClick = onPlayNext,
                interactionSource = nextInteractionSource,
                modifier =
                    Modifier
                        .size(42.dp)
                        .graphicsLayer {
                            scaleX = nextScale
                            scaleY = nextScale
                        },
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_skip_next),
                    contentDescription = "下一曲",
                    tint = contentPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        val queueIconContent: @Composable () -> Unit = {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_queue_music),
                contentDescription = if (isRadioMode) "猜你喜欢队列" else "播放队列",
                tint = contentPrimary.copy(alpha = if (showSkipButtons) 0.72f else 0.85f),
                modifier = Modifier.size(auxIconSize.coerceAtLeast(1.dp)),
            )
        }

        if (showSkipButtons) {
            IconButton(
                onClick = onOpenQueue,
                interactionSource = queueInteractionSource,
                modifier =
                    Modifier
                        .size(auxBtnSize.coerceAtLeast(1.dp))
                        .graphicsLayer {
                            scaleX = queueScale
                            scaleY = queueScale
                        },
                content = queueIconContent,
            )
        } else {
            FilledTonalIconButton(
                onClick = onOpenQueue,
                enabled = true,
                interactionSource = queueInteractionSource,
                shape = auxButtonShape,
                colors =
                    IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = auxButtonBgColor,
                        contentColor = contentPrimary.copy(alpha = 0.85f),
                    ),
                modifier =
                    Modifier
                        .size(auxBtnSize.coerceAtLeast(1.dp))
                        .graphicsLayer {
                            scaleX = queueScale
                            scaleY = queueScale
                        },
                content = queueIconContent,
            )
        }
    }
}
