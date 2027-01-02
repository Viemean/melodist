package org.melodist.mobile.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.melodist.data.AppSettingsManager
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import java.io.ByteArrayOutputStream

private class CachedEncodedOriginCover(
    val bitmap: Bitmap,
    val pngBytes: ByteArray,
)

/**
 * 负责与 OriginOS 独立小组件进程（com.tme.vivowidget）通过 ContentProvider/Broadcast 同步播放状态。
 */
internal object OriginWidgetSyncBridge {
    private const val TAG = "MelodistWidgetUpdater"
    private const val ORIGIN_WIDGET_PKG = "com.tme.vivowidget"
    private const val ORIGIN_WIDGET_RECEIVER = "com.tme.vivowidget.WidgetProvider"
    private const val ORIGIN_SYNC_AUTHORITY = "com.tme.vivowidget.sync"
    private const val ORIGIN_SYNC_METHOD = "sync_state"
    private const val ORIGIN_ACTION_SYNC_STATE = "org.melodist.widget.ACTION_SYNC_STATE"
    private const val COVER_COMPRESS_QUALITY = 90

    private val originSyncDispatcher = Dispatchers.IO.limitedParallelism(1)

    @Volatile
    private var cachedOriginCover: CachedEncodedOriginCover? = null

    fun isOriginWidgetInstalled(context: Context): Boolean =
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

    fun pushState(
        scope: CoroutineScope,
        context: Context,
        song: Song?,
        coverBitmap: Bitmap?,
        playBtnBgColor: Int,
        playBtnIconColor: Int,
        progress: Int,
        positionMs: Long,
        durationMs: Long,
    ) {
        val appContext = context.applicationContext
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
                    putInt("play_bg_color", playBtnBgColor)
                    putInt("play_icon_color", playBtnIconColor)
                    putByteArray("cover_bytes", coverBytes)
                    putString("host_package", hostPkg)
                }
            sendOriginSyncPayloadBlocking(appContext, payload)
        }
    }

    fun pushLyrics(
        scope: CoroutineScope,
        context: Context,
        display: WidgetLyricDisplay,
    ) {
        val payload =
            Bundle().apply {
                putBoolean("lyric_only", true)
                putString("lyric_primary", display.primary)
                putString("lyric_secondary", display.secondary)
            }
        dispatchOriginSyncPayload(scope, context.applicationContext, payload)
    }

    fun pushProgress(
        scope: CoroutineScope,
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
        dispatchOriginSyncPayload(scope, context.applicationContext, payload)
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
            ByteArrayOutputStream().use { stream ->
                coverBitmap.compress(Bitmap.CompressFormat.PNG, COVER_COMPRESS_QUALITY, stream)
                stream.toByteArray()
            }
        cachedOriginCover = CachedEncodedOriginCover(bitmap = coverBitmap, pngBytes = encoded)
        return encoded
    }

    private fun dispatchOriginSyncPayload(
        scope: CoroutineScope,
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
}
