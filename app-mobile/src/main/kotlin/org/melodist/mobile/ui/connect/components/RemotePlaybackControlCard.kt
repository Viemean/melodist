package org.melodist.mobile.ui.connect.components

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.melodist.connect.client.MobileConnectionState
import org.melodist.connect.model.ConnectDevice
import org.melodist.connect.model.DeviceType
import org.melodist.connect.model.PlayerStateEvent
import org.melodist.connect.server.PendingPairRequest
import org.melodist.mobile.connect.ActiveControlTarget
import org.melodist.mobile.connect.MobileConnectManager
import org.melodist.mobile.connect.dlna.DlnaDevice
import org.melodist.mobile.ui.components.getQualityBadgeLabel
import org.melodist.mobile.ui.player.components.formatPlayerTime
import org.melodist.mobile.ui.theme.isAppInDarkTheme
import org.melodist.model.Song
import kotlin.math.roundToInt
import org.melodist.core.ui.R as CoreUiR

/**
 * 远程控制主卡片组件（支持被控模式开关、多设备待命切换、Connect 远控与 DLNA 投屏控制器）
 */
@Composable
fun RemotePlaybackControlCard(
    connectionState: MobileConnectionState,
    sessionsState: Map<String, MobileConnectionState>,
    sessionsPlayerState: Map<String, PlayerStateEvent>,
    activeControlTarget: ActiveControlTarget,
    tvPlayerState: PlayerStateEvent?,
    isReceiverModeEnabled: Boolean,
    receiverLocalDeviceName: String,
    receiverLocalIp: String,
    receiverListenPort: Int,
    receiverPinCode: String,
    receiverQrBitmap: Bitmap?,
    receiverConnectedDevice: ConnectDevice?,
    receiverPendingPair: PendingPairRequest?,
    dlnaDevice: DlnaDevice?,
    dlnaSong: Song?,
    dlnaIsPlaying: Boolean,
    dlnaPositionMs: Long,
    dlnaDurationMs: Long,
    dlnaVolumePercent: Int?,
    onRefreshReceiverPin: () -> Unit,
    onAcceptReceiverPair: (String) -> Unit,
    onRejectReceiverPair: (String) -> Unit,
    onSelectConnectDevice: (String) -> Unit,
    onSelectDlna: () -> Unit,
    onDlnaTogglePlayPause: () -> Unit,
    onDlnaPrevious: () -> Unit,
    onDlnaNext: () -> Unit,
    onDlnaSeekTo: (Long) -> Unit,
    onDlnaSetVolume: (Int) -> Unit,
    onDlnaDisconnect: () -> Unit,
    onRequestScanQr: () -> Unit,
    onRequestManualInput: () -> Unit,
    onRequestTvQualitySheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    val standbyConnectDevices =
        remember(sessionsState) {
            sessionsState.entries.mapNotNull { (_, state) ->
                when (state) {
                    is MobileConnectionState.Paired -> state.targetDevice
                    is MobileConnectionState.Reconnecting -> state.targetDevice
                    else -> null
                }
            }
        }
    val totalStandbyCount = standbyConnectDevices.size + if (dlnaDevice != null) 1 else 0

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isReceiverModeEnabled) {
                RemoteReceiverPanel(
                    localDeviceName = receiverLocalDeviceName,
                    localIp = receiverLocalIp,
                    listenPort = receiverListenPort,
                    pinCode = receiverPinCode,
                    qrBitmap = receiverQrBitmap,
                    connectedController = receiverConnectedDevice,
                    pendingPair = receiverPendingPair,
                    onRefreshPin = onRefreshReceiverPin,
                    onAcceptPair = onAcceptReceiverPair,
                    onRejectPair = onRejectReceiverPair,
                )
            } else {
                // 多设备待命胶囊栏
                if (totalStandbyCount > 1 || (standbyConnectDevices.isNotEmpty() && dlnaDevice != null)) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(standbyConnectDevices, key = { "standby_${it.id}" }) { dev ->
                            val isSelected = activeControlTarget is ActiveControlTarget.Connect && activeControlTarget.deviceId == dev.id
                            val isPlaying = sessionsPlayerState[dev.id]?.isPlaying == true
                            val isReconnecting = sessionsState[dev.id] is MobileConnectionState.Reconnecting
                            StandbyDeviceChip(
                                label = dev.name,
                                icon =
                                    if (dev.type ==
                                        DeviceType.MOBILE
                                    ) {
                                        ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_smartphone)
                                    } else {
                                        ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv)
                                    },
                                isSelected = isSelected,
                                isPlaying = isPlaying,
                                badge = if (isReconnecting) "重连" else null,
                                onClick = { onSelectConnectDevice(dev.id) },
                            )
                        }
                        if (dlnaDevice != null) {
                            item(key = "standby_dlna_${dlnaDevice.id}") {
                                StandbyDeviceChip(
                                    label = dlnaDevice.name,
                                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cast_connected),
                                    isSelected = activeControlTarget is ActiveControlTarget.Dlna,
                                    isPlaying = dlnaIsPlaying,
                                    badge = "DLNA",
                                    onClick = onSelectDlna,
                                )
                            }
                        }
                    }
                }

                if (activeControlTarget is ActiveControlTarget.Dlna && dlnaDevice != null) {
                    RemoteDlnaControlSection(
                        device = dlnaDevice,
                        currentSong = dlnaSong,
                        isPlaying = dlnaIsPlaying,
                        positionMs = dlnaPositionMs,
                        durationMs = dlnaDurationMs,
                        volumePercent = dlnaVolumePercent,
                        onTogglePlayPause = onDlnaTogglePlayPause,
                        onPrevious = onDlnaPrevious,
                        onNext = onDlnaNext,
                        onSeekTo = onDlnaSeekTo,
                        onSetVolume = onDlnaSetVolume,
                        onDisconnect = onDlnaDisconnect,
                    )
                } else {
                    var showVolumeSlider by remember { mutableStateOf(false) }
                    val pairedDevice = (connectionState as? MobileConnectionState.Paired)?.targetDevice
                    val isPaired = pairedDevice != null
                    val isTvDevice = pairedDevice?.type != DeviceType.MOBILE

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
                                imageVector =
                                    when {
                                        !isPaired -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv_off)
                                        isTvDevice -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv)
                                        else -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_smartphone)
                                    },
                                contentDescription = null,
                                tint =
                                    if (isPaired) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text =
                                    when (connectionState) {
                                        is MobileConnectionState.Paired -> connectionState.targetDevice.name
                                        is MobileConnectionState.Connecting -> "正在连接设备..."
                                        is MobileConnectionState.Connected -> "正在握手认证..."
                                        is MobileConnectionState.Reconnecting -> "正在重连 (${connectionState.attempt}/${connectionState.maxAttempts})..."
                                        is MobileConnectionState.Error -> "连接失败"
                                        else -> "远程控制板 (未连接)"
                                    },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (isPaired && tvPlayerState != null) {
                                val headerVol = (tvPlayerState.volume.coerceIn(0f, 1f) * 100f).roundToInt()
                                val headerIcon =
                                    when {
                                        tvPlayerState.volume <= 0.005f -> {
                                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_off)
                                        }

                                        tvPlayerState.volume < tvPlayerState.maxRemoteVolume * 0.5f -> {
                                            ImageVector.vectorResource(
                                                CoreUiR.drawable.ic_rounded_volume_down,
                                            )
                                        }

                                        else -> {
                                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_up)
                                        }
                                    }
                                FilledTonalButton(
                                    onClick = { showVolumeSlider = !showVolumeSlider },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.height(30.dp),
                                ) {
                                    Icon(
                                        imageVector = headerIcon,
                                        contentDescription = "音量调节",
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text("$headerVol%", fontSize = 11.sp)
                                }
                            }
                            if (isPaired && isTvDevice) {
                                FilledTonalButton(
                                    onClick = {
                                        MobileConnectManager.triggerTvAod()
                                        Toast.makeText(context, "已切换 TV 端 AOD 模式", Toast.LENGTH_SHORT).show()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.height(30.dp),
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_dark_mode),
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text("AOD", fontSize = 11.sp)
                                }
                            }
                            if (isPaired || connectionState is MobileConnectionState.Reconnecting) {
                                IconButton(
                                    onClick = { MobileConnectManager.disconnect() },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                                        contentDescription = if (connectionState is MobileConnectionState.Reconnecting) "取消重连" else "断开连接",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }

                    val curSong = tvPlayerState?.currentSong
                    if (isPaired && curSong != null) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (isTvDevice) {
                                            MobileConnectManager.tvOpenPlayer()
                                            val isAod = tvPlayerState.isAodActive
                                            if (isAod) {
                                                Toast
                                                    .makeText(
                                                        context,
                                                        "TV 当前处于 AOD 息屏模式，请退出 AOD 模式查看播放界面",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                            } else {
                                                Toast
                                                    .makeText(
                                                        context,
                                                        "已在 TV 打开播放界面",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                            }
                                        }
                                    }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AsyncImage(
                                model = curSong.coverUrl.ifBlank { curSong.thumbnailCoverUrl },
                                contentDescription = null,
                                modifier =
                                    Modifier
                                        .size(54.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = curSong.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = curSong.singer,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        val durationSafe = (tvPlayerState.durationMs).coerceAtLeast(1L)
                        val currentPosSafe = (tvPlayerState.positionMs).coerceIn(0L, durationSafe)
                        var isDraggingSlider by remember { mutableStateOf(false) }
                        var draggingSliderValue by remember { mutableFloatStateOf(0f) }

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
                                onValueChange = {
                                    isDraggingSlider = true
                                    draggingSliderValue = it
                                },
                                onValueChangeFinished = {
                                    isDraggingSlider = false
                                    val targetMs = (draggingSliderValue * durationSafe).toLong()
                                    MobileConnectManager.tvSeekTo(targetMs)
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
                                    text = formatPlayerTime(durationSafe),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        val isDark = isAppInDarkTheme()
                        val playPauseContainerColor = MaterialTheme.colorScheme.primary
                        val playPauseContentColor = MaterialTheme.colorScheme.onPrimary

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                val tvLoopMode = tvPlayerState.loopMode
                                val loopIcon =
                                    when (tvLoopMode) {
                                        "SingleRepeat" -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_repeat_one)
                                        "Shuffle" -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_shuffle)
                                        else -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_repeat)
                                    }
                                val loopDesc =
                                    when (tvLoopMode) {
                                        "SingleRepeat" -> "单曲循环"
                                        "Shuffle" -> "随机播放"
                                        else -> "列表循环"
                                    }
                                IconButton(
                                    onClick = { MobileConnectManager.tvCycleLoopMode() },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = loopIcon,
                                        contentDescription = loopDesc,
                                        tint =
                                            if (tvLoopMode == "SingleRepeat") {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                                            },
                                        modifier = Modifier.size(20.dp),
                                    )
                                }

                                IconButton(
                                    onClick = { MobileConnectManager.tvPrev() },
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
                                    onClick = {
                                        if (tvPlayerState.isPlaying) {
                                            MobileConnectManager.tvPause()
                                        } else {
                                            MobileConnectManager.tvResume()
                                        }
                                    },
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
                                            if (tvPlayerState.isPlaying) {
                                                ImageVector.vectorResource(
                                                    CoreUiR.drawable.ic_rounded_pause,
                                                )
                                            } else {
                                                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow)
                                            },
                                        contentDescription = if (tvPlayerState.isPlaying) "暂停" else "播放",
                                        modifier = Modifier.size(30.dp),
                                    )
                                }

                                IconButton(
                                    onClick = { MobileConnectManager.tvNext() },
                                    modifier = Modifier.size(42.dp),
                                ) {
                                    Icon(
                                        ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_skip_next),
                                        contentDescription = "下一首",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(26.dp),
                                    )
                                }

                                val currentTvTier = tvPlayerState.currentTier ?: curSong.currentTier
                                val isTvLocalOrWebDav = curSong.isLocal || curSong.isWebDav || !curSong.localFilePath.isNullOrBlank()
                                Surface(
                                    onClick = { if (!isTvLocalOrWebDav) onRequestTvQualitySheet() },
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color.Transparent,
                                    modifier = Modifier.widthIn(min = 36.dp).height(36.dp),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    ) {
                                        Text(
                                            text =
                                                if (currentTvTier == org.melodist.model.AudioQualityTier.DtsX) {
                                                    "DTS"
                                                } else {
                                                    getQualityBadgeLabel(currentTvTier)
                                                },
                                            maxLines = 1,
                                            softWrap = false,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }

                            AnimatedVisibility(visible = showVolumeSlider) {
                                val maxRemoteVolume = tvPlayerState.maxRemoteVolume.coerceIn(0.05f, 1f)
                                var isDraggingVolume by remember { mutableStateOf(false) }
                                var draggingVolumeValue by remember { mutableFloatStateOf(tvPlayerState.volume.coerceIn(0f, maxRemoteVolume)) }
                                var lastNonZeroVolume by remember { mutableFloatStateOf(0.15f.coerceAtMost(maxRemoteVolume)) }
                                var lastVolumeSendMs by remember { mutableLongStateOf(0L) }

                                val currentRemoteVolume = tvPlayerState.volume.coerceIn(0f, 1f)
                                if (currentRemoteVolume > 0.005f) {
                                    lastNonZeroVolume = currentRemoteVolume.coerceAtMost(maxRemoteVolume)
                                }
                                val displayVolume = if (isDraggingVolume) draggingVolumeValue else currentRemoteVolume
                                val sliderVolume = displayVolume.coerceIn(0f, maxRemoteVolume)

                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(top = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    IconButton(
                                        onClick = {
                                            val nextVol = if (currentRemoteVolume > 0.005f) 0f else lastNonZeroVolume
                                            draggingVolumeValue = nextVol
                                            MobileConnectManager.tvSetVolume(nextVol)
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        val volumeIcon =
                                            when {
                                                displayVolume <= 0.005f -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_off)
                                                displayVolume < maxRemoteVolume * 0.5f -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_down)
                                                else -> ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_volume_up)
                                            }
                                        Icon(
                                            imageVector = volumeIcon,
                                            contentDescription = if (displayVolume <= 0.005f) "取消静音" else "静音",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }

                                    val volumeFraction = (sliderVolume / maxRemoteVolume).coerceIn(0f, 1f)
                                    val volumeSliderState = rememberSliderState(volumeFraction)
                                    LaunchedEffect(volumeFraction, isDraggingVolume) {
                                        if (!isDraggingVolume) {
                                            volumeSliderState.value = volumeFraction
                                        }
                                    }

                                    Slider(
                                        state = volumeSliderState,
                                        onValueChange = { nextFraction ->
                                            val clamped = (nextFraction * maxRemoteVolume).coerceIn(0f, maxRemoteVolume)
                                            isDraggingVolume = true
                                            draggingVolumeValue = clamped
                                            val now = System.currentTimeMillis()
                                            if (now - lastVolumeSendMs >= 80L) {
                                                lastVolumeSendMs = now
                                                MobileConnectManager.tvSetVolume(clamped)
                                            }
                                        },
                                        onValueChangeFinished = {
                                            isDraggingVolume = false
                                            MobileConnectManager.tvSetVolume(draggingVolumeValue)
                                        },
                                        colors =
                                            SliderDefaults.colors(
                                                thumbColor = MaterialTheme.colorScheme.primary,
                                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                                inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                            ),
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .height(22.dp),
                                    )

                                    Text(
                                        text = "${(displayVolume * 100f).roundToInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.widthIn(min = 34.dp),
                                    )
                                }
                            }
                        }
                    } else if (isPaired) {
                        Text(
                            text = "远端设备当前暂无播放曲目，可通过手机选歌点播或接力",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "未连接远程设备，靠近同一 Wi-Fi 即可自动连接，或在下方设备列表中手动配对。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = onRequestScanQr,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(
                                        ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_qr_code_scanner),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("扫码配对")
                                }
                                OutlinedButton(
                                    onClick = onRequestManualInput,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(
                                        ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_edit),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("手动连接")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StandbyDeviceChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isSelected: Boolean,
    isPlaying: Boolean,
    badge: String?,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color =
            if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLowest
            },
        border =
            if (isSelected) {
                BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            } else {
                null
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 110.dp),
            )
            if (badge != null) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (isPlaying) {
                Box(
                    modifier =
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}
