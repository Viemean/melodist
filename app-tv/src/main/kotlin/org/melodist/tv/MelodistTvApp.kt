package org.melodist.tv

import android.app.Application
import android.content.Context
import android.util.Log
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
import org.melodist.tv.tcl.TclBeidouBridge
import org.melodist.tv.ui.theme.isLowPerformanceTv
import java.util.concurrent.TimeUnit

class MelodistTvApp :
    Application(),
    SingletonImageLoader.Factory {
    val corePlatformHooks: org.melodist.playback.CorePlatformHooks by lazy {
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
                TclBeidouBridge.clearCachedArt()
                try {
                    SingletonImageLoader.get(this@MelodistTvApp).memoryCache?.clear()
                } catch (e: Exception) {
                    Log.w("MelodistTvApp", "Operation failed", e)
                }
            },
            onClearImageCache = {
                try {
                    SingletonImageLoader.get(this@MelodistTvApp).diskCache?.clear()
                    SingletonImageLoader.get(this@MelodistTvApp).memoryCache?.clear()
                    true
                } catch (_: Exception) {
                    false
                }
            },
            isGuessRecommendPlaying = { org.melodist.playback.PlaybackManager.isRadioMode.value },
            scrobbleClientInfo =
                org.melodist.model.ScrobbleClientInfo(
                    mediaPlayer = "Melodist",
                    submissionClient = "Melodist TV",
                ),
            appVersion = BuildConfig.VERSION_NAME,
        )
    }

    override fun onCreate() {
        super.onCreate()
        org.melodist.playback.CoreBootstrap.initProcess(
            context = this,
            hooks = corePlatformHooks,
            deferEngineInit = true,
        )
        TclBeidouBridge.init()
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
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; MelodistTV) AppleWebKit/537.36")
                            .header("Referer", "https://y.qq.com/")
                            .build()
                    chain.proceed(request)
                }.build()

        val isLowRam = isLowPerformanceTv(context)
        val memoryPercent = if (isLowRam) 0.10 else 0.15
        val tvIoDispatcher = Dispatchers.IO.limitedParallelism(4)

        return ImageLoader
            .Builder(context)
            .fetcherCoroutineContext(tvIoDispatcher)
            .decoderCoroutineContext(tvIoDispatcher)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }.memoryCache {
                MemoryCache
                    .Builder()
                    .maxSizePercent(context, memoryPercent)
                    .build()
            }.diskCache {
                DiskCache
                    .Builder()
                    .directory(context.cacheDir.resolve(org.melodist.data.cache.CacheDirs.IMAGE_CACHE))
                    .maxSizeBytes(256L * 1024 * 1024) // 256MB 磁盘缓存
                    .build()
            }.build()
    }
}
