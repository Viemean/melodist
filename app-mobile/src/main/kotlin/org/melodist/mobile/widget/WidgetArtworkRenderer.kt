package org.melodist.mobile.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.ColorUtils

private const val HALF_DIVISOR = 2f
private const val ACRYLIC_BLUR_SIZE_PX = 96
private const val ACRYLIC_BLUR_RADIUS = 16
private const val ACRYLIC_BLUR_PASSES = 4
private const val ACRYLIC_DARK_TINT_TOP = 0x1AFFFFFF.toInt()
private const val ACRYLIC_DARK_TINT_BOTTOM = 0x420E1018.toInt()
private const val ACRYLIC_LIGHT_TINT_TOP = 0x3CFFFFFF.toInt()
private const val ACRYLIC_LIGHT_TINT_BOTTOM = 0x1CEEF0F6.toInt()
private const val ACRYLIC_NEUTRAL_SAT_THRESHOLD = 0.08f
private const val ACRYLIC_SAT_MIN_BOOST = 0.04f
private const val ACRYLIC_LIGHT_NEUTRAL_BASE_L = 0.80f
private const val ACRYLIC_LIGHT_NEUTRAL_RANGE_L = 0.12f
private const val ACRYLIC_LIGHT_MID_L = 0.78f
private const val ACRYLIC_LIGHT_SPAN_L = 0.16f
private const val ACRYLIC_LIGHT_MIN_L = 0.68f
private const val ACRYLIC_LIGHT_MAX_L = 0.88f
private const val ACRYLIC_LIGHT_SAT_BOOST = 0.85f
private const val ACRYLIC_LIGHT_SAT_MAX = 0.56f
private const val ACRYLIC_DARK_BASE_L = 0.15f
private const val ACRYLIC_DARK_RANGE_L = 0.16f
private const val ACRYLIC_DARK_SAT_BOOST = 0.85f
private const val ACRYLIC_DARK_SAT_MAX = 0.62f
private const val ACRYLIC_HALF_L = 0.5f
private const val COLOR_ALPHA_OPAQUE = 0xFF000000.toInt()
private const val COLOR_CHANNEL_MASK = 0xFF
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8

/**
 * 桌面小组件封面与磨砂亚克力背景位图渲染器。
 */
internal object WidgetArtworkRenderer {
    fun createRoundedCenterCropBitmap(
        source: Bitmap,
        targetSize: Int,
        cornerRadiusPx: Float,
    ): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = maxOf(targetSize.toFloat() / source.width, targetSize.toFloat() / source.height)
        val dx = (targetSize - source.width * scale) / HALF_DIVISOR
        val dy = (targetSize - source.height * scale) / HALF_DIVISOR
        val matrix =
            Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
        shader.setLocalMatrix(matrix)

        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.shader = shader
            }
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint)
        return output
    }

    fun createAcrylicSourceBitmap(source: Bitmap): Bitmap {
        val size = ACRYLIC_BLUR_SIZE_PX
        val scaled = Bitmap.createScaledBitmap(source, size, size, true)
        if (scaled !== source) return scaled
        return scaled.copy(Bitmap.Config.ARGB_8888, false)
    }

    fun createAcrylicBackgroundBitmap(
        source: Bitmap,
        isNight: Boolean,
    ): Bitmap {
        val size = source.width
        val pixels = IntArray(size * size)
        val scratch = IntArray(size * size)
        source.getPixels(pixels, 0, size, 0, 0, size, size)

        remapAcrylicTone(pixels, isNight)

        repeat(ACRYLIC_BLUR_PASSES) {
            boxBlurPass(pixels, scratch, size, ACRYLIC_BLUR_RADIUS, horizontal = true)
            boxBlurPass(scratch, pixels, size, ACRYLIC_BLUR_RADIUS, horizontal = false)
        }

        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, size, 0, 0, size, size)
        val canvas = Canvas(output)
        val topTint = if (isNight) ACRYLIC_DARK_TINT_TOP else ACRYLIC_LIGHT_TINT_TOP
        val bottomTint = if (isNight) ACRYLIC_DARK_TINT_BOTTOM else ACRYLIC_LIGHT_TINT_BOTTOM
        val gradientPaint =
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        size.toFloat(),
                        topTint,
                        bottomTint,
                        Shader.TileMode.CLAMP,
                    )
            }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), gradientPaint)
        return output
    }

    private fun remapAcrylicTone(
        pixels: IntArray,
        isNight: Boolean,
    ) {
        val hsl = FloatArray(3)
        var satSum = 0f
        for (pixel in pixels) {
            ColorUtils.colorToHSL(pixel, hsl)
            satSum += hsl[1]
        }
        val isNeutralCover = (satSum / pixels.size) < ACRYLIC_NEUTRAL_SAT_THRESHOLD

        for (i in pixels.indices) {
            ColorUtils.colorToHSL(pixels[i], hsl)
            val sat = hsl[1]
            val lum = hsl[2]
            if (isNight) {
                hsl[1] =
                    if (sat > ACRYLIC_SAT_MIN_BOOST) {
                        (sat * ACRYLIC_DARK_SAT_BOOST).coerceAtMost(ACRYLIC_DARK_SAT_MAX)
                    } else {
                        sat
                    }
                hsl[2] = ACRYLIC_DARK_BASE_L + lum * ACRYLIC_DARK_RANGE_L
            } else if (isNeutralCover) {
                hsl[2] = ACRYLIC_LIGHT_NEUTRAL_BASE_L + lum * ACRYLIC_LIGHT_NEUTRAL_RANGE_L
            } else {
                hsl[1] =
                    if (sat > ACRYLIC_SAT_MIN_BOOST) {
                        (sat * ACRYLIC_LIGHT_SAT_BOOST).coerceAtMost(ACRYLIC_LIGHT_SAT_MAX)
                    } else {
                        sat
                    }
                val compressed = ACRYLIC_LIGHT_MID_L + (lum - ACRYLIC_HALF_L) * ACRYLIC_LIGHT_SPAN_L
                hsl[2] = compressed.coerceIn(ACRYLIC_LIGHT_MIN_L, ACRYLIC_LIGHT_MAX_L)
            }
            pixels[i] = ColorUtils.HSLToColor(hsl)
        }
    }

    private fun boxBlurPass(
        src: IntArray,
        dst: IntArray,
        size: Int,
        radius: Int,
        horizontal: Boolean,
    ) {
        val window = radius * 2 + 1
        val halfWindow = window / 2
        val maxIdx = size - 1
        for (outer in 0 until size) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val clamped = k.coerceIn(0, maxIdx)
                val pixel = src[if (horizontal) outer * size + clamped else clamped * size + outer]
                sumR += (pixel shr SHIFT_RED) and COLOR_CHANNEL_MASK
                sumG += (pixel shr SHIFT_GREEN) and COLOR_CHANNEL_MASK
                sumB += pixel and COLOR_CHANNEL_MASK
            }
            for (inner in 0 until size) {
                val outIdx = if (horizontal) outer * size + inner else inner * size + outer
                dst[outIdx] =
                    COLOR_ALPHA_OPAQUE or
                    (((sumR + halfWindow) / window) shl SHIFT_RED) or
                    (((sumG + halfWindow) / window) shl SHIFT_GREEN) or
                    ((sumB + halfWindow) / window)

                val addIdx = (inner + radius + 1).coerceAtMost(maxIdx)
                val remIdx = (inner - radius).coerceAtLeast(0)
                val addPixel = src[if (horizontal) outer * size + addIdx else addIdx * size + outer]
                val remPixel = src[if (horizontal) outer * size + remIdx else remIdx * size + outer]
                sumR += ((addPixel shr SHIFT_RED) and COLOR_CHANNEL_MASK) -
                    ((remPixel shr SHIFT_RED) and COLOR_CHANNEL_MASK)
                sumG += ((addPixel shr SHIFT_GREEN) and COLOR_CHANNEL_MASK) -
                    ((remPixel shr SHIFT_GREEN) and COLOR_CHANNEL_MASK)
                sumB += (addPixel and COLOR_CHANNEL_MASK) - (remPixel and COLOR_CHANNEL_MASK)
            }
        }
    }
}
