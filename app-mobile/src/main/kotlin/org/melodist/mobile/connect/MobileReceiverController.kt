package org.melodist.mobile.connect

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.util.Log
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
import kotlinx.serialization.encodeToString
import org.melodist.connect.discovery.ConnectNsdHelper
import org.melodist.connect.model.AudioSourceType
import org.melodist.connect.model.ConnectDevice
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.round
import kotlin.random.Random

/**
 * 移动端被控模式控制器：按需启动 Connect 服务端并注册 mDNS，使本机可被其他 Melodist 设备控制。
 */
internal class MobileReceiverController(
    private val appContext: Context,
    private val storageManager: ConnectStorageManager,
    private val nsdHelper: ConnectNsdHelper,
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val json = org.melodist.model.MelodistJson.withDefaults

    private var server: TvConnectServer? = null
    private var collectorJobs: MutableList<Job> = mutableListOf()
    private var currentQueueSyncId: String? = null
    private val queueSyncChunks = ConcurrentHashMap<Int, List<Song>>()

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _pinCode = MutableStateFlow(generateRandomPin())
    val pinCode: StateFlow<String> = _pinCode.asStateFlow()

    private val _localIp = MutableStateFlow("")
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    private val _listenPort = MutableStateFlow(SERVER_PORT)
    val listenPort: StateFlow<Int> = _listenPort.asStateFlow()

    private val _qrBitmap = MutableStateFlow<Bitmap?>(null)
    val qrBitmap: StateFlow<Bitmap?> = _qrBitmap.asStateFlow()

    private val _connectedController = MutableStateFlow<ConnectDevice?>(null)
    val connectedController: StateFlow<ConnectDevice?> = _connectedController.asStateFlow()

    private val _pendingPair = MutableStateFlow<PendingPairRequest?>(null)
    val pendingPair: StateFlow<PendingPairRequest?> = _pendingPair.asStateFlow()

    fun start() {
        if (_isEnabled.value) return
        _isEnabled.value = true
        _pinCode.value = generateRandomPin()

        val wsServer = TvConnectServer(storageManager, port = SERVER_PORT)
        server = wsServer

        val startJob =
            scope.launch(Dispatchers.IO) {
                val started =
                    try {
                        wsServer.start()
                        true
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Failed to start mobile receiver server", e)
                        false
                    }
                if (!started || !_isEnabled.value) {
                    if (_isEnabled.value) {
                        stop()
                    }
                    return@launch
                }
                val ip = NetworkUtils.getLocalIpv4Address() ?: "127.0.0.1"
                val actualPort = wsServer.actualPort
                _listenPort.value = actualPort
                val localDevice = storageManager.getOrCreateLocalDevice(fallbackHost = ip)
                nsdHelper.registerService(
                    port = actualPort,
                    device = localDevice,
                    pinCode = _pinCode.value,
                )
                if (!_isEnabled.value) {
                    nsdHelper.unregisterService()
                    wsServer.stop()
                    return@launch
                }
                refreshNetworkAndQr(ip, actualPort)
            }
        collectorJobs.add(startJob)

        collectorJobs.add(
            scope.launch {
                wsServer.pendingPairFlow.collect { req ->
                    _pendingPair.value = req
                }
            },
        )
        collectorJobs.add(
            scope.launch {
                wsServer.connectedDeviceFlow.collect { dev ->
                    _connectedController.value = dev
                    if (dev != null) {
                        broadcastPlayerStateNow()
                        broadcastQueueNow()
                    }
                }
            },
        )
        collectorJobs.add(
            scope.launch {
                wsServer.commandsFlow.collect { cmd ->
                    handleIncomingCommand(cmd)
                }
            },
        )
        collectorJobs.add(
            scope.launch {
                var lastQueueSize = -1
                PlaybackManager.playlist.collect { q ->
                    if (lastQueueSize != -1 && q.size != lastQueueSize && _connectedController.value != null) {
                        broadcastQueueNow()
                    }
                    lastQueueSize = q.size
                }
            },
        )
        collectorJobs.add(
            scope.launch(Dispatchers.IO) {
                var lastPosition = -1L
                var lastIsPlaying = false
                var lastSongMid = ""
                var lastLoopMode = ""
                var lastTier: AudioQualityTier? = null
                var lastIsFav = false
                var lastIsRadio = false
                var lastVolume = -1f
                while (isActive && _isEnabled.value) {
                    val s = server ?: break
                    if (s.connectedDeviceFlow.value != null) {
                        val currentSong = PlaybackManager.currentSong.value
                        val isPlaying = PlaybackManager.isPlaying.value
                        val pos = PlaybackManager.currentPositionMs.value
                        val dur = PlaybackManager.durationMs.value
                        val loopMode = PlaybackManager.loopMode.value.name
                        val currentTier = PlaybackManager.currentTier.value
                        val isFav = PlaybackManager.isSongFavorite(currentSong?.songMid)
                        val isRadio = PlaybackManager.isRadioMode.value
                        val volume = getSystemVolumeFraction()
                        val songMid = currentSong?.songMid.orEmpty()

                        if (pos != lastPosition ||
                            isPlaying != lastIsPlaying ||
                            songMid != lastSongMid ||
                            loopMode != lastLoopMode ||
                            currentTier != lastTier ||
                            isFav != lastIsFav ||
                            isRadio != lastIsRadio ||
                            volume != lastVolume
                        ) {
                            lastPosition = pos
                            lastIsPlaying = isPlaying
                            lastSongMid = songMid
                            lastLoopMode = loopMode
                            lastTier = currentTier
                            lastIsFav = isFav
                            lastIsRadio = isRadio
                            lastVolume = volume

                            s.broadcastPlayerState(
                                PlayerStateEvent(
                                    currentSong = currentSong,
                                    isPlaying = isPlaying,
                                    positionMs = pos,
                                    durationMs = dur,
                                    volume = volume,
                                    maxRemoteVolume = 1.0f,
                                    queueSize = PlaybackManager.playlist.value.size,
                                    currentIndex = PlaybackManager.currentIndex.value,
                                    loopMode = loopMode,
                                    isAodActive = false,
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
            },
        )
    }

    fun stop() {
        if (!_isEnabled.value && server == null) return
        _isEnabled.value = false
        collectorJobs.forEach { it.cancel() }
        collectorJobs.clear()
        nsdHelper.unregisterService()
        server?.stop()
        server = null
        currentQueueSyncId = null
        queueSyncChunks.clear()
        _connectedController.value = null
        _pendingPair.value = null
        _qrBitmap.value = null
    }

    fun refreshPinCode() {
        if (!_isEnabled.value) return
        _pinCode.value = generateRandomPin()
        scope.launch(Dispatchers.IO) {
            val ip = NetworkUtils.getLocalIpv4Address() ?: "127.0.0.1"
            val actualPort = server?.actualPort ?: SERVER_PORT
            val localDevice = storageManager.getOrCreateLocalDevice(fallbackHost = ip)
            nsdHelper.registerService(
                port = actualPort,
                device = localDevice,
                pinCode = _pinCode.value,
            )
            refreshNetworkAndQr(ip, actualPort)
        }
    }

    fun acceptPairRequest(requestId: String) {
        server?.acceptPairRequest(requestId)
        if (_pendingPair.value?.requestId == requestId) {
            _pendingPair.value = null
        }
    }

    fun rejectPairRequest(requestId: String) {
        server?.rejectPairRequest(requestId)
        if (_pendingPair.value?.requestId == requestId) {
            _pendingPair.value = null
        }
    }

    private fun refreshNetworkAndQr(
        ip: String,
        port: Int,
    ) {
        _localIp.value = ip
        _listenPort.value = port
        val localDevice = storageManager.getOrCreateLocalDevice(fallbackHost = ip)
        val qrData =
            QrPairData(
                deviceId = localDevice.id,
                deviceName = localDevice.name,
                host = ip,
                port = port,
                token = localDevice.token,
                pinCode = _pinCode.value,
            )
        val qrJson = json.encodeToString(qrData)
        _qrBitmap.value = QrCodeUtils.generateQrBitmap(qrJson, sizePx = 420)
    }

    private fun handleIncomingCommand(command: TvIncomingCommand) {
        when (command) {
            is TvIncomingCommand.PlaySong -> {
                currentQueueSyncId = null
                queueSyncChunks.clear()
                PlaybackManager.startPlaybackService(appContext)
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

            is TvIncomingCommand.CycleLoopMode -> {
                PlaybackManager.cycleLoopMode()
                broadcastPlayerStateNow()
            }

            is TvIncomingCommand.ToggleFavorite -> {
                val cmd = command.command
                val mid = cmd.songMid.ifBlank { cmd.song?.songMid.orEmpty() }
                if (mid.isNotBlank()) {
                    PlaybackManager.setSongFavoriteState(mid, cmd.isFavorite)
                    broadcastPlayerStateNow()
                }
            }

            is TvIncomingCommand.RequestGetPlayerState -> {
                broadcastPlayerStateNow()
            }

            is TvIncomingCommand.RequestGetQueueState -> {
                broadcastQueueNow()
            }

            is TvIncomingCommand.SyncLyrics -> {
                PlaybackManager.setExternalLyrics(command.payload.songMid, command.payload.lyrics)
            }

            is TvIncomingCommand.TriggerAod,
            is TvIncomingCommand.OpenPlayer,
            is TvIncomingCommand.GestureSwipe,
            is TvIncomingCommand.SyncLyricsScroll,
            -> {}
        }
    }

    private fun broadcastPlayerStateNow() {
        val s = server ?: return
        val curSong = PlaybackManager.currentSong.value
        s.broadcastPlayerState(
            PlayerStateEvent(
                currentSong = curSong,
                isPlaying = PlaybackManager.isPlaying.value,
                positionMs = PlaybackManager.currentPositionMs.value,
                durationMs = PlaybackManager.durationMs.value,
                volume = getSystemVolumeFraction(),
                maxRemoteVolume = 1.0f,
                queueSize = PlaybackManager.playlist.value.size,
                currentIndex = PlaybackManager.currentIndex.value,
                loopMode = PlaybackManager.loopMode.value.name,
                isAodActive = false,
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
        server?.broadcastQueueState(
            QueueStateEvent(
                queue = PlaybackManager.playlist.value,
                currentIndex = PlaybackManager.currentIndex.value,
            ),
        )
    }

    private fun getSystemVolumeFraction(): Float {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0.5f
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (current.toFloat() / max).coerceIn(0f, 1f)
    }

    private fun setSystemVolumeFraction(volume: Float) {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val targetStep = round(volume.coerceIn(0f, 1f) * max).toInt().coerceIn(0, max)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
    }

    private fun generateRandomPin(): String = "%06d".format(Random.nextInt(100000, 999999))

    companion object {
        private const val TAG = "MobileReceiverController"
        private const val SERVER_PORT = 8765
    }
}
