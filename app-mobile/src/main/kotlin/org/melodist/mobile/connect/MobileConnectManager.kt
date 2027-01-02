package org.melodist.mobile.connect

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.getGuessRecommendSongs
import org.melodist.api.getLyrics
import org.melodist.api.getPlayUrl
import org.melodist.connect.client.MobileConnectClient
import org.melodist.connect.client.MobileConnectionState
import org.melodist.connect.discovery.ConnectNsdHelper
import org.melodist.connect.model.AudioSourceDescriptor
import org.melodist.connect.model.AudioSourceType
import org.melodist.connect.model.ConnectDevice
import org.melodist.connect.model.DeviceType
import org.melodist.connect.model.LyricsSyncPayload
import org.melodist.connect.model.PlayerStateEvent
import org.melodist.connect.model.QrPairData
import org.melodist.connect.model.RemoteControlMode
import org.melodist.connect.server.PendingPairRequest
import org.melodist.connect.storage.ConnectStorageManager
import org.melodist.data.AppLifecycleManager
import org.melodist.data.LyricCacheManager
import org.melodist.mobile.connect.dlna.DlnaCastManager
import org.melodist.mobile.util.LocalNetworkPermissionHelper
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackInterceptor
import org.melodist.playback.PlaybackManager

sealed interface ActiveControlTarget {
    data object None : ActiveControlTarget

    data class Connect(
        val deviceId: String,
    ) : ActiveControlTarget

    data object Dlna : ActiveControlTarget
}

object MobileConnectManager {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val json = org.melodist.model.MelodistJson.withDefaults

    private var storageManager: ConnectStorageManager? = null
    private var connectClient: MobileConnectClient? = null
    private var receiverController: MobileReceiverController? = null
    private val apiService = MusicApiService.shared
    private var nsdHelper: ConnectNsdHelper? = null
    private var streamServer: LocalAudioStreamServer? = null
    val audioStreamServer: LocalAudioStreamServer?
        get() = streamServer
    private val manuallyDisconnectedIds =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<String>()
    private var autoConnectJob: Job? = null
    private var burstNsdJob: Job? = null
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var isUiDiscoveryActive = false
    private var isSyncingFromTv = false
    private var autoConnectFailureCount = 0
    private const val MAX_AUTO_CONNECT_FAILURES = 6
    private var queueBatchSyncJob: Job? = null
    private const val QUEUE_INITIAL_WINDOW_SIZE = 100
    private const val QUEUE_CHUNK_BATCH_SIZE = 150
    private var pendingTrackTargetMid: String? = null
    private var pendingTrackTransitionTimestamp = 0L
    private const val PENDING_TRACK_TRANSITION_TIMEOUT_MS = 2500L
    private val AUTO_CONNECT_BACKOFF_DELAYS = longArrayOf(15000L, 30000L, 60000L, 60000L, 60000L, 60000L)

    @Volatile
    private var isFetchingRadioBatch = false

    private val _connectionState = MutableStateFlow<MobileConnectionState>(MobileConnectionState.Disconnected)
    val connectionState: StateFlow<MobileConnectionState> = _connectionState.asStateFlow()

    private val _sessionsState = MutableStateFlow<Map<String, MobileConnectionState>>(emptyMap())
    val sessionsState: StateFlow<Map<String, MobileConnectionState>> = _sessionsState.asStateFlow()

    private val _sessionsPlayerState = MutableStateFlow<Map<String, PlayerStateEvent>>(emptyMap())
    val sessionsPlayerState: StateFlow<Map<String, PlayerStateEvent>> = _sessionsPlayerState.asStateFlow()

    private val _activeDeviceId = MutableStateFlow<String?>(null)
    val activeDeviceId: StateFlow<String?> = _activeDeviceId.asStateFlow()

    private val _activeControlTarget = MutableStateFlow<ActiveControlTarget>(ActiveControlTarget.None)
    val activeControlTarget: StateFlow<ActiveControlTarget> = _activeControlTarget.asStateFlow()

    private val _isReceiverModeEnabled = MutableStateFlow(false)
    val isReceiverModeEnabled: StateFlow<Boolean> = _isReceiverModeEnabled.asStateFlow()

    private val _receiverLocalIp = MutableStateFlow("")
    val receiverLocalIp: StateFlow<String> = _receiverLocalIp.asStateFlow()

    private val _receiverListenPort = MutableStateFlow(8765)
    val receiverListenPort: StateFlow<Int> = _receiverListenPort.asStateFlow()

    private val _receiverPinCode = MutableStateFlow("")
    val receiverPinCode: StateFlow<String> = _receiverPinCode.asStateFlow()

    private val _receiverQrBitmap = MutableStateFlow<Bitmap?>(null)
    val receiverQrBitmap: StateFlow<Bitmap?> = _receiverQrBitmap.asStateFlow()

    private val _receiverConnectedDevice = MutableStateFlow<ConnectDevice?>(null)
    val receiverConnectedDevice: StateFlow<ConnectDevice?> = _receiverConnectedDevice.asStateFlow()

    private val _receiverPendingPair = MutableStateFlow<PendingPairRequest?>(null)
    val receiverPendingPair: StateFlow<PendingPairRequest?> = _receiverPendingPair.asStateFlow()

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
        get() = _receiverConnectedDevice.value == null && connectionState.value is MobileConnectionState.Paired

    private val isDlnaTakeoverActive: Boolean
        get() =
            _receiverConnectedDevice.value == null &&
                remoteControlMode.value == RemoteControlMode.TAKEOVER &&
                _activeControlTarget.value is ActiveControlTarget.Dlna &&
                DlnaCastManager.isCasting.value

    private val isConnectTakeoverActive: Boolean
        get() =
            isTvOnline &&
                remoteControlMode.value == RemoteControlMode.TAKEOVER &&
                _activeControlTarget.value !is ActiveControlTarget.Dlna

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

        val receiver = MobileReceiverController(app, storage, nsd)
        receiverController = receiver

        val server = LocalAudioStreamServer()
        streamServer = server
        server.start()

        DlnaCastManager.init(app)

        DlnaCastManager.onCastActivated = {
            scope.launch {
                pauseOtherPlayingDevices(exceptConnectDeviceId = null, exceptDlna = true)
                _activeControlTarget.value = ActiveControlTarget.Dlna
            }
        }
        DlnaCastManager.onCastPlaybackStarted = {
            scope.launch {
                pauseOtherPlayingDevices(exceptConnectDeviceId = null, exceptDlna = true)
            }
        }
        DlnaCastManager.onCastDisconnected = {
            scope.launch {
                val wasDlnaTarget = _activeControlTarget.value is ActiveControlTarget.Dlna
                if (wasDlnaTarget) {
                    val fallbackConnectId = _activeDeviceId.value
                    _activeControlTarget.value =
                        if (fallbackConnectId != null) {
                            ActiveControlTarget.Connect(fallbackConnectId)
                        } else {
                            ActiveControlTarget.None
                        }
                    if (fallbackConnectId == null && PlaybackManager.isRemoteActive.value) {
                        PlaybackManager.setRemoteActive(false, null)
                        PlaybackManager.clearRemotePlayback()
                        PlaybackManager.setVolume(1f)
                    }
                }
            }
        }
        DlnaCastManager.onCastFailed = { message ->
            scope.launch {
                appContext?.let { ctx ->
                    android.widget.Toast
                        .makeText(ctx, message, android.widget.Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }

        setupPlaybackInterceptor()
        org.melodist.playback.DeviceAudioCapability.isRemotePlaybackActive = {
            PlaybackManager.isRemoteActive.value || isTvOnline || DlnaCastManager.isCasting.value
        }

        scope.launch {
            client.connectionState.collect { _connectionState.value = it }
        }
        scope.launch {
            client.sessionsState.collect { _sessionsState.value = it }
        }
        scope.launch {
            client.sessionsPlayerState.collect { _sessionsPlayerState.value = it }
        }
        scope.launch {
            client.activeDeviceId.collect { id ->
                _activeDeviceId.value = id
                if (_activeControlTarget.value !is ActiveControlTarget.Dlna) {
                    _activeControlTarget.value =
                        if (id != null) {
                            ActiveControlTarget.Connect(id)
                        } else if (DlnaCastManager.isCasting.value) {
                            ActiveControlTarget.Dlna
                        } else {
                            ActiveControlTarget.None
                        }
                }
            }
        }
        scope.launch {
            receiver.isEnabled.collect { _isReceiverModeEnabled.value = it }
        }
        scope.launch {
            receiver.localIp.collect { _receiverLocalIp.value = it }
        }
        scope.launch {
            receiver.listenPort.collect { _receiverListenPort.value = it }
        }
        scope.launch {
            receiver.pinCode.collect { _receiverPinCode.value = it }
        }
        scope.launch {
            receiver.qrBitmap.collect { _receiverQrBitmap.value = it }
        }
        scope.launch {
            receiver.connectedController.collect { controller ->
                _receiverConnectedDevice.value = controller
                if (controller != null) {
                    // 仅当真正被其他设备连入接管时，才断开本机已有的对外远控连接
                    queueBatchSyncJob?.cancel()
                    autoConnectJob?.cancel()
                    connectClient?.disconnectAll()
                    _tvPlayerState.value = null
                    _activeControlTarget.value = ActiveControlTarget.None
                    if (PlaybackManager.isRemoteActive.value) {
                        PlaybackManager.setRemoteActive(false, null)
                        PlaybackManager.clearRemotePlayback()
                    }
                    PlaybackManager.setVolume(1f)
                }
            }
        }
        scope.launch {
            receiver.pendingPair.collect { _receiverPendingPair.value = it }
        }
        if (storage.isReceiverModeEnabled()) {
            receiver.start()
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
                    if (_activeControlTarget.value !is ActiveControlTarget.Dlna && PlaybackManager.isRemoteActive.value) {
                        PlaybackManager.setRemoteActive(false, null)
                        PlaybackManager.clearRemotePlayback()
                        PlaybackManager.setVolume(1f)
                    }
                }
            }
        }

        // DLNA 全面接管同步：仅同步 DLNA 支持的曲目、播放状态、进度与时长，不同步收藏/音质/循环模式
        scope.launch {
            combine(
                _activeControlTarget,
                _remoteControlMode,
                DlnaCastManager.castingDevice,
                DlnaCastManager.currentSong,
                DlnaCastManager.isPlaying,
            ) { target, mode, dlnaDev, dlnaSong, dlnaPlaying ->
                DlnaTakeoverSnapshot(
                    isActive =
                        _receiverConnectedDevice.value == null &&
                            mode == RemoteControlMode.TAKEOVER &&
                            target is ActiveControlTarget.Dlna &&
                            dlnaDev != null,
                    deviceName = dlnaDev?.name,
                    song = dlnaSong,
                    isPlaying = dlnaPlaying,
                )
            }.combine(
                combine(DlnaCastManager.positionMs, DlnaCastManager.durationMs) { pos, dur -> pos to dur },
            ) { snap, (pos, dur) ->
                Pair(snap, pos to dur)
            }.collect { (snap, posDur) ->
                if (!snap.isActive) return@collect
                val dlnaSong = snap.song ?: return@collect
                val (dlnaPos, dlnaDur) = posDur
                syncDlnaStateToLocalPlayer(
                    deviceName = snap.deviceName,
                    song = dlnaSong,
                    isPlaying = snap.isPlaying,
                    positionMs = dlnaPos,
                    durationMs = dlnaDur,
                )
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
                if (isConnectTakeoverActive) {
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
                if (isConnectTakeoverActive) {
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
                        org.melodist.connect.model.LyricsSyncPayload(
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
                    is org.melodist.connect.client.MobileIncomingCommand.Next -> {
                        tvNext()
                    }

                    is org.melodist.connect.client.MobileIncomingCommand.Previous -> {
                        tvPrev()
                    }

                    is org.melodist.connect.client.MobileIncomingCommand.PlaySong -> {
                        val targetSong = cmd.song ?: return@collect
                        playOnTv(targetSong)
                    }

                    is org.melodist.connect.client.MobileIncomingCommand.CycleLoopMode -> {
                        PlaybackManager.cycleLoopMode()
                    }

                    is org.melodist.connect.client.MobileIncomingCommand.Pause -> {
                        PlaybackManager.pause()
                    }

                    is org.melodist.connect.client.MobileIncomingCommand.Resume -> {
                        PlaybackManager.play()
                    }
                }
            }
        }

        registerWifiNetworkCallback(app)
        scope.launch {
            var wasForeground = AppLifecycleManager.isForeground.value
            AppLifecycleManager.isForeground.collect { isForeground ->
                if (isForeground && !wasForeground && !_isReceiverModeEnabled.value) {
                    autoConnectFailureCount = 0
                    triggerBurstStandbyProbe()
                }
                wasForeground = isForeground
            }
        }

        startAutoConnectLoop()
    }

    private fun isOnWifiNetwork(): Boolean {
        val ctx = appContext ?: return true
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun registerWifiNetworkCallback(app: Context) {
        if (wifiNetworkCallback != null) return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (_isReceiverModeEnabled.value) return
                    manuallyDisconnectedIds.clear()
                    autoConnectFailureCount = 0
                    triggerBurstStandbyProbe()
                }
            }
        wifiNetworkCallback = callback
        try {
            cm.registerNetworkCallback(request, callback)
        } catch (e: Exception) {
            Log.w("MobileConnectManager", "Failed to register Wi-Fi network callback", e)
            wifiNetworkCallback = null
        }
    }

    private fun triggerBurstStandbyProbe() {
        if (_isReceiverModeEnabled.value || !isOnWifiNetwork()) return
        val app = appContext
        val canNsd = app == null || LocalNetworkPermissionHelper.hasPermission(app)
        if (canNsd && !isUiDiscoveryActive) {
            burstNsdJob?.cancel()
            burstNsdJob =
                scope.launch {
                    val localId = storageManager?.getOrCreateLocalDevice()?.id
                    nsdHelper?.startDiscovery(ignoreDeviceId = localId)
                    delay(8000L)
                    if (!isUiDiscoveryActive) {
                        nsdHelper?.stopDiscovery()
                    }
                }
        }
        scope.launch {
            probeAndAutoConnectPairedDevices()
        }
        if (autoConnectJob?.isActive != true) {
            startAutoConnectLoop()
        }
    }

    private fun autoConnectStandbyDevice(target: ConnectDevice) {
        if (_isReceiverModeEnabled.value) return
        if (manuallyDisconnectedIds.contains(target.id)) return
        if (connectClient?.isEndpointInProtocolCooldown(target.host, target.port) == true) return
        val currentState = connectClient?.sessionsState?.value?.get(target.id) ?: _sessionsState.value[target.id]
        if (currentState is MobileConnectionState.Paired ||
            currentState is MobileConnectionState.Connected ||
            currentState is MobileConnectionState.Connecting ||
            currentState is MobileConnectionState.Reconnecting
        ) {
            return
        }
        val hasExistingActive =
            connectClient?.activeDeviceId?.value != null ||
                _activeDeviceId.value != null ||
                _activeControlTarget.value !is ActiveControlTarget.None ||
                DlnaCastManager.isCasting.value
        if (!hasExistingActive && remoteControlMode.value != RemoteControlMode.BROWSE) {
            // 首次自动连入时默认回到浏览待命状态，避免后台接管打断本地播放
            storageManager?.setRemoteControlMode(RemoteControlMode.BROWSE)
        }
        connectClient?.connect(target, makeActive = !hasExistingActive)
    }

    private suspend fun probeAndAutoConnectPairedDevices(): Boolean {
        if (_isReceiverModeEnabled.value || !isOnWifiNetwork()) return false
        val paired = storageManager?.pairedDevicesFlow?.value.orEmpty()
        if (paired.isEmpty()) return false
        val discoveredById = _discoveredDevices.value.associateBy { it.id }
        val liveSessions = connectClient?.sessionsState?.value ?: _sessionsState.value
        val candidates =
            paired.filter { dev ->
                !manuallyDisconnectedIds.contains(dev.id) &&
                    liveSessions[dev.id].let { st ->
                        st !is MobileConnectionState.Paired &&
                            st !is MobileConnectionState.Connected &&
                            st !is MobileConnectionState.Connecting &&
                            st !is MobileConnectionState.Reconnecting
                    }
            }
        if (candidates.isEmpty()) return false

        val connectedAny =
            withContext(Dispatchers.IO) {
                coroutineScope {
                    candidates
                        .map { saved ->
                            async {
                                val live = discoveredById[saved.id]
                                val candidate =
                                    if (live != null) {
                                        saved.copy(
                                            host = live.host,
                                            port = live.port,
                                            name = live.name,
                                            type = live.type,
                                        )
                                    } else {
                                        saved
                                    }
                                if (candidate.host.isBlank() || candidate.port <= 0) return@async false
                                val reachablePort =
                                    findReachablePort(
                                        host = candidate.host,
                                        preferredPort = candidate.port,
                                        timeoutMs = 350,
                                        skipProtocolCooldown = true,
                                    )
                                if (reachablePort != null) {
                                    val target = if (reachablePort != candidate.port) candidate.copy(port = reachablePort) else candidate
                                    Log.i("MobileConnectManager", "Standby probe reachable ($reachablePort), auto-connecting: ${target.name}")
                                    withContext(Dispatchers.Main) {
                                        autoConnectStandbyDevice(target)
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                        }.awaitAll()
                        .any { it }
                }
            }
        return connectedAny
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
        preferredPort: Int,
        timeoutMs: Int,
        skipProtocolCooldown: Boolean,
    ): Int? =
        withContext(Dispatchers.IO) {
            if (host.isBlank() || preferredPort <= 0) return@withContext null
            val fallbackRange =
                if (preferredPort in 8765..8775) {
                    8765..8775
                } else {
                    (preferredPort + 1)..(preferredPort + 10)
                }
            val candidatePorts =
                buildList {
                    add(preferredPort)
                    for (p in fallbackRange) {
                        if (p != preferredPort) add(p)
                    }
                }
            for (p in candidatePorts) {
                if (skipProtocolCooldown && connectClient?.isEndpointInProtocolCooldown(host, p) == true) {
                    continue
                }
                if (isPortReachable(host, p, timeoutMs)) {
                    return@withContext p
                }
            }
            null
        }

    fun resetAndRetryAutoConnect() {
        manuallyDisconnectedIds.clear()
        connectClient?.clearAllProtocolCooldowns()
        autoConnectFailureCount = 0
        startAutoConnectLoop()
    }

    private fun startAutoConnectLoop() {
        autoConnectJob?.cancel()
        autoConnectJob =
            scope.launch {
                // 监听 NSD 发现的已配对设备，自动静默连入浏览待命池
                launch {
                    nsdHelper?.discoveredDevices?.collect { devices ->
                        if (_isReceiverModeEnabled.value) return@collect
                        devices.forEach { dev ->
                            if (storageManager?.isDevicePaired(dev.id) == true) {
                                autoConnectFailureCount = 0
                                autoConnectStandbyDevice(dev)
                            }
                        }
                    }
                }

                // 前台低频多设备并发探活循环
                var isFirstCheck = true
                while (isActive) {
                    if (isFirstCheck) {
                        delay(1500L)
                        isFirstCheck = false
                    }
                    if (_isReceiverModeEnabled.value || !AppLifecycleManager.isForeground.value || !isOnWifiNetwork()) {
                        delay(8000L)
                        continue
                    }

                    val paired = storageManager?.pairedDevicesFlow?.value.orEmpty()
                    val hasUnconnectedCandidates =
                        paired.any { dev ->
                            !manuallyDisconnectedIds.contains(dev.id) &&
                                _sessionsState.value[dev.id].let { st ->
                                    st !is MobileConnectionState.Paired &&
                                        st !is MobileConnectionState.Connected &&
                                        st !is MobileConnectionState.Connecting &&
                                        st !is MobileConnectionState.Reconnecting
                                }
                        }
                    if (!hasUnconnectedCandidates) {
                        autoConnectFailureCount = 0
                        delay(15000L)
                        continue
                    }

                    if (autoConnectFailureCount >= MAX_AUTO_CONNECT_FAILURES) {
                        delay(60000L)
                        continue
                    }

                    val foundAny = probeAndAutoConnectPairedDevices()
                    if (foundAny) {
                        autoConnectFailureCount = 0
                        delay(5000L)
                    } else {
                        autoConnectFailureCount++
                        val backoff = AUTO_CONNECT_BACKOFF_DELAYS.getOrElse(autoConnectFailureCount - 1) { 60000L }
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
        isUiDiscoveryActive = true
        burstNsdJob?.cancel()
        val localId = storageManager?.getOrCreateLocalDevice()?.id
        nsdHelper?.startDiscovery(ignoreDeviceId = localId)
        if (!_isReceiverModeEnabled.value) {
            autoConnectFailureCount = 0
            scope.launch {
                probeAndAutoConnectPairedDevices()
            }
            if (autoConnectJob?.isActive != true) {
                startAutoConnectLoop()
            }
        }
    }

    fun stopDiscovery() {
        isUiDiscoveryActive = false
        nsdHelper?.stopDiscovery()
    }

    fun connectTo(
        device: ConnectDevice,
        pinCode: String = "",
    ) {
        if (_isReceiverModeEnabled.value) {
            setReceiverModeEnabled(false)
        }
        manuallyDisconnectedIds.remove(device.id)
        _activeControlTarget.value = ActiveControlTarget.Connect(device.id)
        scope.launch {
            connectClient?.clearProtocolCooldownForHost(device.host)
            val reachablePort =
                findReachablePort(
                    host = device.host,
                    preferredPort = device.port,
                    timeoutMs = 400,
                    skipProtocolCooldown = false,
                )
            val effectiveDevice = if (reachablePort != null) device.copy(port = reachablePort) else device
            connectClient?.connect(effectiveDevice, pinCode, makeActive = true)
        }
    }

    fun switchActiveConnectDevice(deviceId: String) {
        if (_isReceiverModeEnabled.value) return
        val currentTarget = _activeControlTarget.value
        if (currentTarget is ActiveControlTarget.Connect && currentTarget.deviceId == deviceId) return
        connectClient?.setActiveDevice(deviceId)
        _activeControlTarget.value = ActiveControlTarget.Connect(deviceId)
        pendingTrackTargetMid = null
    }

    fun switchActiveToDlna() {
        if (_isReceiverModeEnabled.value || !DlnaCastManager.isCasting.value) return
        if (_activeControlTarget.value is ActiveControlTarget.Dlna) return
        _activeControlTarget.value = ActiveControlTarget.Dlna
    }

    private fun pauseOtherPlayingDevices(
        exceptConnectDeviceId: String? = null,
        exceptDlna: Boolean = false,
    ) {
        _sessionsState.value.forEach { (id, state) ->
            if (id != exceptConnectDeviceId &&
                state is MobileConnectionState.Paired &&
                _sessionsPlayerState.value[id]?.isPlaying == true
            ) {
                connectClient?.pauseDevice(id)
            }
        }
        if (!exceptDlna && DlnaCastManager.isCasting.value && DlnaCastManager.isPlaying.value) {
            DlnaCastManager.pause()
        }
    }

    private data class DlnaTakeoverSnapshot(
        val isActive: Boolean,
        val deviceName: String?,
        val song: Song?,
        val isPlaying: Boolean,
    )

    private fun syncDlnaStateToLocalPlayer(
        deviceName: String?,
        song: Song,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
    ) {
        val shouldSyncToLocalPlayer = isPlaying || PlaybackManager.isRemoteActive.value
        if (!shouldSyncToLocalPlayer) return

        val playlist = PlaybackManager.playlist.value
        val localIndex = PlaybackManager.currentIndex.value
        val localPrev = PlaybackManager.getLocalPreviousSong()
        val localNext = PlaybackManager.getLocalNextSong()
        val matchedIndex = playlist.indexOfFirst { it.songMid == song.songMid }
        val resolvedIndex = if (matchedIndex >= 0) matchedIndex else localIndex
        val (resolvedPrev, resolvedNext) =
            when {
                matchedIndex >= 0 && matchedIndex != localIndex && playlist.size > 1 -> {
                    val prev = playlist[(matchedIndex - 1 + playlist.size) % playlist.size]
                    val next = playlist[(matchedIndex + 1) % playlist.size]
                    prev to next
                }

                matchedIndex >= 0 && playlist.size == 1 -> {
                    null to null
                }

                matchedIndex < 0 -> {
                    (localPrev ?: playlist.lastOrNull { it.songMid != song.songMid }) to
                        (localNext ?: playlist.firstOrNull { it.songMid != song.songMid })
                }

                else -> {
                    localPrev to localNext
                }
            }

        appContext?.let { PlaybackManager.startPlaybackService(it) }
        PlaybackManager.setRemoteActive(true, deviceName)
        PlaybackManager.syncRemotePlaybackState(
            song = song,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs.coerceAtLeast((song.durationSeconds * 1000L).coerceAtLeast(0L)),
            currentIndex = resolvedIndex,
            loopModeName = PlaybackManager.loopMode.value.name,
            prevSong = resolvedPrev,
            nextSong = resolvedNext,
            currentTier = PlaybackManager.currentTier.value,
            availableTiers = PlaybackManager.availableTiers.value,
            isRadioMode = PlaybackManager.isRadioMode.value,
            lyricOffsetMs = PlaybackManager.currentLyricOffsetMs.value,
        )

        if (localMute.value) {
            PlaybackManager.resetPlaybackSpeed()
            PlaybackManager.setVolume(1f)
            if (isPlaying) {
                PlaybackManager.startSilentKeepAlive()
            } else {
                PlaybackManager.pauseSilentKeepAlive()
            }
        } else {
            PlaybackManager.stopSilentKeepAlive()
            PlaybackManager.setVolume(1f)
            val isSameSong = PlaybackManager.activeMediaId == song.songMid
            if (!isSameSong) {
                isSyncingFromTv = true
                try {
                    PlaybackManager.resetPlaybackSpeed()
                    PlaybackManager.playSong(song, seekToMs = positionMs)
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
                    if (!PlaybackManager.isTransitioning.value && durationMs > 0L) {
                        val localPos = PlaybackManager.actualAudioPositionMs
                        val diffMs = positionMs - localPos
                        when {
                            kotlin.math.abs(diffMs) >= 4000L -> {
                                isSyncingFromTv = true
                                try {
                                    PlaybackManager.resetPlaybackSpeed()
                                    PlaybackManager.seekTo(positionMs)
                                } finally {
                                    isSyncingFromTv = false
                                }
                            }

                            diffMs > 900L -> {
                                PlaybackManager.setPlaybackSpeed(1.06f)
                            }

                            diffMs < -900L -> {
                                PlaybackManager.setPlaybackSpeed(0.94f)
                            }

                            else -> {
                                PlaybackManager.resetPlaybackSpeed()
                            }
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
            }
        }
    }

    fun setReceiverModeEnabled(enabled: Boolean) {
        val receiver = receiverController ?: return
        storageManager?.setReceiverModeEnabled(enabled)
        if (enabled) {
            receiver.start()
        } else {
            receiver.stop()
            val fallbackId = _activeDeviceId.value
            _activeControlTarget.value =
                when {
                    fallbackId != null -> ActiveControlTarget.Connect(fallbackId)
                    DlnaCastManager.isCasting.value -> ActiveControlTarget.Dlna
                    else -> ActiveControlTarget.None
                }
        }
    }

    fun refreshReceiverPinCode() {
        receiverController?.refreshPinCode()
    }

    fun acceptReceiverPairRequest(requestId: String) {
        receiverController?.acceptPairRequest(requestId)
    }

    fun rejectReceiverPairRequest(requestId: String) {
        receiverController?.rejectPairRequest(requestId)
    }

    fun getLocalDeviceName(): String = storageManager?.getOrCreateLocalDevice()?.name ?: "Melodist Mobile"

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
        val activeId = _activeDeviceId.value
        if (activeId != null) {
            disconnectDevice(activeId)
        } else {
            queueBatchSyncJob?.cancel()
            _sessionsState.value.keys.forEach { manuallyDisconnectedIds.add(it) }
            connectClient?.disconnectAll()
            _tvPlayerState.value = null
            if (PlaybackManager.isRemoteActive.value) {
                PlaybackManager.setRemoteActive(false, null)
                PlaybackManager.clearRemotePlayback()
            }
            PlaybackManager.setVolume(1f)
        }
    }

    fun disconnectDevice(deviceId: String) {
        queueBatchSyncJob?.cancel()
        manuallyDisconnectedIds.add(deviceId)
        connectClient?.disconnect(deviceId)
        if (connectClient?.sessionsState?.value.isNullOrEmpty()) {
            _tvPlayerState.value = null
            if (_activeControlTarget.value !is ActiveControlTarget.Dlna && PlaybackManager.isRemoteActive.value) {
                PlaybackManager.setRemoteActive(false, null)
                PlaybackManager.clearRemotePlayback()
                PlaybackManager.setVolume(1f)
            }
        }
    }

    fun setLocalMute(enabled: Boolean) {
        storageManager?.setLocalMute(enabled)
        if (remoteControlMode.value == RemoteControlMode.TAKEOVER) {
            PlaybackManager.setVolume(1f)
            val activeSong: Song?
            val activePlaying: Boolean
            val activePosMs: Long
            val activeTier: AudioQualityTier?
            if (isDlnaTakeoverActive) {
                activeSong = DlnaCastManager.currentSong.value
                activePlaying = DlnaCastManager.isPlaying.value
                activePosMs = DlnaCastManager.positionMs.value
                activeTier = null
            } else {
                val state = tvPlayerState.value
                activeSong = state?.currentSong
                activePlaying = state?.isPlaying == true
                activePosMs = state?.positionMs ?: 0L
                activeTier = state?.currentTier
            }
            if (enabled) {
                // 开启静音：停止真实音频流，若远端处于播放状态则启动静音保活
                isSyncingFromTv = true
                try {
                    if (PlaybackManager.isRemoteActive.value && activePlaying && activeSong != null) {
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
                if (PlaybackManager.isRemoteActive.value && activePlaying && activeSong != null) {
                    isSyncingFromTv = true
                    try {
                        PlaybackManager.playSong(
                            activeSong,
                            seekToMs = activePosMs,
                            forceTier = activeTier,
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
        } else if (isDlnaTakeoverActive) {
            if (PlaybackManager.isPlaying.value && !PlaybackManager.isRemoteActive.value) {
                isSyncingFromTv = true
                try {
                    PlaybackManager.pause()
                } finally {
                    isSyncingFromTv = false
                }
            }
            PlaybackManager.setVolume(if (localMute.value) 0f else 1f)
            val dlnaSong = DlnaCastManager.currentSong.value
            if (dlnaSong != null && DlnaCastManager.isPlaying.value) {
                syncDlnaStateToLocalPlayer(
                    deviceName = DlnaCastManager.castingDevice.value?.name,
                    song = dlnaSong,
                    isPlaying = true,
                    positionMs = DlnaCastManager.positionMs.value,
                    durationMs = DlnaCastManager.durationMs.value,
                )
            }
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
            val proxyTier = forceTier ?: PlaybackManager.preferredTier.value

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
                    val src = resolveAudioSource(song, proxyTier)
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

            pauseOtherPlayingDevices(exceptConnectDeviceId = _activeDeviceId.value, exceptDlna = false)
            connectClient?.playSong(
                song = effectiveSong,
                queue = preparedInitialQueue,
                index = initialIdx,
                startPositionMs = startPositionMs,
                audioSource = effectiveAudioSource,
                qualityTier = forceTier,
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
                val apiService = MusicApiService.shared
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

    fun tvResume() {
        pauseOtherPlayingDevices(exceptConnectDeviceId = _activeDeviceId.value, exceptDlna = false)
        connectClient?.resume()
    }

    fun tvNext() {
        pauseOtherPlayingDevices(exceptConnectDeviceId = _activeDeviceId.value, exceptDlna = false)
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
        pauseOtherPlayingDevices(exceptConnectDeviceId = _activeDeviceId.value, exceptDlna = false)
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
        state: org.melodist.connect.model.GestureSwipeState,
        fraction: Float = 0f,
        targetFraction: Float = 0f,
        durationMs: Long = 200L,
    ) {
        if (!isTvOnline || remoteControlMode.value != RemoteControlMode.TAKEOVER) return
        val now = System.currentTimeMillis()
        if (state == org.melodist.connect.model.GestureSwipeState.DRAGGING) {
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
                    if (isDlnaTakeoverActive) {
                        val dlna = DlnaCastManager.castingDevice.value ?: return false
                        scope.launch {
                            val ok = DlnaCastManager.cast(song, dlna)
                            if (ok && seekToMs > 0L) {
                                DlnaCastManager.seekTo(seekToMs)
                            }
                        }
                        return true
                    }
                    if (!isConnectTakeoverActive) {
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
                    if (!isConnectTakeoverActive) {
                        return false
                    }
                    connectClient?.switchTier(tier)
                    return true
                }

                override fun onInterceptTogglePlayPause(): Boolean {
                    if (isSyncingFromTv) return false
                    if (isDlnaTakeoverActive) {
                        if (DlnaCastManager.isPlaying.value) {
                            DlnaCastManager.pause()
                        } else {
                            DlnaCastManager.resume()
                        }
                        return true
                    }
                    if (!isConnectTakeoverActive) {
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
                    if (isDlnaTakeoverActive) {
                        DlnaCastManager.pause()
                        return true
                    }
                    if (!isConnectTakeoverActive) {
                        return false
                    }
                    tvPause()
                    return true
                }

                override fun onInterceptResume(): Boolean {
                    if (isSyncingFromTv) return false
                    if (isDlnaTakeoverActive) {
                        DlnaCastManager.resume()
                        return true
                    }
                    if (!isConnectTakeoverActive) {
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
                    if (isDlnaTakeoverActive) {
                        DlnaCastManager.seekTo(positionMs)
                        return true
                    }
                    if (!isConnectTakeoverActive) {
                        return false
                    }
                    tvSeekTo(positionMs)
                    return true
                }

                override fun onInterceptPlayNext(): Boolean {
                    if (isSyncingFromTv) return false
                    if (isDlnaTakeoverActive) {
                        DlnaCastManager.playNext()
                        return true
                    }
                    if (!isConnectTakeoverActive) {
                        return false
                    }
                    tvNext()
                    return true
                }

                override fun onInterceptPlayPrevious(): Boolean {
                    if (isSyncingFromTv) return false
                    if (isDlnaTakeoverActive) {
                        DlnaCastManager.playPrevious()
                        return true
                    }
                    if (!isConnectTakeoverActive) {
                        return false
                    }
                    tvPrev()
                    return true
                }

                override fun onInterceptCycleLoopMode(): Boolean {
                    if (isSyncingFromTv) return false
                    if (!isConnectTakeoverActive) {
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
