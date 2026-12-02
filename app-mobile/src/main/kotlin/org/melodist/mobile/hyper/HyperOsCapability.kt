package org.melodist.mobile.hyper

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * HyperOS 3 焦点通知协议能力检测。
 */
internal object HyperOsCapability {
    private const val FOCUS_PROTOCOL_SETTING = "notification_focus_protocol"
    private const val PROTOCOL_HYPER_OS_3 = 3

    fun isHyperOs3(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return false
        }
        val protocol =
            runCatching {
                Settings.System.getInt(context.contentResolver, FOCUS_PROTOCOL_SETTING, 0)
            }.getOrDefault(0)
        return protocol == PROTOCOL_HYPER_OS_3
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }
}
