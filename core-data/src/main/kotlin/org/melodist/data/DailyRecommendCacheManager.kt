package org.melodist.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.melodist.api.DailyRecommendHistoryDate
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getDailyRecommendDetail
import org.melodist.api.getDailyRecommendHistory
import org.melodist.api.getGuessRecommendSongs
import org.melodist.model.Song
import java.io.File

@Serializable
data class DailyRecommendData(
    val description: String = "",
    val songs: List<Song> = emptyList(),
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

@Serializable
data class DailyRecommendHistoryCacheData(
    val dates: List<DailyRecommendHistoryDate> = emptyList(),
    val songsByDate: Map<String, List<Song>> = emptyMap(),
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

object DailyRecommendCacheManager {
    val ZONE_UTC8: java.time.ZoneId = java.time.ZoneId.of("GMT+8")

    fun getUtc8DateString(timestampMs: Long = System.currentTimeMillis()): String {
        val instant = java.time.Instant.ofEpochMilli(timestampMs)
        val formatter =
            java.time.format.DateTimeFormatter
                .ofPattern("yyyyMMdd")
                .withZone(ZONE_UTC8)
        return formatter.format(instant)
    }

    fun getFormattedLocalDailyRecommendUpdateTime(): String {
        val localZone = java.time.ZoneId.systemDefault()
        val utc8Midnight =
            java.time.LocalDate
                .now(ZONE_UTC8)
                .atStartOfDay(ZONE_UTC8)
        val localTime = utc8Midnight.withZoneSameInstant(localZone)
        return String.format(java.util.Locale.getDefault(), "%02d:%02d", localTime.hour, localTime.minute)
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _recommendFlow = MutableStateFlow(DailyRecommendData())
    val recommendFlow: StateFlow<DailyRecommendData> = _recommendFlow.asStateFlow()
    private val _isLoadingFlow = MutableStateFlow(false)
    val isLoadingFlow: StateFlow<Boolean> = _isLoadingFlow.asStateFlow()
    private val _historyFlow = MutableStateFlow(DailyRecommendHistoryCacheData())
    val historyFlow: StateFlow<DailyRecommendHistoryCacheData> = _historyFlow.asStateFlow()
    private val _isHistoryLoadingFlow = MutableStateFlow(false)
    val isHistoryLoadingFlow: StateFlow<Boolean> = _isHistoryLoadingFlow.asStateFlow()
    private val historyLoadingCounter =
        java.util.concurrent.atomic
            .AtomicInteger(0)

    private var cacheDirectory: File? = null
    private var preloader: ((List<String>) -> Unit)? = null
    private var isObservingUser = false

    @Volatile
    private var diskLoadJob: kotlinx.coroutines.Job? = null

    fun init(
        context: Context,
        preloader: ((List<String>) -> Unit)? = null,
    ) {
        if (preloader != null) {
            this.preloader = preloader
        }
        if (cacheDirectory != null) {
            if (preloader != null) {
                triggerPreload(_recommendFlow.value.songs)
            }
            return
        }
        val appContext = context.applicationContext
        val cDir = appContext.cacheDir
        cacheDirectory = cDir
        diskLoadJob =
            scope.launch {
                cleanupOldCacheFiles(getUtc8DateString())
                loadFromDiskSync()
            }

        if (!isObservingUser) {
            isObservingUser = true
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
                        _recommendFlow.value = DailyRecommendData(accountUin = currentUin)
                        _historyFlow.value = DailyRecommendHistoryCacheData(accountUin = currentUin)
                        deleteCurrentCacheFile()
                        deleteCurrentHistoryCacheFile()
                        loadRecommendSongs(MusicApiService(), forceRefresh = true)
                    }
                }
            }
        }
    }

    private fun getTodayCacheFile(): File? {
        val dir = cacheDirectory ?: return null
        return File(dir, "daily_recommend_${getUtc8DateString()}.json")
    }

    private fun getTodayHistoryCacheFile(): File? {
        val dir = cacheDirectory ?: return null
        return File(dir, "daily_recommend_history_${getUtc8DateString()}.json")
    }

    private fun deleteCurrentCacheFile() {
        JsonCacheFileHelper.deleteQuietly(getTodayCacheFile(), "DailyRecommendData")
    }

    private fun deleteCurrentHistoryCacheFile() {
        JsonCacheFileHelper.deleteQuietly(getTodayHistoryCacheFile(), "DailyRecommendHistoryData")
    }

    private fun cleanupOldCacheFiles(currentDateStr: String) {
        JsonCacheFileHelper.cleanupDatedFiles(
            dir = cacheDirectory,
            prefix = "daily_recommend_",
            keepDateStr = currentDateStr,
            tag = "DailyRecommendData",
            legacyFileName = "daily_recommend_cache.json",
        )
        JsonCacheFileHelper.cleanupDatedFiles(
            dir = cacheDirectory,
            prefix = "daily_recommend_history_",
            keepDateStr = currentDateStr,
            tag = "DailyRecommendHistoryData",
        )
    }

    private fun triggerPreload(songs: List<Song>) {
        if (songs.isEmpty()) return
        val urls = songs.map { it.thumbnailCoverUrl }.filter { it.isNotBlank() }.distinct()
        preloader?.invoke(urls)
    }

    private suspend fun loadFromDiskSync() {
        val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
        val data = JsonCacheFileHelper.read(getTodayCacheFile(), DailyRecommendData.serializer(), "DailyRecommendCache")
        if (data != null && isCacheValidInCycle(data, currentUin)) {
            _recommendFlow.value = data
            triggerPreload(data.songs)
        }
        val historyData =
            JsonCacheFileHelper.read(
                getTodayHistoryCacheFile(),
                DailyRecommendHistoryCacheData.serializer(),
                "DailyRecommendHistoryCache",
            )
        if (historyData != null && isHistoryCacheValidInCycle(historyData, currentUin)) {
            _historyFlow.value = historyData
        }
    }

    private fun saveToDisk(data: DailyRecommendData) {
        scope.launch {
            val todayStr = getUtc8DateString()
            cleanupOldCacheFiles(todayStr)
            JsonCacheFileHelper.write(getTodayCacheFile(), DailyRecommendData.serializer(), data, "DailyRecommendCache")
        }
    }

    private fun saveHistoryToDisk(data: DailyRecommendHistoryCacheData) {
        scope.launch {
            val todayStr = getUtc8DateString()
            cleanupOldCacheFiles(todayStr)
            JsonCacheFileHelper.write(
                getTodayHistoryCacheFile(),
                DailyRecommendHistoryCacheData.serializer(),
                data,
                "DailyRecommendHistoryCache",
            )
        }
    }

    private fun isHistoryCacheValidInCycle(
        data: DailyRecommendHistoryCacheData,
        currentUin: String,
        currentTimeMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (data.fetchTimestamp <= 0L || data.dates.isEmpty()) return false
        if (data.accountUin != currentUin) return false
        return getUtc8DateString(currentTimeMs) == getUtc8DateString(data.fetchTimestamp)
    }

    /**
     * 判断给定缓存是否属于当前 UTC+8 自然日（UTC+8 00:00 更新周期）。
     */
    fun isCacheValidInCycle(
        data: DailyRecommendData,
        currentUin: String,
        currentTimeMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (data.songs.isEmpty() || data.fetchTimestamp <= 0L) {
            return false
        }
        if (data.accountUin != currentUin) {
            return false
        }
        val currentDay = getUtc8DateString(currentTimeMs)
        val cacheDay = getUtc8DateString(data.fetchTimestamp)
        return currentDay == cacheDay
    }

    /**
     * 等待启动阶段的每日推荐磁盘缓存加载完成。
     */
    suspend fun ensureLoadedFromDisk() {
        diskLoadJob?.join()
    }

    suspend fun loadRecommendSongs(
        apiService: MusicApiService,
        forceRefresh: Boolean = false,
    ): DailyRecommendData {
        if (!forceRefresh) {
            diskLoadJob?.join()
        }
        val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
        val currentData = _recommendFlow.value

        if (!forceRefresh && isCacheValidInCycle(currentData, currentUin)) {
            triggerPreload(currentData.songs)
            return currentData
        }

        return withContext(Dispatchers.IO) {
            _isLoadingFlow.value = true
            try {
                val (desc, fetchedSongs) =
                    if (UserSession.isLoggedIn) {
                        val detail = apiService.getDailyRecommendDetail()
                        if (detail.songs.isNotEmpty()) {
                            detail.description to detail.songs
                        } else {
                            "" to apiService.getGuessRecommendSongs(30)
                        }
                    } else {
                        "" to apiService.getGuessRecommendSongs(30)
                    }

                val activeUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                if (activeUin != currentUin) {
                    return@withContext _recommendFlow.value
                }
                val newData =
                    DailyRecommendData(
                        description = desc,
                        songs = fetchedSongs,
                        fetchTimestamp = System.currentTimeMillis(),
                        accountUin = currentUin,
                    )
                _recommendFlow.value = newData
                saveToDisk(newData)
                triggerPreload(newData.songs)
                newData
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("DailyRecommendCache", "Failed to refresh daily recommend songs", e)
                _recommendFlow.value
            } finally {
                _isLoadingFlow.value = false
            }
        }
    }

    suspend fun loadHistory(
        apiService: MusicApiService,
        date: DailyRecommendHistoryDate? = null,
        forceRefresh: Boolean = false,
    ): DailyRecommendHistoryCacheData {
        if (!UserSession.isLoggedIn) {
            _historyFlow.value = DailyRecommendHistoryCacheData()
            return _historyFlow.value
        }
        val currentUin = UserSession.profile.uin
        val rawCurrent = _historyFlow.value
        val validCurrent =
            if (isHistoryCacheValidInCycle(rawCurrent, currentUin)) {
                rawCurrent
            } else {
                DailyRecommendHistoryCacheData(accountUin = currentUin)
            }

        if (!forceRefresh) {
            if (date == null && validCurrent.dates.isNotEmpty()) {
                return validCurrent
            }
            if (date != null) {
                val cachedSongs = validCurrent.songsByDate[date.fullDateLabel]
                if (!cachedSongs.isNullOrEmpty()) {
                    triggerPreload(cachedSongs)
                    return validCurrent
                }
            }
        }

        return withContext(Dispatchers.IO) {
            if (historyLoadingCounter.incrementAndGet() > 0) {
                _isHistoryLoadingFlow.value = true
            }
            try {
                val result = apiService.getDailyRecommendHistory(date = date)
                if (!UserSession.isLoggedIn || UserSession.profile.uin != currentUin) {
                    return@withContext _historyFlow.value
                }
                val latestRaw = _historyFlow.value
                val latestValid =
                    if (isHistoryCacheValidInCycle(latestRaw, currentUin)) {
                        latestRaw
                    } else {
                        DailyRecommendHistoryCacheData(accountUin = currentUin)
                    }
                val mergedDates =
                    if (result.dates.isNotEmpty() && (date == null || latestValid.dates.isEmpty() || result.dates.size >= latestValid.dates.size)) {
                        result.dates
                    } else {
                        latestValid.dates
                    }
                val mergedSongsByDate = latestValid.songsByDate.toMutableMap()
                if (result.songs.isNotEmpty()) {
                    val targetKey = date?.fullDateLabel ?: result.dates.firstOrNull()?.fullDateLabel
                    if (!targetKey.isNullOrBlank()) {
                        mergedSongsByDate[targetKey] = result.songs
                    }
                }
                val newData =
                    DailyRecommendHistoryCacheData(
                        dates = mergedDates,
                        songsByDate = mergedSongsByDate,
                        fetchTimestamp = System.currentTimeMillis(),
                        accountUin = currentUin,
                    )
                _historyFlow.value = newData
                if (newData.dates.isNotEmpty() || newData.songsByDate.isNotEmpty()) {
                    saveHistoryToDisk(newData)
                }
                if (result.songs.isNotEmpty()) {
                    triggerPreload(result.songs)
                }
                newData
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("DailyRecommendCache", "Failed to load daily recommend history", e)
                validCurrent
            } finally {
                if (historyLoadingCounter.decrementAndGet() <= 0) {
                    historyLoadingCounter.set(0)
                    _isHistoryLoadingFlow.value = false
                }
            }
        }
    }
}
