package org.melodist.mobile.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.melodist.playback.PlaybackManager

/**
 * 适配桌面与 vivo 智慧桌面（负一屏）的 4x2 音乐控制小组件。
 */
class MelodistWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        MelodistWidgetUpdater.invalidateWidgetPresenceCache()
        MelodistWidgetUpdater.init(context)
        MelodistWidgetUpdater.updateAllWidgets(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        MelodistWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onDeleted(
        context: Context,
        appWidgetIds: IntArray,
    ) {
        super.onDeleted(context, appWidgetIds)
        MelodistWidgetUpdater.invalidateWidgetPresenceCache()
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        MelodistWidgetUpdater.init(context)
        MelodistWidgetUpdater.updateAllWidgets(context, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        MelodistWidgetUpdater.init(context)
        MelodistWidgetUpdater.updateAllWidgets(context, intArrayOf(appWidgetId))
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        MelodistWidgetUpdater.init(context)
        when (action) {
            ACTION_TOGGLE_PLAY_PAUSE -> {
                runOnMain { PlaybackManager.togglePlayPause() }
            }

            ACTION_PREV -> {
                runOnMain { PlaybackManager.playPrevious() }
            }

            ACTION_NEXT -> {
                runOnMain { PlaybackManager.playNext() }
            }

            ACTION_REQUEST_SYNC -> {
                MelodistWidgetUpdater.updateAllWidgets(context)
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())

        const val ACTION_TOGGLE_PLAY_PAUSE = "org.melodist.mobile.widget.ACTION_TOGGLE_PLAY_PAUSE"
        const val ACTION_PREV = "org.melodist.mobile.widget.ACTION_PREV"
        const val ACTION_NEXT = "org.melodist.mobile.widget.ACTION_NEXT"
        const val ACTION_REQUEST_SYNC = "org.melodist.mobile.widget.ACTION_REQUEST_SYNC"
    }
}
