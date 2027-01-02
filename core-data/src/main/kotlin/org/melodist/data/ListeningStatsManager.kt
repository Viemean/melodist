package org.melodist.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.melodist.api.AnnualReportConfigResult
import org.melodist.api.ApiLogger
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getAnnualReportEntry
import org.melodist.api.getListeningCalendarDetail
import org.melodist.api.getListeningContinuousDays
import org.melodist.api.getListeningRecordReport
import org.melodist.data.cache.MemoryCacheRegistry
import org.melodist.model.AnnualReportEntry
import org.melodist.model.ListeningCalendarMonth
import org.melodist.model.ListeningChartPoint
import org.melodist.model.ListeningContinuousDays
import org.melodist.model.ListeningReportData
import org.melodist.model.ListeningReportPeriod
import org.melodist.model.Song
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 本地有效播放增量条目。
 */
data class LocalPlaybackDelta(
    val songId: Long,
    val playSec: Long,
    val timestampMs: Long,
    val dateKey: String,
    val hour: Int,
)

/**
 * 用户听歌数据报告与足迹统计缓存管理器。
 */
object ListeningStatsManager {
    private val apiService = MusicApiService.shared
    private val json = org.melodist.model.MelodistJson.default
    private val zoneUtc8: ZoneId = ZoneId.of("GMT+8")
    private const val RECENT_DATA_TTL_MS = 5 * 60 * 1000L
    private const val ANNUAL_REPORT_TTL_MS = 30 * 60 * 1000L
    private const val ANNUAL_REPORT_PREFS_NAME = "listening_stats_annual_report"
    private const val PREF_KEY_DISMISSED_CID = "dismissed_cid"
    private val BUILTIN_2026_ANNUAL_REPORT =
        AnnualReportEntry(
            cid = "42804911",
            title = "听歌报告",
            url = "https://c.y.qq.com/r/4eAl?_miniplayer=1&_hidehd=1&_fontscale=1&_button=1&blockDialog=1&_adaptivesize=1&isEdgeToEdge=1&ADTAG=toptab",
            reportYear = "2026",
            endTimeMs = 1801411199000L, // 2027-01-31 23:59:59 GMT+8
        )

    private fun defaultActiveAnnualReportEntry(nowMs: Long = System.currentTimeMillis()): AnnualReportEntry? =
        BUILTIN_2026_ANNUAL_REPORT.takeUnless { it.isExpired(nowMs) }

    private val _annualReportEntry = MutableStateFlow(defaultActiveAnnualReportEntry())
    val annualReportEntry: StateFlow<AnnualReportEntry?> = _annualReportEntry.asStateFlow()

    private val _isAnnualReportBannerDismissed = MutableStateFlow(false)
    val isAnnualReportBannerDismissed: StateFlow<Boolean> = _isAnnualReportBannerDismissed.asStateFlow()

    private var annualReportPrefs: SharedPreferences? = null
    private var annualReportFetchTimeMs: Long = 0L

    private val _currentStats = MutableStateFlow<ListeningReportData?>(null)
    val currentStats: StateFlow<ListeningReportData?> = _currentStats.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _selectedPeriod = MutableStateFlow(ListeningReportPeriod.Day)
    val selectedPeriod: StateFlow<ListeningReportPeriod> = _selectedPeriod.asStateFlow()

    private val _selectedDate = MutableStateFlow<String?>(null)
    val selectedDate: StateFlow<String?> = _selectedDate.asStateFlow()

    private val _continuousDays = MutableStateFlow<ListeningContinuousDays?>(null)
    val continuousDays: StateFlow<ListeningContinuousDays?> = _continuousDays.asStateFlow()

    private val _calendarMonths = MutableStateFlow<Map<String, ListeningCalendarMonth>>(emptyMap())
    val calendarMonths: StateFlow<Map<String, ListeningCalendarMonth>> = _calendarMonths.asStateFlow()

    private val _loadingCalendarMonths = MutableStateFlow<Set<String>>(emptySet())
    val loadingCalendarMonths: StateFlow<Set<String>> = _loadingCalendarMonths.asStateFlow()

    private val _selectedCalendarMonth = MutableStateFlow(currentYearMonthStr())
    val selectedCalendarMonth: StateFlow<String> = _selectedCalendarMonth.asStateFlow()

    private val calendarCache = ConcurrentHashMap<String, ListeningCalendarMonth>()
    private val calendarFetchTimeMap = ConcurrentHashMap<String, Long>()
    private val inFlightCalendarMonths = ConcurrentHashMap.newKeySet<String>()
    private val calendarPrefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var continuousDaysFetchTimeMs: Long = 0L

    private val cache = ConcurrentHashMap<String, ListeningReportData>()
    private val fetchTimeMap = ConcurrentHashMap<String, Long>()
    private val fullAvailableDatesByPeriod = ConcurrentHashMap<ListeningReportPeriod, List<String>>()
    private val fullChartPointsByPeriod = ConcurrentHashMap<ListeningReportPeriod, List<ListeningChartPoint>>()
    private var cacheDirectory: File? = null

    private val localDeltas = CopyOnWriteArrayList<LocalPlaybackDelta>()
    private var todayBaselineFetchTimeMs: Long = 0L
    private var todayCloudBaselineReport: ListeningReportData? = null

    /**
     * 记录本地单次有效播放时长（>=5s），驱动今日统计乐观即时累加。
     */
    fun recordPlaybackDelta(
        song: Song,
        playedSec: Long,
    ) {
        if (playedSec < 5L) return
        val now = LocalDateTime.now(zoneUtc8)
        val todayStr = now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val delta =
            LocalPlaybackDelta(
                songId = song.songId,
                playSec = playedSec,
                timestampMs = System.currentTimeMillis(),
                dateKey = todayStr,
                hour = now.hour,
            )
        localDeltas.add(delta)
        localDeltas.removeIf { it.dateKey != todayStr }

        applyOptimisticUpdateIfApplicable(todayStr)
    }

    private fun accountCacheKey(
        period: ListeningReportPeriod,
        date: String?,
    ): String {
        val accountKey =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(UserSession.profile.uin.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "${accountKey}_${period.typeCode}_${date ?: "latest"}"
    }

    private fun applyOptimisticUpdateIfApplicable(todayStr: String) {
        val currentPeriod = _selectedPeriod.value
        val currentDate = _selectedDate.value
        if (currentPeriod != ListeningReportPeriod.Day) return
        if (currentDate != null && currentDate != todayStr) return

        val baseline = todayCloudBaselineReport ?: _currentStats.value ?: return
        val uncommittedDeltas = localDeltas.filter { it.dateKey == todayStr && it.timestampMs > todayBaselineFetchTimeMs }
        if (uncommittedDeltas.isEmpty()) return

        val addedSec = uncommittedDeltas.sumOf { it.playSec }
        val addedCnt = uncommittedDeltas.size

        val updatedChartPoints = baseline.chartPoints.toMutableList()
        val deltaByHour = uncommittedDeltas.groupBy { it.hour }
        deltaByHour.forEach { (h, deltas) ->
            val hourSlot = h.toString()
            val hourAddedSec = deltas.sumOf { it.playSec }
            val idx = updatedChartPoints.indexOfFirst { it.slot == hourSlot }
            if (idx >= 0) {
                val pt = updatedChartPoints[idx]
                updatedChartPoints[idx] = pt.copy(value = pt.value + hourAddedSec)
            } else {
                updatedChartPoints.add(ListeningChartPoint(slot = hourSlot, value = hourAddedSec))
            }
        }
        val maxHourPt = updatedChartPoints.maxByOrNull { it.value }
        val newActiveHour = maxHourPt?.slot?.toIntOrNull() ?: baseline.activeHour

        val optimisticReport =
            baseline.copy(
                listenTimeSec = baseline.listenTimeSec + addedSec,
                listenCnt = baseline.listenCnt + addedCnt,
                activeHour = if (newActiveHour > 0) newActiveHour else baseline.activeHour,
                chartPoints = updatedChartPoints,
            )

        _currentStats.value = optimisticReport
        val cacheKey = accountCacheKey(ListeningReportPeriod.Day, currentDate)
        cache[cacheKey] = optimisticReport
        cache[accountCacheKey(ListeningReportPeriod.Day, todayStr)] = optimisticReport
    }

    /**
     * 初始化持久化存储环境。
     */
    fun init(context: Context) {
        val appContext = context.applicationContext
        cacheDirectory = appContext.cacheDir.resolve("listening_stats_cache").apply { mkdirs() }
        annualReportPrefs = appContext.getSharedPreferences(ANNUAL_REPORT_PREFS_NAME, Context.MODE_PRIVATE)
        restoreCachedAnnualReportEntry()
    }

    private fun restoreCachedAnnualReportEntry() {
        val prefs = annualReportPrefs ?: return
        val resolved = defaultActiveAnnualReportEntry()
        if (resolved == null || resolved.isExpired()) {
            _annualReportEntry.value = null
            _isAnnualReportBannerDismissed.value = false
            return
        }
        val dismissedCid = prefs.getString(PREF_KEY_DISMISSED_CID, "").orEmpty()
        _annualReportEntry.value = resolved
        _isAnnualReportBannerDismissed.value = resolved.cid == dismissedCid
    }

    /**
     * 刷新官方年度听歌报告入口配置。
     */
    suspend fun refreshAnnualReportEntry(force: Boolean = false): AnnualReportEntry? {
        val now = System.currentTimeMillis()
        val cached = _annualReportEntry.value
        if (!force && annualReportFetchTimeMs > 0L && (now - annualReportFetchTimeMs) < ANNUAL_REPORT_TTL_MS) {
            if (cached != null && cached.isExpired(now)) {
                _annualReportEntry.value = null
                _isAnnualReportBannerDismissed.value = false
                return null
            }
            return cached
        }

        return when (val result = apiService.getAnnualReportEntry(fallbackYear = defaultAnnualReportYear())) {
            is AnnualReportConfigResult.Active -> {
                val entry =
                    if (result.entry.cid == BUILTIN_2026_ANNUAL_REPORT.cid) {
                        result.entry.copy(
                            url = BUILTIN_2026_ANNUAL_REPORT.url,
                            endTimeMs = BUILTIN_2026_ANNUAL_REPORT.endTimeMs,
                        )
                    } else {
                        result.entry
                    }
                annualReportFetchTimeMs = now
                if (!entry.isExpired(now)) {
                    val dismissedCid = annualReportPrefs?.getString(PREF_KEY_DISMISSED_CID, "").orEmpty()
                    _annualReportEntry.value = entry
                    _isAnnualReportBannerDismissed.value = entry.cid == dismissedCid
                    entry
                } else {
                    _annualReportEntry.value = null
                    _isAnnualReportBannerDismissed.value = false
                    null
                }
            }

            AnnualReportConfigResult.Offline -> {
                annualReportFetchTimeMs = now
                _annualReportEntry.value = null
                _isAnnualReportBannerDismissed.value = false
                null
            }

            AnnualReportConfigResult.Failed -> {
                cached?.takeUnless { it.isExpired(now) }
            }
        }
    }

    /**
     * 按活动 CId 关闭听歌足迹顶部的年度报告横幅。
     */
    fun dismissAnnualReportBanner(cid: String) {
        if (cid.isBlank()) return
        annualReportPrefs?.edit()?.putString(PREF_KEY_DISMISSED_CID, cid)?.apply()
        if (_annualReportEntry.value?.cid == cid) {
            _isAnnualReportBannerDismissed.value = true
        }
    }

    /**
     * 判断搜索词是否命中年度听歌报告快捷跳转关键词。
     */
    fun matchesAnnualReportKeyword(rawQuery: String): Boolean {
        val normalized = rawQuery.trim().replace(" ", "").lowercase()
        if (normalized.isEmpty()) return false
        val activeYear = _annualReportEntry.value?.reportYear?.takeIf { it.isNotBlank() } ?: defaultAnnualReportYear()
        return normalized in
            setOf(
                "年度报告",
                "年度听歌报告",
                "听歌报告",
                "年度总结",
                "qq音乐年度报告",
                "qq音乐年度听歌报告",
                "${activeYear}年度报告",
                "${activeYear}年度听歌报告",
                "${activeYear}听歌报告",
                "${activeYear}年度总结",
                "${activeYear}年年度报告",
                "${activeYear}年听歌报告",
            )
    }

    private fun defaultAnnualReportYear(): String {
        val today = LocalDate.now(zoneUtc8)
        return if (today.monthValue <= 3) {
            (today.year - 1).toString()
        } else {
            today.year.toString()
        }
    }

    /**
     * 切换统计周期（日/周/月/年）。
     */
    suspend fun setPeriod(period: ListeningReportPeriod) {
        if (_selectedPeriod.value == period) return
        _selectedPeriod.value = period
        _selectedDate.value = null
        loadStats(period, null)
    }

    /**
     * 切换选定日期。
     */
    suspend fun setDate(date: String?) {
        _selectedDate.value = date
        loadStats(_selectedPeriod.value, date)
    }

    /**
     * 刷新当前维度的统计数据。
     */
    suspend fun refresh(force: Boolean = true) {
        loadStats(_selectedPeriod.value, _selectedDate.value, force = force)
    }

    private fun isHistoricalPeriod(
        period: ListeningReportPeriod,
        date: String?,
    ): Boolean {
        if (date.isNullOrBlank()) return false
        val now = LocalDate.now(zoneUtc8)
        return when (period) {
            ListeningReportPeriod.Day -> {
                val todayStr = now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                date < todayStr
            }

            ListeningReportPeriod.Week -> {
                val currentMonday =
                    now.with(
                        java.time.temporal.TemporalAdjusters
                            .previousOrSame(java.time.DayOfWeek.MONDAY),
                    )
                val currentMondayStr = currentMonday.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                date < currentMondayStr
            }

            ListeningReportPeriod.Month -> {
                val currentMonthStr = now.format(DateTimeFormatter.ofPattern("yyyyMM"))
                date < currentMonthStr
            }

            ListeningReportPeriod.Year -> {
                val currentYearStr = now.year.toString()
                date < currentYearStr
            }
        }
    }

    private fun loadFromDisk(cacheKey: String): ListeningReportData? {
        val dir = cacheDirectory ?: return null
        val file = File(dir, "$cacheKey.json")
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val content = file.readText(Charsets.UTF_8)
            json.decodeFromString<ListeningReportData>(content)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveToDisk(
        cacheKey: String,
        report: ListeningReportData,
    ) {
        val dir = cacheDirectory ?: return
        try {
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "$cacheKey.json")
            val content = json.encodeToString(ListeningReportData.serializer(), report)
            JsonCacheFileHelper.writeTextAtomically(file, content, "ListeningStatsManager")
        } catch (e: Exception) {
            ApiLogger.w("ListeningStatsManager", "Failed to cache listening report to disk: $cacheKey", e)
        }
    }

    private suspend fun loadStats(
        period: ListeningReportPeriod,
        date: String?,
        force: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) {
            _currentStats.value = null
            return@withContext
        }

        val accountUin = UserSession.profile.uin
        val cacheKey = accountCacheKey(period, date)
        val isHistorical = isHistoricalPeriod(period, date)

        if (!force) {
            val memoryCached = cache[cacheKey]
            if (memoryCached != null) {
                if (isHistorical) {
                    _currentStats.value = memoryCached
                    return@withContext
                } else {
                    val lastFetch = fetchTimeMap[cacheKey] ?: 0L
                    if (System.currentTimeMillis() - lastFetch < RECENT_DATA_TTL_MS) {
                        _currentStats.value = memoryCached
                        return@withContext
                    }
                }
            } else if (isHistorical) {
                val diskCached = loadFromDisk(cacheKey)
                if (diskCached != null) {
                    cache[cacheKey] = diskCached
                    _currentStats.value = diskCached
                    return@withContext
                }
            }
        }

        _isLoading.value = true
        try {
            val rawReport = apiService.getListeningRecordReport(period = period, date = date)
            if (!UserSession.isLoggedIn || UserSession.profile.uin != accountUin) return@withContext

            val knownDates = fullAvailableDatesByPeriod[period].orEmpty()
            val mergedAvailableDates =
                (rawReport.availableDates + knownDates)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sortedDescending()
            if (mergedAvailableDates.isNotEmpty()) {
                fullAvailableDatesByPeriod[period] = mergedAvailableDates
            }

            val baselinePoints = fullChartPointsByPeriod[period].orEmpty()
            val currentPointsMap = rawReport.chartPoints.associateBy { it.slot }
            val baselinePointsMap = baselinePoints.associateBy { it.slot }
            val allSlots =
                (currentPointsMap.keys + baselinePointsMap.keys)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sorted()

            val mergedPoints =
                if (allSlots.isNotEmpty()) {
                    allSlots.mapNotNull { slot ->
                        currentPointsMap[slot] ?: baselinePointsMap[slot]
                    }
                } else {
                    rawReport.chartPoints
                }

            if (mergedPoints.isNotEmpty()) {
                fullChartPointsByPeriod[period] = mergedPoints
            }

            val now = LocalDate.now(zoneUtc8)
            val todayStr = now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
            val isTodayDayView = period == ListeningReportPeriod.Day && (date == null || date == todayStr)

            val report =
                if (isTodayDayView) {
                    val fetchTime = System.currentTimeMillis()
                    todayBaselineFetchTimeMs = fetchTime
                    todayCloudBaselineReport = rawReport

                    // 过滤出在此次拉取后发生的未确认增量
                    val uncommittedDeltas = localDeltas.filter { it.dateKey == todayStr && it.timestampMs > fetchTime }
                    val uncommittedSec = uncommittedDeltas.sumOf { it.playSec }
                    val uncommittedCnt = uncommittedDeltas.size

                    // 取当前累积值与已有统计值的较大值，维持单调递增
                    val previousSec = _currentStats.value?.takeIf { it.period == ListeningReportPeriod.Day && it.dateKey == todayStr }?.listenTimeSec ?: 0L
                    val finalSec = maxOf(rawReport.listenTimeSec + uncommittedSec, previousSec)
                    val previousCnt = _currentStats.value?.takeIf { it.period == ListeningReportPeriod.Day && it.dateKey == todayStr }?.listenCnt ?: 0
                    val finalCnt = maxOf(rawReport.listenCnt + uncommittedCnt, previousCnt)

                    rawReport.copy(
                        availableDates = if (mergedAvailableDates.isNotEmpty()) mergedAvailableDates else rawReport.availableDates,
                        chartPoints = if (mergedPoints.isNotEmpty()) mergedPoints else rawReport.chartPoints,
                        listenTimeSec = finalSec,
                        listenCnt = finalCnt,
                    )
                } else {
                    rawReport.copy(
                        availableDates = if (mergedAvailableDates.isNotEmpty()) mergedAvailableDates else rawReport.availableDates,
                        chartPoints = if (mergedPoints.isNotEmpty()) mergedPoints else rawReport.chartPoints,
                    )
                }

            cache[cacheKey] = report
            fetchTimeMap[cacheKey] = System.currentTimeMillis()
            if (isHistorical) {
                saveToDisk(cacheKey, report)
            }

            _currentStats.value = report
            if (date == null && report.dateKey.isNotBlank()) {
                _selectedDate.value = report.dateKey
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            android.util.Log.w("ListeningStatsManager", "Failed to load listening stats: period=$period, date=$date", e)
        } finally {
            _isLoading.value = false
        }
    }

    fun clearMemoryCache() {
        cache.clear()
        fetchTimeMap.clear()
        calendarCache.clear()
        calendarFetchTimeMap.clear()
        inFlightCalendarMonths.clear()
    }

    init {
        MemoryCacheRegistry.register("ListeningStatsManager", onClear = { clearMemoryCache() })
    }

    /**
     * 清理内存与本地持久化缓存。
     */
    fun clearCache() {
        cache.clear()
        fetchTimeMap.clear()
        calendarCache.clear()
        calendarFetchTimeMap.clear()
        continuousDaysFetchTimeMs = 0L
        fullAvailableDatesByPeriod.clear()
        fullChartPointsByPeriod.clear()
        localDeltas.clear()
        todayBaselineFetchTimeMs = 0L
        todayCloudBaselineReport = null
        _currentStats.value = null
        _continuousDays.value = null
        _calendarMonths.value = emptyMap()
        _loadingCalendarMonths.value = emptySet()
        inFlightCalendarMonths.clear()
        try {
            cacheDirectory?.listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            ApiLogger.w("ListeningStatsManager", "Failed to clear disk cache", e)
        }
    }

    /**
     * 获取最近 12 个月的可用月份列表（降序，格式 `YYYYMM`）。
     */
    fun getAvailableCalendarMonths(): List<String> {
        val now = LocalDate.now(zoneUtc8).withDayOfMonth(1)
        val formatter = DateTimeFormatter.ofPattern("yyyyMM")
        return (0 until 12).map { offset ->
            now.minusMonths(offset.toLong()).format(formatter)
        }
    }

    /**
     * 加载指定月份的听歌日历数据、连续听歌天数，预加载相邻月份，并同步加载该月的听歌排行。
     */
    suspend fun loadCalendar(
        month: String = _selectedCalendarMonth.value,
        force: Boolean = false,
    ) {
        val targetMonth = month.ifBlank { currentYearMonthStr() }
        _selectedCalendarMonth.value = targetMonth
        _selectedPeriod.value = ListeningReportPeriod.Month
        _selectedDate.value = targetMonth

        if (UserSession.profile.uin.isBlank()) return

        val nowMs = System.currentTimeMillis()
        _isLoading.value = true
        try {
            if (force || _continuousDays.value == null || (nowMs - continuousDaysFetchTimeMs) >= RECENT_DATA_TTL_MS) {
                apiService.getListeningContinuousDays()?.let { days ->
                    _continuousDays.value = days
                    continuousDaysFetchTimeMs = System.currentTimeMillis()
                }
            }

            ensureCalendarMonthLoaded(targetMonth, force = force)
            prefetchAdjacentCalendarMonths(targetMonth)
            loadStats(ListeningReportPeriod.Month, targetMonth, force = force)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("ListeningStatsManager", "Failed to load listening calendar: month=$targetMonth", e)
        } finally {
            _isLoading.value = false
        }
    }

    private suspend fun ensureCalendarMonthLoaded(
        month: String,
        force: Boolean,
    ) = withContext(Dispatchers.IO) {
        val requestUin = UserSession.profile.uin
        if (!UserSession.isLoggedIn || requestUin.isBlank()) return@withContext
        val cacheKey = calendarCacheKey(month)
        val isHistorical = month < currentYearMonthStr()
        val nowMs = System.currentTimeMillis()

        if (!force) {
            val memCached = calendarCache[cacheKey]
            val lastFetch = calendarFetchTimeMap[cacheKey] ?: 0L
            if (memCached != null && (isHistorical || (nowMs - lastFetch) < RECENT_DATA_TTL_MS)) {
                _calendarMonths.update { it + (month to memCached) }
                return@withContext
            }

            if (isHistorical) {
                val diskCached = loadCalendarFromDisk(cacheKey)
                if (diskCached != null) {
                    if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) return@withContext
                    calendarCache[cacheKey] = diskCached
                    calendarFetchTimeMap[cacheKey] = nowMs
                    _calendarMonths.update { it + (month to diskCached) }
                    return@withContext
                }
            }
        }

        if (!force && !inFlightCalendarMonths.add(cacheKey)) {
            return@withContext
        }
        if (force) {
            inFlightCalendarMonths.add(cacheKey)
        }

        _loadingCalendarMonths.update { it + month }
        try {
            apiService.getListeningCalendarDetail(month)?.let { cal ->
                if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) return@let
                calendarCache[cacheKey] = cal
                calendarFetchTimeMap[cacheKey] = System.currentTimeMillis()
                if (isHistorical) {
                    saveCalendarToDisk(cacheKey, cal)
                }
                _calendarMonths.update { it + (month to cal) }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("ListeningStatsManager", "Failed to fetch calendar month=$month", e)
        } finally {
            inFlightCalendarMonths.remove(cacheKey)
            _loadingCalendarMonths.update { it - month }
        }
    }

    private fun prefetchAdjacentCalendarMonths(centerMonth: String) {
        val months = getAvailableCalendarMonths()
        val idx = months.indexOf(centerMonth)
        if (idx < 0) return

        val neighbors =
            buildList {
                if (idx + 1 < months.size) add(months[idx + 1])
                if (idx - 1 >= 0) add(months[idx - 1])
            }
        neighbors.forEach { neighbor ->
            calendarPrefetchScope.launch {
                ensureCalendarMonthLoaded(neighbor, force = false)
            }
        }
    }

    private fun calendarCacheKey(month: String): String = "${accountPrefix()}_cal_$month"

    private fun loadCalendarFromDisk(cacheKey: String): ListeningCalendarMonth? {
        val dir = cacheDirectory ?: return null
        val file = File(dir, "$cacheKey.json")
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val content = file.readText(Charsets.UTF_8)
            json.decodeFromString<ListeningCalendarMonth>(content)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveCalendarToDisk(
        cacheKey: String,
        calendar: ListeningCalendarMonth,
    ) {
        val dir = cacheDirectory ?: return
        try {
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "$cacheKey.json")
            val content = json.encodeToString(ListeningCalendarMonth.serializer(), calendar)
            JsonCacheFileHelper.writeTextAtomically(file, content, "ListeningStatsManager")
        } catch (e: Exception) {
            ApiLogger.w("ListeningStatsManager", "Failed to cache listening calendar to disk: $cacheKey", e)
        }
    }

    private fun currentYearMonthStr(): String = LocalDate.now(zoneUtc8).format(DateTimeFormatter.ofPattern("yyyyMM"))

    private fun accountPrefix(): String =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(UserSession.profile.uin.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
