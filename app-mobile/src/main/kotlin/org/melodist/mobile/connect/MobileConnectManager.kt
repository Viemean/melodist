package org.melodist.mobile.connect

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.melodist.api.MusicApiService
import org.melodist.api.getGuessRecommendSongs
import org.melodist.api.getLyrics
import org.melodist.api.getPlayUrl
import org.melodist.core.connect.client.MobileConnectClient
import org.melodist.core.connect.client.MobileConnectionState
import org.melodist.core.connect.discovery.ConnectNsdHelper
import org.melodist.core.connect.model.AudioSourceDescriptor
import org.melodist.core.connect.model.AudioSourceType
import org.melodist.core.connect.model.ConnectDevice
import org.melodist.core.connect.model.DeviceType
import org.melodist.core.connect.model.LyricsSyncPayload
import org.melodist.core.connect.model.PlayerStateEvent
import org.melodist.core.connect.model.QrPairData
import org.melodist.core.connect.model.RemoteControlMode
import org.melodist.core.connect.storage.ConnectStorageManager
import org.melodist.data.LyricCacheManager
import org.melodist.mobile.util.LocalNetworkPermissionHelper
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackInterceptor
import org.melodist.playback.PlaybackManager

object MobileConnectManager {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val json = org.melodist.model.MelodistJson.withDefaults

    private var storageManager: ConnectStorageManager? = null
    private var connectClient: MobileConnectClient? = null
    private val apiService = MusicApiService()
    private var nsdHelper: ConnectNsdHelper? = null
    private var streamServer: LocalAudioStreamServer? = null
    val audioStreamServer: LocalAudioStreamServer?
        get() = streamServer
    private var userManuallyDisconnected = false
    private var autoConnectJob: Job? = null
    private var isSyncingFromTv = false
    private var autoConnectFailureCount = 0
    private const val MAX_AUTO_CONNECT_FAILURES = 6
    private var queueBatchSyncJob: Job? = null
    private const val QUEUE_INITIAL_WINDOW_SIZE = 100
    private const val QUEUE_CHUNK_BATCH_SIZE = 150
    private var pendingTrackTargetMid: String? = null
    private var pendingTrackTransitionTimestamp = 0L
    private const val PENDING_TRACK_TRANSITION_TIMEOUT_MS = 2500L
    private val AUTO_CONNECT_BACKOFF_DELAYS = longArrayOf(3000L, 6000L, 12000L, 20000L, 35000L, 60000L)

    @Volatile
    private var isFetchingRadioBatch = false

    private val _connectionState = MutableStateFlow<MobileConnectionState>(MobileConnectionState.Disconnected)
    val connectionState: StateFlow<MobileConnectionState> = _connectionState.asStateFlow()

    private val _tvPlayerState = MutableStateFlow<PlayerStateEvent?>(null)
    val tvPlayerState: StateFlow<PlayerStateEvent?> = _tvPlayerState.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<ConnectDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<ConnectDevice>> = _discoveredDevices.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<ConnectDevice>>(emptyList())
    val pairedDevices: StateFlow<List<ConnectDevice>> = _pairedDevices.asStateFlow()

    private val _localMute = MutableStateFlow<Boolean>(false)
    val localMute: StateFlow<Boolean> = _localMute.asStateFlow()

    private val _tvOfflineProxy = MutableStateFlow<Boolean>(false)
    val tvOfflineProxy: StateFlow<Boolean> = _tvOfflineProxy.asStateFlow()

    private val _remoteControlMode = MutableStateFlow<RemoteControlMode>(RemoteControlMode.BROWSE)
    val remoteControlMode: StateFlow<RemoteControlMode> = _remoteControlMode.asStateFlow()

    private var appContext: Context? = null

    val isTvOnline: Boolean
        get() = connectionState.value is MobileConnectionState.Paired

    fun init(context: Context) {
        if (storageManager != null) return
        val app = context.applicationContext
        appContext = app
        val storage = ConnectStorageManager(app, DeviceType.MOBILE)
        storageManager = storage

        // 默认连接模式为浏览模式
        storage.setRemoteControlMode(RemoteControlMode.BROWSE)

        val client = MobileConnectClient(storage)
        connectClient = client

        val nsd = ConnectNsdHelper(app)
        nsdHelper = nsd

        val server = LocalAudioStreamServer()
        streamServer = server
        server.start()

        setupPlaybackInterceptor()
        org.melodist.playback.DeviceAudioCapability.isRemotePlaybackActive = {
            PlaybackManager.isRemoteActive.value || isTvOnline
        }

        scope.launch {
            client.connectionState.collect { _connectionState.value = it }
        }
        scope.launch {
            nsd.discoveredDevices.collect { _discoveredDevices.value = it }
        }
        scope.launch {
            storage.pairedDevicesFlow.collect { _pairedDevices.value = it }
        }
        scope.launch {
            storage.localMuteFlow.collect { _localMute.value = it }
        }
        scope.launch {
            storage.tvOfflineProxyFlow.collect { _tvOfflineProxy.value = it }
        }
        scope.launch {
            storage.remoteControlModeFlow.collect { _remoteControlMode.value = it }
        }

        scope.launch {
            client.connectionState.collect { state ->
                if (state is MobileConnectionState.Paired) {
                    if (remoteControlMode.value == RemoteControlMode.TAKEOVER) {
                        if (PlaybackManager.isPlaying.value && !PlaybackManager.isRemoteActive.value) {
                            isSyncingFromTv = true
                            try {
                                PlaybackManager.pause()
                            } finally {
                                isSyncingFromTv = false
                            }
                        }
                        if (localMute.value) {
                            PlaybackManager.setVolume(0f)
                        } else {
                            PlaybackManager.setVolume(1f)
                        }
                    } else {
                        PlaybackManager.setVolume(1f)
                    }
                } else {
                    if (PlaybackManager.isRemoteActive.value) {
                        PlaybackManager.setRemoteActive(false, null)
                        PlaybackManager.clearRemotePlayback()
                    }
                    PlaybackManager.setVolume(1f)
                }
            }
        }

        scope.launch {
            client.playerState.collect { state ->
                val resolvedState =
                    if (state != null) {
                        val resolvedSong = state.currentSong?.let { resolveWebDavCoverLocally(it) }
                        val resolvedPrev = state.prevSong?.let { resolveWebDavCoverLocally(it) }
                        val resolvedNext = state.nextSong?.let { resolveWebDavCoverLocally(it) }
                        state.copy(
                            currentSong = resolvedSong,
                            prevSong = resolvedPrev,
                            nextSong = resolvedNext,
                        )
                    } else {
                        null
                    }
                _tvPlayerState.value = resolvedState
                if (remoteControlMode.value == RemoteControlMode.TAKEOVER && isTvOnline) {
                    if (resolvedState != null) {
                        val tvSong = resolvedState.currentSong
                        val isPlaying = resolvedState.isPlaying
                        val tvPos = resolvedState.positionMs

                        val shouldSyncToLocalPlayer = isPlaying || PlaybackManager.isRemoteActive.value
                        if (shouldSyncToLocalPlayer) {
                            val now = System.currentTimeMillis()
                            val isPendingTransition =
                                pendingTrackTargetMid != null &&
                                    (now - pendingTrackTransitionTimestamp < PENDING_TRACK_TRANSITION_TIMEOUT_MS)

                            if (isPendingTransition) {
                                if (tvSong?.songMid == pendingTrackTargetMid) {
                                    pendingTrackTargetMid = null
                                } else {
                                    // 换轨过渡期跳过旧曲目状态同步
                                    return@collect
                                }
                            } else if (pendingTrackTargetMid != null) {
                                pendingTrackTargetMid = null
                            }

                            val pairedName = (connectionState.value as? MobileConnectionState.Paired)?.targetDevice?.name
                            appContext?.let { PlaybackManager.startPlaybackService(it) }
                            PlaybackManager.setRemoteActive(true, pairedName)
                            val effectiveRadioMode = PlaybackManager.isRadioMode.value || resolvedState.isRadioMode
                            PlaybackManager.syncRemotePlaybackState(
                                song = tvSong,
                                isPlaying = isPlaying,
                                positionMs = tvPos,
                                durationMs = resolvedState.durationMs,
                                currentIndex = resolvedState.currentIndex,
                                loopModeName = resolvedState.loopMode,
                                prevSong = resolvedState.prevSong,
                                nextSong = resolvedState.nextSong,
                                currentTier = resolvedState.currentTier,
                                availableTiers = resolvedState.availableTiers,
                                isRadioMode = effectiveRadioMode,
                                lyricOffsetMs = resolvedState.lyricOffsetMs,
                            )
                            checkAndExpandRadioQueue(resolvedState.currentIndex)

                            if (localMute.value) {
                                // 开启本地静音：保持静音保活且不发声，仅同步 UI 与系统媒体控制通知
                                PlaybackManager.resetPlaybackSpeed()
                                PlaybackManager.setVolume(1f)
                                if (isPlaying && tvSong != null) {
                                    PlaybackManager.startSilentKeepAlive()
                                } else {
                                    PlaybackManager.pauseSilentKeepAlive()
                                }
                            } else {
                                PlaybackManager.stopSilentKeepAlive()
                                PlaybackManager.setVolume(1f)
                                if (tvSong != null) {
                                    val isSameSong = PlaybackManager.activeMediaId == tvSong.songMid
                                    if (!isSameSong) {
                                        isSyncingFromTv = true
                                        try {
                                            PlaybackManager.resetPlaybackSpeed()
                                            PlaybackManager.playSong(
                                                tvSong,
                                                seekToMs = tvPos,
                                                forceTier = resolvedState.currentTier,
                                            )
                                            if (!isPlaying) {
                                                PlaybackManager.pause()
                                            }
                                        } finally {
                                            isSyncingFromTv = false
                                        }
                                    } else {
                                        if (isPlaying) {
                                            if (!PlaybackManager.actualAudioIsPlaying) {
                                                isSyncingFromTv = true
                                                try {
                                                    PlaybackManager.play()
                                                } finally {
                                                    isSyncingFromTv = false
                                                }
                                            }
                                        } else {
                                            PlaybackManager.resetPlaybackSpeed()
                                            if (PlaybackManager.actualAudioIsPlaying) {
                                                isSyncingFromTv = true
                                                try {
                                                    PlaybackManager.pause()
                                                } finally {
                                                    isSyncingFromTv = false
                                                }
                                            }
                                        }
                                        if (isPlaying && !PlaybackManager.isTransitioning.value) {
                                            val localPos = PlaybackManager.actualAudioPositionMs
                                            val diffMs = tvPos - localPos // 正数: 手机落后于 TV; 负数: 手机超前于 TV
                                            when {
                                                Math.abs(diffMs) >= 3500L -> {
                                                    // 偏差过大（超过 3.5 秒，通常为用户手动 Seek），执行硬 Seek 并恢复标准倍速
                                                    isSyncingFromTv = true
                                                    try {
                                                        PlaybackManager.resetPlaybackSpeed()
                                                        PlaybackManager.seekTo(tvPos)
                                                    } finally {
                                                        isSyncingFromTv = false
                                                    }
                                                }

                                                diffMs > 800L -> {
                                                    // 手机显著落后 800ms ~ 3500ms：1.08x 较快平稳追赶
                                                    PlaybackManager.setPlaybackSpeed(1.08f)
                                                }

                                                diffMs > 350L -> {
                                                    // 手机中度落后 350ms ~ 800ms：1.05x 平稳追赶
                                                    PlaybackManager.setPlaybackSpeed(1.05f)
                                                }

                                                diffMs > 90L -> {
                                                    // 手机轻度落后 90ms ~ 350ms：通过 1.025x 播放速度追赶
                                                    PlaybackManager.setPlaybackSpeed(1.025f)
                                                }

                                                diffMs < -800L -> {
                                                    // 手机显著超前 800ms ~ 3500ms：0.92x 较快平稳等待
                                                    PlaybackManager.setPlaybackSpeed(0.92f)
                                                }

                                                diffMs < -350L -> {
                                                    // 手机中度超前 350ms ~ 800ms：0.95x 等待
                                                    PlaybackManager.setPlaybackSpeed(0.95f)
                                                }

                                                diffMs < -90L -> {
                                                    // 手机轻度超前 90ms ~ 350ms：通过 0.975x 播放速度对齐
                                                    PlaybackManager.setPlaybackSpeed(0.975f)
                                                }

                                                else -> {
                                                    // 时差在 90ms 死区容差内（过滤局域网 Wi-Fi 抖动），保持 1.0x 标准倍速，消除重采样毛刺
                                                    PlaybackManager.resetPlaybackSpeed()
                                                }
                                            }
                                        } else {
                                            PlaybackManager.resetPlaybackSpeed()
                                        }
                                    }
                                } else {
                                    PlaybackManager.resetPlaybackSpeed()
                                }
                            }
                            val curMid = tvSong?.songMid.orEmpty()
                            if (curMid.isNotBlank() && !curMid.startsWith("webdav_")) {
                                val localFav = PlaybackManager.isSongFavorite(curMid)
                                if (localFav != resolvedState.isFavorite) {
                                    PlaybackManager.setSongFavoriteState(curMid, resolvedState.isFavorite)
                                }
                            }
                        }
                    } else {
                        // TV 暂无播放曲目
                        if (PlaybackManager.isRemoteActive.value) {
                            PlaybackManager.clearRemotePlayback()
                        }
                    }
                }
            }
        }

        scope.launch {
            client.queueState.collect { qState ->
                if (qState != null && remoteControlMode.value == RemoteControlMode.TAKEOVER && isTvOnline) {
                    if (queueBatchSyncJob?.isActive == true) {
                        return@collect
                    }
                    if (PlaybackManager.isRemoteActive.value || tvPlayerState.value?.isPlaying == true) {
                        val resolvedQueue = qState.queue.map { resolveWebDavCoverLocally(it) }
                        if (PlaybackManager.isRadioMode.value && resolvedQueue.size < PlaybackManager.playlist.value.size) {
                            return@collect
                        }
                        PlaybackManager.syncRemoteQueue(resolvedQueue, qState.currentIndex)
                    }
                }
            }
        }

        scope.launch {
            PlaybackManager.songFavoriteToggledEvent.collect { (song, isFav) ->
                if (remoteControlMode.value == RemoteControlMode.TAKEOVER && isTvOnline) {
                    connectClient?.toggleFavorite(song = song, songMid = song.songMid, isFavorite = isFav)
                }
            }
        }

        scope.launch {
            client.lyricsSyncFlow.collect { payload ->
                PlaybackManager.setExternalLyrics(payload.songMid, payload.lyrics)
            }
        }

        scope.launch {
            PlaybackManager.lyricsLoadedFlow.collect { (song, lyrics) ->
                val c = connectClient ?: return@collect
                if (!org.melodist.data.LyricCacheManager
                        .isRemoteSynced(song.songMid) &&
                    isTvOnline
                ) {
                    c.sendLyricsSync(
                        org.melodist.core.connect.model.LyricsSyncPayload(
                            songMid = song.songMid,
                            title = song.name,
                            singer = song.singer,
                            lyrics = lyrics,
                            sourceDeviceId = storageManager?.getOrCreateLocalDevice()?.id.orEmpty(),
                        ),
                    )
                }
            }
        }

        scope.launch {
            client.commandsFlow.collect { cmd ->
                when (cmd) {
                    is org.melodist.core.connect.client.MobileIncomingCommand.Next -> {
                        tvNext()
                    }

                    is org.melodist.core.connect.client.MobileIncomingCommand.Previous -> {
                        tvPrev()
                    }

                    is org.melodist.core.connect.client.MobileIncomingCommand.PlaySong -> {
                        val targetSong = cmd.song ?: return@collect
                        playOnTv(targetSong)
                    }

                    is org.melodist.core.connect.client.MobileIncomingCommand.CycleLoopMode -> {
                        PlaybackManager.cycleLoopMode()
                    }

                    is org.melodist.core.connect.client.MobileIncomingCommand.Pause -> {
                        PlaybackManager.pause()
                    }

                    is org.melodist.core.connect.client.MobileIncomingCommand.Resume -> {
                        PlaybackManager.play()
                    }
                }
            }
        }

        startAutoConnectLoop()
    }

    private suspend fun isPortReachable(
        host: String,
        port: Int,
        timeoutMs: Int = 500,
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (host.isBlank() || port <= 0) return@withContext false
            try {
                java.net.Socket().use { socket ->
                    socket.connect(java.net.InetSocketAddress(host, port), timeoutMs)
                    true
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                false
            }
        }

    private suspend fun findReachablePort(
        host: String,
        basePort: Int = 8765,
        timeoutMs: Int = 400,
    ): Int? =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext null
            if (isPortReachable(host, basePort, timeoutMs)) {
                return@withContext basePort
            }
            for (p in (basePort + 1)..(basePort + 10)) {
                if (isPortReachable(host, p, timeoutMs)) {
                    return@withContext p
                }
            }
            null
        }

    fun resetAndRetryAutoConnect() {
        userManuallyDisconnected = false
        autoConnectFailureCount = 0
        startAutoConnectLoop()
    }

    private fun startAutoConnectLoop() {
        autoConnectJob?.cancel()
        autoConnectJob =
            scope.launch {
                // 监听 NSD 发现的设备并自动连接
                launch {
                    nsdHelper?.discoveredDevices?.collect { devices ->
                        if (userManuallyDisconnected) return@collect
                        val state = connectionState.value
                        if (state is MobileConnectionState.Connected || state is MobileConnectionState.Paired || state is MobileConnectionState.Connecting) {
                            return@collect
                        }
                        val lastDevice = storageManager?.getLastConnectedDevice()
                        val matched =
                            if (lastDevice != null) {
                                devices.find { it.id == lastDevice.id }
                            } else {
                                devices.find { storageManager?.isDevicePaired(it.id) == true }
                            }
                        if (matched != null) {
                            autoConnectFailureCount = 0
                            android.util.Log.i(
                                "MobileConnectManager",
                                "Auto-connecting to discovered device: ${matched.name} (${matched.host}:${matched.port})",
                            )
                            connectClient?.connect(matched)
                        }
                    }
                }

                // 自适应探测重连循环
                var isFirstCheck = true
                while (isActive) {
                    if (isFirstCheck) {
                        delay(1500L)
                        isFirstCheck = false
                    }
                    if (userManuallyDisconnected) {
                        delay(5000L)
                        continue
                    }
                    val state = connectionState.value
                    if (state is MobileConnectionState.Connected || state is MobileConnectionState.Paired || state is MobileConnectionState.Connecting) {
                        autoConnectFailureCount = 0
                        delay(6000L)
                        continue
                    }

                    // 达到最大失败次数后终止探测
                    if (autoConnectFailureCount >= MAX_AUTO_CONNECT_FAILURES) {
                        android.util.Log.i("MobileConnectManager", "Auto-connect stopped after reaching maximum failure attempts ($autoConnectFailureCount).")
                        break
                    }

                    val lastDevice = storageManager?.getLastConnectedDevice()
                    if (lastDevice == null || lastDevice.host.isBlank() || lastDevice.port <= 0) {
                        delay(6000L)
                        continue
                    }

                    // 多端口探测（8765..8775），在线才尝试建立 WebSocket 握手
                    val startPort = if (lastDevice.port in 8765..8775) 8765 else lastDevice.port
                    val reachablePort = findReachablePort(lastDevice.host, startPort, timeoutMs = 400)
                    if (reachablePort != null) {
                        val target = if (reachablePort != lastDevice.port) lastDevice.copy(port = reachablePort) else lastDevice
                        android.util.Log.i("MobileConnectManager", "Device port reachable ($reachablePort), auto-connecting: ${target.name}")
                        connectClient?.connect(target)
                        // 等待连接握手结果
                        delay(4000L)
                    } else {
                        autoConnectFailureCount++
                        val backoff = AUTO_CONNECT_BACKOFF_DELAYS.getOrElse(autoConnectFailureCount - 1) { 60000L }
                        android.util.Log.d(
                            "MobileConnectManager",
                            "Device ${lastDevice.host} unreachable on ports $startPort..${startPort + 10}, probeFailure=$autoConnectFailureCount, nextBackoff=${backoff}ms",
                        )
                        delay(backoff)
                    }
                }
            }
    }

    fun startDiscovery() {
        val app = appContext
        if (app != null && !LocalNetworkPermissionHelper.hasPermission(app)) {
            Log.w("MobileConnectManager", "Local network permission not granted, skipping NSD discovery")
            return
        }
        nsdHelper?.startDiscovery()
        if (!userManuallyDisconnected && autoConnectJob?.isActive != true && connectionState.value !is MobileConnectionState.Paired) {
            resetAndRetryAutoConnect()
        }
    }

    fun stopDiscovery() {
        nsdHelper?.stopDiscovery()
    }

    fun connectTo(
        device: ConnectDevice,
        pinCode: String = "",
    ) {
        userManuallyDisconnected = false
        scope.launch {
            val startPort = if (device.port in 8765..8775) 8765 else device.port
            val reachablePort = findReachablePort(device.host, startPort, timeoutMs = 400)
            val effectiveDevice = if (reachablePort != null) device.copy(port = reachablePort) else device
            connectClient?.connect(effectiveDevice, pinCode)
        }
    }

    fun connectByQrJson(qrJson: String): Boolean =
        try {
            val data = json.decodeFromString<QrPairData>(qrJson)
            val device =
                ConnectDevice(
                    id = data.deviceId,
                    name = data.deviceName,
                    type = DeviceType.TV,
                    host = data.host,
                    port = data.port,
                    token = data.token,
                )
            connectTo(device, data.pinCode)
            true
        } catch (e: Exception) {
            Log.w("MobileConnectManager", "Failed to parse QR code JSON or initiate connect", e)
            false
        }

    fun disconnect() {
        queueBatchSyncJob?.cancel()
        userManuallyDisconnected = true
        connectClient?.disconnect()
        _tvPlayerState.value = null
        if (PlaybackManager.isRemoteActive.value) {
            PlaybackManager.setRemoteActive(false, null)
            PlaybackManager.clearRemotePlayback()
        }
        PlaybackManager.setVolume(1f)
    }

    fun setLocalMute(enabled: Boolean) {
        storageManager?.setLocalMute(enabled)
        if (remoteControlMode.value == RemoteControlMode.TAKEOVER) {
            PlaybackManager.setVolume(1f)
            if (enabled) {
                // 开启静音：停止真实音频流，若 TV 处于播放状态则启动静音保活
                isSyncingFromTv = true
                try {
                    val state = tvPlayerState.value
                    if (PlaybackManager.isRemoteActive.value && state?.isPlaying == true && state.currentSong != null) {
                        PlaybackManager.startSilentKeepAlive()
                    } else {
                        PlaybackManager.stopSilentKeepAlive()
                        PlaybackManager.pause()
                    }
                } finally {
                    isSyncingFromTv = false
                }
            } else {
                PlaybackManager.stopSilentKeepAlive()
                PlaybackManager.resetPlaybackSpeed()
                val state = tvPlayerState.value
                val tvSong = state?.currentSong
                if (PlaybackManager.isRemoteActive.value && state?.isPlaying == true && tvSong != null) {
                    isSyncingFromTv = true
                    try {
                        PlaybackManager.playSong(
                            tvSong,
                            seekToMs = state.positionMs,
                            forceTier = state.currentTier,
                        )
                    } finally {
                        isSyncingFromTv = false
                    }
                }
            }
        }
    }

    fun setTvOfflineProxy(enabled: Boolean) {
        storageManager?.setTvOfflineProxy(enabled)
    }

    fun setRemoteControlMode(mode: RemoteControlMode) {
        storageManager?.setRemoteControlMode(mode)
        if (mode != RemoteControlMode.TAKEOVER) {
            if (PlaybackManager.isRemoteActive.value) {
                PlaybackManager.setRemoteActive(false, null)
                PlaybackManager.clearRemotePlayback()
            }
            PlaybackManager.setVolume(1f)
        } else if (isTvOnline) {
            // 用户切换至接管模式：若手机端正在播放，暂停本地播放进度，保留当前播放位置
            if (PlaybackManager.isPlaying.value && !PlaybackManager.isRemoteActive.value) {
                isSyncingFromTv = true
                try {
                    PlaybackManager.pause()
                } finally {
                    isSyncingFromTv = false
                }
            }
            if (localMute.value) {
                PlaybackManager.setVolume(0f)
            } else {
                PlaybackManager.setVolume(1f)
            }
            val state = tvPlayerState.value
            // 仅在 TV 正在播放时，进入接管模式才立即接管本地播放器；若 TV 处于暂停，保留手机本地当前曲目
            if (state?.isPlaying == true) {
                val pairedName = (connectionState.value as? MobileConnectionState.Paired)?.targetDevice?.name
                appContext?.let { PlaybackManager.startPlaybackService(it) }
                PlaybackManager.setRemoteActive(true, pairedName)
                PlaybackManager.syncRemotePlaybackState(
                    song = state.currentSong,
                    isPlaying = state.isPlaying,
                    positionMs = state.positionMs,
                    durationMs = state.durationMs,
                    currentIndex = state.currentIndex,
                    loopModeName = state.loopMode,
                    prevSong = state.prevSong,
                    nextSong = state.nextSong,
                    currentTier = state.currentTier,
                    availableTiers = state.availableTiers,
                    isRadioMode = state.isRadioMode,
                    lyricOffsetMs = state.lyricOffsetMs,
                )
            }
        }
    }

    fun removePairedDevice(deviceId: String) {
        storageManager?.removePairedDevice(deviceId)
    }

    fun relayCurrentPlaybackToTv() {
        val song = PlaybackManager.currentSong.value ?: return
        val pos = PlaybackManager.currentPositionMs.value
        playOnTv(song, startPositionMs = pos)
        if (remoteControlMode.value == RemoteControlMode.BROWSE) {
            PlaybackManager.pause()
        }
    }

    fun playOnTv(
        song: Song,
        startPositionMs: Long = 0L,
        forceTier: AudioQualityTier? = null,
        queue: List<Song>? = null,
    ) {
        scope.launch(Dispatchers.Main) {
            val currentPlaylist = PlaybackManager.playlist.value
            val targetPlaylist =
                if (!queue.isNullOrEmpty()) {
                    if (queue.any { it.songMid == song.songMid }) queue else listOf(song) + queue
                } else {
                    val containsSong = currentPlaylist.any { it.songMid == song.songMid }
                    if (containsSong) currentPlaylist else listOf(song)
                }
            val rawIdx = targetPlaylist.indexOfFirst { it.songMid == song.songMid }.coerceAtLeast(0)
            val effectiveTier = forceTier ?: PlaybackManager.preferredTier.value

            val needsChunkedSync = targetPlaylist.size > QUEUE_INITIAL_WINDOW_SIZE
            val (initialQueue, initialIdx) =
                if (needsChunkedSync) {
                    val halfWindow = QUEUE_INITIAL_WINDOW_SIZE / 2
                    val start = (rawIdx - halfWindow).coerceAtLeast(0)
                    val end = (start + QUEUE_INITIAL_WINDOW_SIZE).coerceAtMost(targetPlaylist.size)
                    val actualStart = (end - QUEUE_INITIAL_WINDOW_SIZE).coerceAtLeast(0)
                    val windowed = targetPlaylist.subList(actualStart, end)
                    val newIdx = (rawIdx - actualStart).coerceIn(0, (windowed.size - 1).coerceAtLeast(0))
                    Pair(windowed, newIdx)
                } else {
                    Pair(targetPlaylist, rawIdx)
                }

            val (audioSource, effectiveSong, preparedInitialQueue) =
                withContext(Dispatchers.IO) {
                    val src = resolveAudioSource(song, effectiveTier)
                    val effSong = prepareSongForTv(song)
                    val prepQueue = initialQueue.map { prepareSongForTv(it) }
                    Triple(src, effSong, prepQueue)
                }

            val isRadio = PlaybackManager.isRadioMode.value
            val effectiveAudioSource =
                if (isRadio) {
                    audioSource.copy(headers = audioSource.headers + ("x-playback-radio" to "true"))
                } else {
                    audioSource
                }

            connectClient?.playSong(
                song = effectiveSong,
                queue = preparedInitialQueue,
                index = initialIdx,
                startPositionMs = startPositionMs,
                audioSource = effectiveAudioSource,
                qualityTier = effectiveTier,
            )

            if (tvOfflineProxy.value) {
                syncLyricsForOfflineMode(song)
            }

            if (isRadio && targetPlaylist.size <= 10) {
                checkAndExpandRadioQueue(initialIdx, force = true)
            } else if (needsChunkedSync) {
                syncFullQueueToRemote(song, delayMs = 350L, fullQueue = targetPlaylist)
            }
            if (remoteControlMode.value == RemoteControlMode.TAKEOVER) {
                pendingTrackTargetMid = song.songMid
                pendingTrackTransitionTimestamp = System.currentTimeMillis()
                val pairedName = (connectionState.value as? MobileConnectionState.Paired)?.targetDevice?.name
                appContext?.let { PlaybackManager.startPlaybackService(it) }
                PlaybackManager.setRemoteActive(true, pairedName)
                PlaybackManager.optimisticSwitchRemoteTrack(song, isNext = true)
                isSyncingFromTv = true
                try {
                    PlaybackManager.pause()
                } finally {
                    isSyncingFromTv = false
                }
            } else if (localMute.value && remoteControlMode.value == RemoteControlMode.BROWSE) {
                PlaybackManager.pause()
            }
        }
    }

    fun syncFullQueueToRemote(
        targetSong: Song? = null,
        delayMs: Long = 0L,
        fullQueue: List<Song>? = null,
    ) {
        queueBatchSyncJob?.cancel()
        queueBatchSyncJob =
            scope.launch(Dispatchers.IO) {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                val currentPlaylist = fullQueue ?: PlaybackManager.playlist.value
                if (currentPlaylist.isEmpty() || !isTvOnline) return@launch
                val curSong = targetSong ?: PlaybackManager.currentSong.value ?: currentPlaylist.firstOrNull() ?: return@launch
                val syncId =
                    java.util.UUID
                        .randomUUID()
                        .toString()
                val preparedAllSongs = currentPlaylist.map { prepareSongForTv(it) }
                val chunks = preparedAllSongs.chunked(QUEUE_CHUNK_BATCH_SIZE)
                val totalChunks = chunks.size
                for ((chunkIdx, chunkSongs) in chunks.withIndex()) {
                    if (!isActive || !isTvOnline) break
                    connectClient?.syncQueueChunk(
                        syncId = syncId,
                        chunkIndex = chunkIdx,
                        totalChunks = totalChunks,
                        songs = chunkSongs,
                        targetMid = curSong.songMid,
                    )
                    delay(40L)
                }
            }
    }

    private fun checkAndExpandRadioQueue(
        currentIndex: Int,
        force: Boolean = false,
    ) {
        if (!PlaybackManager.isRadioMode.value || isFetchingRadioBatch) return
        if (remoteControlMode.value != RemoteControlMode.TAKEOVER || !isTvOnline) return
        val currentPlaylist = PlaybackManager.playlist.value
        if (currentPlaylist.isEmpty()) return

        val shouldExpand = force || currentIndex >= (currentPlaylist.size - 3).coerceAtLeast(0)
        if (!shouldExpand) return

        isFetchingRadioBatch = true
        scope.launch(Dispatchers.IO) {
            try {
                val apiService = MusicApiService()
                val moreSongs = apiService.getGuessRecommendSongs(count = 15)
                if (moreSongs.isNotEmpty()) {
                    val existingMids =
                        PlaybackManager.playlist.value
                            .map { it.songMid }
                            .toSet()
                    val uniqueMore = moreSongs.filter { it.songMid.isNotBlank() && !existingMids.contains(it.songMid) }
                    if (uniqueMore.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            PlaybackManager.appendPlaylist(uniqueMore)
                        }
                        syncFullQueueToRemote(PlaybackManager.currentSong.value)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                isFetchingRadioBatch = false
            }
        }
    }

    fun enqueueNextOnTv(song: Song) {
        scope.launch(Dispatchers.IO) {
            val audioSource = resolveAudioSource(song)
            val effectiveSong = prepareSongForTv(song)
            connectClient?.enqueueNext(effectiveSong, audioSource)
        }
    }

    fun tvPause() = connectClient?.pause()

    fun tvResume() = connectClient?.resume()

    fun tvNext() {
        val remoteNext = tvPlayerState.value?.nextSong
        val targetSong =
            remoteNext
                ?: PlaybackManager.getNextSong()
                ?: run {
                    val list = PlaybackManager.playlist.value
                    val curIdx = PlaybackManager.currentIndex.value
                    if (curIdx + 1 in list.indices) list[curIdx + 1] else null
                }
        if (targetSong != null) {
            pendingTrackTargetMid = targetSong.songMid
            pendingTrackTransitionTimestamp = System.currentTimeMillis()
            PlaybackManager.optimisticSwitchRemoteTrack(targetSong, isNext = true)
        }
        if (remoteNext == null && targetSong != null) {
            playOnTv(targetSong)
        } else {
            connectClient?.next()
        }
    }

    fun tvPrev() {
        val targetSong =
            tvPlayerState.value?.prevSong
                ?: PlaybackManager.getPreviousSong()
                ?: run {
                    val list = PlaybackManager.playlist.value
                    val curIdx = PlaybackManager.currentIndex.value
                    if (curIdx - 1 in list.indices) list[curIdx - 1] else null
                }
        if (targetSong != null) {
            pendingTrackTargetMid = targetSong.songMid
            pendingTrackTransitionTimestamp = System.currentTimeMillis()
            PlaybackManager.optimisticSwitchRemoteTrack(targetSong, isNext = false)
        }
        connectClient?.previous()
    }

    fun tvSeekTo(positionMs: Long) = connectClient?.seekTo(positionMs)

    fun tvSetVolume(volume: Float) {
        val maxVol = (_tvPlayerState.value?.maxRemoteVolume ?: 1.0f).coerceIn(0.05f, 1.0f)
        connectClient?.setVolume(volume.coerceIn(0f, maxVol))
    }

    fun tvCycleLoopMode() = connectClient?.cycleLoopMode()

    fun tvSwitchTier(tier: AudioQualityTier) = connectClient?.switchTier(tier)

    fun tvOpenPlayer() = connectClient?.openPlayer()

    fun triggerTvAod() = connectClient?.triggerAod()

    private var lastGestureSendTime = 0L

    fun sendGestureSwipe(
        state: org.melodist.core.connect.model.GestureSwipeState,
        fraction: Float = 0f,
        targetFraction: Float = 0f,
        durationMs: Long = 200L,
    ) {
        if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) return
        val now = System.currentTimeMillis()
        if (state == org.melodist.core.connect.model.GestureSwipeState.DRAGGING) {
            if (now - lastGestureSendTime < 20L) return
            lastGestureSendTime = now
        } else {
            lastGestureSendTime = 0L
        }
        connectClient?.sendGestureSwipe(state, fraction, targetFraction, durationMs)
    }

    private var lastLyricsScrollSendTime = 0L

    fun sendLyricsScroll(
        lineIndex: Int,
        isUserScrolling: Boolean,
    ) {
        if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) return
        val now = System.currentTimeMillis()
        if (isUserScrolling) {
            if (now - lastLyricsScrollSendTime < 30L) return
            lastLyricsScrollSendTime = now
        } else {
            lastLyricsScrollSendTime = 0L
        }
        connectClient?.syncLyricsScroll(lineIndex, isUserScrolling)
    }

    private fun setupPlaybackInterceptor() {
        PlaybackManager.playbackInterceptor =
            object : PlaybackInterceptor {
                override fun onInterceptPlaySong(
                    song: Song,
                    forceTier: AudioQualityTier?,
                    seekToMs: Long,
                ): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    val localSong = PlaybackManager.currentSong.value
                    val effectiveSeekMs =
                        if (seekToMs > 0L) {
                            seekToMs
                        } else if (!PlaybackManager.isRemoteActive.value && localSong?.songMid == song.songMid) {
                            PlaybackManager.currentPositionMs.value
                        } else {
                            0L
                        }
                    playOnTv(song, startPositionMs = effectiveSeekMs, forceTier = forceTier)
                    return true
                }

                override fun onInterceptSwitchTier(tier: AudioQualityTier): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    connectClient?.switchTier(tier)
                    return true
                }

                override fun onInterceptTogglePlayPause(): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    if (PlaybackManager.isRemoteActive.value) {
                        val isPlaying = tvPlayerState.value?.isPlaying == true
                        if (isPlaying) {
                            tvPause()
                        } else {
                            tvResume()
                        }
                    } else {
                        val localSong = PlaybackManager.currentSong.value
                        if (localSong != null) {
                            val localPos = PlaybackManager.currentPositionMs.value
                            playOnTv(localSong, startPositionMs = localPos)
                        } else {
                            val tvSong = tvPlayerState.value?.currentSong
                            if (tvSong != null) {
                                tvResume()
                            }
                        }
                    }
                    return true
                }

                override fun onInterceptPause(): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    tvPause()
                    return true
                }

                override fun onInterceptResume(): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    if (PlaybackManager.isRemoteActive.value) {
                        tvResume()
                    } else {
                        val localSong = PlaybackManager.currentSong.value
                        if (localSong != null) {
                            val localPos = PlaybackManager.currentPositionMs.value
                            playOnTv(localSong, startPositionMs = localPos)
                        } else {
                            tvResume()
                        }
                    }
                    return true
                }

                override fun onInterceptSeekTo(positionMs: Long): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    tvSeekTo(positionMs)
                    return true
                }

                override fun onInterceptPlayNext(): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    tvNext()
                    return true
                }

                override fun onInterceptPlayPrevious(): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    tvPrev()
                    return true
                }

                override fun onInterceptCycleLoopMode(): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) {
                        return false
                    }
                    tvCycleLoopMode()
                    return true
                }
            }
    }

    private fun prepareSongForTv(song: Song): Song {
        val server = streamServer ?: return resolveWebDavCoverLocally(song)
        var updated = resolveWebDavCoverLocally(song)
        val isOfflineMode = tvOfflineProxy.value
        val coverUrl = updated.coverUrl
        if (coverUrl.isNotBlank()) {
            if (coverUrl.startsWith("file://") || coverUrl.startsWith("/")) {
                updated = updated.copy(coverUrl = server.buildLocalCoverUrl(coverUrl))
            } else if (isOfflineMode && (coverUrl.startsWith("http://") || coverUrl.startsWith("https://"))) {
                updated = updated.copy(coverUrl = server.buildProxyStreamUrl(coverUrl))
            }
        }
        val isTrueLocal = updated.isLocal || updated.songMid.startsWith("local_")
        val isWebDavSong = updated.isWebDav || updated.songMid.startsWith("webdav_")
        if (isTrueLocal) {
            if (updated.mediaMid.startsWith("http://") || updated.mediaMid.startsWith("https://")) {
                return updated
            }
            val localPath =
                updated.localFilePath.takeIf { !it.isNullOrBlank() }
                    ?: org.melodist.data.LocalMusicManager
                        .getScannedSongs()
                        .find { it.songMid == song.songMid }
                        ?.localFilePath
            if (!localPath.isNullOrBlank()) {
                val streamUrl = server.buildLocalAudioStreamUrl(localPath)
                updated =
                    updated.copy(
                        localFilePath = localPath,
                        mediaMid = streamUrl,
                    )
            }
        } else if (isWebDavSong) {
            if (!updated.mediaMid.startsWith("http://") && !updated.mediaMid.startsWith("https://")) {
                val serverId = updated.songMid.removePrefix("webdav_").substringBeforeLast('_')
                val href = updated.mediaMid.ifBlank { updated.localFilePath.orEmpty() }
                if (serverId.isNotBlank() && href.isNotBlank()) {
                    val streamUrl = server.buildWebDavStreamUrl(serverId, href)
                    updated = updated.copy(mediaMid = streamUrl)
                }
            }
        } else {
            if (updated.localFilePath != null) {
                updated = updated.copy(localFilePath = null)
            }
        }
        return updated
    }

    private fun resolveWebDavCoverLocally(song: Song): Song {
        if (!song.isWebDav) return song
        val coverUrl = song.coverUrl
        if (coverUrl.startsWith("http://") || coverUrl.startsWith("https://")) {
            return song
        }
        if (coverUrl.startsWith("file://")) {
            val f = java.io.File(coverUrl.removePrefix("file://"))
            if (f.exists() && f.length() > 0L) return song
        }
        val serverId = song.songMid.removePrefix("webdav_").substringBeforeLast('_')
        val href = song.mediaMid.ifBlank { song.localFilePath.orEmpty() }
        val servers =
            org.melodist.data.WebDavManager
                .getServers()
        val server =
            servers.find { it.id == serverId }
                ?: org.melodist.data.WebDavManager
                    .getActiveServer()
                ?: servers.firstOrNull()
                ?: return song
        if (href.isNotBlank()) {
            val cachedCover =
                org.melodist.data.WebDavManager
                    .getSongCoverPath(server.id, href)
            if (!cachedCover.isNullOrBlank()) {
                return song.copy(coverUrl = cachedCover)
            }
        }
        return song
    }

    private suspend fun resolveAudioSource(
        song: Song,
        qualityTier: AudioQualityTier? = null,
    ): AudioSourceDescriptor {
        if (song.mediaMid.startsWith("http://") || song.mediaMid.startsWith("https://")) {
            return AudioSourceDescriptor(
                sourceType = AudioSourceType.STREAM_PROXY,
                streamUrl = song.mediaMid,
            )
        }
        val isOfflineMode = tvOfflineProxy.value
        val server = streamServer

        val isTrueLocal = song.isLocal || song.songMid.startsWith("local_")
        val filePath =
            song.localFilePath
                ?: if (isTrueLocal) {
                    org.melodist.data.LocalMusicManager
                        .getScannedSongs()
                        .find { it.songMid == song.songMid }
                        ?.localFilePath
                } else {
                    null
                }

        if (isTrueLocal && !filePath.isNullOrBlank() && server != null) {
            return AudioSourceDescriptor(
                sourceType = AudioSourceType.STREAM_PROXY,
                streamUrl = server.buildLocalAudioStreamUrl(filePath),
            )
        }

        if (song.isWebDav && server != null) {
            val serverId = song.songMid.removePrefix("webdav_").substringBeforeLast('_')
            val href = song.mediaMid.ifBlank { song.localFilePath.orEmpty() }
            if (serverId.isNotBlank() && href.isNotBlank()) {
                return AudioSourceDescriptor(
                    sourceType = AudioSourceType.STREAM_PROXY,
                    streamUrl = server.buildWebDavStreamUrl(serverId, href),
                )
            }
        }

        if (isOfflineMode && server != null) {
            val cachedPath = song.localFilePath?.takeIf { java.io.File(it).exists() }
            if (!cachedPath.isNullOrBlank()) {
                return AudioSourceDescriptor(
                    sourceType = AudioSourceType.STREAM_PROXY,
                    streamUrl = server.buildLocalAudioStreamUrl(cachedPath),
                )
            }
            try {
                val targetTier = qualityTier ?: AudioQualityTier.SQ
                val res = apiService.getPlayUrl(song.songMid, mediaMid = song.mediaMid, preferredTier = targetTier)
                val targetUrl = res.url
                if (!targetUrl.isNullOrBlank()) {
                    return AudioSourceDescriptor(
                        sourceType = AudioSourceType.STREAM_PROXY,
                        streamUrl = server.buildProxyStreamUrl(targetUrl),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MobileConnectManager", "Failed to resolve online stream proxy for TV", e)
            }
        }

        return AudioSourceDescriptor(sourceType = AudioSourceType.DIRECT_API)
    }

    private fun syncLyricsForOfflineMode(song: Song) {
        scope.launch(Dispatchers.IO) {
            try {
                val cached = LyricCacheManager.getLyrics(song.songMid)
                val lyrics =
                    if (!cached.isNullOrEmpty()) {
                        cached
                    } else if (!song.isLocal && !song.songMid.startsWith("local_") && !song.isWebDav) {
                        val fetched = apiService.getLyrics(song.songMid, song.songId, songName = song.name, singer = song.singer)
                        if (fetched.isNotEmpty()) {
                            LyricCacheManager.saveLyrics(song.songMid, fetched)
                        }
                        fetched
                    } else {
                        emptyList()
                    }
                if (lyrics.isNotEmpty()) {
                    connectClient?.sendLyricsSync(
                        LyricsSyncPayload(
                            songMid = song.songMid,
                            title = song.name,
                            singer = song.singer,
                            lyrics = lyrics,
                        ),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MobileConnectManager", "Failed to sync offline lyrics to TV", e)
            }
        }
    }
}
