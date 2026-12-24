package org.melodist.mobile.ui.acr

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import org.melodist.mobile.ui.theme.AppMotion
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.StateFlow
import org.melodist.model.Song
import java.util.Locale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import org.melodist.core.ui.R as CoreUiR

private enum class PillMode {
    Listening,
    Success,
    Empty,
}

/**
 * 灵动岛风格识别胶囊条。
 *
 * - Listening 态：识别计时（0.1s 递增）+ 固定取消按钮
 * - Success 态：封面缩略图 + 歌名/歌手 + 关闭按鈕，点击展开播放界面
 */
@Composable
fun AcrPillBar(
    uiState: AcrMobileUiState,
    onCancel: () -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
    elapsedSecondsFlow: StateFlow<Float>? = null,
    showBriefSuccess: Boolean = false,
    briefSuccessText: String = "",
    modifier: Modifier = Modifier,
) {
    val currentOnCancel by rememberUpdatedState(onCancel)
    val currentOnExpand by rememberUpdatedState(onExpand)
    val currentOnClose by rememberUpdatedState(onClose)

    val currentMode =
        when (uiState) {
            is AcrMobileUiState.Listening -> PillMode.Listening
            is AcrMobileUiState.Success -> PillMode.Success
            else -> PillMode.Empty
        }

    val pillColor by animateColorAsState(
        targetValue =
            when (currentMode) {
                PillMode.Listening -> MaterialTheme.colorScheme.primaryContainer
                PillMode.Success -> MaterialTheme.colorScheme.surfaceContainerHigh
                PillMode.Empty -> MaterialTheme.colorScheme.surfaceContainerHigh
            },
        animationSpec = tween(400),
        label = "pill_color",
    )

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = pillColor,
        modifier =
            modifier
                .height(44.dp)
                .clip(RoundedCornerShape(22.dp))
                // 外层统一处理点击展开/取消，内部关闭按钮独立拦截；仅按模式而非高频计时重建手势
                .pointerInput(currentMode) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        down.consume()
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            up.consume()
                            when (currentMode) {
                                PillMode.Success -> currentOnExpand()
                                PillMode.Listening -> currentOnCancel()
                                PillMode.Empty -> {}
                            }
                        }
                    }
                },
    ) {
        AnimatedContent(
            targetState = currentMode,
            transitionSpec = {
                fadeIn(AppMotion.microEnterSpec()) togetherWith
                    fadeOut(AppMotion.microExitSpec())
            },
            label = "pill_mode_content",
        ) { mode ->
            when (mode) {
                PillMode.Listening -> {
                    val fallbackElapsed = (uiState as? AcrMobileUiState.Listening)?.elapsedSeconds ?: 0f
                    ListeningPillContent(
                        elapsedSecondsFlow = elapsedSecondsFlow,
                        fallbackElapsedSeconds = fallbackElapsed,
                        onCancel = { currentOnCancel() },
                    )
                }

                PillMode.Success -> {
                    val song = (uiState as? AcrMobileUiState.Success)?.song
                    if (song != null) {
                        val isBrief = showBriefSuccess && briefSuccessText.isNotBlank()
                        AnimatedContent(
                            targetState = isBrief,
                            transitionSpec = {
                                fadeIn(AppMotion.microEnterSpec()) togetherWith
                                    fadeOut(AppMotion.microExitSpec())
                            },
                            label = "pill_success_subcontent",
                        ) { briefMode ->
                            if (briefMode) {
                                BriefSuccessPillContent(
                                    text = briefSuccessText,
                                    onClose = { currentOnClose() },
                                )
                            } else {
                                SuccessPillContent(song = song, onClose = { currentOnClose() })
                            }
                        }
                    }
                }

                PillMode.Empty -> {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun ListeningPillContent(
    elapsedSecondsFlow: StateFlow<Float>?,
    fallbackElapsedSeconds: Float,
    onCancel: () -> Unit,
) {
    val currentOnCancel by rememberUpdatedState(onCancel)
    Row(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_graphic_eq),
            contentDescription = "正在识别",
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(18.dp),
        )

        // 识别计时文本隔离在独立子作用域收集，避免高频计时重组外层导航与胶囊
        ListeningElapsedText(
            elapsedSecondsFlow = elapsedSecondsFlow,
            fallbackElapsedSeconds = fallbackElapsedSeconds,
            modifier = Modifier.weight(1f),
        )

        // 固定的取消识别按钮（独立事件拦截，不跟随高频动画重绘）
        Box(
            modifier =
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val up = waitForUpOrCancellation()
                            if (up != null) {
                                up.consume()
                                currentOnCancel()
                            }
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                contentDescription = "取消识别",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun ListeningElapsedText(
    elapsedSecondsFlow: StateFlow<Float>?,
    fallbackElapsedSeconds: Float,
    modifier: Modifier = Modifier,
) {
    val elapsedSeconds =
        if (elapsedSecondsFlow != null) {
            elapsedSecondsFlow.collectAsState().value
        } else {
            fallbackElapsedSeconds
        }
    val formattedTime = String.format(Locale.US, "%.1fs", elapsedSeconds)
    Text(
        text = "正在识别 $formattedTime",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontSize = 13.sp,
    )
}

@Composable
private fun SuccessPillContent(
    song: Song,
    onClose: () -> Unit,
) {
    val currentOnClose by rememberUpdatedState(onClose)
    Row(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(start = 10.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 封面缩略图
        val coverUrl = song.thumbnailCoverUrl.ifBlank { song.coverUrl }
        if (coverUrl.isNotBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier =
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp)),
            )
        }

        // 歌名 + 歌手
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = song.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp,
            )
            if (song.singer.isNotBlank()) {
                Text(
                    text = " · ${song.singer}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                )
            }
        }

        Box(
            modifier =
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    // 独立的 pointerInput 处理关闭，不与父级 pointerInput 冲突
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val up = waitForUpOrCancellation()
                            if (up != null) {
                                up.consume()
                                currentOnClose()
                            }
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                contentDescription = "关闭识别结果",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun BriefSuccessPillContent(
    text: String,
    onClose: () -> Unit,
) {
    val currentOnClose by rememberUpdatedState(onClose)
    Row(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_check),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(13.dp),
            )
        }

        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )

        Box(
            modifier =
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val up = waitForUpOrCancellation()
                            if (up != null) {
                                up.consume()
                                currentOnClose()
                            }
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                contentDescription = "关闭识别结果",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
