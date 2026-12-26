package org.melodist.mobile.acr

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import coil3.load
import coil3.size.Scale
import org.melodist.data.AppSettingsManager
import org.melodist.mobile.ui.theme.resolveMobileColorScheme
import org.melodist.model.Song
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

internal sealed interface FloatingAcrState {
    data object Collapsed : FloatingAcrState

    data class Listening(
        val audioEnergy: Float = 0f,
    ) : FloatingAcrState

    data class ExpandedResult(
        val song: Song,
    ) : FloatingAcrState

    data class Failed(
        val message: String,
    ) : FloatingAcrState
}

/**
 * 原生 Android View 悬浮窗控制器，复用应用内 Material 3 Expressive 主题配色与动效规范。
 */
internal class AcrFloatingOverlayView(
    private val context: Context,
    private val onIconClick: () -> Unit,
    private val onCancelClick: () -> Unit,
    private val onPlayClick: (Song) -> Unit,
    private val onCollapseClick: () -> Unit,
    private val onDismissOverlay: () -> Unit,
) {
    private data class OverlayPalette(
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val surfaceContainerHigh: Int,
        val surfaceContainerHighest: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val outlineVariant: Int,
        val errorContainer: Int,
        val onErrorContainer: Int,
    )

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val compactSizePx = dp(56)
    private val expandedWidthPx = dp(304)
    private val expandedHeightPx = dp(56)
    private val pillCornerPx = compactSizePx / 2f
    private val wrapperPadH = dp(6)
    private val wrapperPadTop = dp(6)
    private val wrapperPadBottom = dp(10)
    private val dismissTargetSizePx = dp(60)
    private val dismissTargetWindowSizePx = dp(88)
    private val dismissTargetBottomMarginPx = dp(40)
    private val dismissHitRadiusPx = dp(58).toFloat()

    private val standardInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val decelerateInterpolator = PathInterpolator(0.25f, 0.90f, 0.35f, 1f)
    private val expressiveOvershoot = OvershootInterpolator(1.1f)
    private val argbEvaluator = ArgbEvaluator()

    private var isAttached = false
    private var isDismissTargetAttached = false
    private var isInDismissZone = false
    private var isAnchoredRight = false
    private var currentPalette: OverlayPalette? = null
    private var currentState: FloatingAcrState = FloatingAcrState.Collapsed
    private var currentSong: Song? = null
    private var currentBgColor: Int = Color.TRANSPARENT
    private var currentCornerPx: Float = 0f
    private var currentStrokeColor: Int = Color.TRANSPARENT
    private var currentWidthPx: Int = compactSizePx
    private var currentHeightPx: Int = compactSizePx

    private var snapAnimator: ValueAnimator? = null
    private var morphAnimator: ValueAnimator? = null

    private val cardBackground = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
    private val rootWrapper = FrameLayout(context)
    private val container = FrameLayout(context)
    private val contentRow = LinearLayout(context)
    private val waveformView = WaveformIconView(context)
    private val statusText = TextView(context)
    private val coverImage = ImageView(context)
    private val textColumn = LinearLayout(context)
    private val titleText = TextView(context)
    private val subtitleText = TextView(context)
    private val playButton = ActionGlyphView(context, ActionGlyphView.Glyph.PLAY)
    private val collapseButton = ActionGlyphView(context, ActionGlyphView.Glyph.COLLAPSE)
    private val dismissTargetWrapper = FrameLayout(context)
    private val dismissTargetView = ActionGlyphView(context, ActionGlyphView.Glyph.CLOSE)

    private val dismissTargetParams =
        WindowManager
            .LayoutParams(
                dismissTargetWindowSizePx,
                dismissTargetWindowSizePx,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                },
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dismissTargetBottomMarginPx
            }

    private val layoutParams =
        WindowManager
            .LayoutParams(
                compactSizePx + wrapperPadH * 2,
                compactSizePx + wrapperPadTop + wrapperPadBottom,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                },
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(10)
                y = dp(180)
            }

    init {
        buildViews()
        renderState(FloatingAcrState.Collapsed, animate = false)
    }

    fun show(): Boolean {
        if (isAttached) return true
        return try {
            windowManager.addView(rootWrapper, layoutParams)
            isAttached = true
            playEntrancePop()
            true
        } catch (e: Exception) {
            android.util.Log.e("AcrFloatingOverlayView", "Failed to add overlay view", e)
            false
        }
    }

    fun dismiss() {
        hideDismissTarget(immediate = true)
        container.animate().cancel()
        snapAnimator?.cancel()
        snapAnimator = null
        morphAnimator?.cancel()
        morphAnimator = null
        waveformView.stopAnimation()
        coverImage.setImageDrawable(null)
        currentSong = null
        if (!isAttached) return
        try {
            windowManager.removeView(rootWrapper)
        } catch (e: Exception) {
            android.util.Log.w("AcrFloatingOverlayView", "Failed to remove overlay view", e)
        } finally {
            isAttached = false
        }
    }

    fun updateState(state: FloatingAcrState) {
        if (state is FloatingAcrState.Listening && currentState is FloatingAcrState.Listening) {
            currentState = state
            waveformView.updateEnergy(state.audioEnergy)
            return
        }
        val shouldAnimate = isAttached && state::class != currentState::class
        currentState = state
        renderState(state, animate = shouldAnimate)
    }

    private fun resolvePalette(): OverlayPalette {
        val settings = AppSettingsManager.settings.value
        val scheme =
            resolveMobileColorScheme(
                context = context,
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
                colorTheme = settings.colorTheme,
                customColorHex = settings.customColorHex,
                amoledDark = settings.amoledDark,
            )
        return OverlayPalette(
            primary = scheme.primary.toArgb(),
            onPrimary = scheme.onPrimary.toArgb(),
            primaryContainer = scheme.primaryContainer.toArgb(),
            onPrimaryContainer = scheme.onPrimaryContainer.toArgb(),
            surfaceContainerHigh = scheme.surfaceContainerHigh.toArgb(),
            surfaceContainerHighest = scheme.surfaceContainerHighest.toArgb(),
            onSurface = scheme.onSurface.toArgb(),
            onSurfaceVariant = scheme.onSurfaceVariant.toArgb(),
            outlineVariant = scheme.outlineVariant.toArgb(),
            errorContainer = scheme.errorContainer.toArgb(),
            onErrorContainer = scheme.onErrorContainer.toArgb(),
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildViews() {
        rootWrapper.clipToPadding = false
        rootWrapper.clipChildren = false
        rootWrapper.setPadding(wrapperPadH, wrapperPadTop, wrapperPadH, wrapperPadBottom)

        container.background = cardBackground
        container.elevation = dp(8).toFloat()
        container.clipToPadding = false
        container.clipChildren = true
        rootWrapper.addView(
            container,
            FrameLayout.LayoutParams(compactSizePx, compactSizePx, Gravity.START or Gravity.CENTER_VERTICAL),
        )

        contentRow.orientation = LinearLayout.HORIZONTAL
        contentRow.gravity = Gravity.CENTER
        container.addView(
            contentRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        contentRow.addView(waveformView, LinearLayout.LayoutParams(dp(24), dp(24)))

        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        statusText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        statusText.maxLines = 1
        statusText.ellipsize = TextUtils.TruncateAt.END
        contentRow.addView(
            statusText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        coverImage.scaleType = ImageView.ScaleType.CENTER_CROP
        coverImage.outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(
                    view: View,
                    outline: Outline,
                ) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
                }
            }
        coverImage.clipToOutline = true
        contentRow.addView(
            coverImage,
            LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginEnd = dp(10)
            },
        )

        textColumn.orientation = LinearLayout.VERTICAL
        titleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        titleText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        titleText.maxLines = 1
        titleText.ellipsize = TextUtils.TruncateAt.END
        subtitleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        subtitleText.maxLines = 1
        subtitleText.ellipsize = TextUtils.TruncateAt.END
        textColumn.addView(titleText)
        textColumn.addView(
            subtitleText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(1)
            },
        )
        contentRow.addView(
            textColumn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            },
        )

        playButton.setOnClickListener {
            currentSong?.let { song -> onPlayClick(song) }
        }
        contentRow.addView(
            playButton,
            LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                marginEnd = dp(6)
            },
        )

        collapseButton.setOnClickListener { onCollapseClick() }
        contentRow.addView(collapseButton, LinearLayout.LayoutParams(dp(32), dp(32)))

        dismissTargetWrapper.clipToPadding = false
        dismissTargetWrapper.clipChildren = false
        dismissTargetView.elevation = dp(8).toFloat()
        dismissTargetWrapper.addView(
            dismissTargetView,
            FrameLayout.LayoutParams(dismissTargetSizePx, dismissTargetSizePx, Gravity.CENTER),
        )

        var downRawX = 0f
        var downRawY = 0f
        var initialX = 0
        var initialY = 0
        var isDragging = false

        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    isDragging = false
                    isInDismissZone = false
                    animatePressScale(pressed = true)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        animatePressScale(pressed = false)
                        showDismissTarget()
                    }
                    if (isDragging && isAttached) {
                        layoutParams.x = (initialX + dx).toInt()
                        layoutParams.y = (initialY + dy).toInt()
                        clampPositionToScreen(allowBottomDismissZone = true)
                        safeUpdateViewLayout()
                        updateDismissZoneHover(event.rawX, event.rawY)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        val shouldDismiss = isInDismissZone
                        isDragging = false
                        isInDismissZone = false
                        hideDismissTarget(immediate = shouldDismiss)
                        animateDismissZoneScale(inZone = false)
                        if (shouldDismiss) {
                            onDismissOverlay()
                        } else {
                            clampPositionToScreen(allowBottomDismissZone = false)
                            safeUpdateViewLayout()
                            snapToHorizontalEdgeIfCompact()
                        }
                    } else {
                        animatePressScale(pressed = false)
                        handleContainerTap()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    animatePressScale(pressed = false)
                    animateDismissZoneScale(inZone = false)
                    hideDismissTarget(immediate = true)
                    isDragging = false
                    isInDismissZone = false
                    true
                }

                else -> false
            }
        }
    }

    private fun handleContainerTap() {
        when (val state = currentState) {
            is FloatingAcrState.Collapsed -> onIconClick()
            is FloatingAcrState.Listening -> onCancelClick()
            is FloatingAcrState.ExpandedResult -> onPlayClick(state.song)
            else -> Unit
        }
    }

    private fun renderState(
        state: FloatingAcrState,
        animate: Boolean,
    ) {
        val palette = resolvePalette()
        applyComponentPalette(palette)

        val targetBg: Int
        val targetCornerPx: Float
        val targetStroke: Int
        val targetWidth: Int
        val targetHeight: Int

        when (state) {
            is FloatingAcrState.Collapsed -> {
                currentSong = null
                coverImage.setImageDrawable(null)
                waveformView.stopAnimation()

                targetBg = palette.primaryContainer
                targetCornerPx = pillCornerPx
                targetStroke = ColorUtils.setAlphaComponent(palette.outlineVariant, 96)
                targetWidth = compactSizePx
                targetHeight = compactSizePx

                contentRow.gravity = Gravity.CENTER
                contentRow.setPadding(0, 0, 0, 0)
                waveformView.setBarColor(palette.onPrimaryContainer)

                waveformView.visibility = View.VISIBLE
                statusText.visibility = View.GONE
                coverImage.visibility = View.GONE
                textColumn.visibility = View.GONE
                playButton.visibility = View.GONE
                collapseButton.visibility = View.GONE
            }

            is FloatingAcrState.Listening -> {
                currentSong = null
                coverImage.setImageDrawable(null)
                waveformView.startAnimation()
                waveformView.updateEnergy(state.audioEnergy)

                targetBg = palette.primary
                targetCornerPx = pillCornerPx
                targetStroke = ColorUtils.setAlphaComponent(palette.onPrimary, 48)
                targetWidth = compactSizePx
                targetHeight = compactSizePx

                contentRow.gravity = Gravity.CENTER
                contentRow.setPadding(0, 0, 0, 0)
                waveformView.setBarColor(palette.onPrimary)

                waveformView.visibility = View.VISIBLE
                statusText.visibility = View.GONE
                coverImage.visibility = View.GONE
                textColumn.visibility = View.GONE
                playButton.visibility = View.GONE
                collapseButton.visibility = View.GONE
            }

            is FloatingAcrState.ExpandedResult -> {
                waveformView.stopAnimation()
                currentSong = state.song

                targetBg = palette.surfaceContainerHigh
                targetCornerPx = pillCornerPx
                targetStroke = ColorUtils.setAlphaComponent(palette.outlineVariant, 120)
                targetWidth = expandedWidthPx
                targetHeight = expandedHeightPx

                contentRow.gravity = Gravity.CENTER_VERTICAL
                contentRow.setPadding(dp(8), 0, dp(10), 0)
                collapseButton.setCollapseRight(isAnchoredRight)

                waveformView.visibility = View.GONE
                statusText.visibility = View.GONE
                coverImage.visibility = View.VISIBLE
                textColumn.visibility = View.VISIBLE
                playButton.visibility = View.VISIBLE
                collapseButton.visibility = View.VISIBLE

                titleText.text = state.song.name.ifBlank { "未知歌曲" }
                subtitleText.text = state.song.singer.ifBlank { "未知歌手" }

                val coverUrl = state.song.thumbnailCoverUrl.ifBlank { state.song.coverUrl }
                if (coverUrl.isNotBlank()) {
                    coverImage.load(coverUrl) {
                        size(dp(56), dp(56))
                        scale(Scale.FILL)
                    }
                } else {
                    coverImage.setImageDrawable(null)
                }
            }

            is FloatingAcrState.Failed -> {
                currentSong = null
                coverImage.setImageDrawable(null)
                waveformView.stopAnimation()

                targetBg = palette.errorContainer
                targetCornerPx = pillCornerPx
                targetStroke = ColorUtils.setAlphaComponent(palette.onErrorContainer, 40)
                targetWidth = expandedWidthPx
                targetHeight = expandedHeightPx

                contentRow.gravity = Gravity.CENTER
                contentRow.setPadding(dp(16), 0, dp(16), 0)
                statusText.setTextColor(palette.onErrorContainer)
                statusText.text = state.message

                waveformView.visibility = View.GONE
                statusText.visibility = View.VISIBLE
                coverImage.visibility = View.GONE
                textColumn.visibility = View.GONE
                playButton.visibility = View.GONE
                collapseButton.visibility = View.GONE
            }
        }

        animateContainerTransition(
            targetBgColor = targetBg,
            targetCornerPx = targetCornerPx,
            targetStrokeColor = targetStroke,
            targetWidthPx = targetWidth,
            targetHeightPx = targetHeight,
            animate = animate,
        )
    }

    private fun applyComponentPalette(palette: OverlayPalette) {
        currentPalette = palette
        titleText.setTextColor(palette.onSurface)
        subtitleText.setTextColor(palette.onSurfaceVariant)
        playButton.setColors(palette.onPrimary, palette.primary)
        collapseButton.setColors(palette.onSurfaceVariant, palette.surfaceContainerHighest)
        coverImage.setBackgroundColor(palette.surfaceContainerHighest)
        applyDismissTargetStyle(active = isInDismissZone)
    }

    private fun applyDismissTargetStyle(active: Boolean) {
        val palette = currentPalette ?: resolvePalette().also { currentPalette = it }
        if (active) {
            dismissTargetView.setColors(palette.onErrorContainer, palette.errorContainer)
        } else {
            dismissTargetView.setColors(
                palette.onSurfaceVariant,
                ColorUtils.setAlphaComponent(palette.surfaceContainerHighest, 232),
            )
        }
    }

    private fun showDismissTarget() {
        if (!isAttached) return
        applyDismissTargetStyle(active = false)
        dismissTargetView.animate().cancel()
        if (!isDismissTargetAttached) {
            try {
                windowManager.addView(dismissTargetWrapper, dismissTargetParams)
                isDismissTargetAttached = true
            } catch (e: Exception) {
                android.util.Log.w("AcrFloatingOverlayView", "Failed to add dismiss target", e)
                return
            }
        }
        dismissTargetView.alpha = 0f
        dismissTargetView.scaleX = 0.72f
        dismissTargetView.scaleY = 0.72f
        dismissTargetView.translationY = dp(24).toFloat()
        dismissTargetView
            .animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(180L)
            .setInterpolator(decelerateInterpolator)
            .start()
    }

    private fun hideDismissTarget(immediate: Boolean) {
        dismissTargetView.animate().cancel()
        if (!isDismissTargetAttached) return
        if (immediate) {
            removeDismissTargetView()
            return
        }
        dismissTargetView
            .animate()
            .alpha(0f)
            .scaleX(0.75f)
            .scaleY(0.75f)
            .translationY(dp(20).toFloat())
            .setDuration(150L)
            .setInterpolator(standardInterpolator)
            .withEndAction { removeDismissTargetView() }
            .start()
    }

    private fun removeDismissTargetView() {
        if (!isDismissTargetAttached) return
        try {
            windowManager.removeView(dismissTargetWrapper)
        } catch (e: Exception) {
            android.util.Log.w("AcrFloatingOverlayView", "Failed to remove dismiss target", e)
        } finally {
            isDismissTargetAttached = false
        }
    }

    private fun updateDismissZoneHover(
        rawX: Float,
        rawY: Float,
    ) {
        val metrics = context.resources.displayMetrics
        val targetCenterX = metrics.widthPixels / 2f
        val targetCenterY = metrics.heightPixels - dismissTargetBottomMarginPx - dismissTargetWindowSizePx / 2f
        val winW = layoutParams.width.takeIf { it > 0 } ?: (compactSizePx + wrapperPadH * 2)
        val winH = layoutParams.height.takeIf { it > 0 } ?: (compactSizePx + wrapperPadTop + wrapperPadBottom)
        val overlayCenterX = layoutParams.x + winW / 2f
        val overlayCenterY = layoutParams.y + winH / 2f

        val fingerDist = hypot((rawX - targetCenterX).toDouble(), (rawY - targetCenterY).toDouble()).toFloat()
        val overlayDist = hypot((overlayCenterX - targetCenterX).toDouble(), (overlayCenterY - targetCenterY).toDouble()).toFloat()
        val hovered = fingerDist <= dismissHitRadiusPx || overlayDist <= dismissHitRadiusPx
        if (hovered == isInDismissZone) return

        isInDismissZone = hovered
        applyDismissTargetStyle(active = hovered)
        val targetScale = if (hovered) 1.18f else 1f
        dismissTargetView
            .animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .setDuration(140L)
            .setInterpolator(standardInterpolator)
            .start()
        animateDismissZoneScale(inZone = hovered)
        if (hovered) {
            rootWrapper.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun animateDismissZoneScale(inZone: Boolean) {
        val targetScale = if (inZone) 0.86f else 1f
        val targetAlpha = if (inZone) 0.85f else 1f
        container
            .animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .alpha(targetAlpha)
            .setDuration(140L)
            .setInterpolator(standardInterpolator)
            .start()
    }

    private fun animateContainerTransition(
        targetBgColor: Int,
        targetCornerPx: Float,
        targetStrokeColor: Int,
        targetWidthPx: Int,
        targetHeightPx: Int,
        animate: Boolean,
    ) {
        morphAnimator?.cancel()
        morphAnimator = null

        val isExpanding = targetWidthPx > currentWidthPx
        val isCollapsing = targetWidthPx < currentWidthPx
        val horizontalGravity = if (isAnchoredRight) Gravity.END else Gravity.START

        if (isExpanding) {
            updateWindowBoundsForWidth(targetWidthPx, targetHeightPx, shiftForAnchor = true)
        }

        (container.layoutParams as FrameLayout.LayoutParams).gravity = horizontalGravity or Gravity.CENTER_VERTICAL

        if (!animate || currentBgColor == Color.TRANSPARENT) {
            currentBgColor = targetBgColor
            currentCornerPx = targetCornerPx
            currentStrokeColor = targetStrokeColor
            currentWidthPx = targetWidthPx
            currentHeightPx = targetHeightPx

            cardBackground.setColor(targetBgColor)
            cardBackground.cornerRadius = targetCornerPx
            cardBackground.setStroke(dp(1), targetStrokeColor)
            applyContainerSize(targetWidthPx, targetHeightPx)
            contentRow.alpha = 1f
            if (isCollapsing) {
                updateWindowBoundsForWidth(targetWidthPx, targetHeightPx, shiftForAnchor = true)
            }
            return
        }

        val startBg = currentBgColor
        val startCorner = currentCornerPx
        val startStroke = currentStrokeColor
        val startWidth = currentWidthPx
        val startHeight = currentHeightPx

        val isSameSizeSwap = startWidth == targetWidthPx && startHeight == targetHeightPx
        contentRow.alpha = if (isSameSizeSwap) 0f else 0.15f

        morphAnimator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (isExpanding || isCollapsing) 300L else 240L
                interpolator = if (isExpanding || isCollapsing) decelerateInterpolator else standardInterpolator
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    currentBgColor = argbEvaluator.evaluate(f, startBg, targetBgColor) as Int
                    currentStrokeColor = argbEvaluator.evaluate(f, startStroke, targetStrokeColor) as Int
                    currentCornerPx = startCorner + (targetCornerPx - startCorner) * f
                    cardBackground.setColor(currentBgColor)
                    cardBackground.cornerRadius = currentCornerPx
                    cardBackground.setStroke(dp(1), currentStrokeColor)

                    if (!isSameSizeSwap) {
                        val w = (startWidth + (targetWidthPx - startWidth) * f).toInt()
                        val h = (startHeight + (targetHeightPx - startHeight) * f).toInt()
                        currentWidthPx = w
                        currentHeightPx = h
                        applyContainerSize(w, h)
                    }
                    contentRow.alpha = ((f - 0.15f) / 0.85f).coerceIn(0f, 1f)
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        private var cancelled = false

                        override fun onAnimationCancel(animation: Animator) {
                            cancelled = true
                        }

                        override fun onAnimationEnd(animation: Animator) {
                            if (cancelled || !isAttached) return
                            currentWidthPx = targetWidthPx
                            currentHeightPx = targetHeightPx
                            applyContainerSize(targetWidthPx, targetHeightPx)
                            contentRow.alpha = 1f
                            if (isCollapsing) {
                                updateWindowBoundsForWidth(targetWidthPx, targetHeightPx, shiftForAnchor = true)
                            }
                        }
                    },
                )
                start()
            }
    }

    private fun applyContainerSize(
        widthPx: Int,
        heightPx: Int,
    ) {
        val lp = container.layoutParams as FrameLayout.LayoutParams
        if (lp.width != widthPx || lp.height != heightPx) {
            lp.width = widthPx
            lp.height = heightPx
            container.layoutParams = lp
        }
    }

    private fun updateWindowBoundsForWidth(
        contentWidthPx: Int,
        contentHeightPx: Int,
        shiftForAnchor: Boolean,
    ) {
        val newWinW = contentWidthPx + wrapperPadH * 2
        val newWinH = contentHeightPx + wrapperPadTop + wrapperPadBottom
        val oldWinW = layoutParams.width
        if (shiftForAnchor && isAnchoredRight && oldWinW > 0 && newWinW != oldWinW) {
            layoutParams.x -= (newWinW - oldWinW)
        }
        layoutParams.width = newWinW
        layoutParams.height = newWinH
        clampPositionToScreen()
        if (isAttached) {
            safeUpdateViewLayout()
        }
    }

    private fun safeUpdateViewLayout() {
        if (!isAttached) return
        try {
            windowManager.updateViewLayout(rootWrapper, layoutParams)
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("AcrFloatingOverlayView", "Failed to update overlay layout", e)
        }
    }

    private fun playEntrancePop() {
        container.scaleX = 0.78f
        container.scaleY = 0.78f
        container.alpha = 0f
        container
            .animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(280L)
            .setInterpolator(expressiveOvershoot)
            .start()
    }

    private fun animatePressScale(pressed: Boolean) {
        val target = if (pressed) 0.93f else 1f
        container
            .animate()
            .scaleX(target)
            .scaleY(target)
            .setDuration(120L)
            .setInterpolator(standardInterpolator)
            .start()
    }

    private fun clampPositionToScreen(allowBottomDismissZone: Boolean = false) {
        val metrics = context.resources.displayMetrics
        val winW = layoutParams.width.takeIf { it > 0 } ?: (compactSizePx + wrapperPadH * 2)
        val winH = layoutParams.height.takeIf { it > 0 } ?: (compactSizePx + wrapperPadTop + wrapperPadBottom)
        val margin = dp(4)
        val bottomInset = if (allowBottomDismissZone) dp(12) else dp(48)
        val maxX = (metrics.widthPixels - winW - margin).coerceAtLeast(margin)
        val maxY = (metrics.heightPixels - winH - bottomInset).coerceAtLeast(dp(36))
        layoutParams.x = layoutParams.x.coerceIn(margin, maxX)
        layoutParams.y = layoutParams.y.coerceIn(dp(36), maxY)
    }

    private fun snapToHorizontalEdgeIfCompact() {
        if (!isAttached) return
        val isCompact = currentState is FloatingAcrState.Collapsed || currentState is FloatingAcrState.Listening
        if (!isCompact) return
        val metrics = context.resources.displayMetrics
        val winW = layoutParams.width.takeIf { it > 0 } ?: (compactSizePx + wrapperPadH * 2)
        val margin = dp(6)
        val centerX = layoutParams.x + winW / 2
        isAnchoredRight = centerX >= metrics.widthPixels / 2
        val targetX =
            if (!isAnchoredRight) {
                margin
            } else {
                (metrics.widthPixels - winW - margin).coerceAtLeast(margin)
            }
        val startX = layoutParams.x
        if (startX == targetX) return

        snapAnimator?.cancel()
        snapAnimator =
            ValueAnimator.ofInt(startX, targetX).apply {
                duration = 240L
                interpolator = decelerateInterpolator
                addUpdateListener { anim ->
                    if (!isAttached) {
                        cancel()
                        return@addUpdateListener
                    }
                    layoutParams.x = anim.animatedValue as Int
                    safeUpdateViewLayout()
                }
                start()
            }
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private class WaveformIconView(
        context: Context,
    ) : View(context) {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }
        private val rect = RectF()
        private var phase = 0f
        private var smoothedEnergy = 0f
        private var lastDrawMs = 0L
        private var animator: ValueAnimator? = null

        fun setBarColor(color: Int) {
            paint.color = color
            invalidate()
        }

        fun updateEnergy(energy: Float) {
            val clamped = energy.coerceIn(0f, 1f)
            smoothedEnergy = smoothedEnergy * 0.55f + clamped * 0.45f
        }

        fun startAnimation() {
            if (animator?.isRunning == true) return
            lastDrawMs = 0L
            animator =
                ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
                    duration = 860L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastDrawMs >= 50L) {
                            lastDrawMs = now
                            phase = it.animatedValue as Float
                            invalidate()
                        }
                    }
                    start()
                }
        }

        fun stopAnimation() {
            animator?.cancel()
            animator = null
            phase = 0f
            smoothedEnergy = 0f
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val barCount = 4
            val barWidth = w * 0.145f
            val gap = (w - barCount * barWidth) / (barCount + 1)
            val centerY = h / 2f
            val staticRatios = floatArrayOf(0.40f, 0.86f, 0.62f, 0.36f)

            for (i in 0 until barCount) {
                val ratio =
                    if (animator?.isRunning == true) {
                        val wave = sin((phase + i * 1.15f).toDouble()).toFloat()
                        val dynamicSpan = 0.36f + smoothedEnergy * 0.32f
                        (0.24f + dynamicSpan * ((wave + 1f) * 0.5f)).coerceAtMost(0.94f)
                    } else {
                        staticRatios[i]
                    }
                val barHeight = h * ratio
                val left = gap + i * (barWidth + gap)
                rect.set(left, centerY - barHeight / 2f, left + barWidth, centerY + barHeight / 2f)
                canvas.drawRoundRect(rect, barWidth / 2f, barWidth / 2f, paint)
            }
        }
    }

    private class ActionGlyphView(
        context: Context,
        private val glyph: Glyph,
    ) : View(context) {
        enum class Glyph {
            PLAY,
            COLLAPSE,
            CLOSE,
        }

        private val bgPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }
        private val fgPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        private val playPath = Path()
        private var collapsePointRight = false

        fun setColors(
            fgColor: Int,
            bgColor: Int,
        ) {
            fgPaint.color = fgColor
            bgPaint.color = bgColor
            invalidate()
        }

        fun setCollapseRight(pointRight: Boolean) {
            if (collapsePointRight != pointRight) {
                collapsePointRight = pointRight
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val cx = w / 2f
            val cy = h / 2f
            val radius = minOf(w, h) / 2f
            if (bgPaint.color != Color.TRANSPARENT) {
                canvas.drawCircle(cx, cy, radius, bgPaint)
            }

            fgPaint.strokeWidth = radius * 0.21f
            when (glyph) {
                Glyph.PLAY -> {
                    fgPaint.style = Paint.Style.FILL
                    val r = radius * 0.38f
                    playPath.reset()
                    playPath.moveTo(cx - r * 0.45f, cy - r * 0.82f)
                    playPath.lineTo(cx + r * 0.92f, cy)
                    playPath.lineTo(cx - r * 0.45f, cy + r * 0.82f)
                    playPath.close()
                    canvas.drawPath(playPath, fgPaint)
                }

                Glyph.COLLAPSE -> {
                    fgPaint.style = Paint.Style.STROKE
                    val dx = radius * 0.20f
                    val dy = radius * 0.32f
                    if (collapsePointRight) {
                        canvas.drawLine(cx - dx * 0.4f, cy - dy, cx + dx, cy, fgPaint)
                        canvas.drawLine(cx + dx, cy, cx - dx * 0.4f, cy + dy, fgPaint)
                    } else {
                        canvas.drawLine(cx + dx * 0.4f, cy - dy, cx - dx, cy, fgPaint)
                        canvas.drawLine(cx - dx, cy, cx + dx * 0.4f, cy + dy, fgPaint)
                    }
                }

                Glyph.CLOSE -> {
                    fgPaint.style = Paint.Style.STROKE
                    val d = radius * 0.30f
                    canvas.drawLine(cx - d, cy - d, cx + d, cy + d, fgPaint)
                    canvas.drawLine(cx + d, cy - d, cx - d, cy + d, fgPaint)
                }
            }
        }
    }
}
