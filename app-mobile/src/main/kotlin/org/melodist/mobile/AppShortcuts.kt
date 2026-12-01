package org.melodist.mobile

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppShortcutAction(
    val id: String,
    val intentAction: String,
    val label: String,
    @param:DrawableRes val iconResId: Int,
) {
    RECOGNIZE(
        id = "shortcut_recognize",
        intentAction = "org.melodist.mobile.ACTION_SHORTCUT_RECOGNIZE",
        label = "听歌识曲",
        iconResId = R.drawable.ic_shortcut_recognize,
    ),
    FAVORITES(
        id = "shortcut_favorites",
        intentAction = "org.melodist.mobile.ACTION_SHORTCUT_FAVORITES",
        label = "我的喜欢",
        iconResId = R.drawable.ic_shortcut_favorites,
    ),
    GUESS(
        id = "shortcut_guess",
        intentAction = "org.melodist.mobile.ACTION_SHORTCUT_GUESS",
        label = "猜你喜欢",
        iconResId = R.drawable.ic_shortcut_guess,
    ),
    RESUME(
        id = "shortcut_resume",
        intentAction = "org.melodist.mobile.ACTION_SHORTCUT_RESUME",
        label = "继续播放",
        iconResId = R.drawable.ic_shortcut_resume,
    ),
}

object AppShortcuts {
    private val _pendingActionFlow = MutableStateFlow<AppShortcutAction?>(null)
    val pendingActionFlow: StateFlow<AppShortcutAction?> = _pendingActionFlow.asStateFlow()

    fun registerShortcuts(context: Context) {
        val shortcuts =
            AppShortcutAction.entries.mapIndexed { index, entry ->
                val intent =
                    Intent(context, MainActivity::class.java).apply {
                        action = entry.intentAction
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                ShortcutInfoCompat
                    .Builder(context, entry.id)
                    .setShortLabel(entry.label)
                    .setLongLabel(entry.label)
                    .setIcon(IconCompat.createWithResource(context, entry.iconResId))
                    .setIntent(intent)
                    .setRank(index)
                    .build()
            }
        try {
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        } catch (e: Exception) {
            Log.w("AppShortcuts", "Failed to register dynamic shortcuts", e)
        }
    }

    fun handleIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        val matched = AppShortcutAction.entries.firstOrNull { it.intentAction == action } ?: return false
        _pendingActionFlow.value = matched
        return true
    }

    fun consume(action: AppShortcutAction) {
        if (_pendingActionFlow.value == action) {
            _pendingActionFlow.value = null
        }
    }
}
