package org.melodist.data.scrobble

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import org.melodist.api.scrobble.ListenBrainzScrobbleClient
import org.melodist.api.scrobble.ScrobbleProvider
import org.melodist.api.scrobble.ScrobbleTokenValidation
import org.melodist.data.JsonCacheFileHelper
import org.melodist.model.MelodistJson
import org.melodist.model.ScrobbleClientInfo
import org.melodist.model.ScrobbleTrackEvent
import org.melodist.model.Song
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 听歌事件回调接口，供第三方同步扩展注册。
 */
interface ScrobbleEventListener {
    fun onNowPlaying(event: ScrobbleTrackEvent) = Unit

    fun onTrackQualified(event: ScrobbleTrackEvent) = Unit
}

/**
 * 听歌记录与第三方 Scrobble 状态快照。
 */
data class ScrobbleUiState(
    val localLogEnabled: Boolean = true,
    val localRecordCount: Int = 0,
    val listenBrainzEnabled: Boolean = false,
    val listenBrainzTokenConfigured: Boolean = false,
    val listenBrainzUserName: String = "",
    val pendingQueueCount: Int = 0,
    val isSyncing: Boolean = false,
    val lastSyncError: String? = null,
)

/**
 * 本地听歌记录与第三方同步管理器。
 */
object ScrobbleManager {
    private const val TAG = "ScrobbleManager"
    private const val PREFS_NAME = "melodist_scrobble_prefs"
    private const val KEY_LOCAL_LOG_ENABLED = "local_log_enabled"
    private const val KEY_LB_ENABLED = "listenbrainz_enabled"
    private const val KEY_LB_TOKEN = "listenbrainz_token"
    private const val KEY_LB_USER_NAME = "listenbrainz_user_name"
    private const val LOGS_DIR_NAME = "listening_logs"
    private const val PENDING_QUEUE_FILE = "scrobble_pending_queue.json"
    private const val MAX_PENDING_QUEUE_SIZE = 500
    private const val SUBMIT_BATCH_SIZE = 50
    private const val MIN_BATCH_INTERVAL_MS = 1_000L
    private const val MAX_INLINE_RATE_LIMIT_WAIT_SEC = 15L

    private val json = MelodistJson.default
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueLock = Any()
    private val flushMutex = Mutex()

    @Volatile
    private var listenBrainzProvider: ScrobbleProvider = ListenBrainzScrobbleClient()
    private val externalListeners = CopyOnWriteArraySet<ScrobbleEventListener>()

    private var prefs: SharedPreferences? = null
    private var localStore: LocalListeningLogStore? = null
    private var pendingQueueFile: File? = null

    @Volatile
    private var clientInfo: ScrobbleClientInfo = ScrobbleClientInfo()

    @Volatile
    private var listenBrainzToken: String = ""

    private val pendingQueue = ArrayDeque<ScrobbleTrackEvent>()

    private val _state = MutableStateFlow(ScrobbleUiState())
    val state: StateFlow<ScrobbleUiState> = _state.asStateFlow()

    fun init(
        context: Context,
        clientInfo: ScrobbleClientInfo,
        appVersion: String = "",
    ) {
        val appContext = context.applicationContext
        this.clientInfo = clientInfo
        listenBrainzProvider =
            ListenBrainzScrobbleClient(
                userAgent = ListenBrainzScrobbleClient.buildUserAgent(appVersion),
            )
        val sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp
        localStore = LocalListeningLogStore(File(appContext.filesDir, LOGS_DIR_NAME))
        pendingQueueFile = File(appContext.filesDir, PENDING_QUEUE_FILE)

        val localEnabled = sp.getBoolean(KEY_LOCAL_LOG_ENABLED, true)
        val lbEnabled = sp.getBoolean(KEY_LB_ENABLED, false)
        val savedToken = sp.getString(KEY_LB_TOKEN, "").orEmpty()
        val savedUser = sp.getString(KEY_LB_USER_NAME, "").orEmpty()
        listenBrainzToken = savedToken

        _state.value =
            ScrobbleUiState(
                localLogEnabled = localEnabled,
                listenBrainzEnabled = lbEnabled,
                listenBrainzTokenConfigured = savedToken.isNotBlank(),
                listenBrainzUserName = savedUser,
            )

        scope.launch {
            val localCount = localStore?.countTotalEntries() ?: 0
            loadPendingQueueFromDisk()
            val queueSize = synchronized(queueLock) { pendingQueue.size }
            _state.update {
                it.copy(
                    localRecordCount = localCount,
                    pendingQueueCount = queueSize,
                )
            }
            if (lbEnabled && savedToken.isNotBlank() && queueSize > 0) {
                flushPendingQueue()
            }
        }
    }

    fun setLocalLogEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_LOCAL_LOG_ENABLED, enabled)?.apply()
        _state.update { it.copy(localLogEnabled = enabled) }
    }

    fun setListenBrainzEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_LB_ENABLED, enabled)?.apply()
        _state.update { it.copy(listenBrainzEnabled = enabled, lastSyncError = null) }
        if (enabled && listenBrainzToken.isNotBlank()) {
            flushPendingQueue()
        }
    }

    fun getSavedListenBrainzToken(): String = listenBrainzToken

    /**
     * 校验并保存 ListenBrainz Token，成功后启用同步。
     */
    suspend fun saveAndValidateListenBrainzToken(rawToken: String): ScrobbleTokenValidation {
        val token = rawToken.trim()
        val result = listenBrainzProvider.validateToken(token)
        if (result.valid) {
            listenBrainzToken = token
            prefs
                ?.edit()
                ?.putString(KEY_LB_TOKEN, token)
                ?.putString(KEY_LB_USER_NAME, result.userName)
                ?.putBoolean(KEY_LB_ENABLED, true)
                ?.apply()
            _state.update {
                it.copy(
                    listenBrainzEnabled = true,
                    listenBrainzTokenConfigured = true,
                    listenBrainzUserName = result.userName,
                    lastSyncError = null,
                )
            }
            flushPendingQueue()
        }
        return result
    }

    fun clearListenBrainzCredentials() {
        listenBrainzToken = ""
        prefs
            ?.edit()
            ?.remove(KEY_LB_TOKEN)
            ?.remove(KEY_LB_USER_NAME)
            ?.putBoolean(KEY_LB_ENABLED, false)
            ?.apply()
        synchronized(queueLock) {
            pendingQueue.clear()
        }
        persistPendingQueue()
        _state.update {
            it.copy(
                listenBrainzEnabled = false,
                listenBrainzTokenConfigured = false,
                listenBrainzUserName = "",
                pendingQueueCount = 0,
                lastSyncError = null,
            )
        }
    }

    fun registerListener(listener: ScrobbleEventListener) {
        externalListeners.add(listener)
    }

    fun unregisterListener(listener: ScrobbleEventListener) {
        externalListeners.remove(listener)
    }

    /**
     * 分发正在播放状态，不写入离线队列。
     */
    fun onNowPlaying(song: Song) {
        val token = listenBrainzToken
        val shouldSyncLb = _state.value.listenBrainzEnabled && token.isNotBlank()
        val hasExternal = externalListeners.isNotEmpty()
        if (!shouldSyncLb && !hasExternal) return
        val event =
            ScrobbleTrackEvent.fromSong(
                song = song,
                playedMs = 0L,
                listenedAtEpochSec = System.currentTimeMillis() / 1000L,
                client = clientInfo,
            ) ?: return

        scope.launch {
            if (shouldSyncLb) {
                try {
                    listenBrainzProvider.submitNowPlaying(token, event)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
            if (hasExternal) {
                externalListeners.forEach { listener ->
                    try {
                        listener.onNowPlaying(event)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "External listener onNowPlaying failed", e)
                    }
                }
            }
        }
    }

    /**
     * 记录已达标的听歌事件并触发本地写入与同步分发。
     */
    fun onTrackQualified(
        song: Song,
        playedMs: Long,
        listenedAtEpochSec: Long,
    ) {
        val snapshot = _state.value
        val shouldRecordLocal = snapshot.localLogEnabled
        val shouldSyncLb = snapshot.listenBrainzEnabled && listenBrainzToken.isNotBlank()
        val hasExternal = externalListeners.isNotEmpty()
        if (!shouldRecordLocal && !shouldSyncLb && !hasExternal) return

        val event =
            ScrobbleTrackEvent.fromSong(
                song = song,
                playedMs = playedMs,
                listenedAtEpochSec = listenedAtEpochSec,
                client = clientInfo,
            ) ?: return

        scope.launch {
            if (shouldRecordLocal) {
                val appended = localStore?.append(event) == true
                if (appended) {
                    _state.update { it.copy(localRecordCount = it.localRecordCount + 1) }
                }
            }

            if (hasExternal) {
                externalListeners.forEach { listener ->
                    try {
                        listener.onTrackQualified(event)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "External listener onTrackQualified failed", e)
                    }
                }
            }

            if (shouldSyncLb) {
                val newSize =
                    synchronized(queueLock) {
                        pendingQueue.addLast(event)
                        while (pendingQueue.size > MAX_PENDING_QUEUE_SIZE) {
                            pendingQueue.removeFirst()
                        }
                        pendingQueue.size
                    }
                persistPendingQueue()
                _state.update { it.copy(pendingQueueCount = newSize) }
                flushPendingQueueInternal()
            }
        }
    }

    fun flushPendingQueue() {
        scope.launch {
            flushPendingQueueInternal()
        }
    }

    suspend fun getExportStartDateKey(): String? =
        withContext(Dispatchers.IO) {
            localStore?.getEarliestRecordDateKey()
        }

    suspend fun exportLocalLogs(outputStream: OutputStream): Int =
        withContext(Dispatchers.IO) {
            localStore?.exportAllTo(outputStream) ?: 0
        }

    suspend fun clearLocalLogs() {
        withContext(Dispatchers.IO) {
            localStore?.clearAll()
            _state.update { it.copy(localRecordCount = 0) }
        }
    }

    private suspend fun flushPendingQueueInternal() {
        val token = listenBrainzToken
        if (!_state.value.listenBrainzEnabled || token.isBlank()) return

        flushMutex.withLock {
            _state.update { it.copy(isSyncing = true) }
            var rateLimitRetried = false
            try {
                while (true) {
                    val batch =
                        synchronized(queueLock) {
                            if (pendingQueue.isEmpty()) {
                                emptyList()
                            } else {
                                pendingQueue.take(SUBMIT_BATCH_SIZE)
                            }
                        }
                    if (batch.isEmpty()) {
                        _state.update { it.copy(lastSyncError = null) }
                        break
                    }

                    val result = listenBrainzProvider.submitListens(token, batch)
                    if (result.success) {
                        rateLimitRetried = false
                        val remaining =
                            synchronized(queueLock) {
                                repeat(minOf(batch.size, pendingQueue.size)) {
                                    pendingQueue.removeFirst()
                                }
                                pendingQueue.size
                            }
                        persistPendingQueue()
                        _state.update {
                            it.copy(
                                pendingQueueCount = remaining,
                                lastSyncError = null,
                            )
                        }
                        if (remaining > 0) {
                            val waitMs =
                                if (result.rateLimitRemaining == 0) {
                                    (result.rateLimitResetInSec?.coerceIn(1L, MAX_INLINE_RATE_LIMIT_WAIT_SEC) ?: 1L) * 1_000L
                                } else {
                                    MIN_BATCH_INTERVAL_MS
                                }
                            delay(waitMs)
                        }
                    } else if (result.httpCode == 401 || result.httpCode == 403) {
                        _state.update {
                            it.copy(lastSyncError = "Token 无效或已失效，请重新验证")
                        }
                        break
                    } else if (result.httpCode == 429 && !rateLimitRetried) {
                        val resetSec = result.rateLimitResetInSec
                        if (resetSec != null && resetSec in 1L..MAX_INLINE_RATE_LIMIT_WAIT_SEC) {
                            rateLimitRetried = true
                            delay(resetSec * 1_000L)
                            continue
                        }
                        _state.update {
                            it.copy(lastSyncError = "触发频率限制，已暂存本地队列待重试")
                        }
                        break
                    } else if (result.retryable) {
                        _state.update {
                            it.copy(lastSyncError = "网络异常，已暂存本地队列待重试")
                        }
                        break
                    } else {
                        // 不可重试的 4xx 响应：跳过本批避免阻塞后续队列
                        Log.w(TAG, "Dropping non-retryable ListenBrainz batch (HTTP ${result.httpCode}): ${result.message}")
                        val remaining =
                            synchronized(queueLock) {
                                repeat(minOf(batch.size, pendingQueue.size)) {
                                    pendingQueue.removeFirst()
                                }
                                pendingQueue.size
                            }
                        persistPendingQueue()
                        _state.update {
                            it.copy(
                                pendingQueueCount = remaining,
                                lastSyncError = result.message.ifBlank { "提交被拒绝" },
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "flushPendingQueue failed", e)
                _state.update { it.copy(lastSyncError = "同步失败，已暂存本地队列") }
            } finally {
                _state.update { it.copy(isSyncing = false) }
            }
        }
    }

    private fun loadPendingQueueFromDisk() {
        val file = pendingQueueFile ?: return
        if (!file.exists() || file.length() == 0L) return
        try {
            val content = file.readText(Charsets.UTF_8)
            if (content.isBlank()) return
            val items = json.decodeFromString<List<ScrobbleTrackEvent>>(content)
            synchronized(queueLock) {
                pendingQueue.clear()
                items.takeLast(MAX_PENDING_QUEUE_SIZE).forEach { pendingQueue.addLast(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load scrobble pending queue", e)
        }
    }

    private fun persistPendingQueue() {
        val file = pendingQueueFile ?: return
        val snapshot = synchronized(queueLock) { pendingQueue.toList() }
        try {
            if (snapshot.isEmpty()) {
                if (file.exists()) file.delete()
            } else {
                val content = json.encodeToString(snapshot)
                JsonCacheFileHelper.writeTextAtomically(file, content, TAG)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist scrobble pending queue", e)
        }
    }
}
