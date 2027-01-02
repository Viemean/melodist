package org.melodist.mobile.ui.settings.sections

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.api.UserProfile
import org.melodist.api.UserSession
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.min
import kotlin.math.roundToInt

internal const val MAX_AVATAR_BYTES = 3_000_000
internal const val MAX_AVATAR_DECODE_SIDE = 2048
internal const val MAX_AVATAR_OUTPUT_SIDE = 1080
internal const val MAX_AVATAR_CROP_ZOOM = 5f

internal fun resolveQqNumberForAvatar(userProfile: UserProfile): String? {
    if (UserSession.loginType != 2) return null
    val candidates =
        listOf(
            userProfile.cookies["pt2gguin"],
            userProfile.cookies["uin"],
            userProfile.cookies["qqmusic_uin"],
            userProfile.uin,
        )
    for (raw in candidates) {
        val cleaned = raw?.trim()?.trimStart('o').orEmpty()
        if (cleaned.length in 5..12 && cleaned.all { it.isDigit() }) {
            return cleaned
        }
    }
    return null
}

/**
 * 拉取 640×640 QQ 头像并转为标准 JPEG 字节数组。
 */
internal suspend fun downloadQqAvatarJpeg(qqNumber: String): ByteArray? =
    withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL("https://q1.qlogo.cn/g?b=qq&nk=$qqNumber&s=640")
            conn =
                (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "GET"
                }
            if (conn.responseCode !in 200..299) return@withContext null
            val rawBytes = conn.inputStream.use { it.readBytes() }
            if (rawBytes.isEmpty()) return@withContext null
            val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return@withContext null
            try {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_AVATAR_BYTES }
            } finally {
                bitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

/**
 * 解码选中图片并按 EXIF 校正方向，控制解码尺寸在 2048px 以内。
 */
internal suspend fun decodeOrientedAvatarBitmap(
    context: Context,
    uri: Uri,
): Bitmap? =
    withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val opened =
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                    true
                } ?: false
            if (!opened || bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            var sampleSize = 1
            while (
                bounds.outWidth / sampleSize > MAX_AVATAR_DECODE_SIDE ||
                bounds.outHeight / sampleSize > MAX_AVATAR_DECODE_SIDE
            ) {
                sampleSize *= 2
            }

            val decoded =
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(
                        it,
                        null,
                        BitmapFactory.Options().apply {
                            inSampleSize = sampleSize
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        },
                    )
                } ?: return@withContext null

            val rotation =
                try {
                    resolver.openInputStream(uri)?.use { stream ->
                        when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                            else -> 0f
                        }
                    } ?: 0f
                } catch (_: Exception) {
                    0f
                }

            if (rotation != 0f) {
                val matrix = Matrix().apply { postRotate(rotation) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

/**
 * 按裁剪框位置从原图截取正方形头像并压缩至 3 MB 以内的 JPEG。
 */
internal suspend fun cropAndCompressAvatar(
    source: Bitmap,
    fitScale: Float,
    zoom: Float,
    offsetX: Float,
    offsetY: Float,
    cropDiameter: Float,
): ByteArray? =
    withContext(Dispatchers.IO) {
        try {
            val totalScale = (fitScale * zoom).coerceAtLeast(0.0001f)
            val cropSidePx = (cropDiameter / totalScale).roundToInt().coerceIn(1, min(source.width, source.height))
            val centerSrcX = source.width / 2f - offsetX / totalScale
            val centerSrcY = source.height / 2f - offsetY / totalScale
            val left = (centerSrcX - cropSidePx / 2f).roundToInt().coerceIn(0, (source.width - cropSidePx).coerceAtLeast(0))
            val top = (centerSrcY - cropSidePx / 2f).roundToInt().coerceIn(0, (source.height - cropSidePx).coerceAtLeast(0))

            val cropped = Bitmap.createBitmap(source, left, top, cropSidePx, cropSidePx)
            val finalBitmap =
                if (cropped.width > MAX_AVATAR_OUTPUT_SIDE) {
                    Bitmap.createScaledBitmap(cropped, MAX_AVATAR_OUTPUT_SIDE, MAX_AVATAR_OUTPUT_SIDE, true).also {
                        if (it !== cropped) cropped.recycle()
                    }
                } else {
                    cropped
                }

            try {
                var quality = 92
                var bytes: ByteArray
                do {
                    val out = ByteArrayOutputStream()
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    bytes = out.toByteArray()
                    quality -= 8
                } while (bytes.size > MAX_AVATAR_BYTES && quality >= 50)
                bytes.takeIf { it.isNotEmpty() && it.size <= MAX_AVATAR_BYTES }
            } finally {
                if (finalBitmap !== source) finalBitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
