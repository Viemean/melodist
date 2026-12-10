package org.melodist.mobile.ui.connect

import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.probeSongQualities
import org.melodist.connect.model.ConnectDevice
import org.melodist.mobile.connect.MobileConnectManager
import org.melodist.mobile.connect.dlna.DlnaCastManager
import org.melodist.mobile.ui.connect.components.RemoteConnectDialogs
import org.melodist.mobile.ui.connect.components.RemotePlaybackControlCard
import org.melodist.mobile.ui.connect.components.RemotePreferencesCard
import org.melodist.mobile.ui.connect.components.remoteDeviceListSection
import org.melodist.mobile.util.LocalNetworkPermissionHelper
import org.melodist.model.QualityOption
import org.melodist.playback.PlaybackManager

/**
 * 移动端投屏互联与多设备远程控制界面
 */
@Composable
fun RemoteControlMobileScreen(contentPadding: PaddingValues = PaddingValues(0.dp)) {
    val connectionState by MobileConnectManager.connectionState.collectAsState()
    val sessionsState by MobileConnectManager.sessionsState.collectAsState()
    val sessionsPlayerState by MobileConnectManager.sessionsPlayerState.collectAsState()
    val activeControlTarget by MobileConnectManager.activeControlTarget.collectAsState()
    val discoveredDevices by MobileConnectManager.discoveredDevices.collectAsState()
    val pairedDevices by MobileConnectManager.pairedDevices.collectAsState()
    val localMute by MobileConnectManager.localMute.collectAsState()
    val tvOfflineProxy by MobileConnectManager.tvOfflineProxy.collectAsState()
    val remoteControlMode by MobileConnectManager.remoteControlMode.collectAsState()
    val tvPlayerState by MobileConnectManager.tvPlayerState.collectAsState()

    val isReceiverModeEnabled by MobileConnectManager.isReceiverModeEnabled.collectAsState()
    val receiverLocalIp by MobileConnectManager.receiverLocalIp.collectAsState()
    val receiverListenPort by MobileConnectManager.receiverListenPort.collectAsState()
    val receiverPinCode by MobileConnectManager.receiverPinCode.collectAsState()
    val receiverQrBitmap by MobileConnectManager.receiverQrBitmap.collectAsState()
    val receiverConnectedDevice by MobileConnectManager.receiverConnectedDevice.collectAsState()
    val receiverPendingPair by MobileConnectManager.receiverPendingPair.collectAsState()

    val dlnaDevices by DlnaCastManager.discoveredDevices.collectAsState()
    val castingDlnaDevice by DlnaCastManager.castingDevice.collectAsState()
    val isDlnaScanning by DlnaCastManager.isScanning.collectAsState()
    val dlnaSong by DlnaCastManager.currentSong.collectAsState()
    val dlnaIsPlaying by DlnaCastManager.isPlaying.collectAsState()
    val dlnaPositionMs by DlnaCastManager.positionMs.collectAsState()
    val dlnaDurationMs by DlnaCastManager.durationMs.collectAsState()
    val dlnaVolumePercent by DlnaCastManager.volumePercent.collectAsState()

    var showQrScanner by remember { mutableStateOf(false) }
    var showManualInputDialog by remember { mutableStateOf(false) }
    var showTvQualitySheet by remember { mutableStateOf(false) }
    var manualHostPrefill by remember { mutableStateOf("") }
    var selectedDeviceForPin by remember { mutableStateOf<ConnectDevice?>(null) }

    var tvProbedQualityOptions by remember { mutableStateOf<List<QualityOption>>(emptyList()) }
    var tvProbedQualityCache by remember { mutableStateOf<Map<String, List<QualityOption>>>(emptyMap()) }
    var isTvProbingQuality by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val localDeviceName = remember { MobileConnectManager.getLocalDeviceName() }

    var hasLocalNetworkPermission by remember {
        mutableStateOf(LocalNetworkPermissionHelper.hasPermission(context))
    }

    LaunchedEffect(Unit) {
        LocalNetworkPermissionHelper.showToastOnceIfDenied(context)
    }

    val localNetworkPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            hasLocalNetworkPermission = granted
            if (granted) {
                MobileConnectManager.startDiscovery()
                DlnaCastManager.startScan()
            } else {
                LocalNetworkPermissionHelper.showToastOnceIfDenied(context)
            }
        }

    val curTvSong = tvPlayerState?.currentSong
    LaunchedEffect(showTvQualitySheet, curTvSong?.songMid) {
        if (showTvQualitySheet && curTvSong != null) {
            val isLocalOrWebDav = curTvSong.isLocal || curTvSong.isWebDav
            if (isLocalOrWebDav) {
                tvProbedQualityOptions = emptyList()
                isTvProbingQuality = false
            } else {
                val cachedFromPlayback =
                    PlaybackManager.currentSong.value
                        ?.takeIf { it.songMid == curTvSong.songMid }
                        ?.let {
                            PlaybackManager.probedQualityOptions.value
                                .takeIf { opts -> opts.isNotEmpty() }
                        }
                val cached = tvProbedQualityCache[curTvSong.songMid] ?: cachedFromPlayback
                if (cached != null) {
                    tvProbedQualityOptions = cached
                    isTvProbingQuality = false
                } else {
                    isTvProbingQuality = true
                    try {
                        val probed =
                            withContext<List<QualityOption>>(Dispatchers.IO) {
                                org.melodist.api
                                    .MusicApiService()
                                    .probeSongQualities(curTvSong.songMid, curTvSong.mediaMid)
                            }
                        tvProbedQualityOptions = probed
                        if (probed.isNotEmpty()) {
                            tvProbedQualityCache = tvProbedQualityCache + (curTvSong.songMid to probed)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("RemoteControl", "Failed to probe TV song qualities for ${curTvSong.songMid}", e)
                    } finally {
                        isTvProbingQuality = false
                    }
                }
            }
        }
    }

    DisposableEffect(hasLocalNetworkPermission) {
        if (hasLocalNetworkPermission) {
            MobileConnectManager.startDiscovery()
            DlnaCastManager.startScan()
        } else if (Build.VERSION.SDK_INT >= 37) {
            localNetworkPermissionLauncher.launch(LocalNetworkPermissionHelper.PERMISSION_ACCESS_LOCAL_NETWORK)
        }
        onDispose {
            MobileConnectManager.stopDiscovery()
            DlnaCastManager.stopScan()
        }
    }

    RemoteConnectDialogs(
        showQrScanner = showQrScanner,
        onDismissQrScanner = { showQrScanner = false },
        showManualInputDialog = showManualInputDialog,
        manualHostPrefill = manualHostPrefill,
        onDismissManualInput = { showManualInputDialog = false },
        onShowManualInputWithHost = { host ->
            manualHostPrefill = host
            showManualInputDialog = true
        },
        selectedDeviceForPin = selectedDeviceForPin,
        onDismissPinDialog = { selectedDeviceForPin = null },
        showTvQualitySheet = showTvQualitySheet,
        onDismissTvQualitySheet = { showTvQualitySheet = false },
        tvPlayerState = tvPlayerState,
        tvProbedQualityOptions = tvProbedQualityOptions,
        isTvProbingQuality = isTvProbingQuality,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 80.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 远程控制主卡片（支持被控模式、多设备待命切换与 DLNA 投屏控制器）
        item {
            RemotePlaybackControlCard(
                connectionState = connectionState,
                sessionsState = sessionsState,
                sessionsPlayerState = sessionsPlayerState,
                activeControlTarget = activeControlTarget,
                tvPlayerState = tvPlayerState,
                isReceiverModeEnabled = isReceiverModeEnabled,
                receiverLocalDeviceName = localDeviceName,
                receiverLocalIp = receiverLocalIp,
                receiverListenPort = receiverListenPort,
                receiverPinCode = receiverPinCode,
                receiverQrBitmap = receiverQrBitmap,
                receiverConnectedDevice = receiverConnectedDevice,
                receiverPendingPair = receiverPendingPair,
                dlnaDevice = castingDlnaDevice,
                dlnaSong = dlnaSong,
                dlnaIsPlaying = dlnaIsPlaying,
                dlnaPositionMs = dlnaPositionMs,
                dlnaDurationMs = dlnaDurationMs,
                dlnaVolumePercent = dlnaVolumePercent,
                onRefreshReceiverPin = { MobileConnectManager.refreshReceiverPinCode() },
                onAcceptReceiverPair = { MobileConnectManager.acceptReceiverPairRequest(it) },
                onRejectReceiverPair = { MobileConnectManager.rejectReceiverPairRequest(it) },
                onSelectConnectDevice = { MobileConnectManager.switchActiveConnectDevice(it) },
                onSelectDlna = { MobileConnectManager.switchActiveToDlna() },
                onDlnaTogglePlayPause = {
                    if (dlnaIsPlaying) {
                        DlnaCastManager.pause()
                    } else {
                        DlnaCastManager.resume()
                    }
                },
                onDlnaPrevious = { DlnaCastManager.playPrevious() },
                onDlnaNext = { DlnaCastManager.playNext() },
                onDlnaSeekTo = { DlnaCastManager.seekTo(it) },
                onDlnaSetVolume = { DlnaCastManager.setVolume(it) },
                onDlnaDisconnect = {
                    uiScope.launch {
                        DlnaCastManager.disconnect()
                    }
                },
                onRequestScanQr = { showQrScanner = true },
                onRequestManualInput = { showManualInputDialog = true },
                onRequestTvQualitySheet = { showTvQualitySheet = true },
            )
        }

        // 互联偏好设置卡片
        item {
            RemotePreferencesCard(
                remoteControlMode = remoteControlMode,
                localMute = localMute,
                tvOfflineProxy = tvOfflineProxy,
                isReceiverModeEnabled = isReceiverModeEnabled,
                onToggleReceiverMode = { enabled ->
                    MobileConnectManager.setReceiverModeEnabled(enabled)
                },
            )
        }

        // 局域网设备（Melodist Connect + DLNA）与历史设备列表
        remoteDeviceListSection(
            discoveredDevices = discoveredDevices,
            pairedDevices = pairedDevices,
            sessionsState = sessionsState,
            activeControlTarget = activeControlTarget,
            dlnaDevices = dlnaDevices,
            castingDlnaDevice = castingDlnaDevice,
            isDlnaScanning = isDlnaScanning,
            onRequestRefresh = {
                if (hasLocalNetworkPermission) {
                    MobileConnectManager.startDiscovery()
                    DlnaCastManager.startScan()
                } else if (Build.VERSION.SDK_INT >= 37) {
                    localNetworkPermissionLauncher.launch(LocalNetworkPermissionHelper.PERMISSION_ACCESS_LOCAL_NETWORK)
                }
            },
            onSelectDeviceToConnect = { device ->
                selectedDeviceForPin = device
            },
            onConnectToPairedDevice = { device ->
                MobileConnectManager.connectTo(device)
            },
            onSwitchActiveConnectDevice = { deviceId ->
                MobileConnectManager.switchActiveConnectDevice(deviceId)
            },
            onDisconnectConnectDevice = { deviceId ->
                MobileConnectManager.disconnectDevice(deviceId)
            },
            onRemovePairedDevice = { deviceId ->
                MobileConnectManager.removePairedDevice(deviceId)
            },
            onSelectDlnaDevice = { dlna ->
                if (castingDlnaDevice?.id == dlna.id) {
                    MobileConnectManager.switchActiveToDlna()
                } else {
                    val targetSong =
                        PlaybackManager.currentSong.value
                            ?: PlaybackManager.playlist.value.firstOrNull()
                            ?: tvPlayerState?.currentSong
                    if (targetSong == null) {
                        Toast.makeText(context, "请先选择一首歌曲再发起 DLNA 投屏", Toast.LENGTH_SHORT).show()
                    } else {
                        if (isReceiverModeEnabled) {
                            MobileConnectManager.setReceiverModeEnabled(false)
                        }
                        Toast.makeText(context, "正在投屏至 ${dlna.name}...", Toast.LENGTH_SHORT).show()
                        uiScope.launch {
                            val ok = DlnaCastManager.cast(targetSong, dlna)
                            if (!ok) {
                                Toast.makeText(context, "投屏至 ${dlna.name} 失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            },
        )
    }
}
