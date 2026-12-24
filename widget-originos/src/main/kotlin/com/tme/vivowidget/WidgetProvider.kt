package com.tme.vivowidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import java.io.File

private data class OriginWidgetState(
    val title: String = "",
    val artist: String = "",
    val lyricPrimary: String = "",
    val lyricSecondary: String = "",
    val hasSong: Boolean = false,
    val isPlaying: Boolean = false,
    val progress: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playBgColor: Int? = null,
    val playIconColor: Int? = null,
    val coverBitmap: Bitmap? = null,
    val hostPackage: String? = null,
)

private data class OriginSystemColors(
    val cardBgColor: Int,
    val primaryTextColor: Int,
    val secondaryTextColor: Int,
    val playBgColor: Int,
    val playIconColor: Int,
)

/**
 * 独立伪装成 OriginOS 官方原子组件（com.tme.vivowidget.WidgetProvider）的入口，
 * 支持接收 OriginOS 系统的实时毛玻璃参数并通过跨进程广播与 Melodist 主应用联动。
 */
open class WidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        requestHostSync(context)
        renderAll(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        requestHostSync(context)
        renderAll(context, appWidgetIds)
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE) {
            val materialIds = VivoMaterialHelper.handleMaterialUpdate(context, intent)
            if (materialIds != null) {
                requestHostSyncThrottled(context)
                renderAll(context, materialIds)
                return
            }
        }
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_SYNC_STATE -> {
                intent.extras?.let { applySyncBundle(context, it) }
            }

            Intent.ACTION_CONFIGURATION_CHANGED -> {
                renderAll(context)
            }
        }
    }

    internal fun applySyncBundle(
        context: Context,
        bundle: Bundle,
    ) {
        synchronized(stateLock) {
            when {
                bundle.getBoolean(EXTRA_PROGRESS_ONLY, false) -> {
                    val nextProgress = bundle.getInt(EXTRA_PROGRESS, 0).coerceIn(0, PROGRESS_MAX)
                    val current = getState(context)
                    val nextPos = bundle.getLong(EXTRA_POSITION_MS, current.positionMs).coerceAtLeast(0L)
                    val nextDur = bundle.getLong(EXTRA_DURATION_MS, current.durationMs).coerceAtLeast(0L)
                    val updated =
                        current.copy(
                            progress = nextProgress,
                            positionMs = nextPos,
                            durationMs = nextDur,
                        )
                    cachedState = updated
                    saveProgress(context, nextProgress, nextPos, nextDur)
                }

                bundle.getBoolean(EXTRA_LYRIC_ONLY, false) -> {
                    val primary = bundle.getString(EXTRA_LYRIC_PRIMARY).orEmpty()
                    val secondary = bundle.getString(EXTRA_LYRIC_SECONDARY).orEmpty()
                    val updated =
                        getState(context).copy(
                            lyricPrimary = primary,
                            lyricSecondary = secondary,
                            hasSong = true,
                        )
                    cachedState = updated
                    saveLyrics(context, primary, secondary)
                }

                else -> {
                    val coverBytes = bundle.getByteArray(EXTRA_COVER_BYTES)
                    val parsed = parseSyncState(bundle, coverBytes)
                    cachedState = parsed
                    saveState(context, parsed, coverBytes)
                }
            }
        }
        renderAll(context)
    }

    private fun parseSyncState(
        bundle: Bundle,
        coverBytes: ByteArray?,
    ): OriginWidgetState {
        val decodedCover =
            if (coverBytes != null && coverBytes.isNotEmpty()) {
                BitmapFactory.decodeByteArray(coverBytes, 0, coverBytes.size)
            } else {
                null
            }
        val playBg =
            if (bundle.containsKey(EXTRA_PLAY_BG_COLOR)) {
                bundle.getInt(EXTRA_PLAY_BG_COLOR, DEFAULT_PLAY_BG)
            } else {
                null
            }
        val playIcon =
            if (bundle.containsKey(EXTRA_PLAY_ICON_COLOR)) {
                bundle.getInt(EXTRA_PLAY_ICON_COLOR, DEFAULT_PLAY_ICON)
            } else {
                null
            }
        return OriginWidgetState(
            title = bundle.getString(EXTRA_TITLE).orEmpty(),
            artist = bundle.getString(EXTRA_ARTIST).orEmpty(),
            lyricPrimary = bundle.getString(EXTRA_LYRIC_PRIMARY).orEmpty(),
            lyricSecondary = bundle.getString(EXTRA_LYRIC_SECONDARY).orEmpty(),
            hasSong =
                bundle.getBoolean(
                    EXTRA_HAS_SONG,
                    bundle.getString(EXTRA_TITLE).orEmpty().isNotBlank(),
                ),
            isPlaying = bundle.getBoolean(EXTRA_IS_PLAYING, false),
            progress = bundle.getInt(EXTRA_PROGRESS, 0).coerceIn(0, PROGRESS_MAX),
            positionMs = bundle.getLong(EXTRA_POSITION_MS, 0L).coerceAtLeast(0L),
            durationMs = bundle.getLong(EXTRA_DURATION_MS, 0L).coerceAtLeast(0L),
            playBgColor = playBg,
            playIconColor = playIcon,
            coverBitmap = decodedCover,
            hostPackage = bundle.getString(EXTRA_HOST_PACKAGE)?.takeIf { it in ALLOWED_HOST_PACKAGES },
        )
    }

    private fun renderAll(
        context: Context,
        appWidgetIds: IntArray? = null,
    ) {
        val manager = AppWidgetManager.getInstance(context)
        val standardProvider = ComponentName(context, WidgetProvider::class.java)
        val expandedProvider = ComponentName(context, ExpandedWidgetProvider::class.java)
        val state = getState(context)
        val hostPkg = resolveHostPackage(context, state.hostPackage)

        if (appWidgetIds != null) {
            if (appWidgetIds.isEmpty()) return
            val defaultLayoutId =
                if (this is ExpandedWidgetProvider) {
                    R.layout.widget_melodist_player_expanded
                } else {
                    R.layout.widget_melodist_player
                }
            for (widgetId in appWidgetIds) {
                val providerClass = manager.getAppWidgetInfo(widgetId)?.provider?.className
                val layoutId =
                    when (providerClass) {
                        ExpandedWidgetProvider::class.java.name -> R.layout.widget_melodist_player_expanded
                        WidgetProvider::class.java.name -> R.layout.widget_melodist_player
                        else -> defaultLayoutId
                    }
                val materialBundle = VivoMaterialHelper.getMaterialBundle(context, widgetId)
                val views = buildRemoteViews(context, widgetId, layoutId, state, hostPkg, materialBundle)
                manager.updateAppWidget(widgetId, views)
            }
            return
        }

        val standardIds = manager.getAppWidgetIds(standardProvider)
        for (widgetId in standardIds) {
            val materialBundle = VivoMaterialHelper.getMaterialBundle(context, widgetId)
            val views =
                buildRemoteViews(
                    context = context,
                    widgetId = widgetId,
                    layoutId = R.layout.widget_melodist_player,
                    state = state,
                    hostPkg = hostPkg,
                    materialBundle = materialBundle,
                )
            manager.updateAppWidget(widgetId, views)
        }

        val expandedIds = manager.getAppWidgetIds(expandedProvider)
        for (widgetId in expandedIds) {
            val materialBundle = VivoMaterialHelper.getMaterialBundle(context, widgetId)
            val views =
                buildRemoteViews(
                    context = context,
                    widgetId = widgetId,
                    layoutId = R.layout.widget_melodist_player_expanded,
                    state = state,
                    hostPkg = hostPkg,
                    materialBundle = materialBundle,
                )
            manager.updateAppWidget(widgetId, views)
        }
    }

    private fun buildRemoteViews(
        context: Context,
        widgetId: Int,
        layoutId: Int,
        state: OriginWidgetState,
        hostPkg: String,
        materialBundle: Bundle?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, layoutId)
        val isSystemNight =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val materialApplied =
            materialBundle != null &&
                VivoMaterialHelper.applyMaterialToRoot(
                    views,
                    R.id.widget_root,
                    widgetId,
                    materialBundle,
                    isSystemNight,
                )

        val colors = resolveSystemColors(context, state, materialBundle, materialApplied)
        if (materialApplied) {
            views.setViewVisibility(R.id.widget_bg, View.GONE)
        } else {
            views.setViewVisibility(R.id.widget_bg, View.VISIBLE)
            views.setInt(R.id.widget_bg, "setColorFilter", colors.cardBgColor)
        }

        applyVisualState(context, views, state, colors)
        if (layoutId == R.layout.widget_melodist_player_expanded) {
            bindExpandedLyrics(context, views, state, colors)
        }
        bindClickActions(context, views, hostPkg)
        return views
    }

    private fun bindExpandedLyrics(
        context: Context,
        views: RemoteViews,
        state: OriginWidgetState,
        colors: OriginSystemColors,
    ) {
        if (!state.hasSong) {
            views.setViewVisibility(R.id.widget_time_row, View.GONE)
            views.setViewVisibility(R.id.widget_lyric_container, View.GONE)
            return
        }
        views.setViewVisibility(R.id.widget_time_row, View.VISIBLE)
        views.setTextViewText(R.id.widget_time_current, formatWidgetTime(state.positionMs))
        views.setTextViewText(R.id.widget_time_duration, formatWidgetTime(state.durationMs))
        views.setTextColor(R.id.widget_time_current, colors.secondaryTextColor)
        views.setTextColor(R.id.widget_time_duration, colors.secondaryTextColor)
        views.setViewVisibility(R.id.widget_lyric_container, View.VISIBLE)
        val hasSecondary = state.lyricSecondary.isNotBlank()
        val primaryText = state.lyricPrimary.ifBlank { context.getString(R.string.widget_no_lyrics) }
        views.setTextViewText(R.id.widget_lyric_primary, primaryText)
        views.setTextViewTextSize(
            R.id.widget_lyric_primary,
            TypedValue.COMPLEX_UNIT_SP,
            resolvePrimaryLyricTextSizeSp(primaryText, hasSecondary),
        )
        views.setTextColor(R.id.widget_lyric_primary, colors.primaryTextColor)
        if (hasSecondary) {
            views.setViewVisibility(R.id.widget_lyric_secondary, View.VISIBLE)
            views.setTextViewText(R.id.widget_lyric_secondary, state.lyricSecondary)
            views.setTextViewTextSize(
                R.id.widget_lyric_secondary,
                TypedValue.COMPLEX_UNIT_SP,
                resolveSecondaryLyricTextSizeSp(state.lyricSecondary),
            )
            val secondaryColor =
                (colors.primaryTextColor and COLOR_RGB_MASK) or (LYRIC_SECONDARY_ALPHA shl ALPHA_SHIFT)
            views.setTextColor(R.id.widget_lyric_secondary, secondaryColor)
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
                weight <= LYRIC_MEDIUM_WEIGHT -> LYRIC_PRIMARY_BILINGUAL_SP
                weight <= LYRIC_LONG_WEIGHT -> LYRIC_PRIMARY_BILINGUAL_MED_SP
                else -> LYRIC_PRIMARY_BILINGUAL_LONG_SP
            }
        } else {
            when {
                weight <= LYRIC_MEDIUM_WEIGHT -> LYRIC_PRIMARY_SINGLE_SP
                weight <= LYRIC_LONG_WEIGHT -> LYRIC_PRIMARY_SINGLE_MED_SP
                else -> LYRIC_PRIMARY_SINGLE_LONG_SP
            }
        }
    }

    private fun resolveSecondaryLyricTextSizeSp(text: String): Float =
        if (computeLyricVisualWeight(text) > LYRIC_SECONDARY_LONG_WEIGHT) {
            LYRIC_SECONDARY_LONG_SP
        } else {
            LYRIC_SECONDARY_SP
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
            total += if (ch.code <= LYRIC_ASCII_MAX) 1 else 2
        }
        return total
    }

    private fun applyVisualState(
        context: Context,
        views: RemoteViews,
        state: OriginWidgetState,
        colors: OriginSystemColors,
    ) {
        views.setInt(R.id.widget_btn_play_pause, "setColorFilter", colors.primaryTextColor)
        views.setInt(R.id.widget_btn_prev, "setColorFilter", colors.primaryTextColor)
        views.setInt(R.id.widget_btn_next, "setColorFilter", colors.primaryTextColor)
        views.setInt(R.id.widget_cover_placeholder, "setColorFilter", colors.secondaryTextColor)

        views.setTextViewText(
            R.id.widget_title,
            state.title.ifBlank { context.getString(R.string.widget_empty_title) },
        )
        views.setTextColor(R.id.widget_title, colors.primaryTextColor)

        views.setTextViewText(
            R.id.widget_artist,
            state.artist.ifBlank { context.getString(R.string.widget_empty_artist) },
        )
        views.setTextColor(R.id.widget_artist, colors.secondaryTextColor)

        val cover = state.coverBitmap
        if (cover != null && !cover.isRecycled) {
            views.setImageViewBitmap(R.id.widget_cover, cover)
            views.setViewVisibility(R.id.widget_cover, View.VISIBLE)
            views.setViewVisibility(R.id.widget_cover_placeholder, View.GONE)
        } else {
            views.setImageViewBitmap(R.id.widget_cover, null)
            views.setViewVisibility(R.id.widget_cover, View.GONE)
            views.setViewVisibility(R.id.widget_cover_placeholder, View.VISIBLE)
        }

        views.setImageViewResource(
            R.id.widget_btn_play_pause,
            if (state.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
        )

        views.setProgressBar(R.id.widget_progress, PROGRESS_MAX, state.progress, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorStateList(
                R.id.widget_progress,
                "setProgressTintList",
                ColorStateList.valueOf(colors.primaryTextColor),
            )
            val trackColor = (colors.primaryTextColor and COLOR_RGB_MASK) or (PROGRESS_TRACK_ALPHA shl ALPHA_SHIFT)
            views.setColorStateList(
                R.id.widget_progress,
                "setProgressBackgroundTintList",
                ColorStateList.valueOf(trackColor),
            )
        }
    }

    private fun bindClickActions(
        context: Context,
        views: RemoteViews,
        hostPkg: String,
    ) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(hostPkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val openAppPendingIntent =
                PendingIntent.getActivity(
                    context,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            views.setOnClickPendingIntent(R.id.widget_root, openAppPendingIntent)
            views.setOnClickPendingIntent(R.id.widget_header, openAppPendingIntent)
        }

        views.setOnClickPendingIntent(
            R.id.widget_btn_prev,
            createControlPendingIntent(context, hostPkg, HOST_ACTION_PREV, REQ_PREV),
        )
        views.setOnClickPendingIntent(
            R.id.widget_btn_play_pause,
            createControlPendingIntent(context, hostPkg, HOST_ACTION_TOGGLE_PLAY_PAUSE, REQ_PLAY_PAUSE),
        )
        views.setOnClickPendingIntent(
            R.id.widget_btn_next,
            createControlPendingIntent(context, hostPkg, HOST_ACTION_NEXT, REQ_NEXT),
        )
    }

    private fun resolveSystemColors(
        context: Context,
        state: OriginWidgetState,
        materialBundle: Bundle?,
        materialApplied: Boolean,
    ): OriginSystemColors {
        val isNight =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        if (materialApplied && materialBundle != null) {
            val darkSurface = VivoMaterialHelper.isDarkBlurSurface(materialBundle, isNight)
            return OriginSystemColors(
                cardBgColor = 0x00000000,
                primaryTextColor = if (darkSurface) BLUR_DARK_PRIMARY_TEXT else BLUR_LIGHT_PRIMARY_TEXT,
                secondaryTextColor = if (darkSurface) BLUR_DARK_SUB_TEXT else BLUR_LIGHT_SUB_TEXT,
                playBgColor = state.playBgColor ?: DEFAULT_PLAY_BG,
                playIconColor = state.playIconColor ?: DEFAULT_PLAY_ICON,
            )
        }

        val cardBgColor: Int
        val primaryTextColor: Int
        val secondaryTextColor: Int
        val fallbackPlayBg: Int

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            cardBgColor =
                context.getColor(
                    if (isNight) android.R.color.system_neutral1_900 else android.R.color.system_accent1_50,
                )
            primaryTextColor =
                context.getColor(
                    if (isNight) android.R.color.system_neutral1_50 else android.R.color.system_neutral1_900,
                )
            secondaryTextColor =
                context.getColor(
                    if (isNight) android.R.color.system_neutral2_300 else android.R.color.system_neutral2_600,
                )
            fallbackPlayBg =
                context.getColor(
                    if (isNight) android.R.color.system_accent1_400 else android.R.color.system_accent1_500,
                )
        } else {
            cardBgColor = if (isNight) FALLBACK_DARK_BG else FALLBACK_LIGHT_BG
            primaryTextColor = if (isNight) FALLBACK_DARK_TEXT else FALLBACK_LIGHT_TEXT
            secondaryTextColor = if (isNight) FALLBACK_DARK_SUBTEXT else FALLBACK_LIGHT_SUBTEXT
            fallbackPlayBg = DEFAULT_PLAY_BG
        }

        return OriginSystemColors(
            cardBgColor = cardBgColor,
            primaryTextColor = primaryTextColor,
            secondaryTextColor = secondaryTextColor,
            playBgColor = state.playBgColor ?: fallbackPlayBg,
            playIconColor = state.playIconColor ?: DEFAULT_PLAY_ICON,
        )
    }

    private fun createControlPendingIntent(
        context: Context,
        hostPkg: String,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent =
            Intent(action).apply {
                component = ComponentName(hostPkg, HOST_RECEIVER_CLASS)
            }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun requestHostSyncThrottled(context: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSyncRequestElapsedMs < SYNC_REQUEST_THROTTLE_MS) return
        lastSyncRequestElapsedMs = now
        requestHostSync(context)
    }

    private fun requestHostSync(context: Context) {
        val hostPkg = resolveHostPackage(context, getState(context).hostPackage)
        val syncIntent =
            Intent(HOST_ACTION_REQUEST_SYNC).apply {
                component = ComponentName(hostPkg, HOST_RECEIVER_CLASS)
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            }
        try {
            context.sendBroadcast(syncIntent)
        } catch (_: Exception) {
            // Host app may not be installed yet.
        }
    }

    private fun getState(context: Context): OriginWidgetState {
        cachedState?.let { return it }
        val loaded = loadState(context)
        cachedState = loaded
        return loaded
    }

    private fun saveState(
        context: Context,
        state: OriginWidgetState,
        coverBytes: ByteArray?,
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString(EXTRA_TITLE, state.title)
            putString(EXTRA_ARTIST, state.artist)
            putString(EXTRA_LYRIC_PRIMARY, state.lyricPrimary)
            putString(EXTRA_LYRIC_SECONDARY, state.lyricSecondary)
            putBoolean(EXTRA_HAS_SONG, state.hasSong)
            putBoolean(EXTRA_IS_PLAYING, state.isPlaying)
            putInt(EXTRA_PROGRESS, state.progress)
            putLong(EXTRA_POSITION_MS, state.positionMs)
            putLong(EXTRA_DURATION_MS, state.durationMs)
            if (state.playBgColor != null) putInt(EXTRA_PLAY_BG_COLOR, state.playBgColor) else remove(EXTRA_PLAY_BG_COLOR)
            if (state.playIconColor != null) {
                putInt(EXTRA_PLAY_ICON_COLOR, state.playIconColor)
            } else {
                remove(EXTRA_PLAY_ICON_COLOR)
            }
            if (state.hostPackage != null) putString(EXTRA_HOST_PACKAGE, state.hostPackage) else remove(EXTRA_HOST_PACKAGE)
            apply()
        }
        val coverFile = File(context.filesDir, COVER_CACHE_FILE)
        try {
            if (coverBytes != null && coverBytes.isNotEmpty()) {
                coverFile.writeBytes(coverBytes)
            } else if (coverFile.exists()) {
                coverFile.delete()
            }
        } catch (_: Exception) {
            // Ignore disk cache write errors.
        }
    }

    private fun saveProgress(
        context: Context,
        progress: Int,
        positionMs: Long,
        durationMs: Long,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(EXTRA_PROGRESS, progress)
            .putLong(EXTRA_POSITION_MS, positionMs)
            .putLong(EXTRA_DURATION_MS, durationMs)
            .apply()
    }

    private fun saveLyrics(
        context: Context,
        primary: String,
        secondary: String,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(EXTRA_LYRIC_PRIMARY, primary)
            .putString(EXTRA_LYRIC_SECONDARY, secondary)
            .putBoolean(EXTRA_HAS_SONG, true)
            .apply()
    }

    private fun loadState(context: Context): OriginWidgetState {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val coverFile = File(context.filesDir, COVER_CACHE_FILE)
        val cover =
            if (coverFile.exists()) {
                try {
                    BitmapFactory.decodeFile(coverFile.absolutePath)
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        val savedTitle = prefs.getString(EXTRA_TITLE, "").orEmpty()
        return OriginWidgetState(
            title = savedTitle,
            artist = prefs.getString(EXTRA_ARTIST, "").orEmpty(),
            lyricPrimary = prefs.getString(EXTRA_LYRIC_PRIMARY, "").orEmpty(),
            lyricSecondary = prefs.getString(EXTRA_LYRIC_SECONDARY, "").orEmpty(),
            hasSong = prefs.getBoolean(EXTRA_HAS_SONG, savedTitle.isNotBlank()),
            isPlaying = prefs.getBoolean(EXTRA_IS_PLAYING, false),
            progress = prefs.getInt(EXTRA_PROGRESS, 0).coerceIn(0, PROGRESS_MAX),
            positionMs = prefs.getLong(EXTRA_POSITION_MS, 0L).coerceAtLeast(0L),
            durationMs = prefs.getLong(EXTRA_DURATION_MS, 0L).coerceAtLeast(0L),
            playBgColor =
                if (prefs.contains(EXTRA_PLAY_BG_COLOR)) prefs.getInt(EXTRA_PLAY_BG_COLOR, DEFAULT_PLAY_BG) else null,
            playIconColor =
                if (prefs.contains(EXTRA_PLAY_ICON_COLOR)) {
                    prefs.getInt(EXTRA_PLAY_ICON_COLOR, DEFAULT_PLAY_ICON)
                } else {
                    null
                },
            coverBitmap = cover,
            hostPackage = prefs.getString(EXTRA_HOST_PACKAGE, null),
        )
    }

    private fun resolveHostPackage(
        context: Context,
        preferred: String?,
    ): String =
        when {
            preferred != null && preferred in ALLOWED_HOST_PACKAGES && isPackageInstalled(context, preferred) -> preferred
            isPackageInstalled(context, PKG_ORIGIN_OS) -> PKG_ORIGIN_OS
            else -> PKG_STANDARD
        }

    private fun isPackageInstalled(
        context: Context,
        packageName: String,
    ): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: Exception) {
            false
        }

    companion object {
        const val ACTION_SYNC_STATE = "org.melodist.widget.ACTION_SYNC_STATE"
        const val EXTRA_TITLE = "title"
        const val EXTRA_ARTIST = "artist"
        const val EXTRA_LYRIC_PRIMARY = "lyric_primary"
        const val EXTRA_LYRIC_SECONDARY = "lyric_secondary"
        const val EXTRA_HAS_SONG = "has_song"
        const val EXTRA_IS_PLAYING = "is_playing"
        const val EXTRA_PROGRESS = "progress"
        const val EXTRA_POSITION_MS = "position_ms"
        const val EXTRA_DURATION_MS = "duration_ms"
        const val EXTRA_PROGRESS_ONLY = "progress_only"
        const val EXTRA_LYRIC_ONLY = "lyric_only"
        const val EXTRA_PLAY_BG_COLOR = "play_bg_color"
        const val EXTRA_PLAY_ICON_COLOR = "play_icon_color"
        const val EXTRA_COVER_BYTES = "cover_bytes"
        const val EXTRA_HOST_PACKAGE = "host_package"

        private const val PKG_ORIGIN_OS = "com.tencent.qqmusic"
        private const val PKG_STANDARD = "org.melodist.mobile"
        private val ALLOWED_HOST_PACKAGES = setOf(PKG_ORIGIN_OS, PKG_STANDARD)
        private const val HOST_RECEIVER_CLASS = "org.melodist.mobile.widget.MelodistWidgetProvider"
        private const val HOST_ACTION_TOGGLE_PLAY_PAUSE =
            "org.melodist.mobile.widget.ACTION_TOGGLE_PLAY_PAUSE"
        private const val HOST_ACTION_PREV = "org.melodist.mobile.widget.ACTION_PREV"
        private const val HOST_ACTION_NEXT = "org.melodist.mobile.widget.ACTION_NEXT"
        private const val HOST_ACTION_REQUEST_SYNC = "org.melodist.mobile.widget.ACTION_REQUEST_SYNC"

        private const val REQ_PREV = 101
        private const val REQ_PLAY_PAUSE = 102
        private const val REQ_NEXT = 103

        private const val BLUR_DARK_PRIMARY_TEXT = 0xFFFFFFFF.toInt()
        private const val BLUR_DARK_SUB_TEXT = 0xD4FFFFFF.toInt()
        private const val BLUR_LIGHT_PRIMARY_TEXT = 0xFF1C1B24.toInt()
        private const val BLUR_LIGHT_SUB_TEXT = 0xFF3E3B49.toInt()

        private const val DEFAULT_PLAY_BG = 0xFFDE5D83.toInt()
        private const val DEFAULT_PLAY_ICON = 0xFFFFFFFF.toInt()
        private const val FALLBACK_DARK_BG = 0xFF1E1F26.toInt()
        private const val FALLBACK_LIGHT_BG = 0xFFEDEAF8.toInt()
        private const val FALLBACK_DARK_TEXT = 0xFFF4F3FA.toInt()
        private const val FALLBACK_LIGHT_TEXT = 0xFF1C1B24.toInt()
        private const val FALLBACK_DARK_SUBTEXT = 0xFFB0ADC0.toInt()
        private const val FALLBACK_LIGHT_SUBTEXT = 0xFF605D6C.toInt()

        private const val PREFS_NAME = "melodist_origin_widget_state"
        private const val COVER_CACHE_FILE = "widget_cover.png"
        private const val SYNC_REQUEST_THROTTLE_MS = 2_000L
        private const val PROGRESS_MAX = 1000
        private const val PROGRESS_TRACK_ALPHA = 56
        private const val MILLIS_PER_SECOND = 1000L
        private const val SECONDS_PER_MINUTE = 60L
        private const val SECONDS_PER_HOUR = 3600L
        private const val LYRIC_PRIMARY_BILINGUAL_SP = 17f
        private const val LYRIC_PRIMARY_BILINGUAL_MED_SP = 14.5f
        private const val LYRIC_PRIMARY_BILINGUAL_LONG_SP = 13f
        private const val LYRIC_PRIMARY_SINGLE_SP = 20f
        private const val LYRIC_PRIMARY_SINGLE_MED_SP = 17f
        private const val LYRIC_PRIMARY_SINGLE_LONG_SP = 14.5f
        private const val LYRIC_SECONDARY_SP = 14.5f
        private const val LYRIC_SECONDARY_LONG_SP = 13f
        private const val LYRIC_MEDIUM_WEIGHT = 28
        private const val LYRIC_LONG_WEIGHT = 46
        private const val LYRIC_SECONDARY_LONG_WEIGHT = 34
        private const val LYRIC_ASCII_MAX = 0x7F
        private const val LYRIC_SECONDARY_ALPHA = 215
        private const val COLOR_RGB_MASK = 0x00FFFFFF
        private const val ALPHA_SHIFT = 24

        private val stateLock = Any()

        @Volatile
        private var lastSyncRequestElapsedMs: Long = 0L

        @Volatile
        private var cachedState: OriginWidgetState? = null

        fun syncFromBundle(
            context: Context,
            bundle: Bundle,
        ) {
            WidgetProvider().applySyncBundle(context.applicationContext, bundle)
        }
    }
}
