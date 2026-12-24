package org.melodist.tv.connect

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.melodist.connect.discovery.ConnectNsdHelper
import org.melodist.connect.model.AudioSourceType
import org.melodist.connect.model.ConnectDevice
import org.melodist.connect.model.DeviceType
import org.melodist.connect.model.PlayerStateEvent
import org.melodist.connect.model.QrPairData
import org.melodist.connect.model.QueueStateEvent
import org.melodist.connect.server.PendingPairRequest
import org.melodist.connect.server.TvConnectServer
import org.melodist.connect.server.TvIncomingCommand
import org.melodist.connect.storage.ConnectStorageManager
import org.melodist.connect.util.NetworkUtils
import org.melodist.connect.util.QrCodeUtils
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import kotlin.random.Random

object TvConnectManager {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val json = org.melodist.model.MelodistJson.withDefaults

    private var storageManager: ConnectStorageManager? = null
    private var connectServer: TvConnectServer? = null
    private var nsdHelper: ConnectNsdHelper? = null
    private var isSyncingFromMobile = false

    private val _currentPinCode = MutableStateFlow(generateRandomPin())
    val currentPinCode: StateFlow<String> = _currentPinCode.asStateFlow()

    private val _qrBitmapFlow = MutableStateFlow<Bitmap?>(null)
    val qrBitmapFlow: StateFlow<Bitmap?> = _qrBitmapFlow.asStateFlow()

    private val _localIpFlow = MutableStateFlow<String>("")
    val localIpFlow: StateFlow<String> = _localIpFlow.asStateFlow()

    private val _pendingPairFlow = MutableStateFlow<PendingPairRequest?>(null)
    val pendingPairFlow: StateFlow<PendingPairRequest?> = _pendingPairFlow.asStateFlow()

    private val _navigateToPlayerEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val navigateToPlayerEvent: SharedFlow<Unit> = _navigateToPlayerEvent.asSharedFlow()

    private val _connectedDevice = MutableStateFlow<ConnectDevice?>(null)
    val connectedDevice: StateFlow<ConnectDevice?> = _connectedDevice.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<ConnectDevice>>(emptyList())
    val pairedDevices: StateFlow<List<ConnectDevice>> = _pairedDevices.asStateFlow()

    private const val SERVER_PORT = 8765
    private var appContext: Context? = null
    private var currentQueueSyncId: String? = null
    private val queueSyncChunks = java.util.concurrent.ConcurrentHashMap<Int, List<Song>>()

    @Volatile
    private var cachedRemoteVolume: Float? = null

    @Volatile
    private var lastObservedSystemStep: Int = -1

    fun init(context: Context) {
        if (storageManager != null) return
        val appContext = context.applicationContext
        this.appContext = appContext
        val storage = ConnectStorageManager(appContext, DeviceType.TV)
        storageManager = storage
        _pairedDevices.value = storage.pairedDevicesFlow.value

        val server = TvConnectServer(storage, port = SERVER_PORT)
        connectServer = server
        _connectedDevice.value = server.connectedDeviceFlow.value

        val nsd = ConnectNsdHelper(appContext)
        nsdHelper = nsd

        setupPlaybackInterceptor()

        val localDevice = storage.getOrCreateLocalDevice()

        scope.launch(Dispatchers.IO) {
            val started =
                try {
                    server.start()
                    true
                } catch (e: Exception) {
                    android.util.Log.e("TvConnectManager", "Failed to start TV connect server", e)
                    false
                }

            if (started) {
                val actualPort = server.actualPort
                nsd.registerTvService(
                    port = actualPort,
                    device = localDevice,
                    pinCode = _currentPinCode.value,
                )
                refreshNetworkAndQr()
            }
        }

        scope.launch {
            server.pendingPairFlow.collect { req ->
                _pendingPairFlow.value = req
            }
        }

        scope.launch {
            server.commandsFlow.collect { cmd ->
                handleIncomingCommand(cmd)
            }
        }

        scope.launch {
            PlaybackManager.lyricsLoadedFlow.collect { (song, lyrics) ->
                val s = connectServer ?: return@collect
                if (!org.melodist.data.LyricCacheManager
                        .isRemoteSynced(song.songMid) &&
                    s.connectedDeviceFlow.value != null
                ) {
                    s.broadcastLyrics(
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
            storage.pairedDevicesFlow.collect { devices ->
                _pairedDevices.value = devices
            }
        }

        scope.launch {
            server.connectedDeviceFlow.collect { dev ->
                _connectedDevice.value = dev
                if (dev != null) {
                    broadcastPlayerStateNow()
                    broadcastQueueNow()
                }
            }
        }

        scope.launch {
            var lastQueueSize = -1
            PlaybackManager.playlist.collect { q ->
                if (lastQueueSize != -1 && q.size != lastQueueSize) {
                    broadcastQueueNow()
                }
                lastQueueSize = q.size
            }
        }

        // 持续同步播放状态给连接端
        scope.launch(Dispatchers.IO) {
            var lastPosition = -1L
            var lastIsPlaying = false
            var lastSongMid = ""
            var lastLoopMode = ""
            var lastAod = false
            var lastTier: AudioQualityTier? = null
            var lastIsFav = false
            var lastIsRadio = false
            var lastVolume = -1f
            var lastMaxRemoteVolume = -1f
            while (isActive) {
                val s = connectServer ?: break
                val dev = s.connectedDeviceFlow.value
                if (dev != null) {
                    val currentSong = PlaybackManager.currentSong.value
                    val isPlaying = PlaybackManager.isPlaying.value
                    val pos = PlaybackManager.currentPositionMs.value
                    val dur = PlaybackManager.durationMs.value
                    val loopMode = PlaybackManager.loopMode.value.name
                    val isAod = org.melodist.tv.screensaver.ScreenSaverManager.isScreenSaverActive.value
                    val currentTier = PlaybackManager.currentTier.value
                    val isFav = PlaybackManager.isSongFavorite(currentSong?.songMid)
                    val isRadio = PlaybackManager.isRadioMode.value
                    val volume = getSystemVolumeFraction()
                    val maxRemoteVolume = maxRemoteVolumeFraction()

                    val songMid = currentSong?.songMid.orEmpty()
                    if (pos != lastPosition ||
                        isPlaying != lastIsPlaying ||
                        songMid != lastSongMid ||
                        loopMode != lastLoopMode ||
                        isAod != lastAod ||
                        currentTier != lastTier ||
                        isFav != lastIsFav ||
                        isRadio != lastIsRadio ||
                        volume != lastVolume ||
                        maxRemoteVolume != lastMaxRemoteVolume
                    ) {
                        lastPosition = pos
                        lastIsPlaying = isPlaying
                        lastSongMid = songMid
                        lastLoopMode = loopMode
                        lastAod = isAod
                        lastTier = currentTier
                        lastIsFav = isFav
                        lastIsRadio = isRadio
                        lastVolume = volume
                        lastMaxRemoteVolume = maxRemoteVolume

                        s.broadcastPlayerState(
                            PlayerStateEvent(
                                currentSong = currentSong,
                                isPlaying = isPlaying,
                                positionMs = pos,
                                durationMs = dur,
                                volume = volume,
                                maxRemoteVolume = maxRemoteVolume,
                                queueSize = PlaybackManager.playlist.value.size,
                                currentIndex = PlaybackManager.currentIndex.value,
                                loopMode = loopMode,
                                isAodActive = isAod,
                                prevSong = PlaybackManager.getPreviousSong(),
                                nextSong = PlaybackManager.getNextSong(),
                                currentTier = currentTier,
                                availableTiers = PlaybackManager.availableTiers.value,
                                isFavorite = isFav,
                                isRadioMode = isRadio,
                                lyricOffsetMs = PlaybackManager.currentLyricOffsetMs.value,
                            ),
                        )
                    }
                }
                val syncIntervalMs = if (PlaybackManager.isPlaying.value) 500L else 1000L
                delay(syncIntervalMs)
            }
        }
    }

    fun refreshPinCode() {
        _currentPinCode.value = generateRandomPin()
        scope.launch(Dispatchers.IO) {
            val storage = storageManager ?: return@launch
            val localDevice = storage.getOrCreateLocalDevice()
            val actualPort = connectServer?.actualPort ?: SERVER_PORT
            nsdHelper?.registerTvService(
                port = actualPort,
                device = localDevice,
                pinCode = _currentPinCode.value,
            )
            refreshNetworkAndQr()
        }
    }

    fun setCustomIp(ip: String?) {
        storageManager?.customTvIp = ip?.trim()?.ifBlank { null }
        refreshNetworkAndQr()
    }

    fun getAvailableIps(): List<String> = NetworkUtils.getAvailableIpv4Addresses()

    private fun refreshNetworkAndQr() {
        val storage = storageManager ?: return
        val ip = storage.customTvIp ?: NetworkUtils.getLocalIpv4Address() ?: "127.0.0.1"
        _localIpFlow.value = ip
        val localDevice = storage.getOrCreateLocalDevice(fallbackHost = ip)
        val actualPort = connectServer?.actualPort ?: SERVER_PORT

        val qrData =
            QrPairData(
                deviceId = localDevice.id,
                deviceName = localDevice.name,
                host = ip,
                port = actualPort,
                token = localDevice.token,
                pinCode = _currentPinCode.value,
            )
        val qrJson = json.encodeToString(qrData)
        val bitmap = QrCodeUtils.generateQrBitmap(qrJson, sizePx = 480)
        _qrBitmapFlow.value = bitmap
    }

    fun acceptPairRequest(requestId: String) {
        connectServer?.acceptPairRequest(requestId)
        if (_pendingPairFlow.value?.requestId == requestId) {
            _pendingPairFlow.value = null
        }
    }

    fun rejectPairRequest(requestId: String) {
        connectServer?.rejectPairRequest(requestId)
        if (_pendingPairFlow.value?.requestId == requestId) {
            _pendingPairFlow.value = null
        }
    }

    fun removePairedDevice(deviceId: String) {
        storageManager?.removePairedDevice(deviceId)
    }

    fun clearAllPairedDevices() {
        storageManager?.clearAllPairedDevices()
    }

    private fun handleIncomingCommand(command: TvIncomingCommand) {
        isSyncingFromMobile = true
        try {
            when (command) {
                is TvIncomingCommand.PlaySong -> {
                    currentQueueSyncId = null
                    queueSyncChunks.clear()
                    val cmd = command.command
                    val audioSource = cmd.audioSource
                    val streamUrl = audioSource?.streamUrl
                    if (audioSource?.sourceType == AudioSourceType.STREAM_PROXY && !streamUrl.isNullOrBlank()) {
                        if (cmd.queue.isNotEmpty()) {
                            PlaybackManager.syncRemoteQueue(cmd.queue, cmd.index)
                        }
                        PlaybackManager.playCustomStream(
                            song = cmd.song,
                            streamUrl = streamUrl,
                            headers = audioSource.headers,
                            seekToMs = cmd.startPositionMs,
                        )
                    } else {
                        val isRadio = audioSource?.headers?.get("x-playback-radio") == "true"
                        if (cmd.queue.isNotEmpty()) {
                            val songInQueueIdx = cmd.queue.indexOfFirst { it.songMid == cmd.song.songMid }
                            if (songInQueueIdx >= 0) {
                                PlaybackManager.setPlaylist(
                                    songs = cmd.queue,
                                    startIndex = songInQueueIdx,
                                    isRadio = isRadio,
                                    forceTier = cmd.qualityTier,
                                    initialSeekToMs = cmd.startPositionMs,
                                )
                            } else {
                                PlaybackManager.setPlaylist(
                                    songs = listOf(cmd.song) + cmd.queue,
                                    startIndex = 0,
                                    isRadio = isRadio,
                                    forceTier = cmd.qualityTier,
                                    initialSeekToMs = cmd.startPositionMs,
                                )
                            }
                        } else {
                            PlaybackManager.playSong(cmd.song, forceTier = cmd.qualityTier, seekToMs = cmd.startPositionMs)
                        }
                    }
                    broadcastQueueNow()
                }

                is TvIncomingCommand.SyncQueueChunk -> {
                    val cmd = command.command
                    if (currentQueueSyncId != cmd.syncId) {
                        currentQueueSyncId = cmd.syncId
                        queueSyncChunks.clear()
                    }
                    queueSyncChunks[cmd.chunkIndex] = cmd.songs
                    if (queueSyncChunks.size == cmd.totalChunks) {
                        val fullList = (0 until cmd.totalChunks).flatMap { queueSyncChunks[it].orEmpty() }
                        currentQueueSyncId = null
                        queueSyncChunks.clear()
                        if (fullList.isNotEmpty()) {
                            val targetMid = cmd.targetMid ?: PlaybackManager.currentSong.value?.songMid
                            val newIdx = fullList.indexOfFirst { it.songMid == targetMid }.coerceAtLeast(0)
                            PlaybackManager.syncRemoteQueue(fullList, newIdx)
                            broadcastQueueNow()
                        }
                    }
                }

                is TvIncomingCommand.EnqueueNext -> {
                    PlaybackManager.insertNextPlay(command.command.song)
                    broadcastQueueNow()
                }

                is TvIncomingCommand.SwitchTier -> {
                    PlaybackManager.switchTier(command.command.tier)
                    broadcastPlayerStateNow()
                }

                is TvIncomingCommand.Pause -> {
                    PlaybackManager.pause()
                }

                is TvIncomingCommand.Resume -> {
                    PlaybackManager.play()
                }

                is TvIncomingCommand.Previous -> {
                    PlaybackManager.playPrevious()
                }

                is TvIncomingCommand.Next -> {
                    PlaybackManager.playNext()
                }

                is TvIncomingCommand.Seek -> {
                    PlaybackManager.seekTo(command.positionMs)
                }

                is TvIncomingCommand.SetVolume -> {
                    setSystemVolumeFraction(command.volume)
                    broadcastPlayerStateNow()
                }

                is TvIncomingCommand.TriggerAod -> {
                    if (org.melodist.tv.screensaver.ScreenSaverManager.isScreenSaverActive.value) {
                        org.melodist.tv.screensaver.ScreenSaverManager
                            .dismissScreenSaver()
                    } else {
                        org.melodist.tv.screensaver.ScreenSaverManager
                            .triggerScreenSaver()
                    }
                }

                is TvIncomingCommand.CycleLoopMode -> {
                    PlaybackManager.cycleLoopMode()
                    broadcastPlayerStateNow()
                }

                is TvIncomingCommand.OpenPlayer -> {
                    _navigateToPlayerEvent.tryEmit(Unit)
                }

                is TvIncomingCommand.GestureSwipe -> {
                    if (!org.melodist.tv.screensaver.ScreenSaverManager.isScreenSaverActive.value) {
                        TakeoverGestureState.updateGesture(command.payload)
                    }
                }

                is TvIncomingCommand.ToggleFavorite -> {
                    val cmd = command.command
                    val mid = cmd.songMid.ifBlank { cmd.song?.songMid.orEmpty() }
                    if (mid.isNotBlank()) {
                        PlaybackManager.setSongFavoriteState(mid, cmd.isFavorite)
                        broadcastPlayerStateNow()
                    }
                }

                is TvIncomingCommand.SyncLyricsScroll -> {
                    TakeoverLyricsState.update(command.payload)
                }

                is TvIncomingCommand.RequestGetPlayerState -> {
                    broadcastPlayerStateNow()
                }

                is TvIncomingCommand.RequestGetQueueState -> {
                    broadcastQueueNow()
                }

                is TvIncomingCommand.SyncLyrics -> {
                    val payload = command.payload
                    PlaybackManager.setExternalLyrics(payload.songMid, payload.lyrics)
                }
            }
        } finally {
            isSyncingFromMobile = false
        }
    }

    private fun broadcastPlayerStateNow() {
        val s = connectServer ?: return
        val curSong = PlaybackManager.currentSong.value
        s.broadcastPlayerState(
            PlayerStateEvent(
                currentSong = curSong,
                isPlaying = PlaybackManager.isPlaying.value,
                positionMs = PlaybackManager.currentPositionMs.value,
                durationMs = PlaybackManager.durationMs.value,
                volume = getSystemVolumeFraction(),
                maxRemoteVolume = maxRemoteVolumeFraction(),
                queueSize = PlaybackManager.playlist.value.size,
                currentIndex = PlaybackManager.currentIndex.value,
                loopMode = PlaybackManager.loopMode.value.name,
                isAodActive = org.melodist.tv.screensaver.ScreenSaverManager.isScreenSaverActive.value,
                prevSong = PlaybackManager.getPreviousSong(),
                nextSong = PlaybackManager.getNextSong(),
                currentTier = PlaybackManager.currentTier.value,
                availableTiers = PlaybackManager.availableTiers.value,
                isFavorite = PlaybackManager.isSongFavorite(curSong?.songMid),
                isRadioMode = PlaybackManager.isRadioMode.value,
                lyricOffsetMs = PlaybackManager.currentLyricOffsetMs.value,
            ),
        )
    }

    private fun broadcastQueueNow() {
        connectServer?.broadcastQueueState(
            QueueStateEvent(
                queue = PlaybackManager.playlist.value,
                currentIndex = PlaybackManager.currentIndex.value,
            ),
        )
    }

    private fun getSystemVolumeFraction(): Float {
        val ctx = appContext ?: return 0.2f
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0.2f
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (current != lastObservedSystemStep) {
            lastObservedSystemStep = current
            cachedRemoteVolume = (current.toFloat() / max).coerceIn(0f, 1f)
        }
        return cachedRemoteVolume ?: (current.toFloat() / max).coerceIn(0f, 1f)
    }

    private fun maxRemoteVolumeFraction(): Float =
        (
            org.melodist.data.AppSettingsManager.settings.value.tvRemoteMaxVolumePercent
                .coerceIn(10, 100) / 100f
        )

    private fun setSystemVolumeFraction(volume: Float) {
        val ctx = appContext ?: return
        val clamped = volume.coerceIn(0f, maxRemoteVolumeFraction())
        cachedRemoteVolume = clamped
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val targetStep =
            kotlin.math
                .round(clamped * max)
                .toInt()
                .coerceIn(0, max)
        lastObservedSystemStep = targetStep
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
    }

    private fun generateRandomPin(): String = "%06d".format(Random.nextInt(100000, 999999))

    private fun setupPlaybackInterceptor() {
        PlaybackManager.playbackInterceptor =
            object : org.melodist.playback.PlaybackInterceptor {
                override fun onInterceptPlayNext(): Boolean {
                    if (isSyncingFromMobile) return false
                    val server = connectServer ?: return false
                    if (server.connectedDeviceFlow.value == null) return false
                    server.broadcastNext()
                    return true
                }

                override fun onInterceptPlayPrevious(): Boolean {
                    if (isSyncingFromMobile) return false
                    val server = connectServer ?: return false
                    if (server.connectedDeviceFlow.value == null) return false
                    server.broadcastPrevious()
                    return true
                }

                override fun onInterceptPlaySong(
                    song: org.melodist.model.Song,
                    forceTier: AudioQualityTier?,
                    seekToMs: Long,
                ): Boolean {
                    if (isSyncingFromMobile) return false
                    val server = connectServer ?: return false
                    if (server.connectedDeviceFlow.value == null) return false
                    val isLocalSong = song.isLocal || song.songMid.startsWith("local_")
                    val localPath = song.localFilePath
                    val directFileExists =
                        if (isLocalSong && !localPath.isNullOrBlank()) {
                            try {
                                java.io.File(localPath).exists()
                            } catch (_: Exception) {
                                false
                            }
                        } else {
                            false
                        }
                    if (isLocalSong && !directFileExists) {
                        server.broadcastPlaySong(song)
                        return true
                    }
                    return false
                }
            }
    }
}
