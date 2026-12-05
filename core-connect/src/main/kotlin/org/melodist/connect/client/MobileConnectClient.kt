package org.melodist.connect.client

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.melodist.connect.model.AudioSourceDescriptor
import org.melodist.connect.model.ConnectActions
import org.melodist.connect.model.ConnectDevice
import org.melodist.connect.model.ConnectMessage
import org.melodist.connect.model.EnqueueNextCommand
import org.melodist.connect.model.PairRequestPayload
import org.melodist.connect.model.PairResponsePayload
import org.melodist.connect.model.PlaySongCommand
import org.melodist.connect.model.PlayerStateEvent
import org.melodist.connect.model.QueueStateEvent
import org.melodist.connect.model.SeekCommand
import org.melodist.connect.model.SetVolumeCommand
import org.melodist.connect.storage.ConnectStorageManager
import org.melodist.model.Song
import java.util.concurrent.TimeUnit

sealed interface MobileConnectionState {
    data object Disconnected : MobileConnectionState

    data object Connecting : MobileConnectionState

    data object Connected : MobileConnectionState

    data class Paired(
        val targetDevice: ConnectDevice,
    ) : MobileConnectionState

    data class Reconnecting(
        val targetDevice: ConnectDevice,
        val attempt: Int,
        val maxAttempts: Int = 5,
    ) : MobileConnectionState

    data class Error(
        val message: String,
    ) : MobileConnectionState
}

sealed interface MobileIncomingCommand {
    data object Next : MobileIncomingCommand

    data object Previous : MobileIncomingCommand

    data class PlaySong(
        val song: Song?,
    ) : MobileIncomingCommand

    data object CycleLoopMode : MobileIncomingCommand

    data object Pause : MobileIncomingCommand

    data object Resume : MobileIncomingCommand
}

class MobileConnectClient(
    private val storageManager: ConnectStorageManager,
    private val okHttpClient: OkHttpClient =
        OkHttpClient
            .Builder()
            .pingInterval(10, TimeUnit.SECONDS)
            .build(),
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = org.melodist.model.MelodistJson.withDefaults

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var currentTarget: ConnectDevice? = null

    @Volatile
    private var isManualDisconnect = false

    @Volatile
    private var wasPairedSuccessfully = false
    private var lastPinCode: String = ""

    @Volatile
    private var reconnectAttempt = 0
    private val maxReconnectAttempts = 5
    private var reconnectJob: Job? = null

    private val _connectionState = MutableStateFlow<MobileConnectionState>(MobileConnectionState.Disconnected)
    val connectionState: StateFlow<MobileConnectionState> = _connectionState.asStateFlow()

    private val _playerState = MutableStateFlow<PlayerStateEvent?>(null)
    val playerState: StateFlow<PlayerStateEvent?> = _playerState.asStateFlow()

    private val _queueState = MutableStateFlow<QueueStateEvent?>(null)
    val queueState: StateFlow<QueueStateEvent?> = _queueState.asStateFlow()

    private val _commandsFlow = MutableSharedFlow<MobileIncomingCommand>(extraBufferCapacity = 32)
    val commandsFlow: SharedFlow<MobileIncomingCommand> = _commandsFlow.asSharedFlow()

    private val _lyricsSyncFlow = MutableSharedFlow<org.melodist.connect.model.LyricsSyncPayload>(extraBufferCapacity = 16)
    val lyricsSyncFlow: SharedFlow<org.melodist.connect.model.LyricsSyncPayload> = _lyricsSyncFlow.asSharedFlow()

    /**
     * 连接到目标 TV 端 Connect 服务；若存在旧连接或重连任务则先清理并建立新 WebSocket 会话。
     *
     * @param targetDevice 目标设备信息（含主机、端口与信任令牌）
     * @param pinCode 首次配对所需的 PIN 码（已配对设备可为空）
     */
    fun connect(
        targetDevice: ConnectDevice,
        pinCode: String = "",
    ) {
        isManualDisconnect = false
        wasPairedSuccessfully = false
        reconnectAttempt = 0
        reconnectJob?.cancel()
        reconnectJob = null
        closeSocket()
        currentTarget = targetDevice
        lastPinCode = pinCode
        _connectionState.value = MobileConnectionState.Connecting
        startSocket(targetDevice, pinCode)
    }

    private fun startSocket(
        targetDevice: ConnectDevice,
        pinCode: String,
    ) {
        val url = "ws://${targetDevice.host}:${targetDevice.port}"
        android.util.Log.d("MelodistConnectClient", "Connecting to $url (deviceName: ${targetDevice.name})")
        val request = Request.Builder().url(url).build()

        activeSocket =
            okHttpClient.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: Response,
                    ) {
                        android.util.Log.i("MelodistConnectClient", "Connected to $url successfully")
                        reconnectJob?.cancel()
                        reconnectJob = null
                        _connectionState.value = MobileConnectionState.Connected
                        val local = storageManager.getOrCreateLocalDevice()
                        sendData(
                            ConnectActions.PAIR_REQUEST,
                            PairRequestPayload(
                                device = local,
                                pinCode = pinCode,
                            ),
                        )
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        android.util.Log.d("MelodistConnectClient", "Received message from TV: $text")
                        handleIncomingMessage(text)
                    }

                    override fun onClosed(
                        webSocket: WebSocket,
                        code: Int,
                        reason: String,
                    ) {
                        if (webSocket !== activeSocket) return
                        android.util.Log.i("MelodistConnectClient", "WebSocket closed: $code, reason: $reason")
                        handleDisconnectionOrScheduleReconnect(targetDevice, isFailure = false, errorMsg = null)
                    }

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        if (webSocket !== activeSocket) return
                        val isUnreachable =
                            t is java.net.ConnectException ||
                                t is java.net.SocketTimeoutException ||
                                t is java.net.NoRouteToHostException ||
                                t is java.net.UnknownHostException
                        if (isUnreachable) {
                            android.util.Log.d("MelodistConnectClient", "WebSocket unreachable to $url: ${t.message ?: "timeout"}")
                        } else {
                            android.util.Log.w("MelodistConnectClient", "WebSocket connect failed to $url: ${t.message}")
                        }
                        val friendlyMsg =
                            if (targetDevice.host.startsWith("10.0.2.")) {
                                "目标 IP (${targetDevice.host}) 是模拟器私有地址，外部手机无法直连。请在 TV 端切换物理网卡 IP 或使用手动连接输入电脑 Wi-Fi IP"
                            } else {
                                t.message ?: "连接失败"
                            }
                        handleDisconnectionOrScheduleReconnect(targetDevice, isFailure = true, errorMsg = friendlyMsg)
                    }
                },
            )
    }

    private fun handleDisconnectionOrScheduleReconnect(
        targetDevice: ConnectDevice,
        isFailure: Boolean,
        errorMsg: String?,
    ) {
        if (isManualDisconnect) {
            wasPairedSuccessfully = false
            _connectionState.value = MobileConnectionState.Disconnected
            _playerState.value = null
            return
        }

        val hasPairedBefore = storageManager.isDevicePaired(targetDevice.id)
        if (wasPairedSuccessfully && hasPairedBefore && reconnectAttempt < maxReconnectAttempts) {
            reconnectAttempt++
            val currentAttempt = reconnectAttempt
            _connectionState.value =
                MobileConnectionState.Reconnecting(
                    targetDevice = targetDevice,
                    attempt = currentAttempt,
                    maxAttempts = maxReconnectAttempts,
                )
            val delayMs = (1L shl (currentAttempt - 1)) * 1000L
            android.util.Log.i("MelodistConnectClient", "Scheduling reconnect attempt $currentAttempt in ${delayMs}ms to ${targetDevice.name}")
            reconnectJob?.cancel()
            reconnectJob =
                scope.launch {
                    delay(delayMs)
                    if (!isManualDisconnect && currentTarget?.id == targetDevice.id) {
                        startSocket(targetDevice, lastPinCode)
                    }
                }
        } else {
            wasPairedSuccessfully = false
            reconnectAttempt = 0
            reconnectJob?.cancel()
            reconnectJob = null
            if (isFailure && errorMsg != null && !hasPairedBefore) {
                _connectionState.value = MobileConnectionState.Error(errorMsg)
            } else {
                _connectionState.value = MobileConnectionState.Disconnected
            }
            _playerState.value = null
        }
    }

    private fun closeSocket() {
        activeSocket?.let {
            try {
                it.close(1000, "Normal closure")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("Disconnected", "Operation failed", e)
            }
        }
        activeSocket = null
    }

    /**
     * 主动断开当前连接，发送下线通知并取消自动重连与心跳任务。
     */
    fun disconnect() {
        isManualDisconnect = true
        wasPairedSuccessfully = false
        reconnectAttempt = 0
        reconnectJob?.cancel()
        reconnectJob = null
        activeSocket?.let {
            val local = storageManager.getOrCreateLocalDevice()
            try {
                val msg =
                    json.encodeToString(
                        ConnectMessage(action = ConnectActions.DISCONNECT, payload = local.id),
                    )
                it.send(msg)
                it.close(1000, "Disconnect requested")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("Disconnected", "Operation failed", e)
            }
        }
        activeSocket = null
        currentTarget = null
        _connectionState.value = MobileConnectionState.Disconnected
        _playerState.value = null
        _queueState.value = null
    }

    /**
     * 向服务端请求同步当前播放器状态。
     */
    fun requestPlayerState() {
        sendAction(ConnectActions.REQ_GET_PLAYER_STATE)
    }

    /**
     * 向服务端请求同步当前播放队列状态。
     */
    fun requestQueueState() {
        sendAction(ConnectActions.REQ_GET_QUEUE_STATE)
    }

    /**
     * 向服务端发送歌词同步负载。
     *
     * @param payload 歌词同步负载
     */
    fun sendLyricsSync(payload: org.melodist.connect.model.LyricsSyncPayload) {
        sendData(ConnectActions.CMD_SYNC_LYRICS, payload)
    }

    /**
     * 指令 TV 端播放指定歌曲并可选同步队列与起始进度。
     *
     * @param song 目标歌曲实体
     * @param queue 附带的播放队列（大队列建议配合 [syncQueueChunk] 分片发送）
     * @param index 目标歌曲在队列中的索引
     * @param startPositionMs 起播位置（毫秒）
     * @param audioSource 可选音频流代理描述符
     * @param qualityTier 可选目标音质档位
     */
    fun playSong(
        song: Song,
        queue: List<Song> = emptyList(),
        index: Int = 0,
        startPositionMs: Long = 0L,
        audioSource: AudioSourceDescriptor? = null,
        qualityTier: org.melodist.model.AudioQualityTier? = null,
    ) {
        val cmd =
            PlaySongCommand(
                song = song,
                queue = queue,
                index = index,
                startPositionMs = startPositionMs,
                audioSource = audioSource,
                qualityTier = qualityTier,
            )
        sendData(ConnectActions.CMD_PLAY_SONG, cmd)
    }

    /**
     * 分片同步大播放队列至 TV 端。
     *
     * @param syncId 本次队列同步会话 ID
     * @param chunkIndex 当前分片序号（从 0 开始）
     * @param totalChunks 分片总数
     * @param songs 当前分片包含的歌曲列表
     * @param targetMid 目标起播歌曲 MID（可选）
     */
    fun syncQueueChunk(
        syncId: String,
        chunkIndex: Int,
        totalChunks: Int,
        songs: List<Song>,
        targetMid: String? = null,
    ) {
        val cmd =
            org.melodist.connect.model.SyncQueueChunkCommand(
                syncId = syncId,
                chunkIndex = chunkIndex,
                totalChunks = totalChunks,
                songs = songs,
                targetMid = targetMid,
            )
        sendData(ConnectActions.CMD_SYNC_QUEUE_CHUNK, cmd)
    }

    /**
     * 将歌曲插入 TV 端下一首播放。
     *
     * @param song 目标歌曲实体
     * @param audioSource 可选音频流代理描述符
     */
    fun enqueueNext(
        song: Song,
        audioSource: AudioSourceDescriptor? = null,
    ) {
        val cmd = EnqueueNextCommand(song = song, audioSource = audioSource)
        sendData(ConnectActions.CMD_ENQUEUE_NEXT, cmd)
    }

    /**
     * 切换 TV 端当前播放音质档位。
     *
     * @param tier 目标音质档位
     */
    fun switchTier(tier: org.melodist.model.AudioQualityTier) {
        val cmd =
            org.melodist.connect.model
                .SwitchTierCommand(tier = tier)
        sendData(ConnectActions.CMD_SWITCH_TIER, cmd)
    }

    /**
     * 暂停 TV 端播放。
     */
    fun pause() {
        sendAction(ConnectActions.CMD_PAUSE)
    }

    /**
     * 恢复 TV 端播放。
     */
    fun resume() {
        sendAction(ConnectActions.CMD_RESUME)
    }

    /**
     * 切换 TV 端至上一首歌曲。
     */
    fun previous() {
        sendAction(ConnectActions.CMD_PREVIOUS)
    }

    /**
     * 切换 TV 端至下一首歌曲。
     */
    fun next() {
        sendAction(ConnectActions.CMD_NEXT)
    }

    /**
     * 跳转 TV 端播放进度。
     *
     * @param positionMs 目标播放位置（毫秒）
     */
    fun seekTo(positionMs: Long) {
        val cmd = SeekCommand(positionMs = positionMs)
        sendData(ConnectActions.CMD_SEEK, cmd)
    }

    /**
     * 设置 TV 端输出音量（限制在 `0.0f..1.0f`）。
     *
     * @param volume 目标音量比例
     */
    fun setVolume(volume: Float) {
        val cmd = SetVolumeCommand(volume = volume.coerceIn(0f, 1f))
        sendData(ConnectActions.CMD_SET_VOLUME, cmd)
    }

    /**
     * 触发 TV 端屏保（AOD）模式切换。
     */
    fun triggerAod() {
        sendAction(ConnectActions.CMD_TRIGGER_AOD)
    }

    /**
     * 循环切换 TV 端播放循环模式。
     */
    fun cycleLoopMode() {
        sendAction(ConnectActions.CMD_CYCLE_LOOP_MODE)
    }

    /**
     * 请求 TV 端打开全屏播放器界面。
     */
    fun openPlayer() {
        sendAction(ConnectActions.CMD_OPEN_PLAYER)
    }

    /**
     * 向 TV 端同步接管手势滑动状态（用于封面跟随滑动交互）。
     *
     * @param state 滑动手势阶段状态
     * @param fraction 当前滑动进度比例
     * @param targetFraction 目标滑动进度比例
     * @param durationMs 过渡动画时长（毫秒）
     */
    fun sendGestureSwipe(
        state: org.melodist.connect.model.GestureSwipeState,
        fraction: Float = 0f,
        targetFraction: Float = 0f,
        durationMs: Long = 200L,
    ) {
        val payload =
            org.melodist.connect.model.GestureSwipePayload(
                state = state,
                fraction = fraction,
                targetFraction = targetFraction,
                durationMs = durationMs,
            )
        sendData(ConnectActions.CMD_GESTURE_SWIPE, payload)
    }

    /**
     * 同步收藏/取消收藏指令至 TV 端。
     *
     * @param song 目标歌曲实体（可选）
     * @param songMid 目标歌曲 MID（为空时尝试从 [song] 读取）
     * @param isFavorite 目标收藏状态
     */
    fun toggleFavorite(
        song: Song? = null,
        songMid: String = "",
        isFavorite: Boolean = false,
    ) {
        val effectiveMid = songMid.ifBlank { song?.songMid.orEmpty() }
        val cmd =
            org.melodist.connect.model.ToggleFavoriteCommand(
                song = song,
                songMid = effectiveMid,
                isFavorite = isFavorite,
            )
        sendData(ConnectActions.CMD_TOGGLE_FAVORITE, cmd)
    }

    /**
     * 同步移动端歌词滚动位置至 TV 端。
     *
     * @param lineIndex 目标歌词行索引
     * @param isUserScrolling 是否为用户主动拖拽滚动
     */
    fun syncLyricsScroll(
        lineIndex: Int,
        isUserScrolling: Boolean,
    ) {
        val payload =
            org.melodist.connect.model.LyricsScrollPayload(
                lineIndex = lineIndex,
                isUserScrolling = isUserScrolling,
            )
        sendData(ConnectActions.CMD_SYNC_LYRICS_SCROLL, payload)
    }

    private inline fun <reified T> sendData(
        action: String,
        data: T,
    ) {
        val socket = activeSocket ?: return
        val message = json.encodeToString(ConnectMessage.create(action, data, json))
        try {
            socket.send(message)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send connect message: action=$action", e)
        }
    }

    private fun sendAction(action: String) {
        val socket = activeSocket ?: return
        val message = json.encodeToString(ConnectMessage(action = action))
        try {
            socket.send(message)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send connect action: action=$action", e)
        }
    }

    private fun handleIncomingMessage(text: String) {
        val msg =
            try {
                json.decodeFromString<ConnectMessage>(text)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to decode incoming connect message: $text", e)
                return
            }

        when (msg.action) {
            ConnectActions.PAIR_RESPONSE -> {
                val resp = msg.decodeData<PairResponsePayload>(json) ?: return
                if (resp.accepted && resp.device != null) {
                    val target = currentTarget ?: resp.device
                    val updated = target.copy(token = resp.device.token)
                    storageManager.savePairedDevice(updated)
                    storageManager.setLastConnectedDevice(updated)
                    wasPairedSuccessfully = true
                    reconnectAttempt = 0
                    _connectionState.value = MobileConnectionState.Paired(updated)
                    requestPlayerState()
                    requestQueueState()
                } else {
                    wasPairedSuccessfully = false
                    _connectionState.value = MobileConnectionState.Error(resp.message.ifBlank { "Pairing rejected" })
                }
            }

            ConnectActions.EVENT_PLAY_STATE -> {
                val state = msg.decodeData<PlayerStateEvent>(json)
                if (state != null) {
                    _playerState.value = state
                }
            }

            ConnectActions.EVENT_QUEUE_STATE -> {
                val queue = msg.decodeData<QueueStateEvent>(json)
                if (queue != null) {
                    _queueState.value = queue
                }
            }

            ConnectActions.EVENT_SYNC_LYRICS -> {
                val payload = msg.decodeData<org.melodist.connect.model.LyricsSyncPayload>(json)
                if (payload != null) {
                    _lyricsSyncFlow.tryEmit(payload)
                }
            }

            ConnectActions.CMD_NEXT -> {
                _commandsFlow.tryEmit(MobileIncomingCommand.Next)
            }

            ConnectActions.CMD_PREVIOUS -> {
                _commandsFlow.tryEmit(MobileIncomingCommand.Previous)
            }

            ConnectActions.CMD_PLAY_SONG -> {
                val song = msg.decodeData<Song>(json)
                _commandsFlow.tryEmit(MobileIncomingCommand.PlaySong(song))
            }

            ConnectActions.CMD_CYCLE_LOOP_MODE -> {
                _commandsFlow.tryEmit(MobileIncomingCommand.CycleLoopMode)
            }

            ConnectActions.CMD_PAUSE -> {
                _commandsFlow.tryEmit(MobileIncomingCommand.Pause)
            }

            ConnectActions.CMD_RESUME -> {
                _commandsFlow.tryEmit(MobileIncomingCommand.Resume)
            }
        }
    }

    companion object {
        private const val TAG = "MobileConnectClient"
    }
}
