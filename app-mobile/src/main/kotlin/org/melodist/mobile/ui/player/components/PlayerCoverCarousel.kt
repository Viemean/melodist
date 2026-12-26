package org.melodist.mobile.ui.player.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.theme.isAppInDarkTheme
import org.melodist.mobile.util.MobileCoverCacheResolver
import org.melodist.model.Song
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerCoverCarousel(
    currentSong: Song?,
    prevSong: Song?,
    nextSong: Song?,
    onPlayNext: () -> Unit,
    onPlayPrevious: () -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    shadowTint: Color = Color(0xFF0D1016),
    isDark: Boolean = isAppInDarkTheme(),
    bottomOverlay: (@Composable BoxScope.(dragFraction: Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    var isSettling by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var settleGeneration by remember { mutableIntStateOf(0) }

    val currentSongState by rememberUpdatedState(currentSong)
    val currentPrevSong by rememberUpdatedState(prevSong)
    val currentNextSong by rememberUpdatedState(nextSong)
    val currentOnPlayNext by rememberUpdatedState(onPlayNext)
    val currentOnPlayPrevious by rememberUpdatedState(onPlayPrevious)

    var centerSlotIndex by remember { mutableIntStateOf(0) }
    var slotSongs by remember {
        mutableStateOf(listOf(currentSong, nextSong, prevSong))
    }
    var pendingTargetSongMid by remember { mutableStateOf<String?>(null) }
    var pendingSwitch by remember { mutableStateOf<PendingTrackSwitch?>(null) }
    var dragStartSongMid by remember { mutableStateOf<String?>(null) }
    var dragPrevSongMid by remember { mutableStateOf<String?>(null) }
    var dragNextSongMid by remember { mutableStateOf<String?>(null) }

    fun flushPendingSwitch(advanceSlot: Boolean) {
        val pending = pendingSwitch ?: return
        pendingSwitch = null
        if (currentSongState?.songMid != pending.targetSongMid) {
            if (advanceSlot) {
                centerSlotIndex = (centerSlotIndex + if (pending.isNext) 1 else -1).floorMod(3)
            }
            pending.action()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            flushPendingSwitch(advanceSlot = false)
        }
    }

    fun syncSlotsToCurrent() {
        val prevSlot = (centerSlotIndex - 1).floorMod(3)
        val nextSlot = (centerSlotIndex + 1).floorMod(3)
        val updated = slotSongs.toMutableList()
        updated[centerSlotIndex] = currentSongState
        updated[nextSlot] = currentNextSong
        updated[prevSlot] = currentPrevSong
        slotSongs = updated
    }

    LaunchedEffect(currentSong, prevSong, nextSong, centerSlotIndex, isDragging, isSettling) {
        if (isDragging || isSettling) return@LaunchedEffect
        val target = pendingTargetSongMid
        if (target != null) {
            if (currentSong?.songMid == target) {
                pendingTargetSongMid = null
                syncSlotsToCurrent()
            }
        } else {
            syncSlotsToCurrent()
        }
    }

    LaunchedEffect(pendingTargetSongMid) {
        if (pendingTargetSongMid != null) {
            delay(1500L)
            pendingTargetSongMid = null
            if (!isDragging && !isSettling) {
                syncSlotsToCurrent()
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val coverFraction = if (maxHeight < maxWidth) 0.96f else 0.92f
        val coverWidthDp = minOf(maxWidth, maxHeight) * coverFraction
        val coverWidthPx = with(density) { coverWidthDp.toPx() }
        val targetCoverSizePx = coverWidthPx.toInt().coerceIn(512, 1200)
        val spacingPx = maxOf(with(density) { 24.dp.toPx() }, coverWidthPx * 0.09f)
        val fullStepPx = coverWidthPx + spacingPx
        val dragThresholdPx = coverWidthPx * 0.45f
        val minFlingDistancePx = with(density) { 72.dp.toPx() }
        val flingVelocityThreshold = 1000f

        val currentFullStepPx by rememberUpdatedState(fullStepPx)
        val currentDragThresholdPx by rememberUpdatedState(dragThresholdPx)
        val currentMinFlingDistancePx by rememberUpdatedState(minFlingDistancePx)

        val velocityTracker = remember { VelocityTracker() }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            if (!isDragging && abs(dragOffsetX) < 10f) {
                                onClick()
                            }
                        },
                        onLongClick = {
                            if (!isDragging && abs(dragOffsetX) < 10f) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onLongClick?.invoke()
                            }
                        },
                    ).pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                if (settleJob?.isActive == true) {
                                    settleGeneration++
                                    settleJob?.cancel()
                                    settleJob = null
                                    isSettling = false
                                    flushPendingSwitch(advanceSlot = true)
                                    pendingTargetSongMid = null
                                    syncSlotsToCurrent()
                                    dragOffsetX = 0f
                                }
                                isDragging = true
                                dragStartSongMid = currentSongState?.songMid
                                dragPrevSongMid = currentPrevSong?.songMid
                                dragNextSongMid = currentNextSong?.songMid
                                velocityTracker.resetTracking()
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val currentVal = dragOffsetX
                                val prospectiveOffset = currentVal + dragAmount
                                val isBlocked =
                                    (prospectiveOffset > 0f && dragPrevSongMid == null) ||
                                        (prospectiveOffset < 0f && dragNextSongMid == null)
                                val factor = if (isBlocked) 0.25f else 1.0f
                                val newOffset = currentVal + dragAmount * factor
                                dragOffsetX = newOffset
                                org.melodist.mobile.connect.MobileConnectManager.sendGestureSwipe(
                                    state = org.melodist.connect.model.GestureSwipeState.DRAGGING,
                                    fraction = (newOffset / currentFullStepPx).coerceIn(-1f, 1f),
                                )
                            },
                            onDragEnd = {
                                isDragging = false
                                val currentOffset = dragOffsetX
                                val velocityX = velocityTracker.calculateVelocity().x
                                val startSongMid = dragStartSongMid
                                val targetNextMid = dragNextSongMid
                                val targetPrevMid = dragPrevSongMid
                                val liveSongMid = currentSongState?.songMid
                                val activeFullStepPx = currentFullStepPx
                                val activeDragThresholdPx = currentDragThresholdPx
                                val activeMinFlingDistancePx = currentMinFlingDistancePx

                                val shouldPlayNext =
                                    targetNextMid != null &&
                                        (
                                            (velocityX < -flingVelocityThreshold && currentOffset < -activeMinFlingDistancePx) ||
                                                (currentOffset <= -activeDragThresholdPx)
                                        )

                                val shouldPlayPrevious =
                                    targetPrevMid != null &&
                                        (
                                            (velocityX > flingVelocityThreshold && currentOffset > activeMinFlingDistancePx) ||
                                                (currentOffset >= activeDragThresholdPx)
                                        )

                                val canTriggerNext = shouldPlayNext && liveSongMid == startSongMid
                                val alreadyAtNext = shouldPlayNext && liveSongMid != startSongMid && liveSongMid == targetNextMid
                                val canTriggerPrevious = shouldPlayPrevious && liveSongMid == startSongMid
                                val alreadyAtPrevious = shouldPlayPrevious && liveSongMid != startSongMid && liveSongMid == targetPrevMid

                                val myGen = ++settleGeneration
                                settleJob?.cancel()
                                isSettling = true
                                if (canTriggerNext) {
                                    pendingTargetSongMid = targetNextMid
                                    pendingSwitch = PendingTrackSwitch(targetNextMid, isNext = true) { currentOnPlayNext() }
                                } else if (canTriggerPrevious) {
                                    pendingTargetSongMid = targetPrevMid
                                    pendingSwitch = PendingTrackSwitch(targetPrevMid, isNext = false) { currentOnPlayPrevious() }
                                } else {
                                    pendingSwitch = null
                                }

                                settleJob =
                                    coroutineScope.launch {
                                        try {
                                            if (canTriggerNext || alreadyAtNext) {
                                                org.melodist.mobile.connect.MobileConnectManager.sendGestureSwipe(
                                                    state = org.melodist.connect.model.GestureSwipeState.SETTLING,
                                                    fraction = (currentOffset / activeFullStepPx).coerceIn(-1f, 1f),
                                                    targetFraction = -1f,
                                                    durationMs = 180L,
                                                )
                                                animate(
                                                    initialValue = currentOffset,
                                                    targetValue = -activeFullStepPx,
                                                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                                ) { value, _ ->
                                                    dragOffsetX = value
                                                }
                                                centerSlotIndex = (centerSlotIndex + 1).floorMod(3)
                                                dragOffsetX = 0f
                                                flushPendingSwitch(advanceSlot = false)
                                            } else if (canTriggerPrevious || alreadyAtPrevious) {
                                                org.melodist.mobile.connect.MobileConnectManager.sendGestureSwipe(
                                                    state = org.melodist.connect.model.GestureSwipeState.SETTLING,
                                                    fraction = (currentOffset / activeFullStepPx).coerceIn(-1f, 1f),
                                                    targetFraction = 1f,
                                                    durationMs = 180L,
                                                )
                                                animate(
                                                    initialValue = currentOffset,
                                                    targetValue = activeFullStepPx,
                                                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                                ) { value, _ ->
                                                    dragOffsetX = value
                                                }
                                                centerSlotIndex = (centerSlotIndex - 1).floorMod(3)
                                                dragOffsetX = 0f
                                                flushPendingSwitch(advanceSlot = false)
                                            } else {
                                                org.melodist.mobile.connect.MobileConnectManager.sendGestureSwipe(
                                                    state = org.melodist.connect.model.GestureSwipeState.CANCEL,
                                                    fraction = (currentOffset / activeFullStepPx).coerceIn(-1f, 1f),
                                                    targetFraction = 0f,
                                                    durationMs = 200L,
                                                )
                                                animate(
                                                    initialValue = currentOffset,
                                                    targetValue = 0f,
                                                    animationSpec =
                                                        spring(
                                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                                            stiffness = Spring.StiffnessMediumLow,
                                                        ),
                                                ) { value, _ ->
                                                    dragOffsetX = value
                                                }
                                            }
                                        } finally {
                                            if (settleGeneration == myGen) {
                                                isSettling = false
                                            }
                                        }
                                    }
                            },
                            onDragCancel = {
                                isDragging = false
                                val currentOffset = dragOffsetX
                                org.melodist.mobile.connect.MobileConnectManager.sendGestureSwipe(
                                    state = org.melodist.connect.model.GestureSwipeState.CANCEL,
                                    fraction = (currentOffset / currentFullStepPx).coerceIn(-1f, 1f),
                                    targetFraction = 0f,
                                    durationMs = 200L,
                                )
                                val myGen = ++settleGeneration
                                settleJob?.cancel()
                                isSettling = true
                                settleJob =
                                    coroutineScope.launch {
                                        try {
                                            animate(
                                                initialValue = currentOffset,
                                                targetValue = 0f,
                                                animationSpec =
                                                    spring(
                                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                                        stiffness = Spring.StiffnessMediumLow,
                                                    ),
                                            ) { value, _ ->
                                                dragOffsetX = value
                                            }
                                        } finally {
                                            if (settleGeneration == myGen) {
                                                isSettling = false
                                            }
                                        }
                                    }
                            },
                        )
                    },
            contentAlignment = Alignment.Center,
        ) {
            val prevSlot = (centerSlotIndex - 1).floorMod(3)
            val nextSlot = (centerSlotIndex + 1).floorMod(3)
            val renderOrder = listOf(prevSlot, nextSlot, centerSlotIndex)

            for (slotIndex in renderOrder) {
                key(slotIndex) {
                    val relativeStep =
                        when (slotIndex) {
                            centerSlotIndex -> 0
                            nextSlot -> 1
                            else -> -1
                        }

                    val slotSong = slotSongs.getOrNull(slotIndex)

                    if (slotSong != null) {
                        val baseX = relativeStep * fullStepPx
                        val isCenter = relativeStep == 0
                        val isPrev = relativeStep == -1
                        val isNext = relativeStep == 1

                        val overlayComposable: (@Composable BoxScope.() -> Unit)? =
                            if (isCenter && bottomOverlay != null) {
                                {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .graphicsLayer {
                                                    val dragFraction = (abs(dragOffsetX) / fullStepPx).coerceIn(0f, 1f)
                                                    alpha = (1f - dragFraction * 2.5f).coerceIn(0f, 1f)
                                                },
                                    ) {
                                        bottomOverlay(0f)
                                    }
                                }
                            } else {
                                null
                            }

                        CoverCard(
                            song = slotSong,
                            coverWidthDp = coverWidthDp,
                            targetSizePx = targetCoverSizePx,
                            shadowTint = shadowTint,
                            isDark = isDark,
                            overlay = overlayComposable,
                            modifier =
                                Modifier.graphicsLayer {
                                    val offsetVal = dragOffsetX
                                    translationX = baseX + offsetVal
                                    val scale =
                                        if (isCenter) {
                                            1f - 0.08f * (abs(offsetVal) / fullStepPx).coerceIn(0f, 1f)
                                        } else {
                                            val progress =
                                                if (isPrev) {
                                                    (offsetVal / fullStepPx).coerceIn(0f, 1f)
                                                } else {
                                                    (-offsetVal / fullStepPx).coerceIn(0f, 1f)
                                                }
                                            0.92f + 0.08f * progress
                                        }
                                    scaleX = scale
                                    scaleY = scale
                                    val dragFraction = (abs(offsetVal) / fullStepPx).coerceIn(0f, 1f)
                                    alpha =
                                        when {
                                            isCenter -> 1f - ((dragFraction - 0.45f) / 0.55f).coerceIn(0f, 1f)
                                            isPrev -> if (offsetVal > 0f) (offsetVal / (fullStepPx * 0.45f)).coerceIn(0f, 1f) else 0f
                                            isNext -> if (offsetVal < 0f) (-offsetVal / (fullStepPx * 0.45f)).coerceIn(0f, 1f) else 0f
                                            else -> 0f
                                        }
                                },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverCard(
    song: Song?,
    coverWidthDp: androidx.compose.ui.unit.Dp,
    targetSizePx: Int,
    shadowTint: Color,
    isDark: Boolean,
    overlay: (@Composable BoxScope.() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val candidates =
        remember(song?.songMid, song?.coverUrl) {
            MobileCoverCacheResolver.resolveCandidates(song)
        }

    val cardShape = RoundedCornerShape(8.dp)

    // 封面投影层
    val spotColor =
        if (isDark) {
            shadowTint.copy(alpha = 0.55f)
        } else {
            shadowTint.copy(alpha = 0.30f)
        }
    val ambientColor =
        if (isDark) {
            shadowTint.copy(alpha = 0.30f)
        } else {
            shadowTint.copy(alpha = 0.14f)
        }

    val borderModifier =
        if (isDark) {
            Modifier.border(
                width = 0.8.dp,
                brush =
                    Brush.verticalGradient(
                        colors =
                            listOf(
                                Color.White.copy(alpha = 0.18f),
                                Color.White.copy(alpha = 0.05f),
                                Color.Transparent,
                            ),
                    ),
                shape = cardShape,
            )
        } else {
            Modifier.border(
                width = 0.8.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f),
                shape = cardShape,
            )
        }

    Box(
        modifier =
            Modifier
                .size(coverWidthDp)
                .then(modifier),
        contentAlignment = Alignment.Center,
    ) {
        // 阴影层
        Spacer(
            modifier =
                Modifier
                    .fillMaxSize()
                    .shadow(
                        elevation = if (isDark) 16.dp else 12.dp,
                        shape = cardShape,
                        spotColor = spotColor,
                        ambientColor = ambientColor,
                        clip = false,
                    ).background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = cardShape,
                    ),
        )

        // 封面卡片容器
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .then(borderModifier)
                    .clip(cardShape),
            contentAlignment = Alignment.Center,
        ) {
            AlbumArtImage(
                coverUrl = song?.coverUrl,
                candidates = candidates,
                songMid = song?.songMid,
                contentDescription = song?.name ?: "封面",
                shape = cardShape,
                elevation = 0.dp,
                border = null,
                crossfade = false,
                targetSizePx = targetSizePx,
                modifier = Modifier.fillMaxSize(),
            )
            overlay?.invoke(this)
        }
    }
}

private data class PendingTrackSwitch(
    val targetSongMid: String?,
    val isNext: Boolean,
    val action: () -> Unit,
)

private fun Int.floorMod(mod: Int): Int = ((this % mod) + mod) % mod
