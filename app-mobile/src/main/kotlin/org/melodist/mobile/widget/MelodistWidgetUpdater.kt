package org.melodist.mobile.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.melodist.data.AppSettingsManager
import org.melodist.mobile.MainActivity
import org.melodist.mobile.R
import org.melodist.mobile.ui.player.components.PlayerMonetCacheManager
import org.melodist.mobile.ui.player.components.PlayerMonetColors
import org.melodist.mobile.ui.player.components.resolveMonetColors
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import kotlin.math.roundToInt

private data class WidgetSizeSpec(
    val layoutId: Int,
    val coverDp: Float,
    val titleSp: Float,
    val artistSp: Float,
    val lyricScale: Float,
    val lyricMaxLines: Int,
)

private data class WidgetSystemTheme(
    val cardBgColor: Int,
    val playBtnBgColor: Int,
    val playBtnIconColor: Int,
    val primaryTextColor: Int,
    val secondaryTextColor: Int,
)

private data class CachedWidgetArtwork(
    val roundedCover: Bitmap,
    val acrylicSource: Bitmap,
    @Volatile var lightAcrylic: Bitmap? = null,
    @Volatile var darkAcrylic: Bitmap? = null,
)

/**
 * 负责监听播放状态并异步刷新桌面/智慧桌面音乐小组件。
 */
object MelodistWidgetUpdater {
    private const val TAG = "MelodistWidgetUpdater"
    private const val COVER_LOAD_SIZE_PX = 500
    private const val COVER_WIDGET_PX = 300
    private const val COVER_CORNER_DP = 8f
    private const val PLAY_ICON_LUMINANCE_THRESHOLD = 0.45
    private const val REQ_CODE_PREV = 2
    private const val REQ_CODE_PLAY_PAUSE = 3
    private const val REQ_CODE_NEXT = 4
    private const val COMPACT_HEIGHT_THRESHOLD_DP = 105
    private const val EXPANDED_HEIGHT_THRESHOLD_DP = 175
    private const val DEFAULT_WIDGET_HEIGHT_DP = 120
    private const val EXPANDED_BASE_HEIGHT_DP = 180f
    private const val EXPANDED_HEIGHT_SPAN_DP = 140f
    private const val EXPANDED_BASE_COVER_DP = 82f
    private const val EXPANDED_EXTRA_COVER_DP = 62f
    private const val EXPANDED_BASE_TITLE_SP = 15.5f
    private const val EXPANDED_EXTRA_TITLE_SP = 4f
    private const val EXPANDED_BASE_ARTIST_SP = 12.5f
    private const val EXPANDED_EXTRA_ARTIST_SP = 3f
    private const val EXPANDED_BASE_LYRIC_SCALE = 0.94f
    private const val EXPANDED_EXTRA_LYRIC_SCALE = 0.42f
    private const val EXPANDED_DEFAULT_MAX_LINES = 2
    private const val WIDGET_LYRIC_SECONDARY_ALPHA = 215
    private const val ACRYLIC_DARK_BORDER_RGB = 0xFFFFFFFF.toInt()
    private const val ACRYLIC_LIGHT_BORDER_RGB = 0xFF1A1922.toInt()
    private const val ACRYLIC_DARK_BORDER_ALPHA = 56
    private const val ACRYLIC_LIGHT_BORDER_ALPHA = 36
    private const val ACRYLIC_DARK_PRIMARY_TEXT = 0xFFF6F6FA.toInt()
    private const val ACRYLIC_DARK_SECONDARY_TEXT = 0xB8FFFFFF.toInt()
    private const val ACRYLIC_LIGHT_PRIMARY_TEXT = 0xFF1A1922.toInt()
    private const val ACRYLIC_LIGHT_SECONDARY_TEXT = 0xFF524F5E.toInt()
    private const val PROGRESS_MAX = 1000
    private const val PROGRESS_UPDATE_STEP = 5
    private const val PROGRESS_TRACK_ALPHA = 56
    private const val ARTWORK_CACHE_CAPACITY = 6

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val artworkCache =
        object : LinkedHashMap<String, CachedWidgetArtwork>(ARTWORK_CACHE_CAPACITY, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedWidgetArtwork>?): Boolean = size > ARTWORK_CACHE_CAPACITY
        }

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedSongMid: String? = null

    @Volatile
    private var cachedCoverUrl: String? = null

    @Volatile
    private var cachedCoverBitmap: Bitmap? = null

    @Volatile
    private var cachedAcrylicSourceUrl: String? = null

    @Volatile
    private var cachedAcrylicSourceBitmap: Bitmap? = null

    @Volatile
    private var cachedAcrylicKey: String? = null

    @Volatile
    private var cachedAcrylicBitmap: Bitmap? = null

    @Volatile
    private var cachedMonetColors: PlayerMonetColors? = null

    @Volatile
    private var lastWidgetLyricKey: String? = null

    @Volatile
    private var lastWidgetProgressKey: String? = null

    @Volatile
    private var cachedStandardWidgetPresent: Boolean = false

    @Volatile
    private var lastStandardWidgetCheckElapsedMs: Long = 0L

    @Volatile
    private var cachedOriginWidgetInstalled: Boolean = false

    @Volatile
    private var lastOriginWidgetCheckElapsedMs: Long = 0L

    private const val STANDARD_WIDGET_CACHE_TTL_MS = 10_000L
    private const val ORIGIN_WIDGET_CACHE_TTL_MS = 30_000L

    private var coverLoadJob: Job? = null

    fun invalidateWidgetPresenceCache() {
        lastStandardWidgetCheckElapsedMs = 0L
        lastOriginWidgetCheckElapsedMs = 0L
    }

    private fun hasStandardWidgetCached(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastStandardWidgetCheckElapsedMs > 0L && now - lastStandardWidgetCheckElapsedMs < STANDARD_WIDGET_CACHE_TTL_MS) {
            return cachedStandardWidgetPresent
        }
        val manager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, MelodistWidgetProvider::class.java)
        val present = manager.getAppWidgetIds(provider).isNotEmpty()
        cachedStandardWidgetPresent = present
        lastStandardWidgetCheckElapsedMs = now
        return present
    }

    private fun isOriginWidgetInstalledCached(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastOriginWidgetCheckElapsedMs > 0L && now - lastOriginWidgetCheckElapsedMs < ORIGIN_WIDGET_CACHE_TTL_MS) {
            return cachedOriginWidgetInstalled
        }
        val installed = isOriginWidgetInstalled(context)
        cachedOriginWidgetInstalled = installed
        lastOriginWidgetCheckElapsedMs = now
        return installed
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val appContext = context.applicationContext
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        scope.launch {
            combine(
                PlaybackManager.currentSong,
                PlaybackManager.isPlaying,
            ) { _, _ -> Unit }
                .collect {
                    lastWidgetLyricKey = null
                    lastWidgetProgressKey = null
                    updateAllWidgetsInternal(appContext)
                }
        }
        scope.launch {
            combine(
                PlaybackManager.lyrics,
                PlaybackManager.currentPositionMs
                    .map { pos -> if (pos <= 0L) 0L else (pos / 250L) * 250L }
                    .distinctUntilChanged(),
                PlaybackManager.currentLyricOffsetMs,
                AppSettingsManager.settings
                    .map { it.showBilingualLyrics to it.islandLyricTransOnly }
                    .distinctUntilChanged(),
            ) { lyrics, positionMs, offsetMs, flags ->
                if (powerManager?.isInteractive == false) {
                    return@combine
                }
                val hasStandardWidget = hasStandardWidgetCached(appContext)
                val hasOriginWidget = isOriginWidgetInstalledCached(appContext)
                if (!hasStandardWidget && !hasOriginWidget) {
                    return@combine
                }
                val songMid =
                    PlaybackManager.currentSong.value
                        ?.songMid
                        .orEmpty()

                val manager = AppWidgetManager.getInstance(appContext)
                val provider = ComponentName(appContext, MelodistWidgetProvider::class.java)
                val allWidgetIds = if (hasStandardWidget) manager.getAppWidgetIds(provider) else IntArray(0)
                if (allWidgetIds.isEmpty()) {
                    cachedStandardWidgetPresent = false
                    lastStandardWidgetCheckElapsedMs = SystemClock.elapsedRealtime()
                    if (!hasOriginWidget) {
                        return@combine
                    }
                }
                val expandedIds = findWidgetIdsByLayout(manager, allWidgetIds, R.layout.widget_melodist_player_expanded)
                val idsToUpdate = LinkedHashSet<Int>()

                if (expandedIds.isNotEmpty() || hasOriginWidget) {
                    val display =
                        resolveExpandedWidgetLyrics(
                            lyrics = lyrics,
                            positionMs = positionMs,
                            offsetMs = offsetMs,
                            showBilingualLyrics = flags.first,
                            translationOnly = flags.second,
                        )
                    val lyricKey = "$songMid|${display.primary}|${display.secondary}"
                    if (lyricKey != lastWidgetLyricKey) {
                        lastWidgetLyricKey = lyricKey
                        if (expandedIds.isNotEmpty()) {
                            idsToUpdate.addAll(expandedIds.toList())
                        }
                        if (hasOriginWidget && PlaybackManager.currentSong.value != null) {
                            pushOriginWidgetLyrics(appContext, display)
                        }
                    }
                }

                val durationMs = PlaybackManager.durationMs.value
                val progress = computeProgressValue(positionMs, durationMs)
                val progressBucket = progress / PROGRESS_UPDATE_STEP
                val trackSeconds = expandedIds.isNotEmpty() || hasOriginWidget
                val posSec = (positionMs / MILLIS_PER_SECOND).coerceAtLeast(0L)
                val durSec = (durationMs / MILLIS_PER_SECOND).coerceAtLeast(0L)
                val progressKey =
                    if (trackSeconds) {
                        "$songMid|$progressBucket|$posSec|$durSec"
                    } else {
                        "$songMid|$progressBucket"
                    }
                if (progressKey != lastWidgetProgressKey) {
                    lastWidgetProgressKey = progressKey
                    idsToUpdate.addAll(allWidgetIds.toList())
                    if (hasOriginWidget) {
                        pushOriginWidgetProgress(appContext, progress, positionMs, durationMs)
                    }
                }

                if (idsToUpdate.isNotEmpty() && coverLoadJob?.isActive != true) {
                    updateAllWidgetsInternal(appContext, idsToUpdate.toIntArray())
                }
            }.collect {}
        }
    }

    private fun findWidgetIdsByLayout(
        manager: AppWidgetManager,
        widgetIds: IntArray,
        targetLayoutId: Int,
    ): IntArray {
        if (widgetIds.isEmpty()) return IntArray(0)
        return widgetIds
            .filter { id ->
                resolveLayoutId(manager.getAppWidgetOptions(id)) == targetLayoutId
            }.toIntArray()
    }

    private fun resolveLayoutId(options: Bundle): Int = resolveWidgetSizeSpec(options).layoutId

    private fun resolveWidgetSizeSpec(options: Bundle): WidgetSizeSpec {
        val minHeightDp =
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, DEFAULT_WIDGET_HEIGHT_DP)
        val maxHeightDp =
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minHeightDp)
        val layoutId =
            when {
                minHeightDp in 1 until COMPACT_HEIGHT_THRESHOLD_DP -> R.layout.widget_melodist_player_compact
                maxHeightDp >= EXPANDED_HEIGHT_THRESHOLD_DP -> R.layout.widget_melodist_player_expanded
                else -> R.layout.widget_melodist_player
            }
        val effectiveHeightDp = maxOf(minHeightDp, maxHeightDp)
        val scale =
            if (layoutId == R.layout.widget_melodist_player_expanded) {
                ((effectiveHeightDp - EXPANDED_BASE_HEIGHT_DP) / EXPANDED_HEIGHT_SPAN_DP).coerceIn(0f, 1f)
            } else {
                0f
            }
        return WidgetSizeSpec(
            layoutId = layoutId,
            coverDp = EXPANDED_BASE_COVER_DP + EXPANDED_EXTRA_COVER_DP * scale,
            titleSp = EXPANDED_BASE_TITLE_SP + EXPANDED_EXTRA_TITLE_SP * scale,
            artistSp = EXPANDED_BASE_ARTIST_SP + EXPANDED_EXTRA_ARTIST_SP * scale,
            lyricScale = EXPANDED_BASE_LYRIC_SCALE + EXPANDED_EXTRA_LYRIC_SCALE * scale,
            lyricMaxLines = EXPANDED_DEFAULT_MAX_LINES,
        )
    }

    private fun computeProgressValue(
        positionMs: Long,
        durationMs: Long,
    ): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs.toDouble() / durationMs.toDouble()) * PROGRESS_MAX)
            .roundToInt()
            .coerceIn(0, PROGRESS_MAX)
    }

    fun updateAllWidgets(
        context: Context,
        appWidgetIds: IntArray? = null,
    ) {
        val appContext = context.applicationContext
        val idsCopy = appWidgetIds?.copyOf()
        scope.launch {
            updateAllWidgetsInternal(appContext, idsCopy)
        }
    }

    private fun updateAllWidgetsInternal(
        appContext: Context,
        appWidgetIds: IntArray? = null,
    ) {
        val manager = AppWidgetManager.getInstance(appContext)
        val provider = ComponentName(appContext, MelodistWidgetProvider::class.java)
        val targetIds = appWidgetIds ?: manager.getAppWidgetIds(provider)
        val hasOriginWidget = isOriginWidgetInstalledCached(appContext)
        val now = SystemClock.elapsedRealtime()
        if (appWidgetIds == null) {
            cachedStandardWidgetPresent = targetIds.isNotEmpty()
            lastStandardWidgetCheckElapsedMs = now
        } else if (targetIds.isNotEmpty()) {
            cachedStandardWidgetPresent = true
            lastStandardWidgetCheckElapsedMs = now
        }
        if (targetIds.isEmpty() && !hasOriginWidget) return

        val currentSong = PlaybackManager.currentSong.value
        val songMid = currentSong?.songMid
        val coverUrl = currentSong?.thumbnailCoverUrl?.takeIf { it.isNotBlank() }

        val cachedArtwork = coverUrl?.let { getValidArtworkEntry(it) }
        val preloadedCover =
            cachedArtwork?.roundedCover
                ?: if (coverUrl != null && coverUrl == cachedCoverUrl) cachedCoverBitmap else null
        val preloadedAcrylic =
            peekCachedAcrylicFromEntry(appContext, cachedArtwork)
                ?: getCachedAcrylicBitmap(appContext, coverUrl)
        val preloadedMonet =
            currentSong?.let { PlayerMonetCacheManager.get(it.songMid) }
                ?: if (songMid != null && songMid == cachedSongMid) cachedMonetColors else null

        val needCoverLoad = coverUrl != null && (coverUrl != cachedCoverUrl || coverUrl != cachedAcrylicSourceUrl)
        val needAcrylicRender = coverUrl != null && preloadedAcrylic == null
        val needMonetLoad = currentSong != null && preloadedMonet == null
        val deferInitialPushForArtwork =
            appWidgetIds == null &&
                coverUrl != null &&
                (needCoverLoad || needAcrylicRender || needMonetLoad)

        val theme = resolveSystemTheme(appContext, preloadedMonet)
        if (!deferInitialPushForArtwork) {
            if (targetIds.isNotEmpty()) {
                pushRemoteViews(appContext, manager, targetIds, preloadedCover, preloadedAcrylic, theme)
            }
            if (hasOriginWidget && appWidgetIds == null) {
                pushOriginWidgetState(appContext, currentSong, preloadedCover, theme)
            }
        }

        if (needCoverLoad || needAcrylicRender || needMonetLoad) {
            loadCoverAndMonetRefresh(appContext, currentSong, coverUrl)
        } else {
            if (coverUrl == null) {
                coverLoadJob?.cancel()
                cachedSongMid = songMid
                cachedCoverUrl = null
                cachedCoverBitmap = null
                cachedAcrylicSourceUrl = null
                cachedAcrylicSourceBitmap = null
                cachedAcrylicKey = null
                cachedAcrylicBitmap = null
                cachedMonetColors = preloadedMonet
            }
            if (appWidgetIds == null) {
                scope.launch(Dispatchers.IO) {
                    prefetchNextSongArtwork(appContext)
                }
            }
        }
    }

    private fun loadCoverAndMonetRefresh(
        appContext: Context,
        song: Song?,
        coverUrl: String?,
    ) {
        coverLoadJob?.cancel()
        coverLoadJob =
            scope.launch(Dispatchers.IO) {
                try {
                    val loaded = loadAndCacheArtwork(appContext, song, coverUrl)
                    val roundedCover = loaded.roundedCover
                    val acrylicSource = loaded.acrylicSource
                    val monetColors = loaded.monetColors

                    cachedSongMid = song?.songMid
                    cachedCoverUrl = coverUrl
                    cachedCoverBitmap = roundedCover
                    cachedAcrylicSourceUrl = coverUrl
                    cachedAcrylicSourceBitmap = acrylicSource
                    cachedMonetColors = monetColors

                    val acrylicBitmap =
                        loaded.acrylicBitmap ?: resolveCachedAcrylicBitmap(appContext, coverUrl)
                    val theme = resolveSystemTheme(appContext, monetColors)
                    val manager = AppWidgetManager.getInstance(appContext)
                    val provider = ComponentName(appContext, MelodistWidgetProvider::class.java)
                    val ids = manager.getAppWidgetIds(provider)
                    if (ids.isNotEmpty()) {
                        pushRemoteViews(appContext, manager, ids, roundedCover, acrylicBitmap, theme)
                    }
                    if (isOriginWidgetInstalled(appContext)) {
                        pushOriginWidgetState(appContext, song, roundedCover, theme)
                    }
                    prefetchNextSongArtwork(appContext)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load widget cover/monet: $coverUrl", e)
                    val fallbackTheme = resolveSystemTheme(appContext, null)
                    val manager = AppWidgetManager.getInstance(appContext)
                    val provider = ComponentName(appContext, MelodistWidgetProvider::class.java)
                    val ids = manager.getAppWidgetIds(provider)
                    if (ids.isNotEmpty()) {
                        pushRemoteViews(appContext, manager, ids, null, null, fallbackTheme)
                    }
                    if (isOriginWidgetInstalled(appContext)) {
                        pushOriginWidgetState(appContext, song, null, fallbackTheme)
                    }
                }
            }
    }

    private data class LoadedArtworkResult(
        val roundedCover: Bitmap?,
        val acrylicSource: Bitmap?,
        val acrylicBitmap: Bitmap?,
        val monetColors: PlayerMonetColors?,
    )

    private suspend fun loadAndCacheArtwork(
        appContext: Context,
        song: Song?,
        coverUrl: String?,
    ): LoadedArtworkResult {
        val existingEntry = coverUrl?.let { getValidArtworkEntry(it) }
        var roundedCover: Bitmap? =
            existingEntry?.roundedCover
                ?: if (coverUrl != null && coverUrl == cachedCoverUrl) cachedCoverBitmap else null
        var acrylicSource: Bitmap? =
            existingEntry?.acrylicSource
                ?: if (coverUrl != null && coverUrl == cachedAcrylicSourceUrl) cachedAcrylicSourceBitmap else null
        var monetColors: PlayerMonetColors? =
            song?.let { PlayerMonetCacheManager.get(it.songMid) }

        if (coverUrl != null && (roundedCover == null || acrylicSource == null || monetColors == null)) {
            val request =
                ImageRequest
                    .Builder(appContext)
                    .data(coverUrl)
                    .size(COVER_LOAD_SIZE_PX, COVER_LOAD_SIZE_PX)
                    .precision(Precision.INEXACT)
                    .allowHardware(false)
                    .build()
            val result = SingletonImageLoader.get(appContext).execute(request)
            if (result is SuccessResult) {
                val rawBitmap = result.image.toBitmap()
                val cornerPx = COVER_CORNER_DP * appContext.resources.displayMetrics.density
                if (roundedCover == null) {
                    roundedCover =
                        createRoundedCenterCropBitmap(
                            source = rawBitmap,
                            targetSize = COVER_WIDGET_PX,
                            cornerRadiusPx = cornerPx,
                        )
                }
                if (acrylicSource == null) {
                    acrylicSource = createAcrylicSourceBitmap(rawBitmap)
                }
                if (monetColors == null) {
                    monetColors = resolveMonetColors(Palette.from(rawBitmap).generate())
                    if (song != null && song.songMid.isNotBlank()) {
                        PlayerMonetCacheManager.put(song.songMid, monetColors)
                    }
                }
            }
        }

        if (monetColors == null && song != null) {
            monetColors = PlayerMonetCacheManager.extractAndCache(appContext, song)
        }

        val entry =
            if (coverUrl != null && roundedCover != null && acrylicSource != null) {
                val created =
                    existingEntry ?: CachedWidgetArtwork(
                        roundedCover = roundedCover,
                        acrylicSource = acrylicSource,
                    )
                synchronized(artworkCache) {
                    artworkCache[coverUrl] = created
                }
                created
            } else {
                null
            }
        val acrylicBitmap = resolveCachedAcrylicFromEntry(appContext, entry)
        return LoadedArtworkResult(
            roundedCover = roundedCover,
            acrylicSource = acrylicSource,
            acrylicBitmap = acrylicBitmap,
            monetColors = monetColors,
        )
    }

    private suspend fun prefetchNextSongArtwork(appContext: Context) {
        val nextSong = PlaybackManager.getNextSong() ?: return
        val nextCoverUrl = nextSong.thumbnailCoverUrl.takeIf { it.isNotBlank() } ?: return
        val existing = getValidArtworkEntry(nextCoverUrl)
        val hasMonet = PlayerMonetCacheManager.get(nextSong.songMid) != null
        val isNight = isNightMode(appContext)
        val hasAcrylic =
            existing != null &&
                (if (isNight) existing.darkAcrylic else existing.lightAcrylic)
                    ?.let { !it.isRecycled } == true
        if (existing != null && hasMonet && hasAcrylic) return
        runCatching {
            loadAndCacheArtwork(appContext, nextSong, nextCoverUrl)
        }.onFailure { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            Log.d(TAG, "Prefetch next widget artwork skipped: $nextCoverUrl", error)
        }
    }

    private fun getValidArtworkEntry(coverUrl: String): CachedWidgetArtwork? =
        synchronized(artworkCache) {
            val entry = artworkCache[coverUrl] ?: return@synchronized null
            if (entry.roundedCover.isRecycled || entry.acrylicSource.isRecycled) {
                artworkCache.remove(coverUrl)
                return@synchronized null
            }
            entry
        }

    private fun peekCachedAcrylicFromEntry(
        context: Context,
        entry: CachedWidgetArtwork?,
    ): Bitmap? {
        if (entry == null || entry.acrylicSource.isRecycled) return null
        val existing = if (isNightMode(context)) entry.darkAcrylic else entry.lightAcrylic
        return existing?.takeIf { !it.isRecycled }
    }

    private fun resolveCachedAcrylicFromEntry(
        context: Context,
        entry: CachedWidgetArtwork?,
    ): Bitmap? {
        if (entry == null || entry.acrylicSource.isRecycled) return null
        val isNight = isNightMode(context)
        val existing = if (isNight) entry.darkAcrylic else entry.lightAcrylic
        if (existing != null && !existing.isRecycled) {
            return existing
        }
        val created = createAcrylicBackgroundBitmap(entry.acrylicSource, isNight)
        if (isNight) {
            entry.darkAcrylic = created
        } else {
            entry.lightAcrylic = created
        }
        return created
    }

    private fun resolveSystemTheme(
        context: Context,
        monetColors: PlayerMonetColors?,
    ): WidgetSystemTheme {
        val isNight =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        val dynamicPlayBg = monetColors?.getAccentColor(isNight)?.toArgb()
        val dynamicPlayIcon =
            dynamicPlayBg?.let { bgColor ->
                if (ColorUtils.calculateLuminance(bgColor) < PLAY_ICON_LUMINANCE_THRESHOLD) {
                    0xFFFFFFFF.toInt()
                } else {
                    0xFF1C1B1F.toInt()
                }
            }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return if (isNight) {
                WidgetSystemTheme(
                    cardBgColor = context.getColor(android.R.color.system_neutral1_900),
                    playBtnBgColor = dynamicPlayBg ?: context.getColor(android.R.color.system_accent1_400),
                    playBtnIconColor = dynamicPlayIcon ?: 0xFFFFFFFF.toInt(),
                    primaryTextColor = context.getColor(android.R.color.system_neutral1_50),
                    secondaryTextColor = context.getColor(android.R.color.system_neutral2_300),
                )
            } else {
                WidgetSystemTheme(
                    cardBgColor = context.getColor(android.R.color.system_accent1_50),
                    playBtnBgColor = dynamicPlayBg ?: context.getColor(android.R.color.system_accent1_500),
                    playBtnIconColor = dynamicPlayIcon ?: 0xFFFFFFFF.toInt(),
                    primaryTextColor = context.getColor(android.R.color.system_neutral1_900),
                    secondaryTextColor = context.getColor(android.R.color.system_neutral2_600),
                )
            }
        }

        return if (isNight) {
            WidgetSystemTheme(
                cardBgColor = 0xFF1E1F26.toInt(),
                playBtnBgColor = dynamicPlayBg ?: 0xFFDE5D83.toInt(),
                playBtnIconColor = dynamicPlayIcon ?: 0xFFFFFFFF.toInt(),
                primaryTextColor = 0xFFF4F3FA.toInt(),
                secondaryTextColor = 0xFFB0ADC0.toInt(),
            )
        } else {
            WidgetSystemTheme(
                cardBgColor = 0xFFEDEAF8.toInt(),
                playBtnBgColor = dynamicPlayBg ?: 0xFFDE5D83.toInt(),
                playBtnIconColor = dynamicPlayIcon ?: 0xFFFFFFFF.toInt(),
                primaryTextColor = 0xFF1C1B24.toInt(),
                secondaryTextColor = 0xFF605D6C.toInt(),
            )
        }
    }

    private fun pushRemoteViews(
        context: Context,
        manager: AppWidgetManager,
        appWidgetIds: IntArray,
        coverBitmap: Bitmap?,
        acrylicBitmap: Bitmap?,
        theme: WidgetSystemTheme,
    ) {
        for (appWidgetId in appWidgetIds) {
            val options = manager.getAppWidgetOptions(appWidgetId)
            val sizeSpec = resolveWidgetSizeSpec(options)
            val views = buildRemoteViews(context, sizeSpec, coverBitmap, acrylicBitmap, theme)
            manager.updateAppWidget(appWidgetId, views)
        }
    }

    private fun buildRemoteViews(
        context: Context,
        sizeSpec: WidgetSizeSpec,
        coverBitmap: Bitmap?,
        acrylicBitmap: Bitmap?,
        baseTheme: WidgetSystemTheme,
    ): RemoteViews {
        val layoutId = sizeSpec.layoutId
        val song = PlaybackManager.currentSong.value
        val isPlaying = PlaybackManager.isPlaying.value
        val hasAcrylic = acrylicBitmap != null && !acrylicBitmap.isRecycled
        val theme = resolveDisplayTheme(context, baseTheme, hasAcrylic)

        val views = RemoteViews(context.packageName, layoutId)
        if (hasAcrylic) {
            val isNight = isNightMode(context)
            views.setViewVisibility(R.id.widget_bg, View.GONE)
            views.setImageViewBitmap(R.id.widget_bg_acrylic, acrylicBitmap)
            views.setViewVisibility(R.id.widget_bg_acrylic, View.VISIBLE)
            views.setViewVisibility(R.id.widget_bg_border, View.VISIBLE)
            views.setInt(
                R.id.widget_bg_border,
                "setColorFilter",
                if (isNight) ACRYLIC_DARK_BORDER_RGB else ACRYLIC_LIGHT_BORDER_RGB,
            )
            views.setInt(
                R.id.widget_bg_border,
                "setImageAlpha",
                if (isNight) ACRYLIC_DARK_BORDER_ALPHA else ACRYLIC_LIGHT_BORDER_ALPHA,
            )
        } else {
            views.setViewVisibility(R.id.widget_bg, View.VISIBLE)
            views.setInt(R.id.widget_bg, "setColorFilter", theme.cardBgColor)
            views.setImageViewBitmap(R.id.widget_bg_acrylic, null)
            views.setViewVisibility(R.id.widget_bg_acrylic, View.GONE)
            views.setViewVisibility(R.id.widget_bg_border, View.GONE)
        }
        views.setInt(R.id.widget_btn_play_pause, "setColorFilter", theme.primaryTextColor)
        views.setInt(R.id.widget_btn_prev, "setColorFilter", theme.primaryTextColor)
        views.setInt(R.id.widget_btn_next, "setColorFilter", theme.primaryTextColor)
        views.setInt(R.id.widget_cover_placeholder, "setColorFilter", theme.secondaryTextColor)

        views.setTextViewText(
            R.id.widget_title,
            song?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.widget_empty_title),
        )
        views.setTextColor(R.id.widget_title, theme.primaryTextColor)

        views.setTextViewText(
            R.id.widget_artist,
            song?.singer?.takeIf { it.isNotBlank() } ?: context.getString(R.string.widget_empty_artist),
        )
        views.setTextColor(R.id.widget_artist, theme.secondaryTextColor)

        if (coverBitmap != null && !coverBitmap.isRecycled) {
            views.setImageViewBitmap(R.id.widget_cover, coverBitmap)
            views.setViewVisibility(R.id.widget_cover, View.VISIBLE)
            views.setViewVisibility(R.id.widget_cover_placeholder, View.GONE)
        } else {
            views.setImageViewBitmap(R.id.widget_cover, null)
            views.setViewVisibility(R.id.widget_cover, View.GONE)
            views.setViewVisibility(R.id.widget_cover_placeholder, View.VISIBLE)
        }

        bindStandardProgress(views, song, theme)
        if (layoutId == R.layout.widget_melodist_player_expanded) {
            applyExpandedSizeSpec(views, sizeSpec)
            bindExpandedLyrics(context, views, song, theme, sizeSpec)
        }

        views.setImageViewResource(
            R.id.widget_btn_play_pause,
            if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
        )

        val openAppIntent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        val openAppPendingIntent =
            PendingIntent.getActivity(
                context,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        views.setOnClickPendingIntent(R.id.widget_root, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_header, openAppPendingIntent)

        views.setOnClickPendingIntent(
            R.id.widget_btn_prev,
            createActionPendingIntent(context, MelodistWidgetProvider.ACTION_PREV, REQ_CODE_PREV),
        )
        views.setOnClickPendingIntent(
            R.id.widget_btn_play_pause,
            createActionPendingIntent(context, MelodistWidgetProvider.ACTION_TOGGLE_PLAY_PAUSE, REQ_CODE_PLAY_PAUSE),
        )
        views.setOnClickPendingIntent(
            R.id.widget_btn_next,
            createActionPendingIntent(context, MelodistWidgetProvider.ACTION_NEXT, REQ_CODE_NEXT),
        )

        return views
    }

    private fun bindStandardProgress(
        views: RemoteViews,
        song: Song?,
        theme: WidgetSystemTheme,
    ) {
        val positionMs = if (song == null) 0L else PlaybackManager.currentPositionMs.value
        val durationMs = if (song == null) 0L else PlaybackManager.durationMs.value
        val progress =
            if (song == null) {
                0
            } else {
                computeProgressValue(positionMs, durationMs)
            }
        views.setProgressBar(R.id.widget_progress, PROGRESS_MAX, progress, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorStateList(
                R.id.widget_progress,
                "setProgressTintList",
                ColorStateList.valueOf(theme.primaryTextColor),
            )
            views.setColorStateList(
                R.id.widget_progress,
                "setProgressBackgroundTintList",
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(theme.primaryTextColor, PROGRESS_TRACK_ALPHA)),
            )
        }
    }

    private fun applyExpandedSizeSpec(
        views: RemoteViews,
        sizeSpec: WidgetSizeSpec,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setViewLayoutWidth(R.id.widget_header, sizeSpec.coverDp, TypedValue.COMPLEX_UNIT_DIP)
            views.setViewLayoutHeight(R.id.widget_header, sizeSpec.coverDp, TypedValue.COMPLEX_UNIT_DIP)
        }
        views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, sizeSpec.titleSp)
        views.setTextViewTextSize(R.id.widget_artist, TypedValue.COMPLEX_UNIT_SP, sizeSpec.artistSp)
    }

    private fun bindExpandedLyrics(
        context: Context,
        views: RemoteViews,
        song: Song?,
        theme: WidgetSystemTheme,
        sizeSpec: WidgetSizeSpec,
    ) {
        if (song == null) {
            views.setViewVisibility(R.id.widget_time_row, View.GONE)
            views.setViewVisibility(R.id.widget_lyric_container, View.GONE)
            return
        }
        val positionMs = PlaybackManager.currentPositionMs.value
        val durationMs = PlaybackManager.durationMs.value
        views.setViewVisibility(R.id.widget_time_row, View.VISIBLE)
        views.setTextViewText(R.id.widget_time_current, formatWidgetTime(positionMs))
        views.setTextViewText(R.id.widget_time_duration, formatWidgetTime(durationMs))
        views.setTextColor(R.id.widget_time_current, theme.secondaryTextColor)
        views.setTextColor(R.id.widget_time_duration, theme.secondaryTextColor)
        val settings = AppSettingsManager.settings.value
        val display =
            resolveExpandedWidgetLyrics(
                lyrics = PlaybackManager.lyrics.value,
                positionMs = PlaybackManager.currentPositionMs.value,
                offsetMs = PlaybackManager.currentLyricOffsetMs.value,
                showBilingualLyrics = settings.showBilingualLyrics,
                translationOnly = settings.islandLyricTransOnly,
            )
        views.setViewVisibility(R.id.widget_lyric_container, View.VISIBLE)
        val hasSecondary = display.secondary.isNotBlank()
        val primaryText = display.primary.ifBlank { context.getString(R.string.widget_no_lyrics) }
        views.setTextViewText(R.id.widget_lyric_primary, primaryText)
        views.setInt(R.id.widget_lyric_primary, "setMaxLines", sizeSpec.lyricMaxLines)
        views.setTextViewTextSize(
            R.id.widget_lyric_primary,
            TypedValue.COMPLEX_UNIT_SP,
            resolvePrimaryLyricTextSizeSp(primaryText, hasSecondary) * sizeSpec.lyricScale,
        )
        views.setTextColor(R.id.widget_lyric_primary, theme.primaryTextColor)
        if (hasSecondary) {
            views.setViewVisibility(R.id.widget_lyric_secondary, View.VISIBLE)
            views.setTextViewText(R.id.widget_lyric_secondary, display.secondary)
            views.setInt(R.id.widget_lyric_secondary, "setMaxLines", sizeSpec.lyricMaxLines)
            views.setTextViewTextSize(
                R.id.widget_lyric_secondary,
                TypedValue.COMPLEX_UNIT_SP,
                resolveSecondaryLyricTextSizeSp(display.secondary) * sizeSpec.lyricScale,
            )
            views.setTextColor(
                R.id.widget_lyric_secondary,
                ColorUtils.setAlphaComponent(theme.primaryTextColor, WIDGET_LYRIC_SECONDARY_ALPHA),
            )
        } else {
            views.setViewVisibility(R.id.widget_lyric_secondary, View.GONE)
        }
    }

    private fun createActionPendingIntent(
        context: Context,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent =
            Intent(context, MelodistWidgetProvider::class.java).apply {
                this.action = action
            }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createRoundedCenterCropBitmap(
        source: Bitmap,
        targetSize: Int,
        cornerRadiusPx: Float,
    ): Bitmap = WidgetArtworkRenderer.createRoundedCenterCropBitmap(source, targetSize, cornerRadiusPx)

    private fun isNightMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun resolveDisplayTheme(
        context: Context,
        baseTheme: WidgetSystemTheme,
        hasAcrylic: Boolean,
    ): WidgetSystemTheme {
        if (!hasAcrylic) return baseTheme
        val isNight = isNightMode(context)
        return baseTheme.copy(
            primaryTextColor = if (isNight) ACRYLIC_DARK_PRIMARY_TEXT else ACRYLIC_LIGHT_PRIMARY_TEXT,
            secondaryTextColor = if (isNight) ACRYLIC_DARK_SECONDARY_TEXT else ACRYLIC_LIGHT_SECONDARY_TEXT,
        )
    }

    private fun getCachedAcrylicBitmap(
        context: Context,
        coverUrl: String?,
    ): Bitmap? {
        if (coverUrl == null) return null
        val key = "$coverUrl|${isNightMode(context)}"
        val cached = cachedAcrylicBitmap
        return if (key == cachedAcrylicKey && cached != null && !cached.isRecycled) {
            cached
        } else {
            null
        }
    }

    private fun resolveCachedAcrylicBitmap(
        context: Context,
        coverUrl: String?,
    ): Bitmap? {
        getCachedAcrylicBitmap(context, coverUrl)?.let { return it }
        val source =
            if (coverUrl != null && coverUrl == cachedAcrylicSourceUrl) {
                cachedAcrylicSourceBitmap
            } else {
                null
            }
        var result: Bitmap? = null
        if (coverUrl != null && source != null && !source.isRecycled) {
            val isNight = isNightMode(context)
            val key = "$coverUrl|$isNight"
            val created = createAcrylicBackgroundBitmap(source, isNight)
            cachedAcrylicKey = key
            cachedAcrylicBitmap = created
            result = created
        }
        return result
    }

    private fun createAcrylicSourceBitmap(source: Bitmap): Bitmap = WidgetArtworkRenderer.createAcrylicSourceBitmap(source)

    private fun createAcrylicBackgroundBitmap(
        source: Bitmap,
        isNight: Boolean,
    ): Bitmap = WidgetArtworkRenderer.createAcrylicBackgroundBitmap(source, isNight)

    private fun pushOriginWidgetState(
        context: Context,
        song: Song?,
        coverBitmap: Bitmap?,
        theme: WidgetSystemTheme,
    ) {
        val positionMs = if (song == null) 0L else PlaybackManager.currentPositionMs.value
        val durationMs = if (song == null) 0L else PlaybackManager.durationMs.value
        val progress = if (song == null) 0 else computeProgressValue(positionMs, durationMs)
        OriginWidgetSyncBridge.pushState(
            scope = scope,
            context = context,
            song = song,
            coverBitmap = coverBitmap,
            playBtnBgColor = theme.playBtnBgColor,
            playBtnIconColor = theme.playBtnIconColor,
            progress = progress,
            positionMs = positionMs,
            durationMs = durationMs,
        )
    }

    private fun pushOriginWidgetLyrics(
        context: Context,
        display: WidgetLyricDisplay,
    ) = OriginWidgetSyncBridge.pushLyrics(scope, context, display)

    private fun pushOriginWidgetProgress(
        context: Context,
        progress: Int,
        positionMs: Long,
        durationMs: Long,
    ) = OriginWidgetSyncBridge.pushProgress(scope, context, progress, positionMs, durationMs)

    private fun isOriginWidgetInstalled(context: Context): Boolean = OriginWidgetSyncBridge.isOriginWidgetInstalled(context)
}
