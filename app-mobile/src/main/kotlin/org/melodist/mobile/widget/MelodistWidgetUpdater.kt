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
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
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

private data class WidgetSystemTheme(
    val cardBgColor: Int,
    val playBtnBgColor: Int,
    val playBtnIconColor: Int,
    val primaryTextColor: Int,
    val secondaryTextColor: Int,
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
    private const val WIDGET_LYRIC_PRIMARY_BILINGUAL_SP = 18f
    private const val WIDGET_LYRIC_PRIMARY_SINGLE_SP = 21f
    private const val WIDGET_LYRIC_SECONDARY_SP = 16f
    private const val WIDGET_LYRIC_SECONDARY_ALPHA = 215
    private const val ACRYLIC_BLUR_SIZE_PX = 72
    private const val ACRYLIC_BLUR_RADIUS = 10
    private const val ACRYLIC_BLUR_PASSES = 3
    private const val ACRYLIC_DARK_TINT = 0x70161820.toInt()
    private const val ACRYLIC_LIGHT_TINT = 0x8AF7F8FC.toInt()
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
    private const val COLOR_ALPHA_OPAQUE = 0xFF000000.toInt()
    private const val COLOR_CHANNEL_MASK = 0xFF
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val originSyncDispatcher = Dispatchers.IO.limitedParallelism(1)

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedSongMid: String? = null

    @Volatile
    private var cachedCoverUrl: String? = null

    @Volatile
    private var cachedCoverBitmap: Bitmap? = null

    @Volatile
    private var cachedBlurredCoverUrl: String? = null

    @Volatile
    private var cachedBlurredCoverBitmap: Bitmap? = null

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

    private var coverLoadJob: Job? = null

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
                    updateAllWidgets(appContext)
                }
        }
        scope.launch {
            combine(
                PlaybackManager.lyrics,
                PlaybackManager.currentPositionMs,
                PlaybackManager.currentLyricOffsetMs,
                AppSettingsManager.settings
                    .map { it.showBilingualLyrics to it.islandLyricTransOnly }
                    .distinctUntilChanged(),
            ) { lyrics, positionMs, offsetMs, flags ->
                if (powerManager?.isInteractive == false) {
                    return@combine
                }
                val songMid =
                    PlaybackManager.currentSong.value
                        ?.songMid
                        .orEmpty()

                val manager = AppWidgetManager.getInstance(appContext)
                val provider = ComponentName(appContext, MelodistWidgetProvider::class.java)
                val allWidgetIds = manager.getAppWidgetIds(provider)
                val hasOriginWidget = isOriginWidgetInstalled(appContext)
                if (allWidgetIds.isEmpty() && !hasOriginWidget) {
                    return@combine
                }
                val expandedIds = findWidgetIdsByLayout(appContext, R.layout.widget_melodist_player_expanded)
                val idsToUpdate = LinkedHashSet<Int>()

                if (expandedIds.isNotEmpty()) {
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
                        idsToUpdate.addAll(expandedIds.toList())
                    }
                }

                val durationMs = PlaybackManager.durationMs.value
                val progress = computeProgressValue(positionMs, durationMs)
                val progressBucket = progress / PROGRESS_UPDATE_STEP
                val progressKey = "$songMid|$progressBucket"
                if (progressKey != lastWidgetProgressKey) {
                    lastWidgetProgressKey = progressKey
                    idsToUpdate.addAll(allWidgetIds.toList())
                    if (hasOriginWidget) {
                        pushOriginWidgetProgress(appContext, progress)
                    }
                }

                if (idsToUpdate.isNotEmpty()) {
                    updateAllWidgets(appContext, idsToUpdate.toIntArray())
                }
            }.collect {}
        }
    }

    private fun findWidgetIdsByLayout(
        context: Context,
        targetLayoutId: Int,
    ): IntArray {
        val manager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, MelodistWidgetProvider::class.java)
        return manager
            .getAppWidgetIds(provider)
            .filter { id ->
                resolveLayoutId(manager.getAppWidgetOptions(id)) == targetLayoutId
            }.toIntArray()
    }

    private fun resolveLayoutId(options: Bundle): Int {
        val minHeightDp =
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, DEFAULT_WIDGET_HEIGHT_DP)
        val maxHeightDp =
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minHeightDp)
        return when {
            minHeightDp in 1 until COMPACT_HEIGHT_THRESHOLD_DP -> R.layout.widget_melodist_player_compact
            maxHeightDp >= EXPANDED_HEIGHT_THRESHOLD_DP -> R.layout.widget_melodist_player_expanded
            else -> R.layout.widget_melodist_player
        }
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
        val manager = AppWidgetManager.getInstance(appContext)
        val provider = ComponentName(appContext, MelodistWidgetProvider::class.java)
        val targetIds = appWidgetIds ?: manager.getAppWidgetIds(provider)
        val hasOriginWidget = isOriginWidgetInstalled(appContext)
        if (targetIds.isEmpty() && !hasOriginWidget) return

        val currentSong = PlaybackManager.currentSong.value
        val songMid = currentSong?.songMid
        val coverUrl = currentSong?.coverUrl?.takeIf { it.isNotBlank() }

        val preloadedCover =
            if (coverUrl != null && coverUrl == cachedCoverUrl) cachedCoverBitmap else null
        val preloadedAcrylic = resolveCachedAcrylicBitmap(appContext, coverUrl)
        val preloadedMonet =
            currentSong?.let { PlayerMonetCacheManager.get(it.songMid) }
                ?: if (songMid != null && songMid == cachedSongMid) cachedMonetColors else null

        val theme = resolveSystemTheme(appContext, preloadedMonet)
        if (targetIds.isNotEmpty()) {
            pushRemoteViews(appContext, manager, targetIds, preloadedCover, preloadedAcrylic, theme)
        }
        if (hasOriginWidget) {
            pushOriginWidgetState(appContext, currentSong, preloadedCover, theme)
        }

        val needCoverLoad = coverUrl != null && (coverUrl != cachedCoverUrl || coverUrl != cachedBlurredCoverUrl)
        val needMonetLoad = currentSong != null && preloadedMonet == null
        if (needCoverLoad || needMonetLoad) {
            loadCoverAndMonetRefresh(appContext, currentSong, coverUrl)
        } else if (coverUrl == null) {
            coverLoadJob?.cancel()
            cachedSongMid = songMid
            cachedCoverUrl = null
            cachedCoverBitmap = null
            cachedBlurredCoverUrl = null
            cachedBlurredCoverBitmap = null
            cachedAcrylicKey = null
            cachedAcrylicBitmap = null
            cachedMonetColors = preloadedMonet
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
                    var roundedCover: Bitmap? =
                        if (coverUrl != null && coverUrl == cachedCoverUrl) cachedCoverBitmap else null
                    var blurredCover: Bitmap? =
                        if (coverUrl != null && coverUrl == cachedBlurredCoverUrl) cachedBlurredCoverBitmap else null
                    var monetColors: PlayerMonetColors? =
                        song?.let { PlayerMonetCacheManager.get(it.songMid) }

                    if (coverUrl != null && (roundedCover == null || blurredCover == null || monetColors == null)) {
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
                            if (blurredCover == null) {
                                blurredCover = createBlurredCoverBitmap(rawBitmap)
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

                    cachedSongMid = song?.songMid
                    cachedCoverUrl = coverUrl
                    cachedCoverBitmap = roundedCover
                    cachedBlurredCoverUrl = coverUrl
                    cachedBlurredCoverBitmap = blurredCover
                    cachedMonetColors = monetColors

                    val acrylicBitmap = resolveCachedAcrylicBitmap(appContext, coverUrl)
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
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load widget cover/monet: $coverUrl", e)
                }
            }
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
            val layoutId = resolveLayoutId(options)
            val views = buildRemoteViews(context, layoutId, coverBitmap, acrylicBitmap, theme)
            manager.updateAppWidget(appWidgetId, views)
        }
    }

    private fun buildRemoteViews(
        context: Context,
        layoutId: Int,
        coverBitmap: Bitmap?,
        acrylicBitmap: Bitmap?,
        baseTheme: WidgetSystemTheme,
    ): RemoteViews {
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
            bindExpandedLyrics(context, views, song, theme)
        }

        views.setImageViewResource(
            R.id.widget_btn_play_pause,
            if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
        )

        val openAppIntent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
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
        val progress =
            if (song == null) {
                0
            } else {
                computeProgressValue(PlaybackManager.currentPositionMs.value, PlaybackManager.durationMs.value)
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

    private fun bindExpandedLyrics(
        context: Context,
        views: RemoteViews,
        song: Song?,
        theme: WidgetSystemTheme,
    ) {
        if (song == null) {
            views.setViewVisibility(R.id.widget_lyric_container, View.GONE)
            return
        }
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
        views.setTextViewText(
            R.id.widget_lyric_primary,
            display.primary.ifBlank { context.getString(R.string.widget_no_lyrics) },
        )
        views.setTextViewTextSize(
            R.id.widget_lyric_primary,
            TypedValue.COMPLEX_UNIT_SP,
            if (hasSecondary) WIDGET_LYRIC_PRIMARY_BILINGUAL_SP else WIDGET_LYRIC_PRIMARY_SINGLE_SP,
        )
        views.setTextColor(R.id.widget_lyric_primary, theme.primaryTextColor)
        if (hasSecondary) {
            views.setViewVisibility(R.id.widget_lyric_secondary, View.VISIBLE)
            views.setTextViewText(R.id.widget_lyric_secondary, display.secondary)
            views.setTextViewTextSize(
                R.id.widget_lyric_secondary,
                TypedValue.COMPLEX_UNIT_SP,
                WIDGET_LYRIC_SECONDARY_SP,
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

    private fun resolveCachedAcrylicBitmap(
        context: Context,
        coverUrl: String?,
    ): Bitmap? {
        val blurred =
            if (coverUrl != null && coverUrl == cachedBlurredCoverUrl) {
                cachedBlurredCoverBitmap
            } else {
                null
            }
        var result: Bitmap? = null
        if (coverUrl != null && blurred != null && !blurred.isRecycled) {
            val isNight = isNightMode(context)
            val key = "$coverUrl|$isNight"
            val cached = cachedAcrylicBitmap
            if (key == cachedAcrylicKey && cached != null && !cached.isRecycled) {
                result = cached
            } else {
                val created = createAcrylicBackgroundBitmap(blurred, isNight)
                cachedAcrylicKey = key
                cachedAcrylicBitmap = created
                result = created
            }
        }
        return result
    }

    private fun createAcrylicBackgroundBitmap(
        blurredCover: Bitmap,
        isNight: Boolean,
    ): Bitmap {
        val output = Bitmap.createBitmap(blurredCover.width, blurredCover.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawBitmap(blurredCover, 0f, 0f, null)
        canvas.drawColor(if (isNight) ACRYLIC_DARK_TINT else ACRYLIC_LIGHT_TINT)
        return output
    }

    private fun createBlurredCoverBitmap(source: Bitmap): Bitmap {
        val size = ACRYLIC_BLUR_SIZE_PX
        val scaled = Bitmap.createScaledBitmap(source, size, size, true)
        val pixels = IntArray(size * size)
        val scratch = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        if (scaled !== source) scaled.recycle()

        repeat(ACRYLIC_BLUR_PASSES) {
            boxBlurPass(pixels, scratch, size, ACRYLIC_BLUR_RADIUS, horizontal = true)
            boxBlurPass(scratch, pixels, size, ACRYLIC_BLUR_RADIUS, horizontal = false)
        }

        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun boxBlurPass(
        src: IntArray,
        dst: IntArray,
        size: Int,
        radius: Int,
        horizontal: Boolean,
    ) {
        val window = radius * 2 + 1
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
                    ((sumR / window) shl SHIFT_RED) or
                    ((sumG / window) shl SHIFT_GREEN) or
                    (sumB / window)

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
        val coverBytes =
            if (coverBitmap != null && !coverBitmap.isRecycled) {
                java.io.ByteArrayOutputStream().use { stream ->
                    coverBitmap.compress(Bitmap.CompressFormat.PNG, COVER_COMPRESS_QUALITY, stream)
                    stream.toByteArray()
                }
            } else {
                null
            }

        val progress =
            if (song == null) {
                0
            } else {
                computeProgressValue(PlaybackManager.currentPositionMs.value, PlaybackManager.durationMs.value)
            }
        val payload =
            Bundle().apply {
                putString("title", song?.name.orEmpty())
                putString("artist", song?.singer.orEmpty())
                putBoolean("is_playing", PlaybackManager.isPlaying.value)
                putInt("progress", progress)
                putInt("play_bg_color", theme.playBtnBgColor)
                putInt("play_icon_color", theme.playBtnIconColor)
                putByteArray("cover_bytes", coverBytes)
                putString("host_package", context.packageName)
            }
        dispatchOriginSyncPayload(context.applicationContext, payload)
    }

    private fun pushOriginWidgetProgress(
        context: Context,
        progress: Int,
    ) {
        val payload =
            Bundle().apply {
                putBoolean("progress_only", true)
                putInt("progress", progress)
            }
        dispatchOriginSyncPayload(context.applicationContext, payload)
    }

    private fun dispatchOriginSyncPayload(
        appContext: Context,
        payload: Bundle,
    ) {
        scope.launch(originSyncDispatcher) {
            val syncedViaProvider =
                try {
                    appContext.contentResolver.call(
                        Uri.parse("content://$ORIGIN_SYNC_AUTHORITY"),
                        ORIGIN_SYNC_METHOD,
                        null,
                        payload,
                    ) != null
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
