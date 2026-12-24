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
import java.util.concurrent.ConcurrentHashMap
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
    private val maxReconnectAttempts = 5

    private class DeviceSession(
        val deviceId: String,
        @Volatile var targetDevice: ConnectDevice,
        @Volatile var lastPinCode: String = "",
        @Volatile var socket: WebSocket? = null,
        @Volatile var isManualDisconnect: Boolean = false,
        @Volatile var wasPairedSuccessfully: Boolean = false,
        @Volatile var reconnectAttempt: Int = 0,
        @Volatile var reconnectJob: Job? = null,
        @Volatile var connectionState: MobileConnectionState = MobileConnectionState.Disconnected,
        @Volatile var playerState: PlayerStateEvent? = null,
        @Volatile var queueState: QueueStateEvent? = null,
    )

    private val sessions = ConcurrentHashMap<String, DeviceSession>()
    private val protocolMismatchCooldownUntilMs = ConcurrentHashMap<String, Long>()

    private fun endpointKey(
        host: String,
        port: Int,
    ): String = "$host:$port"

    /**
     * 判断目标端点是否因非 WebSocket 协议响应（如 HTTP 200）处于自动重连冷却期。
     */
    fun isEndpointInProtocolCooldown(
        host: String,
        port: Int,
    ): Boolean {
        val key = endpointKey(host, port)
        val untilMs = protocolMismatchCooldownUntilMs[key] ?: return false
        if (System.currentTimeMillis() < untilMs) return true
        protocolMismatchCooldownUntilMs.remove(key, untilMs)
        return false
    }

    /**
     * 清除所有端点的协议不匹配冷却状态（用于手动重试）。
     */
    fun clearAllProtocolCooldowns() {
        protocolMismatchCooldownUntilMs.clear()
    }

    /**
     * 清除指定主机下的协议不匹配冷却状态（用于用户手动发起连接）。
     */
    fun clearProtocolCooldownForHost(host: String) {
        val prefix = "$host:"
        protocolMismatchCooldownUntilMs.keys.removeIf { it.startsWith(prefix) }
    }

    private val _activeDeviceId = MutableStateFlow<String?>(null)
    val activeDeviceId: StateFlow<String?> = _activeDeviceId.asStateFlow()

    private val _sessionsState = MutableStateFlow<Map<String, MobileConnectionState>>(emptyMap())
    val sessionsState: StateFlow<Map<String, MobileConnectionState>> = _sessionsState.asStateFlow()

    private val _sessionsPlayerState = MutableStateFlow<Map<String, PlayerStateEvent>>(emptyMap())
    val sessionsPlayerState: StateFlow<Map<String, PlayerStateEvent>> = _sessionsPlayerState.asStateFlow()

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
     * 连接到目标 Connect 服务，支持多台设备同时保持在线待命；若该设备已存在旧会话则重建其 WebSocket。
     *
     * @param targetDevice 目标设备信息（含主机、端口与信任令牌）
     * @param pinCode 首次配对所需的 PIN 码（已配对设备可为空）
     * @param makeActive 是否将该设备设为当前活跃控制目标
     */
    fun connect(
        targetDevice: ConnectDevice,
        pinCode: String = "",
        makeActive: Boolean = true,
    ) {
        val existing = sessions[targetDevice.id]
        val isAliveSession =
            existing != null &&
                (
                    existing.connectionState is MobileConnectionState.Paired ||
                        existing.connectionState is MobileConnectionState.Connecting ||
                        existing.connectionState is MobileConnectionState.Connected
                ) &&
                existing.socket != null &&
                existing.targetDevice.host == targetDevice.host &&
                existing.targetDevice.port == targetDevice.port
        if (isAliveSession) {
            if (makeActive) {
                setActiveDevice(targetDevice.id)
            }
            return
        }

        val session =
            existing?.also {
                it.isManualDisconnect = false
                it.wasPairedSuccessfully = false
                it.reconnectAttempt = 0
                it.reconnectJob?.cancel()
                it.reconnectJob = null
                closeSocket(it)
                it.targetDevice = targetDevice
                it.lastPinCode = pinCode
                it.connectionState = MobileConnectionState.Connecting
            } ?: DeviceSession(
                deviceId = targetDevice.id,
                targetDevice = targetDevice,
                lastPinCode = pinCode,
                connectionState = MobileConnectionState.Connecting,
            ).also { sessions[targetDevice.id] = it }

        if (makeActive || _activeDeviceId.value == null) {
            _activeDeviceId.value = targetDevice.id
        }
        publishSnapshots()
        startSocket(session)
    }

    /**
     * 切换当前活跃控制设备，不断开其他待命设备连接。
     */
    fun setActiveDevice(deviceId: String?) {
        if (deviceId == null) {
            _activeDeviceId.value = null
            publishSnapshots()
            return
        }
        if (sessions.containsKey(deviceId)) {
            _activeDeviceId.value = deviceId
            publishSnapshots()
            requestPlayerState(deviceId)
            requestQueueState(deviceId)
        }
    }

    /**
     * 检查指定设备当前是否处于已配对在线状态。
     */
    fun isDevicePaired(deviceId: String): Boolean = sessions[deviceId]?.connectionState is MobileConnectionState.Paired

    /**
     * 向指定设备发送暂停指令（用于切换活跃设备时暂停旧设备）。
     */
    fun pauseDevice(deviceId: String) {
        val session = sessions[deviceId] ?: return
        if (session.connectionState is MobileConnectionState.Paired) {
            sendAction(session, ConnectActions.CMD_PAUSE)
        }
    }

    private fun startSocket(session: DeviceSession) {
        val targetDevice = session.targetDevice
        val url = "ws://${targetDevice.host}:${targetDevice.port}"
        android.util.Log.d("MelodistConnectClient", "Connecting to $url (deviceName: ${targetDevice.name})")
        val request = Request.Builder().url(url).build()

        val listener =
            object : WebSocketListener() {
                private fun isCurrentSocket(webSocket: WebSocket): Boolean = synchronized(session) { session.socket === webSocket }

                override fun onOpen(
                    webSocket: WebSocket,
                    response: Response,
                ) {
                    if (!isCurrentSocket(webSocket)) return
                    protocolMismatchCooldownUntilMs.remove(endpointKey(targetDevice.host, targetDevice.port))
                    android.util.Log.i("MelodistConnectClient", "Connected to $url successfully")
                    session.reconnectJob?.cancel()
                    session.reconnectJob = null
                    session.connectionState = MobileConnectionState.Connected
                    publishSnapshots()
                    val local = storageManager.getOrCreateLocalDevice()
                    sendData(
                        session,
                        ConnectActions.PAIR_REQUEST,
                        PairRequestPayload(
                            device = local,
                            pinCode = session.lastPinCode,
                        ),
                    )
                }

                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    if (!isCurrentSocket(webSocket)) return
                    android.util.Log.d("MelodistConnectClient", "Received message from ${targetDevice.name}: $text")
                    handleIncomingMessage(session, text)
                }

                override fun onClosed(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String,
                ) {
                    if (!isCurrentSocket(webSocket)) return
                    android.util.Log.i("MelodistConnectClient", "WebSocket closed (${targetDevice.name}): $code, reason: $reason")
                    handleDisconnectionOrScheduleReconnect(
                        session = session,
                        isFailure = false,
                        errorMsg = null,
                        allowReconnect = true,
                    )
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?,
                ) {
                    if (!isCurrentSocket(webSocket)) return
                    val isProtocolMismatch =
                        (response != null && response.code != 101) ||
                            (t is java.net.ProtocolException && t.message?.contains("Expected HTTP 101", ignoreCase = true) == true)
                    val isUnreachable =
                        t is java.net.ConnectException ||
                            t is java.net.SocketTimeoutException ||
                            t is java.net.NoRouteToHostException ||
                            t is java.net.UnknownHostException
                    if (isProtocolMismatch) {
                        protocolMismatchCooldownUntilMs[endpointKey(targetDevice.host, targetDevice.port)] =
                            System.currentTimeMillis() + PROTOCOL_MISMATCH_COOLDOWN_MS
                        android.util.Log.w(
                            "MelodistConnectClient",
                            "WebSocket protocol mismatch at $url (${t.message}); cooling down for ${PROTOCOL_MISMATCH_COOLDOWN_MS / 1000}s",
                        )
                    } else if (isUnreachable) {
                        android.util.Log.d("MelodistConnectClient", "WebSocket unreachable to $url: ${t.message ?: "timeout"}")
                    } else {
                        android.util.Log.w("MelodistConnectClient", "WebSocket connect failed to $url: ${t.message}")
                    }
                    val friendlyMsg =
                        if (targetDevice.host.startsWith("10.0.2.")) {
                            "目标 IP (${targetDevice.host}) 是模拟器私有地址，外部手机无法直连。请在目标端切换物理网卡 IP 或使用手动连接输入局域网 IP"
                        } else {
                            t.message ?: "连接失败"
                        }
                    handleDisconnectionOrScheduleReconnect(
                        session = session,
                        isFailure = true,
                        errorMsg = friendlyMsg,
                        allowReconnect = !isProtocolMismatch,
                    )
                }
            }

        synchronized(session) {
            session.socket = okHttpClient.newWebSocket(request, listener)
        }
    }

    private fun handleDisconnectionOrScheduleReconnect(
        session: DeviceSession,
        isFailure: Boolean,
        errorMsg: String?,
        allowReconnect: Boolean,
    ) {
        val targetDevice = session.targetDevice
        if (session.isManualDisconnect) {
            session.wasPairedSuccessfully = false
            session.connectionState = MobileConnectionState.Disconnected
            session.playerState = null
            session.queueState = null
            sessions.remove(session.deviceId, session)
            reconcileActiveDeviceAfterRemoval(session.deviceId)
            publishSnapshots()
            return
        }

        val hasPairedBefore = storageManager.isDevicePaired(targetDevice.id)
        if (allowReconnect && session.wasPairedSuccessfully && hasPairedBefore && session.reconnectAttempt < maxReconnectAttempts) {
            session.reconnectAttempt++
            val currentAttempt = session.reconnectAttempt
            session.connectionState =
                MobileConnectionState.Reconnecting(
                    targetDevice = targetDevice,
                    attempt = currentAttempt,
                    maxAttempts = maxReconnectAttempts,
                )
            publishSnapshots()
            val delayMs = (1L shl (currentAttempt - 1)) * 1000L
            android.util.Log.i("MelodistConnectClient", "Scheduling reconnect attempt $currentAttempt in ${delayMs}ms to ${targetDevice.name}")
            session.reconnectJob?.cancel()
            session.reconnectJob =
                scope.launch {
                    delay(delayMs)
                    if (!session.isManualDisconnect && sessions[session.deviceId] === session) {
                        startSocket(session)
                    }
                }
        } else {
            session.wasPairedSuccessfully = false
            session.reconnectAttempt = 0
            session.reconnectJob?.cancel()
            session.reconnectJob = null
            session.playerState = null
            session.queueState = null
            if (isFailure && errorMsg != null && !hasPairedBefore) {
                session.connectionState = MobileConnectionState.Error(errorMsg)
                publishSnapshots()
                // 若存在其他已连接设备，避免未配对错误覆盖主状态；若无其他设备则保留错误提示
                if (sessions.values.any { it !== session && it.connectionState is MobileConnectionState.Paired }) {
                    sessions.remove(session.deviceId, session)
                    reconcileActiveDeviceAfterRemoval(session.deviceId)
                    publishSnapshots()
                }
            } else {
                sessions.remove(session.deviceId, session)
                reconcileActiveDeviceAfterRemoval(session.deviceId)
                publishSnapshots()
            }
        }
    }

    private fun reconcileActiveDeviceAfterRemoval(removedId: String) {
        if (_activeDeviceId.value == removedId) {
            val fallback =
                sessions.values
                    .firstOrNull { it.connectionState is MobileConnectionState.Paired }
                    ?.deviceId
                    ?: sessions.keys.firstOrNull()
            _activeDeviceId.value = fallback
        }
    }

    private fun closeSocket(session: DeviceSession) {
        val oldSocket =
            synchronized(session) {
                session.socket.also { session.socket = null }
            }
        oldSocket?.let {
            try {
                it.close(1000, "Normal closure")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to close socket for ${session.deviceId}", e)
            }
        }
    }

    /**
     * 主动断开当前活跃设备连接；若仍有其他待命设备则自动切换至下一台。
     */
    fun disconnect() {
        val activeId = _activeDeviceId.value
        if (activeId != null) {
            disconnect(activeId)
        } else {
            disconnectAll()
        }
    }

    /**
     * 主动断开指定设备连接，不影响其他已连接待命设备。
     */
    fun disconnect(deviceId: String) {
        val session = sessions.remove(deviceId) ?: return
        teardownSession(session)
        reconcileActiveDeviceAfterRemoval(deviceId)
        publishSnapshots()
    }

    /**
     * 主动断开所有已连接与重连中的设备。
     */
    fun disconnectAll() {
        val all = sessions.values.toList()
        sessions.clear()
        all.forEach { teardownSession(it) }
        _activeDeviceId.value = null
        publishSnapshots()
    }

    private fun teardownSession(session: DeviceSession) {
        session.isManualDisconnect = true
        session.wasPairedSuccessfully = false
        session.reconnectAttempt = 0
        session.reconnectJob?.cancel()
        session.reconnectJob = null
        val socketToClose =
            synchronized(session) {
                session.socket.also { session.socket = null }
            }
        socketToClose?.let {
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
                Log.w(TAG, "Failed to send disconnect for ${session.deviceId}", e)
            }
        }
        session.connectionState = MobileConnectionState.Disconnected
        session.playerState = null
        session.queueState = null
    }

    private fun activeSession(): DeviceSession? = _activeDeviceId.value?.let { sessions[it] }

    private fun publishSnapshots() {
        val stateMap = LinkedHashMap<String, MobileConnectionState>()
        val playerMap = LinkedHashMap<String, PlayerStateEvent>()
        sessions.forEach { (id, session) ->
            stateMap[id] = session.connectionState
            session.playerState?.let { playerMap[id] = it }
        }
        _sessionsState.value = stateMap
        _sessionsPlayerState.value = playerMap

        val active = activeSession()
        _connectionState.value = active?.connectionState ?: MobileConnectionState.Disconnected
        _playerState.value = active?.playerState
        _queueState.value = active?.queueState
    }

    /**
     * 向服务端请求同步当前播放器状态。
     */
    fun requestPlayerState(deviceId: String? = null) {
        val session = if (deviceId != null) sessions[deviceId] else activeSession()
        if (session != null) {
            sendAction(session, ConnectActions.REQ_GET_PLAYER_STATE)
        }
    }

    /**
     * 向服务端请求同步当前播放队列状态。
     */
    fun requestQueueState(deviceId: String? = null) {
        val session = if (deviceId != null) sessions[deviceId] else activeSession()
        if (session != null) {
            sendAction(session, ConnectActions.REQ_GET_QUEUE_STATE)
        }
    }

    /**
     * 向当前活跃服务端发送歌词同步负载。
     */
    fun sendLyricsSync(payload: org.melodist.connect.model.LyricsSyncPayload) {
        sendDataToActive(ConnectActions.CMD_SYNC_LYRICS, payload)
    }

    /**
     * 指令当前活跃远端设备播放指定歌曲并可选同步队列与起始进度。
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
        sendDataToActive(ConnectActions.CMD_PLAY_SONG, cmd)
    }

    /**
     * 分片同步大播放队列至当前活跃远端设备。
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
        sendDataToActive(ConnectActions.CMD_SYNC_QUEUE_CHUNK, cmd)
    }

    /**
     * 将歌曲插入当前活跃远端设备下一首播放。
     */
    fun enqueueNext(
        song: Song,
        audioSource: AudioSourceDescriptor? = null,
    ) {
        val cmd = EnqueueNextCommand(song = song, audioSource = audioSource)
        sendDataToActive(ConnectActions.CMD_ENQUEUE_NEXT, cmd)
    }

    /**
     * 切换当前活跃远端设备播放音质档位。
     */
    fun switchTier(tier: org.melodist.model.AudioQualityTier) {
        val cmd =
            org.melodist.connect.model
                .SwitchTierCommand(tier = tier)
        sendDataToActive(ConnectActions.CMD_SWITCH_TIER, cmd)
    }

    /**
     * 暂停当前活跃远端设备播放。
     */
    fun pause() {
        sendActionToActive(ConnectActions.CMD_PAUSE)
    }

    /**
     * 恢复当前活跃远端设备播放。
     */
    fun resume() {
        sendActionToActive(ConnectActions.CMD_RESUME)
    }

    /**
     * 切换当前活跃远端设备至上一首歌曲。
     */
    fun previous() {
        sendActionToActive(ConnectActions.CMD_PREVIOUS)
    }

    /**
     * 切换当前活跃远端设备至下一首歌曲。
     */
    fun next() {
        sendActionToActive(ConnectActions.CMD_NEXT)
    }

    /**
     * 跳转当前活跃远端设备播放进度。
     */
    fun seekTo(positionMs: Long) {
        val cmd = SeekCommand(positionMs = positionMs)
        sendDataToActive(ConnectActions.CMD_SEEK, cmd)
    }

    /**
     * 设置当前活跃远端设备输出音量（限制在 `0.0f..1.0f`）。
     */
    fun setVolume(volume: Float) {
        val cmd = SetVolumeCommand(volume = volume.coerceIn(0f, 1f))
        sendDataToActive(ConnectActions.CMD_SET_VOLUME, cmd)
    }

    /**
     * 触发当前活跃远端设备屏保（AOD）模式切换。
     */
    fun triggerAod() {
        sendActionToActive(ConnectActions.CMD_TRIGGER_AOD)
    }

    /**
     * 循环切换当前活跃远端设备播放循环模式。
     */
    fun cycleLoopMode() {
        sendActionToActive(ConnectActions.CMD_CYCLE_LOOP_MODE)
    }

    /**
     * 请求当前活跃远端设备打开全屏播放器界面。
     */
    fun openPlayer() {
        sendActionToActive(ConnectActions.CMD_OPEN_PLAYER)
    }

    /**
     * 向当前活跃远端设备同步接管手势滑动状态。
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
        sendDataToActive(ConnectActions.CMD_GESTURE_SWIPE, payload)
    }

    /**
     * 同步收藏/取消收藏指令至当前活跃远端设备。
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
        sendDataToActive(ConnectActions.CMD_TOGGLE_FAVORITE, cmd)
    }

    /**
     * 同步移动端歌词滚动位置至当前活跃远端设备。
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
        sendDataToActive(ConnectActions.CMD_SYNC_LYRICS_SCROLL, payload)
    }

    private inline fun <reified T> sendDataToActive(
        action: String,
        data: T,
    ) {
        val session = activeSession() ?: return
        sendData(session, action, data)
    }

    private fun sendActionToActive(action: String) {
        val session = activeSession() ?: return
        sendAction(session, action)
    }

    private inline fun <reified T> sendData(
        session: DeviceSession,
        action: String,
        data: T,
    ) {
        val socket = session.socket ?: return
        val message = json.encodeToString(ConnectMessage.create(action, data, json))
        try {
            socket.send(message)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send connect message: action=$action, target=${session.deviceId}", e)
        }
    }

    private fun sendAction(
        session: DeviceSession,
        action: String,
    ) {
        val socket = session.socket ?: return
        val message = json.encodeToString(ConnectMessage(action = action))
        try {
            socket.send(message)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send connect action: action=$action, target=${session.deviceId}", e)
        }
    }

    private fun handleIncomingMessage(
        session: DeviceSession,
        text: String,
    ) {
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
                    val target = session.targetDevice
                    val updated =
                        target.copy(
                            name = resp.device.name.ifBlank { target.name },
                            type = resp.device.type,
                            token = resp.device.token,
                        )
                    session.targetDevice = updated
                    storageManager.savePairedDevice(updated)
                    storageManager.setLastConnectedDevice(updated)
                    session.wasPairedSuccessfully = true
                    session.reconnectAttempt = 0
                    session.connectionState = MobileConnectionState.Paired(updated)
                    publishSnapshots()
                    requestPlayerState(session.deviceId)
                    requestQueueState(session.deviceId)
                } else {
                    session.wasPairedSuccessfully = false
                    session.connectionState = MobileConnectionState.Error(resp.message.ifBlank { "Pairing rejected" })
                    publishSnapshots()
                }
            }

            ConnectActions.EVENT_PLAY_STATE -> {
                val state = msg.decodeData<PlayerStateEvent>(json)
                if (state != null) {
                    session.playerState = state
                    publishSnapshots()
                }
            }

            ConnectActions.EVENT_QUEUE_STATE -> {
                val queue = msg.decodeData<QueueStateEvent>(json)
                if (queue != null) {
                    session.queueState = queue
                    publishSnapshots()
                }
            }

            ConnectActions.EVENT_SYNC_LYRICS -> {
                if (session.deviceId == _activeDeviceId.value) {
                    val payload = msg.decodeData<org.melodist.connect.model.LyricsSyncPayload>(json)
                    if (payload != null) {
                        _lyricsSyncFlow.tryEmit(payload)
                    }
                }
            }

            ConnectActions.CMD_NEXT -> {
                if (session.deviceId == _activeDeviceId.value) {
                    _commandsFlow.tryEmit(MobileIncomingCommand.Next)
                }
            }

            ConnectActions.CMD_PREVIOUS -> {
                if (session.deviceId == _activeDeviceId.value) {
                    _commandsFlow.tryEmit(MobileIncomingCommand.Previous)
                }
            }

            ConnectActions.CMD_PLAY_SONG -> {
                if (session.deviceId == _activeDeviceId.value) {
                    val song = msg.decodeData<Song>(json)
                    _commandsFlow.tryEmit(MobileIncomingCommand.PlaySong(song))
                }
            }

            ConnectActions.CMD_CYCLE_LOOP_MODE -> {
                if (session.deviceId == _activeDeviceId.value) {
                    _commandsFlow.tryEmit(MobileIncomingCommand.CycleLoopMode)
                }
            }

            ConnectActions.CMD_PAUSE -> {
                if (session.deviceId == _activeDeviceId.value) {
                    _commandsFlow.tryEmit(MobileIncomingCommand.Pause)
                }
            }

            ConnectActions.CMD_RESUME -> {
                if (session.deviceId == _activeDeviceId.value) {
                    _commandsFlow.tryEmit(MobileIncomingCommand.Resume)
                }
            }
        }
    }

    companion object {
        private const val TAG = "MobileConnectClient"
        private const val PROTOCOL_MISMATCH_COOLDOWN_MS = 5 * 60 * 1000L
    }
}
