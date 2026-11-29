package org.melodist.mobile.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 在横屏沉浸模式下，同步为 ModalBottomSheet 的独立 Dialog 窗口隐藏系统状态栏，
 * 避免弹窗打开时重新拉出状态栏导致底层界面高度跳变。
 */
@Composable
fun HideDialogStatusBarEffect(hideStatusBar: Boolean) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    DisposableEffect(window, view, hideStatusBar) {
        if (window != null && hideStatusBar && !view.isInEditMode) {
            val controller = WindowInsetsControllerCompat(window, view)
            val originalBehavior = controller.systemBarsBehavior
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.statusBars())
            onDispose {
                controller.systemBarsBehavior = originalBehavior
            }
        } else {
            onDispose {}
        }
    }
}
