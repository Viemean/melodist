package org.melodist.tv.ui.theme

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private const val LOW_RAM_THRESHOLD_BYTES = 2560L * 1024L * 1024L

private object TvDevicePerformanceCache {
    @Volatile
    var isLowPerformance: Boolean? = null
}

/**
 * 判定当前设备是否为低内存/入门级 TV（系统标记 isLowRamDevice 或物理总内存低于 2.5 GiB，
 * 覆盖 1.5GB / 2GB 机型同时避免误伤 3GB 主流设备）
 */
fun isLowPerformanceTv(context: Context): Boolean {
    TvDevicePerformanceCache.isLowPerformance?.let { return it }
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val result =
        if (am == null) {
            false
        } else if (am.isLowRamDevice) {
            true
        } else {
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            memInfo.totalMem in 1L until LOW_RAM_THRESHOLD_BYTES
        }
    TvDevicePerformanceCache.isLowPerformance = result
    return result
}

@Composable
fun rememberIsLowPerformanceTv(): Boolean {
    val context = LocalContext.current
    return remember(context) { isLowPerformanceTv(context) }
}

/**
 * 遵循 Google Android TV 官方设计指南的响应式尺寸计算系统
 * 屏幕尺寸与比例适配
 */
data class TvWindowMetrics(
    val screenWidthDp: Dp,
    val screenHeightDp: Dp,
    val horizontalSafePadding: Dp,
    val verticalSafePadding: Dp,
    val heroCardHeight: Dp,
    val playerCoverSize: Dp,
    val trackCardWidth: Dp,
)

@Composable
fun rememberTvWindowMetrics(): TvWindowMetrics {
    val configuration = LocalConfiguration.current
    val width = configuration.screenWidthDp.dp
    val height = configuration.screenHeightDp.dp

    // Google TV 官方建议的安全区 Overscan 边距：约 5%~6%
    val horizontalSafe = (width * 0.055f).coerceIn(40.dp, 80.dp)
    val verticalSafe = (height * 0.055f).coerceIn(24.dp, 56.dp)

    // 正在播放卡片高度
    val heroHeight = (height * 0.46f).coerceIn(220.dp, 360.dp)

    val coverSize = (height * 0.56f).coerceIn(220.dp, 480.dp)

    // 推荐轨道卡片宽度：占屏幕宽度约 26%
    val trackWidth = (width * 0.26f).coerceIn(220.dp, 380.dp)

    return TvWindowMetrics(
        screenWidthDp = width,
        screenHeightDp = height,
        horizontalSafePadding = horizontalSafe,
        verticalSafePadding = verticalSafe,
        heroCardHeight = heroHeight,
        playerCoverSize = coverSize,
        trackCardWidth = trackWidth,
    )
}
