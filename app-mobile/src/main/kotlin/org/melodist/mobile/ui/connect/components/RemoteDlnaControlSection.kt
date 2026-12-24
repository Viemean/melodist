package org.melodist.mobile.ui.connect.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.melodist.mobile.connect.dlna.DlnaDevice
import org.melodist.mobile.ui.player.components.formatPlayerTime
import org.melodist.mobile.ui.theme.isAppInDarkTheme
import org.melodist.model.Song
import kotlin.math.roundToInt
import org.melodist.core.ui.R as CoreUiR

/**
 * DLNA 投屏控制器面板（播放/暂停、进度、上下曲、可选音量与断开投屏；实际可用性视接收端设备支持而定）
 */
@Composable
fun RemoteDlnaControlSection(
    device: DlnaDevice,
    currentSong: Song?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    volumePercent: Int?,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSetVolume: (Int) -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showVolumeSlider by remember(device.id) { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cast_connected),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = "DLNA",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!device.renderingControlUrl.isNullOrBlank()) {
                    val vol = volumePercent ?: 50
                    val headerIcon =
                        when {
                            vol <= 0 -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_off)
                            vol < 50 -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_down)
                            else -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_up)
                        }
                    FilledTonalButton(
                        onClick = { showVolumeSlider = !showVolumeSlider },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(30.dp),
                    ) {
                        Icon(
                            imageVector = headerIcon,
                            contentDescription = "DLNA 音量",
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(if (volumePercent != null) "$volumePercent%" else "音量", fontSize = 11.sp)
                    }
                }
                IconButton(
                    onClick = onDisconnect,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                        contentDescription = "停止 DLNA 投屏",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (currentSong != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AsyncImage(
                    model = currentSong.coverUrl.ifBlank { currentSong.thumbnailCoverUrl },
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(10.dp)),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentSong.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = currentSong.singer,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        val durationSafe = durationMs.coerceAtLeast(1L)
        val currentPosSafe = positionMs.coerceIn(0L, durationSafe)
        var isDraggingSlider by remember(device.id) { mutableStateOf(false) }
        var draggingSliderValue by remember(device.id) { mutableFloatStateOf(0f) }

        val displayPosition =
            if (isDraggingSlider) {
                (draggingSliderValue * durationSafe).toLong()
            } else {
                currentPosSafe
            }
        val progressFraction = (displayPosition.toFloat() / durationSafe).coerceIn(0f, 1f)
        val sliderState = rememberSliderState(progressFraction)
        LaunchedEffect(progressFraction, isDraggingSlider) {
            if (!isDraggingSlider) {
                sliderState.value = progressFraction
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Slider(
                state = sliderState,
                enabled = durationMs > 0L,
                onValueChange = {
                    isDraggingSlider = true
                    draggingSliderValue = it
                },
                onValueChangeFinished = {
                    isDraggingSlider = false
                    val targetMs = (draggingSliderValue * durationSafe).toLong()
                    onSeekTo(targetMs)
                },
                colors =
                    SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(24.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatPlayerTime(displayPosition),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (durationMs > 0L) formatPlayerTime(durationMs) else "--:--",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val isDark = isAppInDarkTheme()
        val playPauseContainerColor = MaterialTheme.colorScheme.primary
        val playPauseContentColor = MaterialTheme.colorScheme.onPrimary

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            IconButton(
                onClick = onPrevious,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_skip_previous),
                    contentDescription = "上一首",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(26.dp),
                )
            }

            FilledIconButton(
                onClick = onTogglePlayPause,
                shape = RoundedCornerShape(16.dp),
                modifier =
                    Modifier
                        .size(54.dp)
                        .shadow(
                            elevation = 4.dp,
                            shape = RoundedCornerShape(16.dp),
                            spotColor = playPauseContainerColor.copy(alpha = if (isDark) 0.38f else 0.22f),
                            ambientColor = playPauseContainerColor.copy(alpha = 0.08f),
                            clip = false,
                        ),
                colors =
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = playPauseContainerColor,
                        contentColor = playPauseContentColor,
                    ),
            ) {
                Icon(
                    imageVector =
                        if (isPlaying) {
                            ImageVector.vectorResource(
                                CoreUiR.drawable.ic_rounded_pause,
                            )
                        } else {
                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow)
                        },
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    modifier = Modifier.size(30.dp),
                )
            }

            IconButton(
                onClick = onNext,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_skip_next),
                    contentDescription = "下一首",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        AnimatedVisibility(visible = showVolumeSlider && !device.renderingControlUrl.isNullOrBlank()) {
            var isDraggingVol by remember(device.id) { mutableStateOf(false) }
            var draggingVolFraction by remember(device.id) { mutableFloatStateOf((volumePercent ?: 50) / 100f) }
            var lastVolSendMs by remember(device.id) { mutableLongStateOf(0L) }

            val displayVol =
                if (isDraggingVol) {
                    (draggingVolFraction * 100f).roundToInt().coerceIn(0, 100)
                } else {
                    (volumePercent ?: 50).coerceIn(0, 100)
                }
            val volFraction = (displayVol / 100f).coerceIn(0f, 1f)
            val volSliderState = rememberSliderState(volFraction)
            LaunchedEffect(volFraction, isDraggingVol) {
                if (!isDraggingVol) {
                    volSliderState.value = volFraction
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_up),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Slider(
                    state = volSliderState,
                    onValueChange = { next ->
                        isDraggingVol = true
                        draggingVolFraction = next.coerceIn(0f, 1f)
                        val now = System.currentTimeMillis()
                        if (now - lastVolSendMs >= 120L) {
                            lastVolSendMs = now
                            onSetVolume((draggingVolFraction * 100f).roundToInt())
                        }
                    },
                    onValueChangeFinished = {
                        isDraggingVol = false
                        onSetVolume((draggingVolFraction * 100f).roundToInt())
                    },
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(22.dp),
                )
                Text(
                    text = "$displayVol%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 34.dp),
                )
            }
        }

        Text(
            text = "DLNA 音频控制、进度与音量取决于接收端设备支持情况",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
