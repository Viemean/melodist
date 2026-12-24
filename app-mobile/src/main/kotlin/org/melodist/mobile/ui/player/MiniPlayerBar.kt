package org.melodist.mobile.ui.player

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.melodist.connect.client.MobileConnectionState
import org.melodist.connect.model.DeviceType
import org.melodist.connect.model.RemoteControlMode
import org.melodist.mobile.connect.MobileConnectManager
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.player.components.rememberStartedPositionMs
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.core.ui.R as CoreUiR

private enum class MiniPlayerDragDirection {
    NONE,
    HORIZONTAL,
    VERTICAL,
}

@Composable
fun MiniPlayerBar(
    song: Song?,
    isPlaying: Boolean,
    progressFraction: (() -> Float)? = null,
    onTogglePlayPause: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayNext: () -> Unit = { PlaybackManager.playNext() },
    onPlayPrevious: () -> Unit = { PlaybackManager.playPrevious() },
    prevSong: Song? = null,
    nextSong: Song? = null,
    onDragStart: (() -> Unit)? = null,
    onDragUp: ((Float) -> Unit)? = null,
    onDragUpEnd: ((Float) -> Unit)? = null,
    onDragUpCancel: (() -> Unit)? = null,
) {
    val coroutineScope = rememberCoroutineScope()
    val dragOffsetX = remember { Animatable(0f) }
    var isDraggingHorizontal by remember { mutableStateOf(false) }
    var isSettling by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var settleGeneration by remember { mutableIntStateOf(0) }
    val connectSessionsState by MobileConnectManager.sessionsState.collectAsState()
    val remoteControlMode by MobileConnectManager.remoteControlMode.collectAsState()
    val isReceiverModeEnabled by MobileConnectManager.isReceiverModeEnabled.collectAsState()
    val standbyConnectDevices =
        remember(connectSessionsState) {
            connectSessionsState.values.mapNotNull { (it as? MobileConnectionState.Paired)?.targetDevice }
        }

    val currentSongState by rememberUpdatedState(song)
    val currentOnPlayNext by rememberUpdatedState(onPlayNext)
    val currentOnPlayPrevious by rememberUpdatedState(onPlayPrevious)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragUp by rememberUpdatedState(onDragUp)
    val currentOnDragUpEnd by rememberUpdatedState(onDragUpEnd)
    val currentOnDragUpCancel by rememberUpdatedState(onDragUpCancel)
    val currentPrevSong by rememberUpdatedState(prevSong ?: PlaybackManager.getPreviousSong())
    val currentNextSong by rememberUpdatedState(nextSong ?: PlaybackManager.getNextSong())

    var centerSlotIndex by remember { mutableIntStateOf(0) }
    var slotSongs by remember {
        mutableStateOf(listOf(song, currentNextSong, currentPrevSong))
    }
    var pendingTargetSongMid by remember { mutableStateOf<String?>(null) }
    var dragStartSongMid by remember { mutableStateOf<String?>(null) }
    var dragPrevSongMid by remember { mutableStateOf<String?>(null) }
    var dragNextSongMid by remember { mutableStateOf<String?>(null) }

    fun syncSlotsToCurrent() {
        val prevSlot = (centerSlotIndex - 1).floorMod(3)
        val nextSlot = (centerSlotIndex + 1).floorMod(3)
        val updated = slotSongs.toMutableList()
        updated[centerSlotIndex] = currentSongState
        updated[nextSlot] = currentNextSong
        updated[prevSlot] = currentPrevSong
        slotSongs = updated
    }

    LaunchedEffect(song, currentPrevSong, currentNextSong, centerSlotIndex, isDraggingHorizontal, isSettling) {
        if (isDraggingHorizontal || isSettling) return@LaunchedEffect
        val target = pendingTargetSongMid
        if (target != null) {
            if (song?.songMid == target) {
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
            if (!isDraggingHorizontal && !isSettling) {
                syncSlotsToCurrent()
            }
        }
    }

    val playPauseInteractionSource = remember { MutableInteractionSource() }
    val isPlayPausePressed by playPauseInteractionSource.collectIsPressedAsState()
    val playPauseScale by animateFloatAsState(
        targetValue = if (isPlayPausePressed) 0.88f else 1f,
        animationSpec =
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        label = "MiniPlayPauseScale",
    )

    LaunchedEffect(song?.songMid) {
        if (!isDraggingHorizontal && !isSettling) {
            dragOffsetX.snapTo(0f)
        }
    }

    val density = LocalDensity.current
    val minFlingDistancePx = with(density) { 32.dp.toPx() }
    val flingVelocityThreshold = 750f

    var dragDirection by remember { mutableStateOf(MiniPlayerDragDirection.NONE) }
    var accumulatedX by remember { mutableFloatStateOf(0f) }
    var accumulatedY by remember { mutableFloatStateOf(0f) }
    val velocityTracker = remember { VelocityTracker() }

    val cardShape = RoundedCornerShape(14.dp)

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .height(58.dp)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = {
                            velocityTracker.resetTracking()
                            dragDirection = MiniPlayerDragDirection.NONE
                            accumulatedX = 0f
                            accumulatedY = 0f
                        },
                        onDrag = { change, dragAmount ->
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            accumulatedX += dragAmount.x
                            accumulatedY += dragAmount.y

                            if (dragDirection == MiniPlayerDragDirection.NONE) {
                                val absX = kotlin.math.abs(accumulatedX)
                                val absY = kotlin.math.abs(accumulatedY)
                                if (absX > 4f || absY > 4f) {
                                    if (absX > absY) {
                                        if (settleJob?.isActive == true) {
                                            settleGeneration++
                                            settleJob?.cancel()
                                            settleJob = null
                                            isSettling = false
                                            pendingTargetSongMid = null
                                            syncSlotsToCurrent()
                                            coroutineScope.launch {
                                                dragOffsetX.snapTo(0f)
                                            }
                                        }
                                        dragDirection = MiniPlayerDragDirection.HORIZONTAL
                                        isDraggingHorizontal = true
                                        dragStartSongMid = currentSongState?.songMid
                                        dragPrevSongMid = currentPrevSong?.songMid
                                        dragNextSongMid = currentNextSong?.songMid
                                    } else {
                                        dragDirection = MiniPlayerDragDirection.VERTICAL
                                        currentOnDragStart?.invoke()
                                    }
                                }
                            }

                            when (dragDirection) {
                                MiniPlayerDragDirection.HORIZONTAL -> {
                                    change.consume()
                                    val isBlocked =
                                        (dragOffsetX.value + dragAmount.x > 0 && dragPrevSongMid == null) ||
                                            (dragOffsetX.value + dragAmount.x < 0 && dragNextSongMid == null)
                                    val factor = if (isBlocked) 0.25f else 1.0f
                                    val newOffset = dragOffsetX.value + dragAmount.x * factor
                                    val fullStepPx = with(density) { 280.dp.toPx() }
                                    MobileConnectManager.sendGestureSwipe(
                                        state = org.melodist.connect.model.GestureSwipeState.DRAGGING,
                                        fraction = (newOffset / fullStepPx).coerceIn(-1f, 1f),
                                    )
                                    coroutineScope.launch {
                                        dragOffsetX.snapTo(newOffset)
                                    }
                                }

                                MiniPlayerDragDirection.VERTICAL -> {
                                    if (dragAmount.y < 0f || accumulatedY < 0f) {
                                        change.consume()
                                        currentOnDragUp?.invoke(dragAmount.y)
                                    }
                                }

                                MiniPlayerDragDirection.NONE -> {}
                            }
                        },
                        onDragEnd = {
                            if (dragDirection == MiniPlayerDragDirection.HORIZONTAL) {
                                isDraggingHorizontal = false
                                val currentOffset = dragOffsetX.value
                                val velocityX = velocityTracker.calculateVelocity().x
                                val fullStepPx = with(density) { 280.dp.toPx() }
                                val dragThresholdPx = fullStepPx * 0.38f
                                val startSongMid = dragStartSongMid
                                val targetNextMid = dragNextSongMid
                                val targetPrevMid = dragPrevSongMid
                                val liveSongMid = currentSongState?.songMid

                                val shouldPlayNext =
                                    targetNextMid != null &&
                                        (
                                            (velocityX < -flingVelocityThreshold && currentOffset < -minFlingDistancePx) ||
                                                (currentOffset <= -dragThresholdPx)
                                        )
                                val shouldPlayPrevious =
                                    targetPrevMid != null &&
                                        (
                                            (velocityX > flingVelocityThreshold && currentOffset > minFlingDistancePx) ||
                                                (currentOffset >= dragThresholdPx)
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
                                    currentOnPlayNext()
                                } else if (canTriggerPrevious) {
                                    pendingTargetSongMid = targetPrevMid
                                    currentOnPlayPrevious()
                                }

                                settleJob =
                                    coroutineScope.launch {
                                        try {
                                            if (canTriggerNext || alreadyAtNext) {
                                                MobileConnectManager.sendGestureSwipe(
                                                    state = org.melodist.connect.model.GestureSwipeState.SETTLING,
                                                    fraction = (currentOffset / fullStepPx).coerceIn(-1f, 1f),
                                                    targetFraction = -1f,
                                                    durationMs = 280L,
                                                )
                                                dragOffsetX.animateTo(
                                                    targetValue = -fullStepPx,
                                                    animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                                                )
                                                centerSlotIndex = (centerSlotIndex + 1).floorMod(3)
                                                dragOffsetX.snapTo(0f)
                                            } else if (canTriggerPrevious || alreadyAtPrevious) {
                                                MobileConnectManager.sendGestureSwipe(
                                                    state = org.melodist.connect.model.GestureSwipeState.SETTLING,
                                                    fraction = (currentOffset / fullStepPx).coerceIn(-1f, 1f),
                                                    targetFraction = 1f,
                                                    durationMs = 280L,
                                                )
                                                dragOffsetX.animateTo(
                                                    targetValue = fullStepPx,
                                                    animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                                                )
                                                centerSlotIndex = (centerSlotIndex - 1).floorMod(3)
                                                dragOffsetX.snapTo(0f)
                                            } else {
                                                MobileConnectManager.sendGestureSwipe(
                                                    state = org.melodist.connect.model.GestureSwipeState.CANCEL,
                                                    fraction = (currentOffset / fullStepPx).coerceIn(-1f, 1f),
                                                    targetFraction = 0f,
                                                    durationMs = 260L,
                                                )
                                                dragOffsetX.animateTo(
                                                    targetValue = 0f,
                                                    animationSpec =
                                                        spring(
                                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                                            stiffness = Spring.StiffnessLow,
                                                        ),
                                                )
                                            }
                                        } finally {
                                            if (settleGeneration == myGen) {
                                                isSettling = false
                                            }
                                        }
                                    }
                            } else if (dragDirection == MiniPlayerDragDirection.VERTICAL) {
                                val velocityY = velocityTracker.calculateVelocity().y
                                val endCallback = currentOnDragUpEnd
                                if (endCallback != null) {
                                    endCallback(velocityY)
                                } else if (accumulatedY < -60f || velocityY < -600f) {
                                    currentOnClick()
                                }
                            }
                            dragDirection = MiniPlayerDragDirection.NONE
                            accumulatedX = 0f
                            accumulatedY = 0f
                        },
                        onDragCancel = {
                            if (dragDirection == MiniPlayerDragDirection.HORIZONTAL) {
                                isDraggingHorizontal = false
                                val fullStepPx = with(density) { 280.dp.toPx() }
                                MobileConnectManager.sendGestureSwipe(
                                    state = org.melodist.connect.model.GestureSwipeState.CANCEL,
                                    fraction = (dragOffsetX.value / fullStepPx).coerceIn(-1f, 1f),
                                    targetFraction = 0f,
                                    durationMs = 200L,
                                )
                                val myGen = ++settleGeneration
                                settleJob?.cancel()
                                isSettling = true
                                settleJob =
                                    coroutineScope.launch {
                                        try {
                                            dragOffsetX.animateTo(
                                                targetValue = 0f,
                                                animationSpec =
                                                    spring(
                                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                                        stiffness = Spring.StiffnessMediumLow,
                                                    ),
                                            )
                                        } finally {
                                            if (settleGeneration == myGen) {
                                                isSettling = false
                                            }
                                        }
                                    }
                            } else if (dragDirection == MiniPlayerDragDirection.VERTICAL) {
                                currentOnDragUpCancel?.invoke()
                            }
                            dragDirection = MiniPlayerDragDirection.NONE
                            accumulatedX = 0f
                            accumulatedY = 0f
                        },
                    )
                }.clickable(onClick = onClick),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        tonalElevation = 4.dp,
        shadowElevation = 3.dp,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clip(cardShape),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 歌曲信息展示区
                BoxWithConstraints(
                    modifier =
                        Modifier
                            .weight(1f)
                            .clipToBounds(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val fullStepPx = with(density) { maxWidth.toPx() + 16.dp.toPx() }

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

                                MiniPlayerSongContent(
                                    song = slotSong,
                                    modifier =
                                        Modifier.graphicsLayer {
                                            val offsetVal = dragOffsetX.value
                                            translationX = baseX + offsetVal
                                            alpha =
                                                when {
                                                    isCenter -> {
                                                        val progress = (kotlin.math.abs(offsetVal) / fullStepPx).coerceIn(0f, 1f)
                                                        (1f - progress * 0.45f).coerceIn(0.2f, 1f)
                                                    }

                                                    isPrev -> {
                                                        if (offsetVal > 0.5f) {
                                                            val progress = (offsetVal / fullStepPx).coerceIn(0f, 1f)
                                                            progress * 0.9f
                                                        } else {
                                                            0f
                                                        }
                                                    }

                                                    isNext -> {
                                                        if (offsetVal < -0.5f) {
                                                            val progress = (-offsetVal / fullStepPx).coerceIn(0f, 1f)
                                                            progress * 0.9f
                                                        } else {
                                                            0f
                                                        }
                                                    }

                                                    else -> {
                                                        0f
                                                    }
                                                }
                                        },
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                val showQuickRelayButton =
                    !isReceiverModeEnabled &&
                        remoteControlMode == RemoteControlMode.BROWSE &&
                        standbyConnectDevices.isNotEmpty()
                if (showQuickRelayButton) {
                    val localCtx = androidx.compose.ui.platform.LocalContext.current
                    var showRelayDeviceMenu by remember { mutableStateOf(false) }
                    Box {
                        androidx.compose.material3.IconButton(
                            onClick = {
                                if (standbyConnectDevices.size == 1) {
                                    val target = standbyConnectDevices.first()
                                    MobileConnectManager.switchActiveConnectDevice(target.id)
                                    MobileConnectManager.relayCurrentPlaybackToTv()
                                    android.widget.Toast
                                        .makeText(localCtx, "正在接力至 ${target.name} 播放", android.widget.Toast.LENGTH_SHORT)
                                        .show()
                                } else {
                                    showRelayDeviceMenu = true
                                }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_computer),
                                contentDescription = "快速进度接力",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        DropdownMenu(
                            expanded = showRelayDeviceMenu,
                            onDismissRequest = { showRelayDeviceMenu = false },
                        ) {
                            Text(
                                text = "进度接力",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                            standbyConnectDevices.forEach { target ->
                                DropdownMenuItem(
                                    text = { Text(target.name) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector =
                                                if (target.type == DeviceType.MOBILE) {
                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_smartphone)
                                                } else {
                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv)
                                                },
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    },
                                    onClick = {
                                        showRelayDeviceMenu = false
                                        MobileConnectManager.switchActiveConnectDevice(target.id)
                                        MobileConnectManager.relayCurrentPlaybackToTv()
                                        android.widget.Toast
                                            .makeText(localCtx, "正在接力至 ${target.name} 播放", android.widget.Toast.LENGTH_SHORT)
                                            .show()
                                    },
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }

                FilledIconButton(
                    onClick = onTogglePlayPause,
                    interactionSource = playPauseInteractionSource,
                    modifier =
                        Modifier
                            .size(40.dp)
                            .graphicsLayer {
                                scaleX = playPauseScale
                                scaleY = playPauseScale
                            },
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                ) {
                    AnimatedContent(
                        targetState = isPlaying,
                        transitionSpec = {
                            (fadeIn(animationSpec = tween(180)) + scaleIn(initialScale = 0.75f, animationSpec = tween(180)))
                                .togetherWith(
                                    fadeOut(animationSpec = tween(140)) + scaleOut(targetScale = 0.75f, animationSpec = tween(140)),
                                )
                        },
                        label = "MiniPlayPauseIconAnim",
                    ) { targetPlaying ->
                        Icon(
                            imageVector =
                                if (targetPlaying) {
                                    ImageVector.vectorResource(
                                        CoreUiR.drawable.ic_rounded_pause,
                                    )
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow)
                                },
                            contentDescription = if (targetPlaying) "暂停" else "播放",
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }

            val progressModifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .align(Alignment.BottomCenter)

            if (progressFraction != null) {
                LinearProgressIndicator(
                    progress = progressFraction,
                    modifier = progressModifier,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    gapSize = 0.dp,
                )
            } else {
                MiniPlayerProgressBar(
                    modifier = progressModifier,
                )
            }
        }
    }
}

@Composable
private fun MiniPlayerProgressBar(modifier: Modifier = Modifier) {
    val durationMs by PlaybackManager.durationMs.collectAsState()
    val throttledPositionMs by rememberStartedPositionMs(bucketMs = 500L)

    val progressFraction =
        if (durationMs > 0L) {
            (throttledPositionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        } else {
            0f
        }

    LinearProgressIndicator(
        progress = { progressFraction },
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

@Composable
private fun MiniPlayerSongContent(
    song: Song?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtImage(
            coverUrl = song?.thumbnailCoverUrl,
            songMid = song?.songMid,
            contentDescription = song?.name,
            shape = RoundedCornerShape(8.dp),
            elevation = 3.dp,
            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.12f)),
            placeholderIconSize = 22.dp,
            crossfade = false,
            modifier = Modifier.size(42.dp),
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = song?.name ?: "未在播放",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.basicMarquee(),
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = song?.singer ?: "Melodist",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

private fun Int.floorMod(mod: Int): Int = ((this % mod) + mod) % mod
