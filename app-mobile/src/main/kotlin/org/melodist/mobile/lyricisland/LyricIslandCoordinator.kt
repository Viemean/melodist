package org.melodist.mobile.lyricisland

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.toArgb
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.data.AppSettingsManager
import org.melodist.mobile.hyper.HyperSuperIslandPublisher
import org.melodist.mobile.ui.player.components.PlayerMonetCacheManager
import org.melodist.mobile.ui.player.components.resolveMonetColors
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager

/**
 * 协调 Android 16+ 实况通知与 HyperOS 3 超级岛的歌词推送。
 */
object LyricIslandCoordinator {
    private const val TAG = "LyricIslandCoordinator"
    private const val MIN_RENDER_INTERVAL_MS = 1_500L
    private const val PAUSE_DISMISS_DELAY_MS = 1_500L
    private const val COVER_LOAD_SIZE_PX = 256
    private const val DEFAULT_ACCENT_COLOR = 0xFF3482FF.toInt()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val coordinatorDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + coordinatorDispatcher)

    @Volatile
    private var initialized = false

    private var appContext: Context? = null
    private var powerManager: PowerManager? = null
    private var collectJob: Job? = null
    private var coverLoadJob: Job? = null
    private var pauseDismissJob: Job? = null
    private var pendingRenderJob: Job? = null
    private var pendingSnapshot: LyricIslandSnapshot? = null
    private var lastRenderElapsedMs = 0L
    private var lastDispatchedKey: String? = null
    private var cachedCoverKey: String? = null
    private var cachedCoverBitmap: Bitmap? = null
    private var cachedAccentColor: Int = DEFAULT_ACCENT_COLOR

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            val applicationContext = context.applicationContext
            appContext = applicationContext
            powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            HyperSuperIslandPublisher.init(applicationContext)
            startCollecting()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun startCollecting() {
        collectJob?.cancel()
        collectJob =
            scope.launch {
                val trackFlow =
                    combine(
                        PlaybackManager.currentSong,
                        PlaybackManager.isPlaying,
                        PlaybackManager.lyrics,
                    ) { song, isPlaying, lyrics -> Triple(song, isPlaying, lyrics) }
                val timingFlow =
                    combine(
                        PlaybackManager.currentPositionMs
                            .map { pos -> if (pos <= 0L) 0L else (pos / 500L) * 500L }
                            .distinctUntilChanged(),
                        PlaybackManager.durationMs,
                        PlaybackManager.currentLyricOffsetMs,
                    ) { positionMs, durationMs, offsetMs -> Triple(positionMs, durationMs, offsetMs) }
                val settingsFlow =
                    AppSettingsManager.settings
                        .map {
                            LyricIslandSettings(
                                liveUpdateEnabled = it.enableLiveUpdateLyrics,
                                hyperSuperIslandEnabled = it.enableHyperSuperIsland,
                                showBilingualLyrics = it.showBilingualLyrics,
                                translationOnly = it.islandLyricTransOnly,
                            )
                        }.distinctUntilChanged()
                settingsFlow
                    .flatMapLatest { lyricSettings ->
                        if (!lyricSettings.liveUpdateEnabled && !lyricSettings.hyperSuperIslandEnabled) {
                            appContext?.let { dismissAll(it) }
                            emptyFlow()
                        } else {
                            combine(trackFlow, timingFlow) { track, timing ->
                                PlaybackSnapshotInput(
                                    song = track.first,
                                    isPlaying = track.second,
                                    lyrics = track.third,
                                    positionMs = timing.first,
                                    durationMs = timing.second,
                                    offsetMs = timing.third,
                                    liveUpdateEnabled = lyricSettings.liveUpdateEnabled,
                                    hyperSuperIslandEnabled = lyricSettings.hyperSuperIslandEnabled,
                                    showBilingualLyrics = lyricSettings.showBilingualLyrics,
                                    translationOnly = lyricSettings.translationOnly,
                                )
                            }
                        }
                    }.collect { input ->
                        handlePlaybackUpdate(input)
                    }
            }
    }

    private fun handlePlaybackUpdate(input: PlaybackSnapshotInput) {
        val context = appContext ?: return
        val song = input.song
        if (song == null) {
            dismissAll(context)
        } else if (!input.isPlaying) {
            schedulePauseDismiss(context)
        } else {
            pauseDismissJob?.cancel()
            pauseDismissJob = null

            val screenInteractive = powerManager?.isInteractive ?: true
            val snapshot =
                LyricIslandHelper.buildSnapshot(
                    song = song,
                    lyrics = input.lyrics,
                    positionMs = input.positionMs,
                    durationMs = input.durationMs,
                    offsetMs = input.offsetMs,
                    isPlaying = true,
                    screenInteractive = screenInteractive,
                    showBilingualLyrics = input.showBilingualLyrics,
                    translationOnly = input.translationOnly,
                )

            if (!input.liveUpdateEnabled) {
                LiveUpdateLyricPublisher.dismiss(context)
            }
            if (!input.hyperSuperIslandEnabled) {
                HyperSuperIslandPublisher.dismiss(context)
            }
            val effectiveDispatchKey =
                "${snapshot.dispatchKey}|${input.liveUpdateEnabled}|${input.hyperSuperIslandEnabled}"
            if (effectiveDispatchKey != lastDispatchedKey) {
                renderThrottled(context, snapshot)
            }
            ensureCoverLoaded(
                context = context,
                song = song,
                snapshot = snapshot,
                needsCoverBitmap = input.liveUpdateEnabled,
            )
        }
    }

    fun onShizukuPermissionChanged() {
        if (appContext == null) return
        scope.launch {
            lastDispatchedKey = null
            val settings = AppSettingsManager.settings.value
            handlePlaybackUpdate(
                PlaybackSnapshotInput(
                    song = PlaybackManager.currentSong.value,
                    isPlaying = PlaybackManager.isPlaying.value,
                    lyrics = PlaybackManager.lyrics.value,
                    positionMs = PlaybackManager.currentPositionMs.value,
                    durationMs = PlaybackManager.durationMs.value,
                    offsetMs = PlaybackManager.currentLyricOffsetMs.value,
                    liveUpdateEnabled = settings.enableLiveUpdateLyrics,
                    hyperSuperIslandEnabled = settings.enableHyperSuperIsland,
                    showBilingualLyrics = settings.showBilingualLyrics,
                    translationOnly = settings.islandLyricTransOnly,
                ),
            )
        }
    }

    private fun renderThrottled(
        context: Context,
        snapshot: LyricIslandSnapshot,
    ) {
        val now = SystemClock.elapsedRealtime()
        val remaining = (lastRenderElapsedMs + MIN_RENDER_INTERVAL_MS - now).coerceAtLeast(0L)
        if (remaining == 0L) {
            pendingRenderJob?.cancel()
            pendingRenderJob = null
            pendingSnapshot = null
            lastRenderElapsedMs = now
            dispatch(context, snapshot)
            return
        }

        pendingSnapshot = snapshot
        pendingRenderJob?.cancel()
        pendingRenderJob =
            scope.launch {
                delay(remaining)
                val latest = pendingSnapshot ?: return@launch
                pendingSnapshot = null
                pendingRenderJob = null
                lastRenderElapsedMs = SystemClock.elapsedRealtime()
                dispatch(context, latest)
            }
    }

    private fun dispatch(
        context: Context,
        snapshot: LyricIslandSnapshot,
    ) {
        val settings = AppSettingsManager.settings.value
        val liveUpdateEnabled = settings.enableLiveUpdateLyrics
        val hyperSuperIslandEnabled = settings.enableHyperSuperIsland
        lastDispatchedKey = "${snapshot.dispatchKey}|$liveUpdateEnabled|$hyperSuperIslandEnabled"
        val coverKey = "${snapshot.songMid}|${snapshot.coverUrl}"
        val coverBitmap = if (coverKey == cachedCoverKey) cachedCoverBitmap else null
        val accentColor = if (coverKey == cachedCoverKey) cachedAccentColor else DEFAULT_ACCENT_COLOR

        if (hyperSuperIslandEnabled && HyperSuperIslandPublisher.isAvailable(context)) {
            LiveUpdateLyricPublisher.dismiss(context)
            HyperSuperIslandPublisher.publish(context, snapshot, accentColor)
            return
        }

        HyperSuperIslandPublisher.dismiss(context)

        if (liveUpdateEnabled && LiveUpdateLyricPublisher.isAvailable(context)) {
            LiveUpdateLyricPublisher.publish(
                context = context,
                snapshot = snapshot,
                coverBitmap = coverBitmap,
                accentColor = accentColor,
            )
            return
        }

        LiveUpdateLyricPublisher.dismiss(context)
    }

    private fun ensureCoverLoaded(
        context: Context,
        song: Song,
        snapshot: LyricIslandSnapshot,
        needsCoverBitmap: Boolean,
    ) {
        val coverKey = "${snapshot.songMid}|${snapshot.coverUrl}"
        if (coverKey == cachedCoverKey) return

        cachedCoverKey = coverKey
        cachedCoverBitmap = null
        cachedAccentColor = DEFAULT_ACCENT_COLOR
        coverLoadJob?.cancel()

        if (!needsCoverBitmap) {
            val cachedMonet = PlayerMonetCacheManager.get(song.songMid)
            if (cachedMonet != null) {
                val isNight =
                    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                        Configuration.UI_MODE_NIGHT_YES
                cachedAccentColor = cachedMonet.getAccentColor(isNight).toArgb()
                val currentSnapshot = pendingSnapshot ?: snapshot
                if (currentSnapshot.songMid == song.songMid) {
                    renderThrottled(context, currentSnapshot)
                }
                return
            }
        }

        val coverUrl = snapshot.coverUrl
        if (coverUrl.isBlank()) return

        coverLoadJob =
            scope.launch(Dispatchers.IO) {
                try {
                    val request =
                        ImageRequest
                            .Builder(context)
                            .data(coverUrl)
                            .size(COVER_LOAD_SIZE_PX, COVER_LOAD_SIZE_PX)
                            .precision(Precision.INEXACT)
                            .allowHardware(false)
                            .build()
                    val result = SingletonImageLoader.get(context).execute(request)
                    val rawBitmap = (result as? SuccessResult)?.image?.toBitmap() ?: return@launch
                    val cachedMonet = PlayerMonetCacheManager.get(song.songMid)
                    val monetColors =
                        cachedMonet ?: resolveMonetColors(Palette.from(rawBitmap).generate()).also {
                            if (song.songMid.isNotBlank()) {
                                PlayerMonetCacheManager.put(song.songMid, it)
                            }
                        }
                    val isNight =
                        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                            Configuration.UI_MODE_NIGHT_YES
                    val accentColor = monetColors.getAccentColor(isNight).toArgb()

                    withContext(coordinatorDispatcher) {
                        if (cachedCoverKey != coverKey) return@withContext
                        cachedCoverBitmap = rawBitmap
                        cachedAccentColor = accentColor
                        val currentSnapshot = pendingSnapshot ?: snapshot
                        if (currentSnapshot.songMid == song.songMid) {
                            renderThrottled(context, currentSnapshot)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load cover for lyric island: $coverUrl", e)
                }
            }
    }

    private fun schedulePauseDismiss(context: Context) {
        if (pauseDismissJob?.isActive == true) return
        pauseDismissJob =
            scope.launch {
                delay(PAUSE_DISMISS_DELAY_MS)
                dismissAll(context)
            }
    }

    private fun dismissAll(context: Context) {
        pauseDismissJob?.cancel()
        pauseDismissJob = null
        coverLoadJob?.cancel()
        coverLoadJob = null
        pendingRenderJob?.cancel()
        pendingRenderJob = null
        pendingSnapshot = null
        lastDispatchedKey = null
        cachedCoverKey = null
        cachedCoverBitmap = null
        cachedAccentColor = DEFAULT_ACCENT_COLOR
        lastRenderElapsedMs = 0L
        LiveUpdateLyricPublisher.dismiss(context)
        HyperSuperIslandPublisher.dismiss(context)
    }

    private data class LyricIslandSettings(
        val liveUpdateEnabled: Boolean,
        val hyperSuperIslandEnabled: Boolean,
        val showBilingualLyrics: Boolean,
        val translationOnly: Boolean,
    )

    private data class PlaybackSnapshotInput(
        val song: Song?,
        val isPlaying: Boolean,
        val lyrics: List<LyricLine>,
        val positionMs: Long,
        val durationMs: Long,
        val offsetMs: Long,
        val liveUpdateEnabled: Boolean,
        val hyperSuperIslandEnabled: Boolean,
        val showBilingualLyrics: Boolean,
        val translationOnly: Boolean,
    )
}
