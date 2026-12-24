package org.melodist.data

import android.content.Context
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getRecommendFeed
import org.melodist.model.RecommendShelf
import java.io.File

@Serializable
data class RecommendFeedData(
    val shelves: List<RecommendShelf> = emptyList(),
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

object RecommendFeedCacheManager {
    private const val TAG = "RecommendFeedCacheManager"
    private const val CACHE_FILE_NAME = "recommend_feed_cache.json"
    private const val AUTO_REFRESH_INTERVAL_MS = 10 * 60 * 1000L // 10 分钟

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()

    private val _shelvesFlow = MutableStateFlow<List<RecommendShelf>>(emptyList())
    val shelvesFlow: StateFlow<List<RecommendShelf>> = _shelvesFlow.asStateFlow()

    private val _isLoadingFlow = MutableStateFlow(false)
    val isLoadingFlow: StateFlow<Boolean> = _isLoadingFlow.asStateFlow()

    private var cacheFile: File? = null
    private var diskLoadJob: Job? = null
    private var loopJob: Job? = null
    private var isUserObserverStarted = false

    @Volatile
    private var isInitialized = false

    @Volatile
    private var lastFetchTimestamp = 0L

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            isInitialized = true
            val appContext = context.applicationContext
            cacheFile = File(appContext.cacheDir, CACHE_FILE_NAME)
        }
        loadFromDisk()
        startObserverAndLoop()
    }

    private fun loadFromDisk() {
        diskLoadJob =
            scope.launch {
                val data = JsonCacheFileHelper.read(cacheFile, RecommendFeedData.serializer(), TAG) ?: return@launch
                val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                if (data.accountUin == currentUin && data.shelves.isNotEmpty() && _shelvesFlow.value.isEmpty()) {
                    _shelvesFlow.value = data.shelves
                    lastFetchTimestamp = data.fetchTimestamp
                }
            }
    }

    private fun saveToDisk(data: RecommendFeedData) {
        scope.launch {
            JsonCacheFileHelper.write(cacheFile, RecommendFeedData.serializer(), data, TAG)
        }
    }

    private fun startObserverAndLoop() {
        if (!isUserObserverStarted) {
            isUserObserverStarted = true
            scope.launch {
                var lastUin: String? = null
                UserSession.profileFlow.collect { profile ->
                    val currentUin = if (UserSession.isLoggedIn) profile.uin else ""
                    if (lastUin == null) {
                        lastUin = currentUin
                        if (currentUin.isNotBlank()) {
                            diskLoadJob?.join()
                            refresh(MusicApiService(), forceRefresh = _shelvesFlow.value.isEmpty())
                        }
                        return@collect
                    }
                    if (currentUin != lastUin) {
                        lastUin = currentUin
                        _shelvesFlow.value = emptyList()
                        lastFetchTimestamp = 0L
                        cacheFile?.delete()
                        if (currentUin.isNotBlank()) {
                            refresh(MusicApiService(), forceRefresh = true)
                        }
                    }
                }
            }
        }

        if (loopJob?.isActive != true) {
            loopJob =
                scope.launch {
                    val apiService = MusicApiService()
                    diskLoadJob?.join()
                    while (isActive) {
                        AppLifecycleManager.awaitForeground()
                        val now = System.currentTimeMillis()
                        val elapsed = if (lastFetchTimestamp > 0L) now - lastFetchTimestamp else 0L
                        val remaining = AUTO_REFRESH_INTERVAL_MS - elapsed
                        if (remaining > 0L) {
                            delay(remaining)
                        } else {
                            if (UserSession.isLoggedIn) {
                                refresh(apiService, forceRefresh = false)
                            }
                            delay(AUTO_REFRESH_INTERVAL_MS)
                        }
                    }
                }
        }
    }

    suspend fun refresh(
        apiService: MusicApiService = MusicApiService(),
        forceRefresh: Boolean = false,
    ) {
        if (!UserSession.isLoggedIn) {
            _shelvesFlow.value = emptyList()
            return
        }

        if (!forceRefresh) {
            diskLoadJob?.join()
        }

        val currentUin = UserSession.profile.uin
        val now = System.currentTimeMillis()
        if (!forceRefresh && _shelvesFlow.value.isNotEmpty() && (now - lastFetchTimestamp < AUTO_REFRESH_INTERVAL_MS)) {
            return
        }

        refreshMutex.withLock<Unit> {
            val lockedNow = System.currentTimeMillis()
            if (!forceRefresh && _shelvesFlow.value.isNotEmpty() && (lockedNow - lastFetchTimestamp < AUTO_REFRESH_INTERVAL_MS)) {
                return
            }
            if (_isLoadingFlow.value && !forceRefresh) return
            _isLoadingFlow.value = _shelvesFlow.value.isEmpty()
            try {
                val shelves = apiService.getRecommendFeed(direction = 0, page = 1, sNum = 15)
                if (!UserSession.isLoggedIn || UserSession.profile.uin != currentUin) {
                    return
                }
                if (shelves.isNotEmpty()) {
                    _shelvesFlow.value = shelves
                    lastFetchTimestamp = System.currentTimeMillis()
                    saveToDisk(
                        RecommendFeedData(
                            shelves = shelves,
                            fetchTimestamp = lastFetchTimestamp,
                            accountUin = currentUin,
                        ),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to refresh recommend feed", e)
            } finally {
                _isLoadingFlow.value = false
            }
        }
    }
}
