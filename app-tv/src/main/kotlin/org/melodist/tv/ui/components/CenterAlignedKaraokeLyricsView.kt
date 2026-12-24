package org.melodist.tv.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.melodist.data.AppSettingsManager
import org.melodist.model.LyricLine
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.theme.MelodistColors
import kotlin.math.abs

@Composable
fun CenterAlignedKaraokeLyricsView(
    lyrics: List<LyricLine>,
    currentPositionMs: Long? = null,
    modifier: Modifier = Modifier,
    songMid: String = "",
    isActive: Boolean = true,
    lyricOffsetMs: Long =
        PlaybackManager.currentLyricOffsetMs
            .collectAsState()
            .value,
    highlightColor: Color = MelodistColors.AccentGreen,
) {
    val settings by AppSettingsManager.settings.collectAsState()
    val baseFontSize = settings.effectiveLyricTitleSp
    val enableWordAnim = settings.enableWordByWordAnim
    val showBilingual = settings.showBilingualLyrics
    val showRomaji = settings.showRomajiLyrics

    if (lyrics.isEmpty()) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "纯音乐，请静心欣赏",
                color = MelodistColors.TextMuted,
                fontSize = 24.sp,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    val isUntimed = remember(lyrics) { lyrics.all { !it.isTimed } }

    // 仅在活跃行索引变化时重组 LazyColumn，避免 50ms 播放进度更新引发整列重组风暴
    val initialIndex =
        remember(songMid, lyrics, isUntimed, lyricOffsetMs, isActive) {
            if (isUntimed) {
                0
            } else {
                val initPos = (currentPositionMs ?: PlaybackManager.currentPositionMs.value) + lyricOffsetMs
                val index = lyrics.indexOfLast { it.timestampMs <= initPos }
                if (index == -1) 0 else index
            }
        }
    val activeIndex by
        if (currentPositionMs != null) {
            remember(lyrics, currentPositionMs, lyricOffsetMs, isUntimed) {
                mutableIntStateOf(
                    if (isUntimed) {
                        -1
                    } else {
                        val effective = currentPositionMs + lyricOffsetMs
                        val index = lyrics.indexOfLast { it.timestampMs <= effective }
                        if (index == -1) 0 else index
                    },
                )
            }
        } else if (isUntimed) {
            remember { mutableIntStateOf(-1) }
        } else if (!isActive) {
            remember(initialIndex) { mutableIntStateOf(initialIndex) }
        } else {
            remember(lyrics, lyricOffsetMs, isActive) {
                PlaybackManager.currentPositionMs
                    .map { posMs ->
                        val effective = posMs + lyricOffsetMs
                        val index = lyrics.indexOfLast { it.timestampMs <= effective }
                        if (index == -1) 0 else index
                    }.distinctUntilChanged()
            }.collectAsState(initial = initialIndex)
        }
    val listState =
        remember(songMid.ifBlank { lyrics.firstOrNull()?.text.orEmpty() }) {
            androidx.compose.foundation.lazy.LazyListState(
                firstVisibleItemIndex = initialIndex.coerceIn(0, (lyrics.size - 1).coerceAtLeast(0)),
                firstVisibleItemScrollOffset = 0,
            )
        }
    var isInitialAligned by remember(songMid, lyrics, isActive) { mutableStateOf(false) }
    val takeoverScroll by org.melodist.tv.connect.TakeoverLyricsState.scrollFlow
        .collectAsState()

    // 居中滚动至当前行 / 接收接管端歌词滚动同步
    LaunchedEffect(activeIndex, takeoverScroll, isUntimed, isActive) {
        if (!isActive) return@LaunchedEffect
        val takeover = takeoverScroll
        if (takeover != null && takeover.isUserScrolling) {
            if (takeover.lineIndex in lyrics.indices) {
                listState.animateScrollToItem(
                    index = takeover.lineIndex,
                    scrollOffset = -80,
                )
            }
        } else if (!isUntimed) {
            if (activeIndex in lyrics.indices) {
                val currentVisibleIndex = listState.firstVisibleItemIndex
                val distance = abs(activeIndex - currentVisibleIndex)
                if (!isInitialAligned || distance > 3) {
                    isInitialAligned = true
                    listState.scrollToItem(
                        index = activeIndex,
                        scrollOffset = -80,
                    )
                } else {
                    listState.animateScrollToItem(
                        index = activeIndex,
                        scrollOffset = -80,
                    )
                }
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = if (isUntimed) PaddingValues(vertical = 24.dp) else PaddingValues(vertical = 120.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (isUntimed) {
            item(key = "untimed_notice") {
                Text(
                    text = "本歌词暂不支持滚动",
                    color = MelodistColors.TextMuted,
                    fontSize = baseFontSize.sp,
                    lineHeight = (baseFontSize * 1.42f).sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                )
            }
        }

        itemsIndexed(
            items = lyrics,
            key = { index, line -> "${line.timestampMs}_$index" },
        ) { index, line ->
            val isCurrent = !isUntimed && index == activeIndex
            val distance = abs(index - activeIndex)

            val alpha =
                if (isUntimed) {
                    1.0f
                } else {
                    when (distance) {
                        0 -> 1.0f
                        1 -> 0.86f
                        2 -> 0.72f
                        3 -> 0.58f
                        else -> 0.44f
                    }
                }

            LyricLineItem(
                line = line,
                isCurrent = isCurrent,
                alphaVal = alpha,
                isActive = isActive,
                explicitPositionMs = if (isCurrent && currentPositionMs != null) currentPositionMs + lyricOffsetMs else null,
                lyricOffsetMs = lyricOffsetMs,
                baseFontSize = baseFontSize,
                enableWordAnim = enableWordAnim,
                showBilingual = showBilingual,
                showRomaji = showRomaji,
                highlightColor = highlightColor,
            )
        }
    }
}

private val UnplayedLyricColor = Color.White.copy(alpha = 0.70f)

@Composable
private fun LyricLineItem(
    line: LyricLine,
    isCurrent: Boolean,
    alphaVal: Float = 1.0f,
    isActive: Boolean = true,
    explicitPositionMs: Long? = null,
    lyricOffsetMs: Long = 0L,
    baseFontSize: Int = 24,
    enableWordAnim: Boolean = true,
    showBilingual: Boolean = true,
    showRomaji: Boolean = false,
    highlightColor: Color = MelodistColors.AccentGreen,
) {
    // 歌词行切换动画 (graphicsLayer 内读取状态)
    val animatedScale =
        animateFloatAsState(
            targetValue = if (isCurrent) 1.04f else 1.0f,
            animationSpec = tween(durationMillis = 350, easing = FastOutSlowInEasing),
            label = "LyricScale",
        )
    val animatedAlpha =
        animateFloatAsState(
            targetValue = alphaVal,
            animationSpec = tween(durationMillis = 350, easing = FastOutSlowInEasing),
            label = "LyricAlpha",
        )
    val transColor =
        if (isCurrent) {
            highlightColor.copy(alpha = 0.88f)
        } else {
            Color.White.copy(alpha = (alphaVal * 0.88f).coerceIn(0.40f, 0.88f))
        }

    val fontSp = baseFontSize.sp
    val lineHeightSp = (baseFontSize * 1.42f).sp

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .padding(horizontal = 24.dp)
                .graphicsLayer {
                    scaleX = animatedScale.value
                    scaleY = animatedScale.value
                    this.alpha = animatedAlpha.value
                },
    ) {
        // 歌词原文渲染：当前行逐字使用 core-ui ContinuousKaraokeText 硬件裁切平滑流动，非当前行静态渲染
        if (isCurrent && line.isWordSynced && enableWordAnim && isActive) {
            ActiveWordSyncedLyricText(
                line = line,
                explicitPositionMs = explicitPositionMs,
                lyricOffsetMs = lyricOffsetMs,
                highlightColor = highlightColor,
                fontSize = fontSp,
                lineHeight = lineHeightSp,
            )
        } else {
            val color = if (isCurrent) highlightColor else Color.White
            org.melodist.ui.lyrics.SmartWrappedLyricText(
                text = line.text,
                color = color,
                fontSize = fontSp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                lineHeight = lineHeightSp,
            )
        }

        if (line.hasRomaji && showRomaji) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = line.romaText,
                color = transColor.copy(alpha = transColor.alpha * 0.85f),
                fontSize = (baseFontSize * 0.62f).sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                lineHeight = (baseFontSize * 0.92f).sp,
            )
        }

        // 译文渲染 (置于下方，带颜色过渡)
        if (line.hasTranslation && showBilingual) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = line.transText,
                color = transColor,
                fontSize = (baseFontSize * 0.70f).sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                lineHeight = (baseFontSize * 1.0f).sp,
            )
        }
    }
}

@Composable
private fun ActiveWordSyncedLyricText(
    line: LyricLine,
    explicitPositionMs: Long?,
    lyricOffsetMs: Long,
    highlightColor: Color,
    fontSize: androidx.compose.ui.unit.TextUnit,
    lineHeight: androidx.compose.ui.unit.TextUnit,
) {
    val effectivePosMs =
        explicitPositionMs
            ?: (PlaybackManager.currentPositionMs.collectAsState().value + lyricOffsetMs)
    val currentLineElapsedMs = (effectivePosMs - line.timestampMs).coerceAtLeast(0L)
    org.melodist.ui.lyrics.ContinuousKaraokeText(
        line = line,
        currentLineElapsedMs = currentLineElapsedMs,
        highlightColor = highlightColor,
        defaultTextColor = UnplayedLyricColor,
        fontSize = fontSize,
        lineHeight = lineHeight,
        textAlign = TextAlign.Center,
        fontWeight = FontWeight.Bold,
    )
}
