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
        org.melodist.api.ApiLogger.logger = { priority, tag, message, throwable ->
            if (throwable != null) {
                android.util.Log.println(priority, tag, "$message\n${android.util.Log.getStackTraceString(throwable)}")
            } else {
                android.util.Log.println(priority, tag, message)
            }
        }
        org.melodist.data.AppLifecycleManager
            .init(this)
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
        org.melodist.data.AppLifecycleManager.onTrimMemoryAction = { level ->
            org.melodist.data.cache.MemoryCacheRegistry
                .trimMemory(level)
            try {
                SingletonImageLoader.get(this@MelodistMobileApp).memoryCache?.clear()
            } catch (e: Exception) {
                Log.w("MelodistMobileApp", "Operation failed", e)
            }
        }
        org.melodist.data.AppSettingsManager
            .init(this)
        org.melodist.data.ListeningStatsManager
            .init(this)
        org.melodist.data.LyricCacheManager
            .init(this)
        appScope.launch {
            org.melodist.playback.AudioQualityAuditor
                .cleanOrphanProbeFiles(this@MelodistMobileApp)
        }
        org.melodist.data.AppSettingsManager.imageCacheClearAction = {
            try {
                SingletonImageLoader.get(this@MelodistMobileApp).diskCache?.clear()
                SingletonImageLoader.get(this@MelodistMobileApp).memoryCache?.clear()
                true
            } catch (_: Exception) {
                false
            }
        }
        org.melodist.data.UserSessionManager
            .init(this)
        org.melodist.playback.PlaybackManager
            .init(this, deferEngineInit = true)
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
