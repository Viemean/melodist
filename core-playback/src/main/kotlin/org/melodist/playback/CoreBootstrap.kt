package org.melodist.playback

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.melodist.api.ApiLogger
import org.melodist.data.AppLifecycleManager
import org.melodist.data.AppSettingsManager
import org.melodist.data.DailyRecommendCacheManager
import org.melodist.data.FavoriteArtistsManager
import org.melodist.data.GuessRecommendCacheManager
import org.melodist.data.ListeningStatsManager
import org.melodist.data.LocalMusicManager
import org.melodist.data.LyricCacheManager
import org.melodist.data.MessageCenterCacheManager
import org.melodist.data.MillionRecommendCacheManager
import org.melodist.data.RecentPlaybackManager
import org.melodist.data.RecommendFeedCacheManager
import org.melodist.data.SearchKeywordHistoryManager
import org.melodist.data.UserLibraryCacheManager
import org.melodist.data.UserSessionManager
import org.melodist.data.WebDavManager
import org.melodist.data.download.DownloadManager
import org.melodist.data.scrobble.ScrobbleManager
import org.melodist.model.ScrobbleClientInfo

/**
 * 宿主端提供的平台级回调与配置契约。
 */
data class CorePlatformHooks(
    val apiLogger: (priority: Int, tag: String, message: String, throwable: Throwable?) -> Unit,
    val onTrimMemory: (level: Int) -> Unit,
    val onClearImageCache: suspend () -> Boolean,
    val isGuessRecommendPlaying: () -> Boolean,
    val scrobbleClientInfo: ScrobbleClientInfo,
    val appVersion: String,
    val maxRecentItems: Int = RecentPlaybackManager.MAX_RECENT_ITEMS,
    val dailyRecommendPreloader: ((List<String>) -> Unit)? = null,
)

/**
 * 核心层初始化入口，按顺序幂等初始化 `core-api`、`core-data` 与 `core-playback`。
 */
object CoreBootstrap {
    private val bootstrapScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var processInitialized = false

    @Volatile
    private var foregroundInitialized = false

    @Volatile
    private var deferredInitialized = false

    /**
     * 进程级核心初始化（在 `Application.onCreate` 调用）。
     */
    fun initProcess(
        context: Context,
        hooks: CorePlatformHooks,
        deferEngineInit: Boolean = true,
    ) {
        if (processInitialized) return
        synchronized(this) {
            if (processInitialized) return
            val app = context.applicationContext
            ApiLogger.logger = hooks.apiLogger
            (app as? Application)?.let { AppLifecycleManager.init(it) }
            AppLifecycleManager.onTrimMemoryAction = hooks.onTrimMemory
            AppSettingsManager.init(app)
            AppSettingsManager.imageCacheClearAction = hooks.onClearImageCache
            ListeningStatsManager.init(app)
            LyricCacheManager.init(app)
            UserSessionManager.init(app)
            PlaybackManager.init(app, deferEngineInit = deferEngineInit)
            bootstrapScope.launch {
                AudioQualityAuditor.cleanOrphanProbeFiles(app)
            }
            processInitialized = true
        }
    }

    /**
     * 前台核心缓存与设备能力初始化（在 `MainActivity.onCreate` 调用）。
     */
    fun initForeground(
        context: Context,
        hooks: CorePlatformHooks,
    ) {
        val app = context.applicationContext
        initProcess(app, hooks)
        if (foregroundInitialized) return
        synchronized(this) {
            if (foregroundInitialized) return
            DailyRecommendCacheManager.init(app, hooks.dailyRecommendPreloader)
            UserLibraryCacheManager.init(app)
            GuessRecommendCacheManager.init(app)
            GuessRecommendCacheManager.isPlayingPredicate = hooks.isGuessRecommendPlaying
            RecommendFeedCacheManager.init(app)
            MillionRecommendCacheManager.init(app)
            RecentPlaybackManager.init(app, maxRecentItems = hooks.maxRecentItems)
            ScrobbleManager.init(
                context = app,
                clientInfo = hooks.scrobbleClientInfo,
                appVersion = hooks.appVersion,
            )
            bootstrapScope.launch(Dispatchers.Default) {
                DeviceAudioCapability.init(app)
            }
            val restoredMid =
                PlaybackManager.currentSong.value
                    ?.songMid
                    .orEmpty()
            if (restoredMid.startsWith("webdav_")) {
                bootstrapScope.launch { WebDavManager.init(app) }
            } else if (restoredMid.startsWith("local_")) {
                bootstrapScope.launch { LocalMusicManager.init(app) }
            }
            foregroundInitialized = true
        }
    }

    /**
     * 错峰延迟初始化非首屏管理器（在主屏渲染稳定后的后台协程中调用）。
     */
    fun initDeferredManagers(
        context: Context,
        includeMobileOnly: Boolean = true,
    ) {
        if (deferredInitialized) return
        synchronized(this) {
            if (deferredInitialized) return
            val app = context.applicationContext
            FavoriteArtistsManager.init(app)
            SearchKeywordHistoryManager.init(app)
            WebDavManager.init(app)
            LocalMusicManager.init(app)
            if (includeMobileOnly) {
                DownloadManager.init(app)
                MessageCenterCacheManager.init(app)
            }
            deferredInitialized = true
        }
    }
}
