package org.melodist.mobile.ui.lyrics

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.melodist.data.AppSettingsManager
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.ui.lyrics.ContinuousKaraokeText
import org.melodist.ui.lyrics.SmartWrappedLyricText
import kotlin.math.abs

@Composable
fun LyricsMobileView(
    lyrics: List<LyricLine>,
    currentPositionMsProvider: () -> Long,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    lyricOffsetMs: Long =
        org.melodist.playback.PlaybackManager.currentLyricOffsetMs
            .collectAsState()
            .value,
    highlightColor: Color = MaterialTheme.colorScheme.primary,
    textColor: Color = Color.White.copy(alpha = 0.88f),
    transColor: Color = Color.White.copy(alpha = 0.60f),
) {
    val settings by AppSettingsManager.settings.collectAsState()
    val keepScreenOn = settings.keepScreenOnOnLyrics
    val context = LocalContext.current
    val view = LocalView.current

    DisposableEffect(keepScreenOn) {
        if (keepScreenOn) {
            view.keepScreenOn = true
            val window = context.findActivity()?.window
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                view.keepScreenOn = false
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } else {
            onDispose {}
        }
    }

    if (lyrics.isEmpty()) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "纯音乐，请静心欣赏",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    val baseFontSize = settings.effectiveLyricTitleSp.sp
    val baseLineHeight = (settings.effectiveLyricTitleSp * 1.30f).sp
    val transFontSize = settings.effectiveLyricSubSp.sp
    val transLineHeight = (settings.effectiveLyricSubSp * 1.30f).sp

    val isUntimed = remember(lyrics) { lyrics.all { !it.isTimed } }

    val activeIndex by remember(lyrics, lyricOffsetMs, isUntimed) {
        derivedStateOf {
            if (isUntimed) {
                -1
            } else {
                val effectivePositionMs = currentPositionMsProvider() + lyricOffsetMs
                val index = lyrics.indexOfLast { it.timestampMs <= effectivePositionMs }
                if (index == -1) 0 else index
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val viewportHeightPx = with(density) { maxHeight.roundToPx() }
        val halfHeight = maxHeight / 2

        val estimatedItemHeight = with(density) { (settings.effectiveLyricTitleSp * 2.2f).dp.roundToPx() }
        val centerScrollOffset = -((viewportHeightPx - estimatedItemHeight) / 2)
        val initialItemIndex = if (isUntimed) 0 else (activeIndex + 1).coerceIn(0, lyrics.size)

        val listState =
            rememberLazyListState(
                initialFirstVisibleItemIndex = initialItemIndex,
                initialFirstVisibleItemScrollOffset = if (isUntimed) 0 else centerScrollOffset,
            )
        val isDragged by listState.interactionSource.collectIsDraggedAsState()
        var isUserInteracting by remember { mutableStateOf(false) }
        var isInitialAligned by remember(lyrics) { mutableStateOf(false) }

        // 手动拖拽歌词时暂停自动滚动，抬手 3 秒后恢复居中滚动
        LaunchedEffect(isDragged) {
            if (isDragged) {
                isUserInteracting = true
            } else if (isUserInteracting) {
                delay(3000L)
                isUserInteracting = false
            }
        }

        val centerVisibleLyricIndex by remember(lyrics) {
            derivedStateOf {
                val layoutInfo = listState.layoutInfo
                if (layoutInfo.visibleItemsInfo.isEmpty()) return@derivedStateOf activeIndex
                val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
                val centerItem =
                    layoutInfo.visibleItemsInfo.minByOrNull { item ->
                        abs((item.offset + item.size / 2) - viewportCenter)
                    }
                val lineIndex = centerItem?.index?.minus(1) ?: activeIndex
                lineIndex.coerceIn(0, (lyrics.size - 1).coerceAtLeast(0))
            }
        }

        // 全面接管模式下同步歌词滚动视图至 TV
        LaunchedEffect(centerVisibleLyricIndex, isUserInteracting) {
            if (isUserInteracting) {
                org.melodist.mobile.connect.MobileConnectManager.sendLyricsScroll(
                    lineIndex = centerVisibleLyricIndex,
                    isUserScrolling = true,
                )
            } else {
                org.melodist.mobile.connect.MobileConnectManager.sendLyricsScroll(
                    lineIndex = activeIndex,
                    isUserScrolling = false,
                )
            }
        }

        LaunchedEffect(activeIndex, isUserInteracting, isUntimed) {
            if (!isUntimed && !isUserInteracting && activeIndex in lyrics.indices) {
                val targetIndex = activeIndex + 1
                val layoutInfo = listState.layoutInfo
                val viewportHeight = layoutInfo.viewportSize.height.takeIf { it > 0 } ?: viewportHeightPx
                val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
                val currentCenterOffset = -((viewportHeight - estimatedItemHeight) / 2)

                val targetItem = layoutInfo.visibleItemsInfo.find { it.index == targetIndex }
                if (!isInitialAligned) {
                    isInitialAligned = true
                    if (targetItem != null) {
                        val itemCenter = targetItem.offset + targetItem.size / 2
                        val diff = (itemCenter - viewportCenter).toFloat()
                        if (abs(diff) > 1.5f) {
                            listState.scrollBy(diff)
                        }
                    } else {
                        listState.scrollToItem(targetIndex, currentCenterOffset)
                    }
                    return@LaunchedEffect
                }

                if (targetItem != null) {
                    val itemCenter = targetItem.offset + targetItem.size / 2
                    val diff = (itemCenter - viewportCenter).toFloat()
                    if (abs(diff) > 1.5f) {
                        listState.animateScrollBy(
                            value = diff,
                            animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                        )
                    }
                } else {
                    listState.animateScrollToItem(
                        index = targetIndex,
                        scrollOffset = currentCenterOffset,
                    )
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "top_spacer") {
                Spacer(modifier = Modifier.height(if (isUntimed) 12.dp else halfHeight))
            }

            if (isUntimed) {
                item(key = "untimed_notice") {
                    Text(
                        text = "本歌词暂不支持滚动",
                        style = MaterialTheme.typography.titleLarge,
                        fontSize = baseFontSize,
                        lineHeight = baseLineHeight,
                        fontWeight = FontWeight.Medium,
                        color = textColor.copy(alpha = 0.65f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                }
            }

            itemsIndexed(
                items = lyrics,
                key = { index, line -> "${line.timestampMs}_$index" },
            ) { index, line ->
                val isCurrent = !isUntimed && index == activeIndex
                val distance = abs(index - activeIndex)
                val alpha by animateFloatAsState(
                    targetValue =
                        when {
                            isUntimed -> 1.0f
                            isCurrent -> 1.0f
                            else -> (0.76f - distance * 0.05f).coerceIn(0.50f, 0.76f)
                        },
                    animationSpec = tween(380, easing = FastOutSlowInEasing),
                    label = "lyric_alpha",
                )
                val scale by animateFloatAsState(
                    targetValue =
                        if (isCurrent) {
                            1.02f
                        } else if (isUntimed) {
                            1.0f
                        } else {
                            0.98f
                        },
                    animationSpec = tween(380, easing = FastOutSlowInEasing),
                    label = "lyric_scale",
                )

                LyricLineItem(
                    line = line,
                    isCurrent = isCurrent,
                    currentLineElapsedMsProvider = {
                        if (isCurrent) {
                            ((currentPositionMsProvider() + lyricOffsetMs) - line.timestampMs).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                    },
                    alpha = alpha,
                    scale = scale,
                    highlightColor = highlightColor,
                    textColor = textColor,
                    transColor = transColor,
                    fontSize = baseFontSize,
                    lineHeight = baseLineHeight,
                    transFontSize = transFontSize,
                    transLineHeight = transLineHeight,
                    enableWordByWordAnim = settings.enableWordByWordAnim,
                    showBilingualLyrics = settings.showBilingualLyrics,
                    showRomajiLyrics = settings.showRomajiLyrics,
                    onClick =
                        if (isUntimed) {
                            null
                        } else {
                            {
                                isUserInteracting = false
                                onSeekTo((line.timestampMs - lyricOffsetMs).coerceAtLeast(0L))
                            }
                        },
                )
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(if (isUntimed) 24.dp else halfHeight))
            }
        }
    }
}

@Composable
private fun LyricLineItem(
    line: LyricLine,
    isCurrent: Boolean,
    currentLineElapsedMsProvider: () -> Long,
    alpha: Float,
    scale: Float,
    highlightColor: Color,
    textColor: Color,
    transColor: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    transFontSize: TextUnit,
    transLineHeight: TextUnit,
    enableWordByWordAnim: Boolean,
    showBilingualLyrics: Boolean,
    showRomajiLyrics: Boolean,
    onClick: (() -> Unit)?,
) {
    val defaultTextColor = textColor
    val defaultTransColor = transColor

    val naturalTransHighlightColor =
        remember(highlightColor) {
            highlightColor.copy(alpha = 0.88f)
        }

    val animatedTransColor by animateColorAsState(
        targetValue = if (isCurrent) naturalTransHighlightColor else defaultTransColor,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "trans_color",
    )

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    this.alpha = alpha
                    scaleX = scale
                    scaleY = scale
                }.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (enableWordByWordAnim && line.isWordSynced && isCurrent) {
            ContinuousKaraokeText(
                line = line,
                currentLineElapsedMsProvider = currentLineElapsedMsProvider,
                highlightColor = highlightColor,
                defaultTextColor = defaultTextColor,
                fontSize = fontSize,
                lineHeight = lineHeight,
            )
        } else {
            val textColor by animateColorAsState(
                targetValue = if (isCurrent) highlightColor else defaultTextColor,
                animationSpec = tween(320, easing = FastOutSlowInEasing),
                label = "line_color",
            )
            SmartWrappedLyricText(
                text = line.text,
                color = textColor,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                lineHeight = lineHeight,
                textAlign = TextAlign.Center,
            )
        }

        if (showRomajiLyrics && line.hasRomaji) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = line.romaText,
                color = animatedTransColor.copy(alpha = animatedTransColor.alpha * 0.85f),
                fontSize = (transFontSize.value * 0.92f).sp,
                lineHeight = (transLineHeight.value * 0.92f).sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (showBilingualLyrics && line.hasTranslation) {
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = line.transText,
                color = animatedTransColor,
                fontSize = transFontSize,
                lineHeight = transLineHeight,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
