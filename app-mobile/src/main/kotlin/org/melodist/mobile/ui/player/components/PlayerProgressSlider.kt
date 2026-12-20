package org.melodist.mobile.ui.player.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.melodist.playback.PlaybackManager

/**
 * 仅在组件宿主处于 STARTED 及以上生命周期时收集当前播放进度，避免退后台后触发无效重组与无障碍语义树遍历。
 */
@Composable
internal fun rememberStartedPositionMs(bucketMs: Long = 0L): State<Long> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val initialPos =
        if (bucketMs > 0L) {
            val raw = PlaybackManager.currentPositionMs.value
            if (raw <= 0L) 0L else (raw / bucketMs) * bucketMs
        } else {
            PlaybackManager.currentPositionMs.value
        }
    return produceState(initialValue = initialPos, key1 = lifecycleOwner, key2 = bucketMs) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val sourceFlow =
                if (bucketMs > 0L) {
                    PlaybackManager.currentPositionMs
                        .map { pos -> if (pos <= 0L) 0L else (pos / bucketMs) * bucketMs }
                        .distinctUntilChanged()
                } else {
                    PlaybackManager.currentPositionMs
                }
            sourceFlow.collect { value = it }
        }
    }
}

/**
 * 播放器进度滑块与时间显示组件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerProgressSlider(
    durationMs: Long,
    accentColor: Color,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val isFromCache by PlaybackManager.isCurrentTrackFromCache.collectAsState()
    val fileCacheFraction by PlaybackManager.fileCacheFraction.collectAsState()
    var isDraggingSlider by remember { mutableStateOf(false) }
    var draggingSliderValue by remember { mutableFloatStateOf(0f) }
    val interactionSource = remember { MutableInteractionSource() }

    val durationSafe = durationMs.coerceAtLeast(1L)
    val initialPosMs = PlaybackManager.currentPositionMs.value.coerceIn(0L, durationSafe)
    val initialFraction = (initialPosMs.toFloat() / durationSafe).coerceIn(0f, 1f)
    val sliderState = remember { SliderState(initialFraction) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(durationSafe, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            PlaybackManager.currentPositionMs
                .map { pos -> if (pos <= 0L) 0L else (pos / 250L) * 250L }
                .distinctUntilChanged()
                .collect { posMs ->
                    if (!isDraggingSlider) {
                        val target = (posMs.coerceIn(0L, durationSafe).toFloat() / durationSafe).coerceIn(0f, 1f)
                        if (sliderState.value != target) {
                            sliderState.value = target
                        }
                    }
                }
        }
    }
    // 磁盘缓存比例
    val actualCacheFraction = if (isFromCache) 1f else fileCacheFraction.coerceIn(0f, 1f)

    val effectiveAccent = accentColor
    val trackInactiveColor = textColor.copy(alpha = 0.20f)

    val sliderColors =
        SliderDefaults.colors(
            thumbColor = effectiveAccent,
            activeTrackColor = Color.Transparent,
            inactiveTrackColor = Color.Transparent,
        )

    Column(modifier = modifier.fillMaxWidth()) {
        PlayerProgressTimeRow(
            durationSafe = durationSafe,
            isDraggingSlider = isDraggingSlider,
            draggingSliderValue = draggingSliderValue,
            textColor = textColor,
        )

        Slider(
            state = sliderState,
            onValueChange = {
                isDraggingSlider = true
                draggingSliderValue = it
            },
            onValueChangeFinished = {
                isDraggingSlider = false
                val targetMs = (draggingSliderValue * durationSafe).toLong()
                onSeekTo(targetMs)
            },
            interactionSource = interactionSource,
            colors = sliderColors,
            thumb = { _ -> },
            track = { _ ->
                val density = LocalDensity.current
                val isPressed by interactionSource.collectIsPressedAsState()
                val isEngaged = isPressed || isDraggingSlider
                val thumbRadius by animateDpAsState(
                    targetValue = if (isEngaged) 8.dp else 5.dp,
                    animationSpec =
                        spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    label = "thumb_radius",
                )
                val thumbRadiusPx = with(density) { thumbRadius.toPx() }
                val trackHeightPx = with(density) { 5.dp.toPx() }

                Canvas(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(24.dp),
                ) {
                    val currentFraction = (if (isDraggingSlider) draggingSliderValue else sliderState.value).coerceIn(0f, 1f)
                    val centerY = size.height / 2f
                    val activeWidth = size.width * currentFraction
                    val cachedWidth = size.width * actualCacheFraction

                    // 未播放底轨
                    drawLine(
                        color = trackInactiveColor,
                        start = Offset(0f, centerY),
                        end = Offset(size.width, centerY),
                        strokeWidth = trackHeightPx,
                        cap = StrokeCap.Round,
                    )

                    // 音频文件磁盘缓存进度
                    if (cachedWidth > 0f) {
                        drawLine(
                            color = effectiveAccent.copy(alpha = 0.35f),
                            start = Offset(0f, centerY),
                            end = Offset(cachedWidth, centerY),
                            strokeWidth = trackHeightPx,
                            cap = StrokeCap.Round,
                        )
                    }

                    // 已播放进度线
                    if (activeWidth > 0f) {
                        drawLine(
                            color = effectiveAccent,
                            start = Offset(0f, centerY),
                            end = Offset(activeWidth, centerY),
                            strokeWidth = trackHeightPx,
                            cap = StrokeCap.Round,
                        )
                    }

                    // 进度条滑块
                    if (isEngaged || activeWidth > 0f) {
                        drawCircle(
                            color = effectiveAccent,
                            radius = thumbRadiusPx,
                            center = Offset(activeWidth, centerY),
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PlayerProgressTimeRow(
    durationSafe: Long,
    isDraggingSlider: Boolean,
    draggingSliderValue: Float,
    textColor: Color,
) {
    val positionMs by rememberStartedPositionMs(bucketMs = 1000L)

    val currentPosSafe =
        if (isDraggingSlider) {
            (draggingSliderValue * durationSafe).toLong().coerceIn(0L, durationSafe)
        } else {
            positionMs.coerceIn(0L, durationSafe)
        }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = formatPlayerTime(currentPosSafe),
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
        )
        Text(
            text = formatPlayerTime(durationSafe),
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
        )
    }
}

fun formatPlayerTime(timeMs: Long): String {
    val totalSeconds = (timeMs / 1000).coerceAtLeast(0L)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val minPrefix = if (minutes < 10) "0" else ""
    val secPrefix = if (seconds < 10) "0" else ""
    return "$minPrefix$minutes:$secPrefix$seconds"
}
