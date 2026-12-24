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
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getGuessRecommendSongs
import org.melodist.model.Song
import java.io.File

@Serializable
data class GuessRecommendData(
    val songs: List<Song> = emptyList(),
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

object GuessRecommendCacheManager {
    private const val TAG = "GuessRecommendCacheManager"
    private const val CACHE_FILE_NAME = "guess_recommend_cache.json"
    private const val REFRESH_INTERVAL_MS = 15 * 60 * 1000L // 15 分钟保鲜冷却
    private const val TARGET_BATCH_SIZE = 30
    private const val RECENT_COOLDOWN_COUNT = 30
    private const val RECENT_SEED_WINDOW = 30

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()

    private val _songsFlow = MutableStateFlow<List<Song>>(emptyList())
    val songsFlow: StateFlow<List<Song>> = _songsFlow.asStateFlow()

    private val _isLoadingFlow = MutableStateFlow(false)
    val isLoadingFlow: StateFlow<Boolean> = _isLoadingFlow.asStateFlow()

    private var cacheFile: File? = null
    private var diskLoadJob: Job? = null
    private var loopJob: Job? = null
    private var isUserObserverStarted = false

    @Volatile
    private var isInitialized = false

    @Volatile
    private var lastRefreshTimestamp = 0L
    private var lastBatchSongIds: Set<Long> = emptySet()

    var isPlayingPredicate: (() -> Boolean)? = null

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
                val data = JsonCacheFileHelper.read(cacheFile, GuessRecommendData.serializer(), TAG) ?: return@launch
                val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                if (data.accountUin == currentUin && data.songs.isNotEmpty() && _songsFlow.value.isEmpty()) {
                    _songsFlow.value = data.songs
                    lastBatchSongIds = data.songs.mapNotNull { it.songId.takeIf { id -> id > 0L } }.toSet()
                    lastRefreshTimestamp = data.fetchTimestamp
                }
            }
    }

    private fun saveToDisk(data: GuessRecommendData) {
        scope.launch {
            JsonCacheFileHelper.write(cacheFile, GuessRecommendData.serializer(), data, TAG)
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
                        return@collect
                    }
                    if (currentUin != lastUin) {
                        lastUin = currentUin
                        _songsFlow.value = emptyList()
                        lastBatchSongIds = emptySet()
                        lastRefreshTimestamp = 0L
                        cacheFile?.delete()
                        refresh(MusicApiService(), forceRefresh = true)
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
                        val elapsed = System.currentTimeMillis() - lastRefreshTimestamp
                        if (elapsed >= REFRESH_INTERVAL_MS) {
                            if (isPlayingPredicate?.invoke() != true) {
                                refresh(apiService, forceRefresh = false)
                            }
                            delay(REFRESH_INTERVAL_MS)
                        } else {
                            val remaining = REFRESH_INTERVAL_MS - elapsed
                            delay(if (remaining > 0) remaining else REFRESH_INTERVAL_MS)
                        }
                    }
                }
        }
    }

    /**
     * 自适应分级获取猜你喜欢歌曲。
     * 红心与历史充足时按配比采样种子，并用最近播放前 30 首做短期冷却排除；若过滤后为空则回退放开冷却。
     */
    suspend fun fetchRecommendBatch(
        apiService: MusicApiService = MusicApiService(),
        count: Int = TARGET_BATCH_SIZE,
        maxSeeds: Int = 6,
        favQuota: Int = 4,
        extraExcludeSongIds: Set<Long> = emptySet(),
    ): List<Song> {
        val favSongs = UserLibraryCacheManager.loadFavoriteSongs(apiService, forceRefresh = false)
        val recentSongs = RecentPlaybackManager.recentSongsFlow.value

        val seeds =
            selectDiverseSeeds(
                favSongs = favSongs,
                recentSongs = recentSongs,
                maxSeeds = maxSeeds,
                favQuota = favQuota,
            )
        val seedIds = seeds.mapNotNull { it.songId.takeIf { id -> id > 0L } }
        val excludeIds =
            buildExcludeSongIds(
                seedIds = seedIds,
                recentSongs = recentSongs,
                extraExcludeSongIds = extraExcludeSongIds,
            )

        val songs =
            apiService.getGuessRecommendSongs(
                count = count,
                seedSongIds = seedIds,
                excludeSongIds = excludeIds,
            )
        if (songs.isNotEmpty() || excludeIds.size <= seedIds.size) {
            return songs
        }
        return apiService.getGuessRecommendSongs(
            count = count,
            seedSongIds = seedIds,
            excludeSongIds = seedIds.toSet(),
        )
    }

    internal fun buildExcludeSongIds(
        seedIds: List<Long>,
        recentSongs: List<Song>,
        extraExcludeSongIds: Set<Long> = emptySet(),
        cooldownCount: Int = RECENT_COOLDOWN_COUNT,
    ): Set<Long> {
        val recentCooldownIds =
            recentSongs
                .take(cooldownCount.coerceAtLeast(0))
                .mapNotNull { it.songId.takeIf { id -> id > 0L } }
        return buildSet {
            addAll(seedIds)
            addAll(recentCooldownIds)
            addAll(extraExcludeSongIds)
        }
    }

    /**
     * 从红心收藏（前 50 位不同歌手）与最近播放中，按 4:2 比例跨歌手抽取种子歌曲。
     */
    internal fun selectDiverseSeeds(
        favSongs: List<Song>,
        recentSongs: List<Song> = emptyList(),
        maxSeeds: Int = 6,
        favQuota: Int = 4,
    ): List<Song> {
        val validFavs = favSongs.filter { it.songId > 0L }
        val validRecents = recentSongs.filter { it.songId > 0L }

        if (validFavs.isEmpty() && validRecents.isEmpty()) return emptyList()

        fun extractPrimarySinger(song: Song): String =
            song.singer
                .split('/', ',', '&', '、')
                .firstOrNull()
                ?.trim()
                .orEmpty()

        val favBySinger = LinkedHashMap<String, MutableList<Song>>()
        for (song in validFavs) {
            val singer = extractPrimarySinger(song)
            favBySinger.getOrPut(singer) { mutableListOf() }.add(song)
        }
        val topFavSingers = favBySinger.keys.take(50).shuffled()

        val diverse = mutableListOf<Song>()
        val selectedSingers = mutableSetOf<String>()

        for (singer in topFavSingers) {
            val songs = favBySinger[singer].orEmpty()
            if (songs.isNotEmpty()) {
                diverse.add(songs.random())
                selectedSingers.add(singer)
            }
            if (diverse.size >= favQuota) break
        }

        val recentQuota = (maxSeeds - favQuota).coerceAtLeast(0)
        if (recentQuota > 0 && diverse.size < maxSeeds) {
            val recentBySinger = LinkedHashMap<String, MutableList<Song>>()
            for (song in validRecents.take(RECENT_SEED_WINDOW)) {
                val singer = extractPrimarySinger(song)
                if (!selectedSingers.contains(singer)) {
                    recentBySinger.getOrPut(singer) { mutableListOf() }.add(song)
                }
            }
            val shuffledRecentSingers = recentBySinger.keys.shuffled()
            for (singer in shuffledRecentSingers) {
                val songs = recentBySinger[singer].orEmpty()
                if (songs.isNotEmpty()) {
                    diverse.add(songs.random())
                    selectedSingers.add(singer)
                }
                if (diverse.size >= favQuota + recentQuota || diverse.size >= maxSeeds) break
            }
        }

        if (diverse.size < maxSeeds) {
            for (singer in topFavSingers) {
                if (selectedSingers.contains(singer)) continue
                val songs = favBySinger[singer].orEmpty()
                if (songs.isNotEmpty()) {
                    diverse.add(songs.random())
                    selectedSingers.add(singer)
                }
                if (diverse.size >= maxSeeds) break
            }
        }

        if (diverse.size < maxSeeds) {
            val remainingRecents =
                validRecents
                    .filter { s -> diverse.none { it.songId == s.songId } }
                    .shuffled()
            for (song in remainingRecents) {
                val singer = extractPrimarySinger(song)
                if (!selectedSingers.contains(singer)) {
                    diverse.add(song)
                    selectedSingers.add(singer)
                }
                if (diverse.size >= maxSeeds) break
            }
        }

        if (diverse.size < maxSeeds) {
            val allCandidates = (validFavs + validRecents).filter { s -> diverse.none { it.songId == s.songId } }.shuffled()
            for (song in allCandidates) {
                diverse.add(song)
                if (diverse.size >= maxSeeds) break
            }
        }

        return diverse
    }

    suspend fun refresh(
        apiService: MusicApiService = MusicApiService(),
        forceRefresh: Boolean = false,
    ) {
        if (!forceRefresh) {
            diskLoadJob?.join()
        }
        val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
        refreshMutex.withLock<Unit> {
            val lockedNow = System.currentTimeMillis()
            if (!forceRefresh && _songsFlow.value.isNotEmpty() && (lockedNow - lastRefreshTimestamp < REFRESH_INTERVAL_MS)) {
                return
            }
            if (isPlayingPredicate?.invoke() == true && !forceRefresh) return
            if (_isLoadingFlow.value && !forceRefresh) return
            _isLoadingFlow.value = _songsFlow.value.isEmpty()
            try {
                val songs = fetchRecommendBatch(apiService, extraExcludeSongIds = lastBatchSongIds)
                val activeUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                if (activeUin != currentUin) return
                if (songs.isNotEmpty()) {
                    lastBatchSongIds = songs.mapNotNull { it.songId.takeIf { id -> id > 0L } }.toSet()
                    _songsFlow.value = songs
                    lastRefreshTimestamp = System.currentTimeMillis()
                    saveToDisk(
                        GuessRecommendData(
                            songs = songs,
                            fetchTimestamp = lastRefreshTimestamp,
                            accountUin = activeUin,
                        ),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Operation failed", e)
            } finally {
                _isLoadingFlow.value = false
            }
        }
    }
}
