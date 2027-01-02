package org.melodist.mobile

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import android.os.Process
import android.util.Log
import android.webkit.WebView
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MelodistMobileApp :
    Application(),
    SingletonImageLoader.Factory {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val corePlatformHooks: org.melodist.playback.CorePlatformHooks by lazy {
        val appContext = applicationContext
        org.melodist.playback.CorePlatformHooks(
            apiLogger = { priority, tag, message, throwable ->
                if (throwable != null) {
                    android.util.Log.println(priority, tag, "$message\n${android.util.Log.getStackTraceString(throwable)}")
                } else {
                    android.util.Log.println(priority, tag, message)
                }
            },
            onTrimMemory = { level ->
                org.melodist.data.cache.MemoryCacheRegistry
                    .trimMemory(level)
                try {
                    SingletonImageLoader.get(this@MelodistMobileApp).memoryCache?.clear()
                } catch (e: Exception) {
                    Log.w("MelodistMobileApp", "Operation failed", e)
                }
            },
            onClearImageCache = {
                try {
                    SingletonImageLoader.get(this@MelodistMobileApp).diskCache?.clear()
                    SingletonImageLoader.get(this@MelodistMobileApp).memoryCache?.clear()
                    true
                } catch (_: Exception) {
                    false
                }
            },
            isGuessRecommendPlaying = { org.melodist.playback.PlaybackManager.isRadioMode.value },
            scrobbleClientInfo =
                org.melodist.model.ScrobbleClientInfo(
                    mediaPlayer = "Melodist",
                    submissionClient = "Melodist Mobile",
                ),
            appVersion = BuildConfig.MELODIST_VERSION_NAME,
            maxRecentItems = org.melodist.data.RecentPlaybackManager.MOBILE_MAX_RECENT_ITEMS,
            dailyRecommendPreloader = { urls ->
                appScope.launch {
                    // 错峰延迟 1.5 秒，避开冷启动首屏布局、JIT 编译与主线程渲染高峰
                    kotlinx.coroutines.delay(1500)
                    val imageLoader = SingletonImageLoader.get(appContext)
                    val semaphore = kotlinx.coroutines.sync.Semaphore(2)
                    for (url in urls) {
                        semaphore.acquire()
                        try {
                            val request =
                                coil3.request.ImageRequest
                                    .Builder(appContext)
                                    .data(url)
                                    .memoryCachePolicy(coil3.request.CachePolicy.DISABLED)
                                    .diskCachePolicy(coil3.request.CachePolicy.ENABLED)
                                    .build()
                            imageLoader.execute(request)
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Log.w("MelodistMobileApp", "Daily recommend cover preload failed", e)
                        } finally {
                            semaphore.release()
                        }
                    }
                }
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        if (isWebProcess()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    WebView.setDataDirectorySuffix(WEB_PROCESS_SUFFIX)
                } catch (e: Exception) {
                    Log.w("MelodistMobileApp", "Failed to set WebView data directory suffix", e)
                }
            }
            return
        }
        org.melodist.playback.CoreBootstrap.initProcess(
            context = this,
            hooks = corePlatformHooks,
            deferEngineInit = true,
        )
        org.melodist.data.diag.DiagnosticLogHub.configureAppMetadata(
            linkedMapOf(
                "appName" to "Melodist Mobile",
                "versionName" to BuildConfig.MELODIST_VERSION_NAME,
                "versionCode" to BuildConfig.VERSION_CODE.toString(),
                "variant" to if (packageName == "com.tencent.qqmusic") "originOs" else "standard",
                "debuggable" to BuildConfig.DEBUG.toString(),
            ),
        )
        org.melodist.data.diag.DiagnosticLogHub.registerSnapshotProvider("Settings") {
            val s = org.melodist.data.AppSettingsManager.settings.value
            linkedMapOf(
                "enableAudioPassthrough" to s.enableAudioPassthrough.toString(),
                "enableUsbBitPerfect" to s.enableUsbBitPerfect.toString(),
                "enableLoudnessNormalization" to s.enableLoudnessNormalization.toString(),
                "enableLiveUpdateLyrics" to s.enableLiveUpdateLyrics.toString(),
                "enableHyperSuperIsland" to s.enableHyperSuperIsland.toString(),
                "enableWordByWordAnim" to s.enableWordByWordAnim.toString(),
                "themeMode" to s.themeMode.name,
                "amoledDark" to s.amoledDark.toString(),
                "enableMcpServer" to s.enableMcpServer.toString(),
            )
        }
        org.melodist.data.diag.MainThreadStallWatchdog
            .start()
        appScope.launch {
            org.melodist.data.AppLifecycleManager.isForeground.collect { isForeground ->
                org.melodist.data.diag.MainThreadStallWatchdog
                    .setForeground(isForeground)
            }
        }
        org.melodist.mobile.coloros.ColorOsLyricBridge
            .init()
        org.melodist.mobile.lyricisland.LyricIslandCoordinator
            .init(this)
        org.melodist.mobile.widget.MelodistWidgetUpdater
            .init(this)
        org.melodist.mobile.notification.DirectMessageNotifier
            .init(this)
        try {
            if (packageName == "com.tencent.qqmusic") {
                val serviceIntent =
                    android.content.Intent().apply {
                        setComponent(android.content.ComponentName("com.tencent.qqmusic", "com.tencent.qqmusic.third.api.QQMusicApiService"))
                    }
                startService(serviceIntent)
            }
        } catch (e: Exception) {
            Log.w("MelodistMobileApp", "Operation failed", e)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isWebProcess()) return
        org.melodist.mobile.widget.MelodistWidgetUpdater
            .updateAllWidgets(this)
    }

    private fun isWebProcess(): Boolean {
        val processName =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                getProcessName()
            } else {
                val pid = Process.myPid()
                val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager
                am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName
            }
        return processName?.endsWith(":$WEB_PROCESS_SUFFIX") == true
    }

    companion object {
        private const val WEB_PROCESS_SUFFIX = "web"
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val okHttpClient =
            OkHttpClient
                .Builder()
                .retryOnConnectionFailure(true)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .addInterceptor { chain: Interceptor.Chain ->
                    val original = chain.request()
                    val request =
                        original
                            .newBuilder()
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android 16; MelodistMobile) AppleWebKit/537.36")
                            .header("Referer", "https://y.qq.com/")
                            .build()
                    chain.proceed(request)
                }.build()

        return ImageLoader
            .Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }.memoryCache {
                MemoryCache
                    .Builder()
                    .maxSizePercent(context, 0.15)
                    .build()
            }.diskCache {
                DiskCache
                    .Builder()
                    .directory(context.cacheDir.resolve(org.melodist.data.cache.CacheDirs.IMAGE_CACHE))
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }.build()
    }
}
