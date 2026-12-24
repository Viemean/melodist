package org.melodist.mobile.ui.player

import android.content.res.Configuration
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.mobile.ui.player.components.PlayerMonetCacheManager
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.mobile.ui.theme.isAppInDarkTheme
import org.melodist.playback.PlaybackManager
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

enum class SheetExpandDirection {
    BottomToTop,
    TopToBottom,
}

class TopSheetDragController(
    val onDragStart: () -> Unit,
    val onDrag: (dragAmount: Float) -> Unit,
    val onDragEnd: (velocityY: Float, onCollapse: () -> Unit) -> Unit,
    val onDragCancel: (onCollapse: () -> Unit) -> Unit,
)

val LocalTopSheetDragController = compositionLocalOf<TopSheetDragController?> { null }

@Composable
fun PlayerContainer(
    modifier: Modifier = Modifier,
    isFullPlayerExpanded: Boolean? = null,
    onFullPlayerExpandChange: ((Boolean) -> Unit)? = null,
    onFullPlayerSheetVisibleChange: ((Boolean) -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.background,
    hideBackdropContent: Boolean = false,
    isBackHandlerEnabled: Boolean = true,
    content: @Composable (PaddingValues) -> Unit,
) {
    var internalExpanded by remember { mutableStateOf(false) }
    val effectiveExpanded = isFullPlayerExpanded ?: internalExpanded

    fun setExpanded(expanded: Boolean) {
        if (onFullPlayerExpandChange != null) {
            onFullPlayerExpandChange(expanded)
        } else {
            internalExpanded = expanded
        }
    }

    val currentSong by PlaybackManager.currentSong.collectAsState()
    val isPlaying by PlaybackManager.isPlaying.collectAsState()
    val loopMode by PlaybackManager.loopMode.collectAsState()
    val lyrics by PlaybackManager.lyrics.collectAsState()
    val remotePrevSong by PlaybackManager.remotePrevSong.collectAsState()
    val remoteNextSong by PlaybackManager.remoteNextSong.collectAsState()

    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // 预加载封面调色板
    LaunchedEffect(currentSong?.songMid, currentSong?.coverUrl) {
        val song = currentSong ?: return@LaunchedEffect
        if (PlayerMonetCacheManager.get(song.songMid) == null) {
            PlayerMonetCacheManager.extractAndCache(context, song)
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerMaxWidth = maxWidth
        val screenWidthPx = constraints.maxWidth.toFloat()
        val screenHeightPx = constraints.maxHeight.toFloat()
        val density = LocalDensity.current
        val thresholdPx = with(density) { 72.dp.toPx() }

        var activeDirection by remember { mutableStateOf(SheetExpandDirection.BottomToTop) }
        val sheetOffsetY = remember { Animatable(if (effectiveExpanded) 0f else screenHeightPx) }
        val navigateExitOffsetX = remember { Animatable(0f) }
        var isNavigatingOut by remember { mutableStateOf(false) }

        LaunchedEffect(effectiveExpanded, screenHeightPx) {
            if (effectiveExpanded) {
                isNavigatingOut = false
                if (navigateExitOffsetX.value != 0f) {
                    navigateExitOffsetX.snapTo(0f)
                }
            }
            if (screenHeightPx > 0f) {
                val collapsedTarget =
                    when (activeDirection) {
                        SheetExpandDirection.BottomToTop -> screenHeightPx
                        SheetExpandDirection.TopToBottom -> -screenHeightPx
                    }
                if (effectiveExpanded && sheetOffsetY.value != 0f) {
                    if (activeDirection == SheetExpandDirection.BottomToTop && sheetOffsetY.value < 0f) {
                        sheetOffsetY.snapTo(screenHeightPx)
                    }
                    sheetOffsetY.animateTo(0f, AppMotion.sheetTweenSpec())
                } else if (!effectiveExpanded && sheetOffsetY.value != collapsedTarget) {
                    if (sheetOffsetY.value == 0f) {
                        sheetOffsetY.snapTo(collapsedTarget)
                    } else {
                        sheetOffsetY.animateTo(collapsedTarget, AppMotion.sheetTweenSpec())
                    }
                }
            }
        }

        val isBackEnabled by remember(effectiveExpanded, activeDirection, screenHeightPx) {
            derivedStateOf {
                when (activeDirection) {
                    SheetExpandDirection.BottomToTop -> effectiveExpanded || sheetOffsetY.value < screenHeightPx - 10f
                    SheetExpandDirection.TopToBottom -> effectiveExpanded || sheetOffsetY.value > -screenHeightPx + 10f
                }
            }
        }

        LaunchedEffect(isBackEnabled) {
            onFullPlayerSheetVisibleChange?.invoke(isBackEnabled)
        }

        PredictiveBackHandler(enabled = isBackEnabled && isBackHandlerEnabled) { progressFlow ->
            try {
                progressFlow.collect { backEvent ->
                    val easedProgress = FastOutSlowInEasing.transform(backEvent.progress)
                    val targetOffset =
                        when (activeDirection) {
                            SheetExpandDirection.BottomToTop -> screenHeightPx * easedProgress * 0.38f
                            SheetExpandDirection.TopToBottom -> -screenHeightPx + (screenHeightPx * (1f - easedProgress) * 0.38f)
                        }
                    sheetOffsetY.snapTo(targetOffset)
                }
                sheetOffsetY.animateTo(screenHeightPx, AppMotion.sheetTweenSpec())
                setExpanded(false)
                activeDirection = SheetExpandDirection.BottomToTop
            } catch (_: CancellationException) {
                withContext(NonCancellable) {
                    sheetOffsetY.animateTo(0f, spring(dampingRatio = Spring.DampingRatioLowBouncy))
                }
            }
        }

        val topSheetDragController =
            remember(screenHeightPx, thresholdPx) {
                TopSheetDragController(
                    onDragStart = {
                        activeDirection = SheetExpandDirection.TopToBottom
                        scope.launch {
                            if (sheetOffsetY.value >= 0f) {
                                sheetOffsetY.snapTo(-screenHeightPx)
                            }
                            sheetOffsetY.stop()
                        }
                    },
                    onDrag = { dragAmount ->
                        activeDirection = SheetExpandDirection.TopToBottom
                        scope.launch {
                            val current = if (sheetOffsetY.value > 0f) -screenHeightPx else sheetOffsetY.value
                            val target = (current + dragAmount).coerceIn(-screenHeightPx, 0f)
                            sheetOffsetY.snapTo(target)
                        }
                    },
                    onDragEnd = { velocityY, onCollapse ->
                        scope.launch {
                            activeDirection = SheetExpandDirection.TopToBottom
                            val pulledPx = screenHeightPx + sheetOffsetY.value
                            val expandThreshold = (screenHeightPx * 0.22f).coerceAtLeast(thresholdPx)
                            if (pulledPx > expandThreshold || velocityY > 650f) {
                                sheetOffsetY.animateTo(0f, AppMotion.sheetTweenSpec())
                                setExpanded(true)
                                activeDirection = SheetExpandDirection.BottomToTop
                            } else {
                                sheetOffsetY.animateTo(-screenHeightPx, spring(dampingRatio = Spring.DampingRatioLowBouncy))
                                setExpanded(false)
                                onCollapse()
                                activeDirection = SheetExpandDirection.BottomToTop
                                sheetOffsetY.snapTo(screenHeightPx)
                            }
                        }
                    },
                    onDragCancel = { onCollapse ->
                        scope.launch {
                            activeDirection = SheetExpandDirection.TopToBottom
                            sheetOffsetY.animateTo(-screenHeightPx, spring(dampingRatio = Spring.DampingRatioLowBouncy))
                            setExpanded(false)
                            onCollapse()
                            activeDirection = SheetExpandDirection.BottomToTop
                            sheetOffsetY.snapTo(screenHeightPx)
                        }
                    },
                )
            }

        val isDark = isAppInDarkTheme()

        // 迷你播放栏可见状态
        val isMiniPlayerVisible by remember(currentSong, activeDirection, isNavigatingOut) {
            derivedStateOf {
                currentSong != null &&
                    (
                        activeDirection != SheetExpandDirection.BottomToTop ||
                            sheetOffsetY.value > 10f ||
                            isNavigatingOut
                    )
            }
        }

        CompositionLocalProvider(LocalTopSheetDragController provides topSheetDragController) {
            Scaffold(
                containerColor = containerColor,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (isMiniPlayerVisible) {
                        val configuration = LocalConfiguration.current
                        val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                        val navBars = WindowInsets.navigationBars.asPaddingValues()
                        val layoutDir = LocalLayoutDirection.current
                        val navBottom = navBars.calculateBottomPadding()
                        val safeBottomPadding = maxOf(navBottom + 6.dp, 18.dp)

                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = navBars.calculateStartPadding(layoutDir),
                                        end = navBars.calculateEndPadding(layoutDir),
                                        bottom = safeBottomPadding,
                                    ),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            MiniPlayerBar(
                                song = currentSong,
                                isPlaying = isPlaying,
                                onTogglePlayPause = { PlaybackManager.togglePlayPause() },
                                onPlayNext = { PlaybackManager.playNext() },
                                onPlayPrevious = { PlaybackManager.playPrevious() },
                                prevSong = remember(currentSong, remotePrevSong) { PlaybackManager.getPreviousSong() },
                                nextSong = remember(currentSong, remoteNextSong) { PlaybackManager.getNextSong() },
                                onClick = {
                                    scope.launch {
                                        activeDirection = SheetExpandDirection.BottomToTop
                                        if (sheetOffsetY.value < 0f) {
                                            sheetOffsetY.snapTo(screenHeightPx)
                                        }
                                        sheetOffsetY.animateTo(0f, AppMotion.sheetTweenSpec())
                                        setExpanded(true)
                                    }
                                },
                                onDragStart = {
                                    activeDirection = SheetExpandDirection.BottomToTop
                                    scope.launch {
                                        if (sheetOffsetY.value < 0f) {
                                            sheetOffsetY.snapTo(screenHeightPx)
                                        }
                                        sheetOffsetY.stop()
                                    }
                                },
                                onDragUp = { dragAmount ->
                                    activeDirection = SheetExpandDirection.BottomToTop
                                    scope.launch {
                                        val current = if (sheetOffsetY.value < 0f) screenHeightPx else sheetOffsetY.value
                                        val target = (current + dragAmount).coerceIn(0f, screenHeightPx)
                                        sheetOffsetY.snapTo(target)
                                    }
                                },
                                onDragUpEnd = { velocityY ->
                                    scope.launch {
                                        activeDirection = SheetExpandDirection.BottomToTop
                                        val pulledPx = screenHeightPx - sheetOffsetY.value
                                        val expandThreshold = (screenHeightPx * 0.22f).coerceAtLeast(thresholdPx)
                                        if (pulledPx > expandThreshold || velocityY < -700f) {
                                            sheetOffsetY.animateTo(0f, AppMotion.sheetTweenSpec())
                                            setExpanded(true)
                                        } else {
                                            sheetOffsetY.animateTo(screenHeightPx, spring(dampingRatio = Spring.DampingRatioLowBouncy))
                                            setExpanded(false)
                                        }
                                    }
                                },
                                onDragUpCancel = {
                                    scope.launch {
                                        activeDirection = SheetExpandDirection.BottomToTop
                                        sheetOffsetY.animateTo(screenHeightPx, spring(dampingRatio = Spring.DampingRatioLowBouncy))
                                        setExpanded(false)
                                    }
                                },
                                modifier =
                                    Modifier
                                        .then(
                                            if (isLandscape) {
                                                val landscapeMaxWidth = (containerMaxWidth * 0.68f).coerceIn(520.dp, 920.dp)
                                                Modifier.widthIn(max = landscapeMaxWidth)
                                            } else {
                                                Modifier.fillMaxWidth()
                                            },
                                        ),
                            )
                        }
                    }
                },
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = if (hideBackdropContent) 0f else 1f
                        },
            ) { innerPadding ->
                content(innerPadding)
            }
        }

        val isPanelVisible by remember(currentSong, effectiveExpanded, activeDirection, screenHeightPx) {
            derivedStateOf {
                currentSong != null &&
                    (
                        effectiveExpanded ||
                            (activeDirection == SheetExpandDirection.BottomToTop && screenHeightPx > 0f && sheetOffsetY.value < screenHeightPx * 0.98f) ||
                            (activeDirection == SheetExpandDirection.TopToBottom && screenHeightPx > 0f && sheetOffsetY.value > -screenHeightPx * 0.98f)
                    )
            }
        }

        if (isPanelVisible) {
            val isPanelAtRest by remember(activeDirection, screenHeightPx) {
                derivedStateOf {
                    val offsetY =
                        when (activeDirection) {
                            SheetExpandDirection.BottomToTop -> sheetOffsetY.value.roundToInt().coerceIn(0, screenHeightPx.toInt())
                            SheetExpandDirection.TopToBottom -> sheetOffsetY.value.roundToInt().coerceIn(-screenHeightPx.toInt(), 0)
                        }
                    offsetY == 0
                }
            }
            val cornerShape =
                when (activeDirection) {
                    SheetExpandDirection.BottomToTop -> RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
                    SheetExpandDirection.TopToBottom -> RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
                }

            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .offset {
                            val offsetY =
                                when (activeDirection) {
                                    SheetExpandDirection.BottomToTop -> sheetOffsetY.value.roundToInt().coerceIn(0, screenHeightPx.toInt())
                                    SheetExpandDirection.TopToBottom -> sheetOffsetY.value.roundToInt().coerceIn(-screenHeightPx.toInt(), 0)
                                }
                            IntOffset(0, offsetY)
                        }.graphicsLayer {
                            translationX = navigateExitOffsetX.value
                        }.shadow(
                            elevation = if (!isPanelAtRest) 16.dp else 0.dp,
                            shape = cornerShape,
                            spotColor = if (isDark) Color.Black.copy(alpha = 0.70f) else Color.Black.copy(alpha = 0.35f),
                            ambientColor = if (isDark) Color.Black.copy(alpha = 0.40f) else Color.Black.copy(alpha = 0.15f),
                            clip = false,
                        ).clip(cornerShape),
            ) {
                fun collapseNormally() {
                    scope.launch {
                        sheetOffsetY.animateTo(screenHeightPx, AppMotion.sheetTweenSpec())
                        setExpanded(false)
                        activeDirection = SheetExpandDirection.BottomToTop
                    }
                }

                fun collapseWithHorizontalExit(navigateAction: () -> Unit) {
                    isNavigatingOut = true
                    navigateAction()
                    scope.launch {
                        try {
                            navigateExitOffsetX.animateTo(
                                -screenWidthPx,
                                AppMotion.pageSlideSpec(),
                            )
                            sheetOffsetY.snapTo(screenHeightPx)
                            setExpanded(false)
                            activeDirection = SheetExpandDirection.BottomToTop
                            navigateExitOffsetX.snapTo(0f)
                        } finally {
                            isNavigatingOut = false
                        }
                    }
                }

                FullPlayerSheet(
                    song = currentSong,
                    isPlaying = isPlaying,
                    loopMode = loopMode,
                    lyrics = lyrics,
                    isFullyExpanded = effectiveExpanded && isPanelAtRest && !isNavigatingOut,
                    onCollapse = { collapseNormally() },
                    onCollapseAndNavigate = { navigateAction -> collapseWithHorizontalExit(navigateAction) },
                    onDragStart = {
                        scope.launch {
                            sheetOffsetY.stop()
                        }
                    },
                    onDragDown = { dragAmount ->
                        scope.launch {
                            sheetOffsetY.snapTo((sheetOffsetY.value + dragAmount).coerceIn(0f, screenHeightPx))
                        }
                    },
                    onDragDownEnd = { velocityY ->
                        scope.launch {
                            val dismissDistanceThreshold = (screenHeightPx * 0.32f).coerceAtLeast(thresholdPx)
                            val shouldDismiss =
                                when {
                                    velocityY > 500f -> true
                                    velocityY < -400f -> false
                                    else -> sheetOffsetY.value > dismissDistanceThreshold
                                }
                            if (shouldDismiss) {
                                sheetOffsetY.animateTo(screenHeightPx, AppMotion.sheetTweenSpec())
                                setExpanded(false)
                                activeDirection = SheetExpandDirection.BottomToTop
                            } else {
                                sheetOffsetY.animateTo(0f, AppMotion.sheetSpringSpec())
                            }
                        }
                    },
                    onDragDownCancel = {
                        scope.launch {
                            sheetOffsetY.animateTo(screenHeightPx, AppMotion.sheetTweenSpec())
                            setExpanded(false)
                            activeDirection = SheetExpandDirection.BottomToTop
                        }
                    },
                )
            }
        }
    }
}
