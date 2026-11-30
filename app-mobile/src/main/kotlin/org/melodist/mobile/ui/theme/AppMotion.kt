package org.melodist.mobile.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * 移动端分层动画规范：统一全屏转场、面板展开与容器内切换的时长与缓动曲线。
 */
object AppMotion {
    val DecelerateEasing = CubicBezierEasing(0.25f, 0.90f, 0.35f, 1f)
    val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val SheetEasing = CubicBezierEasing(0.35f, 0.0f, 0.25f, 1f)

    const val PAGE_DURATION_MS = 420
    const val PAGE_FADE_OUT_MS = 280
    const val SHEET_DURATION_MS = 320
    const val CONTAINER_ENTER_MS = 280
    const val CONTAINER_EXIT_MS = 190
    const val MICRO_ENTER_MS = 220
    const val MICRO_EXIT_MS = 180

    fun <T> pageSlideSpec(): TweenSpec<T> = tween(durationMillis = PAGE_DURATION_MS, easing = DecelerateEasing)

    fun pageFadeInSpec(): TweenSpec<Float> = tween(durationMillis = PAGE_DURATION_MS, easing = DecelerateEasing)

    fun pageFadeOutSpec(): TweenSpec<Float> = tween(durationMillis = PAGE_FADE_OUT_MS, easing = StandardEasing)

    fun sheetTweenSpec(): TweenSpec<Float> = tween(durationMillis = SHEET_DURATION_MS, easing = SheetEasing)

    fun sheetSpringSpec(): SpringSpec<Float> = spring(dampingRatio = 0.92f, stiffness = 220f)

    fun <T> containerEnterSpec(): TweenSpec<T> = tween(durationMillis = CONTAINER_ENTER_MS, easing = StandardEasing)

    fun <T> containerExitSpec(): TweenSpec<T> = tween(durationMillis = CONTAINER_EXIT_MS, easing = StandardEasing)

    fun <T> microEnterSpec(): TweenSpec<T> = tween(durationMillis = MICRO_ENTER_MS, easing = StandardEasing)

    fun <T> microExitSpec(): TweenSpec<T> = tween(durationMillis = MICRO_EXIT_MS, easing = StandardEasing)
}
