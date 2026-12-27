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
import org.melodist.api.scrobble.LastFmAuthTokenResult
import org.melodist.api.scrobble.LastFmCredentials
import org.melodist.api.scrobble.LastFmScrobbleClient
import org.melodist.api.scrobble.LastFmSessionResult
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
    val qqListeningStatusEnabled: Boolean = false,
    val localLogEnabled: Boolean = true,
    val localRecordCount: Int = 0,
    val listenBrainzEnabled: Boolean = false,
    val listenBrainzTokenConfigured: Boolean = false,
    val listenBrainzUserName: String = "",
    val pendingQueueCount: Int = 0,
    val isSyncing: Boolean = false,
    val lastSyncError: String? = null,
    val lastFmEnabled: Boolean = false,
    val lastFmConfigured: Boolean = false,
    val lastFmUserName: String = "",
    val lastFmPendingQueueCount: Int = 0,
    val isLastFmSyncing: Boolean = false,
    val lastFmSyncError: String? = null,
) {
    val totalPendingQueueCount: Int
        get() = pendingQueueCount + lastFmPendingQueueCount

    val isAnySyncing: Boolean
        get() = isSyncing || isLastFmSyncing
}

/**
 * 本地听歌记录与第三方同步管理器。
 */
object ScrobbleManager {
    private const val TAG = "ScrobbleManager"
    private const val PREFS_NAME = "melodist_scrobble_prefs"
    private const val KEY_QQ_LISTENING_STATUS_ENABLED = "qq_listening_status_enabled"
    private const val KEY_LOCAL_LOG_ENABLED = "local_log_enabled"
    private const val KEY_LB_ENABLED = "listenbrainz_enabled"
    private const val KEY_LB_TOKEN = "listenbrainz_token"
    private const val KEY_LB_USER_NAME = "listenbrainz_user_name"
    private const val KEY_LASTFM_ENABLED = "lastfm_enabled"
    private const val KEY_LASTFM_API_KEY = "lastfm_api_key"
    private const val KEY_LASTFM_API_SECRET = "lastfm_api_secret"
    private const val KEY_LASTFM_SESSION_KEY = "lastfm_session_key"
    private const val KEY_LASTFM_USER_NAME = "lastfm_user_name"
    private const val LOGS_DIR_NAME = "listening_logs"
    private const val PENDING_QUEUE_FILE = "scrobble_pending_queue.json"
    private const val LASTFM_PENDING_QUEUE_FILE = "scrobble_lastfm_pending_queue.json"
    private const val MAX_PENDING_QUEUE_SIZE = 500
    private const val SUBMIT_BATCH_SIZE = 50
    private const val MIN_BATCH_INTERVAL_MS = 1_000L
    private const val MAX_INLINE_RATE_LIMIT_WAIT_SEC = 15L

    private val json = MelodistJson.default
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueLock = Any()
    private val flushMutex = Mutex()
    private val lastFmQueueLock = Any()
    private val lastFmFlushMutex = Mutex()

    @Volatile
    private var listenBrainzProvider: ScrobbleProvider = ListenBrainzScrobbleClient()

    @Volatile
    private var lastFmClient: LastFmScrobbleClient = LastFmScrobbleClient()
    private val externalListeners = CopyOnWriteArraySet<ScrobbleEventListener>()

    private var prefs: SharedPreferences? = null
    private var localStore: LocalListeningLogStore? = null
    private var pendingQueueFile: File? = null
    private var lastFmPendingQueueFile: File? = null

    @Volatile
    private var clientInfo: ScrobbleClientInfo = ScrobbleClientInfo()

    @Volatile
    private var listenBrainzToken: String = ""

    @Volatile
    private var lastFmApiKey: String = ""

    @Volatile
    private var lastFmApiSecret: String = ""

    @Volatile
    private var lastFmSessionKey: String = ""

    private val pendingQueue = ArrayDeque<ScrobbleTrackEvent>()
    private val lastFmPendingQueue = ArrayDeque<ScrobbleTrackEvent>()

    private val _state = MutableStateFlow(ScrobbleUiState())
    val state: StateFlow<ScrobbleUiState> = _state.asStateFlow()

    fun init(
        context: Context,
        clientInfo: ScrobbleClientInfo,
        appVersion: String = "",
    ) {
        val appContext = context.applicationContext
        this.clientInfo = clientInfo
        val userAgent = ListenBrainzScrobbleClient.buildUserAgent(appVersion)
        listenBrainzProvider = ListenBrainzScrobbleClient(userAgent = userAgent)
        lastFmClient = LastFmScrobbleClient(userAgent = userAgent)
        val sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp
        localStore = LocalListeningLogStore(File(appContext.filesDir, LOGS_DIR_NAME))
        pendingQueueFile = File(appContext.filesDir, PENDING_QUEUE_FILE)
        lastFmPendingQueueFile = File(appContext.filesDir, LASTFM_PENDING_QUEUE_FILE)

        val qqStatusEnabled = sp.getBoolean(KEY_QQ_LISTENING_STATUS_ENABLED, false)
        val localEnabled = sp.getBoolean(KEY_LOCAL_LOG_ENABLED, true)
        val lbEnabled = sp.getBoolean(KEY_LB_ENABLED, false)
        val savedToken = sp.getString(KEY_LB_TOKEN, "").orEmpty()
        val savedUser = sp.getString(KEY_LB_USER_NAME, "").orEmpty()
        listenBrainzToken = savedToken

        val lfmEnabled = sp.getBoolean(KEY_LASTFM_ENABLED, false)
        val savedLfmKey = sp.getString(KEY_LASTFM_API_KEY, "").orEmpty()
        val savedLfmSecret = sp.getString(KEY_LASTFM_API_SECRET, "").orEmpty()
        val savedLfmSession = sp.getString(KEY_LASTFM_SESSION_KEY, "").orEmpty()
        val savedLfmUser = sp.getString(KEY_LASTFM_USER_NAME, "").orEmpty()
        lastFmApiKey = savedLfmKey
        lastFmApiSecret = savedLfmSecret
        lastFmSessionKey = savedLfmSession
        val lfmConfigured = savedLfmKey.isNotBlank() && savedLfmSecret.isNotBlank() && savedLfmSession.isNotBlank()

        _state.value =
            ScrobbleUiState(
                qqListeningStatusEnabled = qqStatusEnabled,
                localLogEnabled = localEnabled,
                listenBrainzEnabled = lbEnabled,
                listenBrainzTokenConfigured = savedToken.isNotBlank(),
                listenBrainzUserName = savedUser,
                lastFmEnabled = lfmEnabled && lfmConfigured,
                lastFmConfigured = lfmConfigured,
                lastFmUserName = savedLfmUser,
            )

        scope.launch {
            val localCount = localStore?.countTotalEntries() ?: 0
            loadPendingQueueFromDisk(pendingQueueFile, queueLock, pendingQueue)
            loadPendingQueueFromDisk(lastFmPendingQueueFile, lastFmQueueLock, lastFmPendingQueue)
            val lbQueueSize = synchronized(queueLock) { pendingQueue.size }
            val lfmQueueSize = synchronized(lastFmQueueLock) { lastFmPendingQueue.size }
            _state.update {
                it.copy(
                    localRecordCount = localCount,
                    pendingQueueCount = lbQueueSize,
                    lastFmPendingQueueCount = lfmQueueSize,
                )
            }
            if (lbEnabled && savedToken.isNotBlank() && lbQueueSize > 0) {
                flushListenBrainzQueue()
            }
            if (lfmEnabled && lfmConfigured && lfmQueueSize > 0) {
                flushLastFmPendingQueue()
            }
        }
    }

    fun setQqListeningStatusEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_QQ_LISTENING_STATUS_ENABLED, enabled)?.apply()
        _state.update { it.copy(qqListeningStatusEnabled = enabled) }
    }

    fun setLocalLogEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_LOCAL_LOG_ENABLED, enabled)?.apply()
        _state.update { it.copy(localLogEnabled = enabled) }
    }

    fun setListenBrainzEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_LB_ENABLED, enabled)?.apply()
        _state.update { it.copy(listenBrainzEnabled = enabled, lastSyncError = null) }
        if (enabled && listenBrainzToken.isNotBlank()) {
            flushListenBrainzQueue()
        }
    }

    fun getSavedListenBrainzToken(): String = listenBrainzToken

    fun setLastFmEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_LASTFM_ENABLED, enabled)?.apply()
        _state.update { it.copy(lastFmEnabled = enabled, lastFmSyncError = null) }
        if (enabled && getLastFmCredentials() != null) {
            flushLastFmPendingQueue()
        }
    }

    fun getSavedLastFmApiKey(): String = lastFmApiKey

    fun getSavedLastFmApiSecret(): String = lastFmApiSecret

    /**
     * 申请 Last.fm Web 授权临时 Token 及授权页面链接。
     */
    suspend fun requestLastFmAuthToken(
        rawApiKey: String,
        rawApiSecret: String,
    ): LastFmAuthTokenResult = lastFmClient.requestAuthToken(rawApiKey.trim(), rawApiSecret.trim())

    /**
     * 使用用户已授权的临时 Token 换取并保存 Last.fm Session Key，成功后自动启用同步。
     */
    suspend fun completeLastFmAuth(
        rawApiKey: String,
        rawApiSecret: String,
        token: String,
    ): LastFmSessionResult {
        val apiKey = rawApiKey.trim()
        val apiSecret = rawApiSecret.trim()
        val result = lastFmClient.fetchSession(apiKey, apiSecret, token)
        if (result.success) {
            lastFmApiKey = apiKey
            lastFmApiSecret = apiSecret
            lastFmSessionKey = result.sessionKey
            prefs
                ?.edit()
                ?.putString(KEY_LASTFM_API_KEY, apiKey)
                ?.putString(KEY_LASTFM_API_SECRET, apiSecret)
                ?.putString(KEY_LASTFM_SESSION_KEY, result.sessionKey)
                ?.putString(KEY_LASTFM_USER_NAME, result.userName)
                ?.putBoolean(KEY_LASTFM_ENABLED, true)
                ?.apply()
            _state.update {
                it.copy(
                    lastFmEnabled = true,
                    lastFmConfigured = true,
                    lastFmUserName = result.userName,
                    lastFmSyncError = null,
                )
            }
            flushLastFmPendingQueue()
        }
        return result
    }

    fun clearLastFmCredentials() {
        lastFmApiKey = ""
        lastFmApiSecret = ""
        lastFmSessionKey = ""
        prefs
            ?.edit()
            ?.remove(KEY_LASTFM_API_KEY)
            ?.remove(KEY_LASTFM_API_SECRET)
            ?.remove(KEY_LASTFM_SESSION_KEY)
            ?.remove(KEY_LASTFM_USER_NAME)
            ?.putBoolean(KEY_LASTFM_ENABLED, false)
            ?.apply()
        synchronized(lastFmQueueLock) {
            lastFmPendingQueue.clear()
        }
        persistPendingQueue(lastFmPendingQueueFile, lastFmQueueLock, lastFmPendingQueue)
        _state.update {
            it.copy(
                lastFmEnabled = false,
                lastFmConfigured = false,
                lastFmUserName = "",
                lastFmPendingQueueCount = 0,
                lastFmSyncError = null,
            )
        }
    }

    private fun getLastFmCredentials(): LastFmCredentials? {
        val key = lastFmApiKey
        val secret = lastFmApiSecret
        val session = lastFmSessionKey
        if (key.isBlank() || secret.isBlank() || session.isBlank()) return null
        return LastFmCredentials(apiKey = key, apiSecret = secret, sessionKey = session)
    }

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
            flushListenBrainzQueue()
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
        persistPendingQueue(pendingQueueFile, queueLock, pendingQueue)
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
        val snapshot = _state.value
        val token = listenBrainzToken
        val shouldSyncLb = snapshot.listenBrainzEnabled && token.isNotBlank()
        val lfmCredentials = if (snapshot.lastFmEnabled) getLastFmCredentials() else null
        val hasExternal = externalListeners.isNotEmpty()
        if (!shouldSyncLb && lfmCredentials == null && !hasExternal) return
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
            if (lfmCredentials != null) {
                try {
                    lastFmClient.submitNowPlaying(lfmCredentials, event)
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
        val shouldSyncLfm = snapshot.lastFmEnabled && getLastFmCredentials() != null
        val hasExternal = externalListeners.isNotEmpty()
        if (!shouldRecordLocal && !shouldSyncLb && !shouldSyncLfm && !hasExternal) return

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
                persistPendingQueue(pendingQueueFile, queueLock, pendingQueue)
                _state.update { it.copy(pendingQueueCount = newSize) }
                launch { flushListenBrainzQueueInternal() }
            }

            if (shouldSyncLfm) {
                val newSize =
                    synchronized(lastFmQueueLock) {
                        lastFmPendingQueue.addLast(event)
                        while (lastFmPendingQueue.size > MAX_PENDING_QUEUE_SIZE) {
                            lastFmPendingQueue.removeFirst()
                        }
                        lastFmPendingQueue.size
                    }
                persistPendingQueue(lastFmPendingQueueFile, lastFmQueueLock, lastFmPendingQueue)
                _state.update { it.copy(lastFmPendingQueueCount = newSize) }
                launch { flushLastFmPendingQueueInternal() }
            }
        }
    }

    fun flushPendingQueue() {
        flushListenBrainzQueue()
        flushLastFmPendingQueue()
    }

    fun flushListenBrainzQueue() {
        scope.launch {
            flushListenBrainzQueueInternal()
        }
    }

    fun flushLastFmPendingQueue() {
        scope.launch {
            flushLastFmPendingQueueInternal()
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

    private suspend fun flushListenBrainzQueueInternal() {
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
                        persistPendingQueue(pendingQueueFile, queueLock, pendingQueue)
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
                        Log.w(TAG, "Dropping non-retryable ListenBrainz batch (HTTP ${result.httpCode}): ${result.message}")
                        val remaining =
                            synchronized(queueLock) {
                                repeat(minOf(batch.size, pendingQueue.size)) {
                                    pendingQueue.removeFirst()
                                }
                                pendingQueue.size
                            }
                        persistPendingQueue(pendingQueueFile, queueLock, pendingQueue)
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
                Log.w(TAG, "flushListenBrainzQueue failed", e)
                _state.update { it.copy(lastSyncError = "同步失败，已暂存本地队列") }
            } finally {
                _state.update { it.copy(isSyncing = false) }
            }
        }
    }

    private suspend fun flushLastFmPendingQueueInternal() {
        val credentials = getLastFmCredentials()
        if (!_state.value.lastFmEnabled || credentials == null) return

        lastFmFlushMutex.withLock {
            _state.update { it.copy(isLastFmSyncing = true) }
            try {
                while (true) {
                    val batch =
                        synchronized(lastFmQueueLock) {
                            if (lastFmPendingQueue.isEmpty()) {
                                emptyList()
                            } else {
                                lastFmPendingQueue.take(LastFmScrobbleClient.MAX_SCROBBLE_BATCH_SIZE)
                            }
                        }
                    if (batch.isEmpty()) {
                        _state.update { it.copy(lastFmSyncError = null) }
                        break
                    }

                    val result = lastFmClient.submitListens(credentials, batch)
                    if (result.success) {
                        val remaining =
                            synchronized(lastFmQueueLock) {
                                repeat(minOf(batch.size, lastFmPendingQueue.size)) {
                                    lastFmPendingQueue.removeFirst()
                                }
                                lastFmPendingQueue.size
                            }
                        persistPendingQueue(lastFmPendingQueueFile, lastFmQueueLock, lastFmPendingQueue)
                        _state.update {
                            it.copy(
                                lastFmPendingQueueCount = remaining,
                                lastFmSyncError = null,
                            )
                        }
                        if (remaining > 0) {
                            delay(MIN_BATCH_INTERVAL_MS)
                        }
                    } else if (result.httpCode == 401 || result.httpCode == 403) {
                        _state.update {
                            it.copy(lastFmSyncError = result.message.ifBlank { "Last.fm 会话已失效，请重新授权" })
                        }
                        break
                    } else if (result.retryable) {
                        _state.update {
                            it.copy(lastFmSyncError = result.message.ifBlank { "网络异常，已暂存本地队列待重试" })
                        }
                        break
                    } else {
                        Log.w(TAG, "Dropping non-retryable Last.fm batch (HTTP ${result.httpCode}): ${result.message}")
                        val remaining =
                            synchronized(lastFmQueueLock) {
                                repeat(minOf(batch.size, lastFmPendingQueue.size)) {
                                    lastFmPendingQueue.removeFirst()
                                }
                                lastFmPendingQueue.size
                            }
                        persistPendingQueue(lastFmPendingQueueFile, lastFmQueueLock, lastFmPendingQueue)
                        _state.update {
                            it.copy(
                                lastFmPendingQueueCount = remaining,
                                lastFmSyncError = result.message.ifBlank { "提交被拒绝" },
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "flushLastFmPendingQueue failed", e)
                _state.update { it.copy(lastFmSyncError = "同步失败，已暂存本地队列") }
            } finally {
                _state.update { it.copy(isLastFmSyncing = false) }
            }
        }
    }

    private fun loadPendingQueueFromDisk(
        file: File?,
        lock: Any,
        queue: ArrayDeque<ScrobbleTrackEvent>,
    ) {
        if (file == null || !file.exists() || file.length() == 0L) return
        try {
            val content = file.readText(Charsets.UTF_8)
            if (content.isBlank()) return
            val items = json.decodeFromString<List<ScrobbleTrackEvent>>(content)
            synchronized(lock) {
                queue.clear()
                items.takeLast(MAX_PENDING_QUEUE_SIZE).forEach { queue.addLast(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load scrobble pending queue: ${file.name}", e)
        }
    }

    private fun persistPendingQueue(
        file: File?,
        lock: Any,
        queue: ArrayDeque<ScrobbleTrackEvent>,
    ) {
        if (file == null) return
        val snapshot = synchronized(lock) { queue.toList() }
        try {
            if (snapshot.isEmpty()) {
                if (file.exists()) file.delete()
            } else {
                val content = json.encodeToString(snapshot)
                JsonCacheFileHelper.writeTextAtomically(file, content, TAG)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist scrobble pending queue: ${file.name}", e)
        }
    }
}
