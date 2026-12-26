package org.melodist.mobile.hyper

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Bundle
import android.util.Log
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.melodist.mobile.MainActivity
import org.melodist.mobile.lyricisland.LyricIslandSnapshot

/**
 * HyperOS 3 超级岛歌词发布器。
 */
internal object HyperSuperIslandPublisher {
    private const val TAG = "HyperSuperIsland"
    private const val CHANNEL_ID = "melodist_hyper_super_island_v1"
    private const val CHANNEL_NAME = "超级岛歌词"
    private const val NOTIFICATION_ID = 0x4D485901
    private const val XMSF_TIMED_CUT_MS = 2_500L
    private const val REQ_CODE_OPEN_APP = 3602
    private const val DEFAULT_ACCENT_COLOR = 0xFF3482FF.toInt()
    private const val MIN_ISLAND_ICON_LUMINANCE = 0.35
    private const val ISLAND_ICON_WHITE_BLEND = 0.55f
    private const val EXTRA_FOCUS_PARAM = "miui.focus.param"
    private const val EXTRA_FOCUS_PICS = "miui.focus.pics"
    private const val KEY_PIC_APP = "miui.focus.pic_app"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val networkMutex = Mutex()

    @Volatile
    private var unavailableForSession = false

    @Volatile
    private var isActive = false

    @Volatile
    private var channelEnsured = false

    @Volatile
    private var xmsfBlocked = false

    @Volatile
    private var dispatchGeneration = 0L

    private var networkJob: Job? = null

    fun init(context: Context) {
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            networkMutex.withLock {
                ShizukuXmsfBypass.recoverIfNeeded(appContext)
            }
        }
    }

    fun isAvailable(context: Context): Boolean {
        if (unavailableForSession) return false
        return HyperOsCapability.isHyperOs3(context) &&
            HyperOsCapability.hasNotificationPermission(context) &&
            ShizukuXmsfBypass.isShizukuReady()
    }

    fun publish(
        context: Context,
        snapshot: LyricIslandSnapshot,
        accentColor: Int = DEFAULT_ACCENT_COLOR,
    ) {
        if (unavailableForSession) return
        val appContext = context.applicationContext
        val notification =
            runCatching {
                buildFocusNotification(appContext, snapshot, accentColor)
            }.onFailure { error ->
                if (error is LinkageError) {
                    unavailableForSession = true
                }
                Log.w(TAG, "Failed to build HyperOS Focus V3 notification", error)
            }.getOrNull() ?: return

        val generation =
            synchronized(this) {
                networkJob?.cancel()
                ++dispatchGeneration
            }
        val job =
            scope.launch(Dispatchers.IO) {
                networkMutex.withLock {
                    if (generation != dispatchGeneration) return@withLock
                    if (!xmsfBlocked) {
                        val blocked =
                            withContext(NonCancellable) {
                                ShizukuXmsfBypass.setXmsfNetworkingEnabled(appContext, enabled = false)
                            }
                        if (blocked) {
                            xmsfBlocked = true
                        }
                    }
                    if (generation != dispatchGeneration) {
                        restoreXmsfIfBlocked(appContext)
                        return@withLock
                    }
                    postNotification(appContext, notification)
                    if (!xmsfBlocked) return@withLock
                    try {
                        delay(XMSF_TIMED_CUT_MS)
                    } catch (_: CancellationException) {
                        return@withLock
                    }
                    if (generation == dispatchGeneration) {
                        restoreXmsfIfBlocked(appContext)
                    }
                }
            }
        synchronized(this) {
            if (generation == dispatchGeneration) {
                networkJob = job
            } else {
                job.cancel()
            }
        }
    }

    fun dismiss(context: Context) {
        if (!isActive && !xmsfBlocked) return
        val appContext = context.applicationContext
        val generation =
            synchronized(this) {
                networkJob?.cancel()
                networkJob = null
                ++dispatchGeneration
            }

        val notificationManager =
            appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        try {
            notificationManager?.cancel(NOTIFICATION_ID)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel HyperOS Super Island notification", e)
        }
        isActive = false

        scope.launch(Dispatchers.IO) {
            networkMutex.withLock {
                if (generation == dispatchGeneration) {
                    restoreXmsfIfBlocked(appContext)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun postNotification(
        context: Context,
        notification: Notification,
    ) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
        ensureChannel(notificationManager)
        runCatching {
            notificationManager.notify(NOTIFICATION_ID, notification)
            isActive = true
        }.onFailure { error ->
            Log.w(TAG, "Failed to post HyperOS Super Island notification", error)
        }
    }

    private suspend fun restoreXmsfIfBlocked(context: Context) {
        if (!xmsfBlocked) return
        val restored =
            withContext(NonCancellable) {
                ShizukuXmsfBypass.setXmsfNetworkingEnabled(context, enabled = true)
            }
        if (restored) {
            xmsfBlocked = false
        }
    }

    private fun buildFocusNotification(
        context: Context,
        snapshot: LyricIslandSnapshot,
        accentColor: Int,
    ): Notification {
        val contentIntent =
            PendingIntent.getActivity(
                context,
                REQ_CODE_OPEN_APP,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val islandIconColor = resolveIslandIconColor(accentColor)
        val accentHex = String.format("#FF%06X", 0xFFFFFF and islandIconColor)
        val focusParam =
            HyperFocusV3PayloadBuilder.buildParamJson(
                snapshot = snapshot,
                packageName = context.packageName,
                hasIslandArtwork = false,
                accentHex = accentHex,
            )
        val picsBundle =
            Bundle().apply {
                putParcelable(
                    KEY_PIC_APP,
                    Icon
                        .createWithResource(
                            context,
                            org.melodist.core.playback.R.drawable.ic_notification,
                        ).setTint(islandIconColor),
                )
            }
        val focusExtras =
            Bundle().apply {
                putString(EXTRA_FOCUS_PARAM, focusParam)
                putBundle(EXTRA_FOCUS_PICS, picsBundle)
            }

        return Notification
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(org.melodist.core.playback.R.drawable.ic_notification)
            .setColor(islandIconColor)
            .setContentTitle(snapshot.fullLyric)
            .setContentText(snapshot.subtitle)
            .setSubText(context.packageName)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addExtras(focusExtras)
            .build()
    }

    private fun resolveIslandIconColor(accentColor: Int): Int {
        if (ColorUtils.calculateLuminance(accentColor) >= MIN_ISLAND_ICON_LUMINANCE) {
            return accentColor
        }
        return ColorUtils.blendARGB(accentColor, Color.WHITE, ISLAND_ICON_WHITE_BLEND)
    }

    private fun ensureChannel(notificationManager: NotificationManager) {
        if (channelEnsured) return
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) {
            channelEnsured = true
            return
        }
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "HyperOS 3 超级岛歌词焦点通知"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            }
        notificationManager.createNotificationChannel(channel)
        channelEnsured = true
    }
}
