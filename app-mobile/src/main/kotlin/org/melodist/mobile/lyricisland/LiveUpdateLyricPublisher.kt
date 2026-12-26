package org.melodist.mobile.lyricisland

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.melodist.mobile.MainActivity
import org.melodist.mobile.hyper.HyperOsCapability

/**
 * Android 16+ (API 36+) 标准实况通知（Live Update）歌词发布器。
 */
internal object LiveUpdateLyricPublisher {
    private const val TAG = "LiveUpdateLyric"
    private const val CHANNEL_ID = "melodist_live_update_lyrics_v1"
    private const val CHANNEL_NAME = "实况歌词"
    private const val NOTIFICATION_ID = 0x4D4C5501
    private const val DEFAULT_ACCENT_COLOR = 0xFF3482FF.toInt()
    private const val PROGRESS_SEGMENT_MAX = 100
    private const val COMPACT_SLIDER_SEGMENTS = 4
    private const val REQ_CODE_OPEN_APP = 3601

    @Volatile
    private var isActive = false

    @Volatile
    private var channelEnsured = false

    fun isAvailable(context: Context): Boolean {
        if (!HyperOsCapability.isLiveUpdateSupported()) return false
        val hasPostPermission =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
        val notificationManager =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && hasPostPermission) {
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            } else {
                null
            }
        return notificationManager != null &&
            runCatching { notificationManager.canPostPromotedNotifications() }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun publish(
        context: Context,
        snapshot: LyricIslandSnapshot,
        coverBitmap: Bitmap? = null,
        accentColor: Int = DEFAULT_ACCENT_COLOR,
    ) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
        ensureChannel(notificationManager)

        val contentIntent =
            PendingIntent.getActivity(
                context,
                REQ_CODE_OPEN_APP,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(org.melodist.core.playback.R.drawable.ic_notification)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setColor(HyperOsCapability.resolveLiveUpdateNotificationColor(accentColor))

        if (snapshot.transLyric.isNotBlank()) {
            builder
                .setContentTitle(snapshot.displayLyric)
                .setContentText(snapshot.transLyric)
        } else {
            builder
                .setContentTitle(snapshot.subtitle)
                .setContentText(snapshot.displayLyric)
        }

        if (coverBitmap != null) {
            builder.setLargeIcon(coverBitmap)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder.setRequestPromotedOngoing(true)
            val shortText =
                if (HyperOsCapability.usesCompactProgressBarCapsule()) {
                    formatCompactProgressBar(snapshot.progressPercent)
                } else {
                    LyricIslandHelper.truncateCapsuleText(
                        text = snapshot.displayLyric,
                        maxUnits = HyperOsCapability.resolveLiveUpdateCapsuleMaxUnits(),
                    )
                }
            if (shortText.isNotBlank()) {
                builder.setShortCriticalText(shortText)
            }
            applyProgressStyle(builder, snapshot.progressPercent, accentColor)
        }

        runCatching {
            notificationManager.notify(NOTIFICATION_ID, builder.build())
            isActive = true
        }.onFailure { error ->
            Log.w(TAG, "Failed to post Live Update lyric notification", error)
        }
    }

    fun dismiss(context: Context) {
        if (!isActive) return
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
        try {
            notificationManager.cancel(NOTIFICATION_ID)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel Live Update notification", e)
        }
        isActive = false
    }

    private fun formatCompactProgressBar(progressPercent: Int): String {
        val clamped = progressPercent.coerceIn(0, PROGRESS_SEGMENT_MAX)
        val filledCount =
            ((clamped * COMPACT_SLIDER_SEGMENTS + PROGRESS_SEGMENT_MAX / 2) / PROGRESS_SEGMENT_MAX)
                .coerceIn(0, COMPACT_SLIDER_SEGMENTS)
        return CharArray(COMPACT_SLIDER_SEGMENTS) { index ->
            if (index < filledCount) '━' else '─'
        }.concatToString()
    }

    private fun applyProgressStyle(
        builder: NotificationCompat.Builder,
        progressPercent: Int,
        accentColor: Int,
    ) {
        val segment = NotificationCompat.ProgressStyle.Segment(PROGRESS_SEGMENT_MAX)
        segment.setColor(accentColor)
        val progressStyle =
            NotificationCompat
                .ProgressStyle()
                .setProgressSegments(arrayListOf(segment))
        if (progressPercent >= 0) {
            progressStyle
                .setStyledByProgress(true)
                .setProgress(progressPercent.coerceIn(0, PROGRESS_SEGMENT_MAX))
        } else {
            progressStyle.setProgressIndeterminate(true)
        }
        builder.setStyle(progressStyle)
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
                description = "Android 16+ 状态栏实况歌词通知"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            }
        notificationManager.createNotificationChannel(channel)
        channelEnsured = true
    }
}
