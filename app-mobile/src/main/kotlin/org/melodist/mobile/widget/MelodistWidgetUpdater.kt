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

private class CachedEncodedOriginCover(
    val bitmap: Bitmap,
    val pngBytes: ByteArray,
)

internal data class WidgetLyricDisplay(
    val primary: String,
    val secondary: String,
)

internal fun resolveExpandedWidgetLyrics(
    lyrics: List<LyricLine>,
    positionMs: Long,
    offsetMs: Long,
    showBilingualLyrics: Boolean,
    translationOnly: Boolean,
): WidgetLyricDisplay {
    val effectiveMs = (positionMs + offsetMs).coerceAtLeast(0L)
    val timedIndex =
        lyrics.indexOfLast { line ->
            line.isTimed && line.timestampMs <= effectiveMs
        }
    val activeIndex =
        if (timedIndex >= 0) timedIndex else lyrics.indexOfFirst { it.text.isNotBlank() }

    return if (activeIndex < 0) {
        WidgetLyricDisplay(primary = "", secondary = "")
    } else {
        val activeLine = lyrics[activeIndex]
        val useTransOnly = showBilingualLyrics && translationOnly

        val primary: String
        val secondary: String
        when {
            useTransOnly -> {
                primary = activeLine.transText.trim().ifBlank { activeLine.text.trim() }
                secondary = ""
            }

            showBilingualLyrics -> {
                primary = activeLine.text.trim()
                secondary = activeLine.transText.trim()
            }

            else -> {
                primary = activeLine.text.trim()
                secondary = ""
            }
        }
        WidgetLyricDisplay(primary = primary, secondary = secondary)
    }
}

/**
 * 负责监听播放状态并异步刷新桌面/智慧桌面音乐小组件。
 */
object MelodistWidgetUpdater {
    private const val TAG = "MelodistWidgetUpdater"
    private const val COVER_LOAD_SIZE_PX = 500
    private const val COVER_WIDGET_PX = 300
    private const val COVER_CORNER_DP = 8f
    private const val HALF_DIVISOR = 2f
    private const val PLAY_ICON_LUMINANCE_THRESHOLD = 0.45
    private const val ORIGIN_WIDGET_PKG = "com.tme.vivowidget"
    private const val ORIGIN_WIDGET_RECEIVER = "com.tme.vivowidget.WidgetProvider"
    private const val ORIGIN_SYNC_AUTHORITY = "com.tme.vivowidget.sync"
    private const val ORIGIN_SYNC_METHOD = "sync_state"
    private const val ORIGIN_ACTION_SYNC_STATE = "org.melodist.widget.ACTION_SYNC_STATE"
    private const val COVER_COMPRESS_QUALITY = 90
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
    private const val WIDGET_LYRIC_PRIMARY_BILINGUAL_SP = 17f
    private const val WIDGET_LYRIC_PRIMARY_BILINGUAL_MED_SP = 14.5f
    private const val WIDGET_LYRIC_PRIMARY_BILINGUAL_LONG_SP = 13f
    private const val WIDGET_LYRIC_PRIMARY_SINGLE_SP = 20f
    private const val WIDGET_LYRIC_PRIMARY_SINGLE_MED_SP = 17f
    private const val WIDGET_LYRIC_PRIMARY_SINGLE_LONG_SP = 14.5f
    private const val WIDGET_LYRIC_SECONDARY_SP = 14.5f
    private const val WIDGET_LYRIC_SECONDARY_LONG_SP = 13f
    private const val WIDGET_LYRIC_MEDIUM_WEIGHT = 28
    private const val WIDGET_LYRIC_LONG_WEIGHT = 46
    private const val WIDGET_LYRIC_SECONDARY_LONG_WEIGHT = 34
    private const val WIDGET_LYRIC_ASCII_MAX = 0x7F
    private const val WIDGET_LYRIC_SECONDARY_ALPHA = 215
    private const val ACRYLIC_BLUR_SIZE_PX = 96
    private const val ACRYLIC_BLUR_RADIUS = 16
    private const val ACRYLIC_BLUR_PASSES = 4
    private const val ACRYLIC_DARK_TINT_TOP = 0x1AFFFFFF.toInt()
    private const val ACRYLIC_DARK_TINT_BOTTOM = 0x420E1018.toInt()
    private const val ACRYLIC_LIGHT_TINT_TOP = 0x3CFFFFFF.toInt()
    private const val ACRYLIC_LIGHT_TINT_BOTTOM = 0x1CEEF0F6.toInt()
    private const val ACRYLIC_NEUTRAL_SAT_THRESHOLD = 0.08f
    private const val ACRYLIC_SAT_MIN_BOOST = 0.04f
    private const val ACRYLIC_LIGHT_NEUTRAL_BASE_L = 0.80f
    private const val ACRYLIC_LIGHT_NEUTRAL_RANGE_L = 0.12f
    private const val ACRYLIC_LIGHT_MID_L = 0.78f
    private const val ACRYLIC_LIGHT_SPAN_L = 0.16f
    private const val ACRYLIC_LIGHT_MIN_L = 0.68f
    private const val ACRYLIC_LIGHT_MAX_L = 0.88f
    private const val ACRYLIC_LIGHT_SAT_BOOST = 0.85f
    private const val ACRYLIC_LIGHT_SAT_MAX = 0.56f
    private const val ACRYLIC_DARK_BASE_L = 0.15f
    private const val ACRYLIC_DARK_RANGE_L = 0.16f
    private const val ACRYLIC_DARK_SAT_BOOST = 0.85f
    private const val ACRYLIC_DARK_SAT_MAX = 0.62f
    private const val ACRYLIC_HALF_L = 0.5f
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
    private const val MILLIS_PER_SECOND = 1000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3600L
    private const val COLOR_ALPHA_OPAQUE = 0xFF000000.toInt()
    private const val COLOR_CHANNEL_MASK = 0xFF
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8
    private const val ARTWORK_CACHE_CAPACITY = 6

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val originSyncDispatcher = Dispatchers.IO.limitedParallelism(1)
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
    private var cachedOriginCover: CachedEncodedOriginCover? = null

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

    private fun resolvePrimaryLyricTextSizeSp(
        text: String,
        hasSecondary: Boolean,
    ): Float {
        val weight = computeLyricVisualWeight(text)
        return if (hasSecondary) {
            when {
                weight <= WIDGET_LYRIC_MEDIUM_WEIGHT -> WIDGET_LYRIC_PRIMARY_BILINGUAL_SP
                weight <= WIDGET_LYRIC_LONG_WEIGHT -> WIDGET_LYRIC_PRIMARY_BILINGUAL_MED_SP
                else -> WIDGET_LYRIC_PRIMARY_BILINGUAL_LONG_SP
            }
        } else {
            when {
                weight <= WIDGET_LYRIC_MEDIUM_WEIGHT -> WIDGET_LYRIC_PRIMARY_SINGLE_SP
                weight <= WIDGET_LYRIC_LONG_WEIGHT -> WIDGET_LYRIC_PRIMARY_SINGLE_MED_SP
                else -> WIDGET_LYRIC_PRIMARY_SINGLE_LONG_SP
            }
        }
    }

    private fun resolveSecondaryLyricTextSizeSp(text: String): Float =
        if (computeLyricVisualWeight(text) > WIDGET_LYRIC_SECONDARY_LONG_WEIGHT) {
            WIDGET_LYRIC_SECONDARY_LONG_SP
        } else {
            WIDGET_LYRIC_SECONDARY_SP
        }

    private fun formatWidgetTime(timeMs: Long): String {
        val totalSeconds = (timeMs / MILLIS_PER_SECOND).coerceAtLeast(0L)
        val hours = totalSeconds / SECONDS_PER_HOUR
        val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun computeLyricVisualWeight(text: String): Int {
        var total = 0
        for (ch in text) {
            total += if (ch.code <= WIDGET_LYRIC_ASCII_MAX) 1 else 2
        }
        return total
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
    ): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = maxOf(targetSize.toFloat() / source.width, targetSize.toFloat() / source.height)
        val dx = (targetSize - source.width * scale) / HALF_DIVISOR
        val dy = (targetSize - source.height * scale) / HALF_DIVISOR
        val matrix =
            Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
        shader.setLocalMatrix(matrix)

        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.shader = shader
            }
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint)
        return output
    }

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

    private fun createAcrylicSourceBitmap(source: Bitmap): Bitmap {
        val size = ACRYLIC_BLUR_SIZE_PX
        val scaled = Bitmap.createScaledBitmap(source, size, size, true)
        if (scaled !== source) return scaled
        return scaled.copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun createAcrylicBackgroundBitmap(
        source: Bitmap,
        isNight: Boolean,
    ): Bitmap {
        val size = source.width
        val pixels = IntArray(size * size)
        val scratch = IntArray(size * size)
        source.getPixels(pixels, 0, size, 0, 0, size, size)

        remapAcrylicTone(pixels, isNight)

        repeat(ACRYLIC_BLUR_PASSES) {
            boxBlurPass(pixels, scratch, size, ACRYLIC_BLUR_RADIUS, horizontal = true)
            boxBlurPass(scratch, pixels, size, ACRYLIC_BLUR_RADIUS, horizontal = false)
        }

        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, size, 0, 0, size, size)
        val canvas = Canvas(output)
        val topTint = if (isNight) ACRYLIC_DARK_TINT_TOP else ACRYLIC_LIGHT_TINT_TOP
        val bottomTint = if (isNight) ACRYLIC_DARK_TINT_BOTTOM else ACRYLIC_LIGHT_TINT_BOTTOM
        val gradientPaint =
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        size.toFloat(),
                        topTint,
                        bottomTint,
                        Shader.TileMode.CLAMP,
                    )
            }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), gradientPaint)
        return output
    }

    private fun remapAcrylicTone(
        pixels: IntArray,
        isNight: Boolean,
    ) {
        val hsl = FloatArray(3)
        var satSum = 0f
        for (pixel in pixels) {
            ColorUtils.colorToHSL(pixel, hsl)
            satSum += hsl[1]
        }
        val isNeutralCover = (satSum / pixels.size) < ACRYLIC_NEUTRAL_SAT_THRESHOLD

        for (i in pixels.indices) {
            ColorUtils.colorToHSL(pixels[i], hsl)
            val sat = hsl[1]
            val lum = hsl[2]
            if (isNight) {
                hsl[1] =
                    if (sat > ACRYLIC_SAT_MIN_BOOST) {
                        (sat * ACRYLIC_DARK_SAT_BOOST).coerceAtMost(ACRYLIC_DARK_SAT_MAX)
                    } else {
                        sat
                    }
                hsl[2] = ACRYLIC_DARK_BASE_L + lum * ACRYLIC_DARK_RANGE_L
            } else if (isNeutralCover) {
                hsl[2] = ACRYLIC_LIGHT_NEUTRAL_BASE_L + lum * ACRYLIC_LIGHT_NEUTRAL_RANGE_L
            } else {
                hsl[1] =
                    if (sat > ACRYLIC_SAT_MIN_BOOST) {
                        (sat * ACRYLIC_LIGHT_SAT_BOOST).coerceAtMost(ACRYLIC_LIGHT_SAT_MAX)
                    } else {
                        sat
                    }
                val compressed = ACRYLIC_LIGHT_MID_L + (lum - ACRYLIC_HALF_L) * ACRYLIC_LIGHT_SPAN_L
                hsl[2] = compressed.coerceIn(ACRYLIC_LIGHT_MIN_L, ACRYLIC_LIGHT_MAX_L)
            }
            pixels[i] = ColorUtils.HSLToColor(hsl)
        }
    }

    private fun boxBlurPass(
        src: IntArray,
        dst: IntArray,
        size: Int,
        radius: Int,
        horizontal: Boolean,
    ) {
        val window = radius * 2 + 1
        val halfWindow = window / 2
        val maxIdx = size - 1
        for (outer in 0 until size) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val clamped = k.coerceIn(0, maxIdx)
                val pixel = src[if (horizontal) outer * size + clamped else clamped * size + outer]
                sumR += (pixel shr SHIFT_RED) and COLOR_CHANNEL_MASK
                sumG += (pixel shr SHIFT_GREEN) and COLOR_CHANNEL_MASK
                sumB += pixel and COLOR_CHANNEL_MASK
            }
            for (inner in 0 until size) {
                val outIdx = if (horizontal) outer * size + inner else inner * size + outer
                dst[outIdx] =
                    COLOR_ALPHA_OPAQUE or
                    (((sumR + halfWindow) / window) shl SHIFT_RED) or
                    (((sumG + halfWindow) / window) shl SHIFT_GREEN) or
                    ((sumB + halfWindow) / window)

                val addIdx = (inner + radius + 1).coerceAtMost(maxIdx)
                val remIdx = (inner - radius).coerceAtLeast(0)
                val addPixel = src[if (horizontal) outer * size + addIdx else addIdx * size + outer]
                val remPixel = src[if (horizontal) outer * size + remIdx else remIdx * size + outer]
                sumR += ((addPixel shr SHIFT_RED) and COLOR_CHANNEL_MASK) -
                    ((remPixel shr SHIFT_RED) and COLOR_CHANNEL_MASK)
                sumG += ((addPixel shr SHIFT_GREEN) and COLOR_CHANNEL_MASK) -
                    ((remPixel shr SHIFT_GREEN) and COLOR_CHANNEL_MASK)
                sumB += (addPixel and COLOR_CHANNEL_MASK) - (remPixel and COLOR_CHANNEL_MASK)
            }
        }
    }

    private fun pushOriginWidgetState(
        context: Context,
        song: Song?,
        coverBitmap: Bitmap?,
        theme: WidgetSystemTheme,
    ) {
        val appContext = context.applicationContext
        val positionMs = if (song == null) 0L else PlaybackManager.currentPositionMs.value
        val durationMs = if (song == null) 0L else PlaybackManager.durationMs.value
        val progress =
            if (song == null) {
                0
            } else {
                computeProgressValue(positionMs, durationMs)
            }
        val settings = AppSettingsManager.settings.value
        val lyricDisplay =
            if (song == null) {
                WidgetLyricDisplay(primary = "", secondary = "")
            } else {
                resolveExpandedWidgetLyrics(
                    lyrics = PlaybackManager.lyrics.value,
                    positionMs = PlaybackManager.currentPositionMs.value,
                    offsetMs = PlaybackManager.currentLyricOffsetMs.value,
                    showBilingualLyrics = settings.showBilingualLyrics,
                    translationOnly = settings.islandLyricTransOnly,
                )
            }
        val isPlaying = PlaybackManager.isPlaying.value
        val hostPkg = appContext.packageName
        scope.launch(originSyncDispatcher) {
            val coverBytes = encodeOriginCoverCached(coverBitmap)
            val payload =
                Bundle().apply {
                    putString("title", song?.name.orEmpty())
                    putString("artist", song?.singer.orEmpty())
                    putString("lyric_primary", lyricDisplay.primary)
                    putString("lyric_secondary", lyricDisplay.secondary)
                    putBoolean("has_song", song != null)
                    putBoolean("is_playing", isPlaying)
                    putInt("progress", progress)
                    putLong("position_ms", positionMs)
                    putLong("duration_ms", durationMs)
                    putInt("play_bg_color", theme.playBtnBgColor)
                    putInt("play_icon_color", theme.playBtnIconColor)
                    putByteArray("cover_bytes", coverBytes)
                    putString("host_package", hostPkg)
                }
            sendOriginSyncPayloadBlocking(appContext, payload)
        }
    }

    private fun encodeOriginCoverCached(coverBitmap: Bitmap?): ByteArray? {
        if (coverBitmap == null || coverBitmap.isRecycled) {
            cachedOriginCover = null
            return null
        }
        val cached = cachedOriginCover
        if (cached != null && cached.bitmap === coverBitmap) {
            return cached.pngBytes
        }
        val encoded =
            java.io.ByteArrayOutputStream().use { stream ->
                coverBitmap.compress(Bitmap.CompressFormat.PNG, COVER_COMPRESS_QUALITY, stream)
                stream.toByteArray()
            }
        cachedOriginCover = CachedEncodedOriginCover(bitmap = coverBitmap, pngBytes = encoded)
        return encoded
    }

    private fun pushOriginWidgetLyrics(
        context: Context,
        display: WidgetLyricDisplay,
    ) {
        val payload =
            Bundle().apply {
                putBoolean("lyric_only", true)
                putString("lyric_primary", display.primary)
                putString("lyric_secondary", display.secondary)
            }
        dispatchOriginSyncPayload(context.applicationContext, payload)
    }

    private fun pushOriginWidgetProgress(
        context: Context,
        progress: Int,
        positionMs: Long,
        durationMs: Long,
    ) {
        val payload =
            Bundle().apply {
                putBoolean("progress_only", true)
                putInt("progress", progress)
                putLong("position_ms", positionMs)
                putLong("duration_ms", durationMs)
            }
        dispatchOriginSyncPayload(context.applicationContext, payload)
    }

    private fun dispatchOriginSyncPayload(
        appContext: Context,
        payload: Bundle,
    ) {
        scope.launch(originSyncDispatcher) {
            sendOriginSyncPayloadBlocking(appContext, payload)
        }
    }

    private fun sendOriginSyncPayloadBlocking(
        appContext: Context,
        payload: Bundle,
    ) {
        val syncedViaProvider =
            try {
                // 使用 unstable 连接，避免小组件进程被系统清理时连带杀掉主进程（DEPENDENCY_DIED）
                appContext.contentResolver
                    .acquireUnstableContentProviderClient(ORIGIN_SYNC_AUTHORITY)
                    ?.use { client ->
                        client.call(ORIGIN_SYNC_METHOD, null, payload) != null
                    }
                    ?: false
            } catch (e: Exception) {
                Log.w(TAG, "ContentProvider sync failed, falling back to broadcast", e)
                false
            }
        if (!syncedViaProvider) {
            val intent =
                Intent(ORIGIN_ACTION_SYNC_STATE).apply {
                    component = ComponentName(ORIGIN_WIDGET_PKG, ORIGIN_WIDGET_RECEIVER)
                    addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    putExtras(payload)
                }
            try {
                appContext.sendBroadcast(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to sync OriginOS widget state", e)
            }
        }
    }

    private fun isOriginWidgetInstalled(context: Context): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    ORIGIN_WIDGET_PKG,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(ORIGIN_WIDGET_PKG, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
}
