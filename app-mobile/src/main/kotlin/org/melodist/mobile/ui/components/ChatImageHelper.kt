package org.melodist.mobile.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.api.PRIVATE_MSG_TYPE_IMAGE
import org.melodist.model.PrivateMessageItem
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import org.melodist.core.ui.R as CoreUiR

private const val MAX_STATIC_IMAGE_BYTES = 5 * 1024 * 1024
private const val MAX_GIF_IMAGE_BYTES = 10 * 1024 * 1024
private const val MAX_SHORT_SIDE_PX = 1080

data class PreparedChatImage(
    val bytes: ByteArray,
    val fileName: String,
    val contentType: String,
    val width: Int,
    val height: Int,
)

/**
 * 判断私信消息是否为可展示的图片消息。
 */
fun isImagePrivateMessage(msg: PrivateMessageItem): Boolean {
    if (msg.msgType != PRIVATE_MSG_TYPE_IMAGE) return false
    val md = msg.metaData ?: return false
    return md.picUrl.startsWith("http", ignoreCase = true) ||
        md.url.startsWith("http", ignoreCase = true)
}

/**
 * 解析图片消息候选地址，优先原图 `url`，回退缩略图 `pic`。
 */
fun resolveImagePreviewCandidates(msg: PrivateMessageItem): List<String> {
    val md = msg.metaData ?: return emptyList()
    return buildList {
        if (md.url.startsWith("http", ignoreCase = true)) add(md.url)
        if (md.picUrl.startsWith("http", ignoreCase = true) && !contains(md.picUrl)) add(md.picUrl)
    }
}

/**
 * 准备待发送图片：GIF 保留原文件（上限 10MB），方向正常且 ≤ 5MB 的 JPG/PNG 直传，
 * 其余按短边 ≤ 1080px 缩放并压缩至 ≤ 5MB。
 */
suspend fun prepareChatImageForUpload(
    context: Context,
    uri: Uri,
): PreparedChatImage? =
    withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val mimeType = resolver.getType(uri).orEmpty().lowercase()
            val displayName = queryDisplayName(context, uri)
            val isGif = mimeType.contains("gif") || displayName.endsWith(".gif", ignoreCase = true)

            if (isGif) {
                val rawBytes =
                    resolver.openInputStream(uri)?.use { stream ->
                        readBytesWithLimit(stream, MAX_GIF_IMAGE_BYTES)
                    } ?: return@withContext null
                if (rawBytes.isEmpty()) return@withContext null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                val fileName = displayName.ifBlank { "pm_${System.currentTimeMillis()}.gif" }
                return@withContext PreparedChatImage(
                    bytes = rawBytes,
                    fileName = if (fileName.endsWith(".gif", ignoreCase = true)) fileName else "$fileName.gif",
                    contentType = "image/gif",
                    width = bounds.outWidth.coerceAtLeast(0),
                    height = bounds.outHeight.coerceAtLeast(0),
                )
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val opened =
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                    true
                } ?: false
            if (!opened) return@withContext null
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@withContext null

            val rotationDegrees =
                try {
                    resolver.openInputStream(uri)?.use { stream ->
                        when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                            ExifInterface.ORIENTATION_ROTATE_90 -> 90
                            ExifInterface.ORIENTATION_ROTATE_180 -> 180
                            ExifInterface.ORIENTATION_ROTATE_270 -> 270
                            else -> 0
                        }
                    } ?: 0
                } catch (_: Exception) {
                    0
                }

            val decodedMime = bounds.outMimeType.orEmpty().lowercase()
            val isJpeg = decodedMime == "image/jpeg" || mimeType.contains("jpeg") || mimeType.contains("jpg")
            val isPng = decodedMime == "image/png" || mimeType.contains("png") || displayName.endsWith(".png", ignoreCase = true)
            val base =
                displayName
                    .substringBeforeLast('.', "")
                    .trim()
                    .ifBlank { "pm_${System.currentTimeMillis()}" }

            if (rotationDegrees == 0 && (isJpeg || isPng)) {
                val rawBytes =
                    resolver.openInputStream(uri)?.use { stream ->
                        readBytesWithLimit(stream, MAX_STATIC_IMAGE_BYTES)
                    }
                if (rawBytes != null && rawBytes.isNotEmpty()) {
                    val ext = if (isPng && !isJpeg) "png" else "jpg"
                    val contentType = if (ext == "png") "image/png" else "image/jpeg"
                    return@withContext PreparedChatImage(
                        bytes = rawBytes,
                        fileName = "$base.$ext",
                        contentType = contentType,
                        width = srcW,
                        height = srcH,
                    )
                }
            }

            // 短边过大时按 2 的幂预降采样防 OOM
            val shortSide = min(srcW, srcH)
            var sampleSize = 1
            while (shortSide / (sampleSize * 2) >= MAX_SHORT_SIDE_PX * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded =
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                    ?: return@withContext null

            var bitmap =
                try {
                    if (rotationDegrees != 0) {
                        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                        if (rotated !== decoded) decoded.recycle()
                        rotated
                    } else {
                        decoded
                    }
                } catch (e: Throwable) {
                    decoded.recycle()
                    throw e
                }

            try {
                val decodedShortSide = min(bitmap.width, bitmap.height)
                if (decodedShortSide > MAX_SHORT_SIDE_PX) {
                    val scale = MAX_SHORT_SIDE_PX.toFloat() / decodedShortSide.toFloat()
                    val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
                    val scaled = scaleBitmapLanczos3(bitmap, targetW, targetH)
                    if (scaled !== bitmap) {
                        bitmap.recycle()
                        bitmap = scaled
                    }
                }

                val outW = bitmap.width
                val outH = bitmap.height
                val outStream = ByteArrayOutputStream()

                if (isPng && !isJpeg) {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, outStream)
                    if (outStream.size() <= MAX_STATIC_IMAGE_BYTES) {
                        return@withContext PreparedChatImage(
                            bytes = outStream.toByteArray(),
                            fileName = "$base.png",
                            contentType = "image/png",
                            width = outW,
                            height = outH,
                        )
                    }
                    outStream.reset()
                }

                var quality = 100
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outStream)
                while (outStream.size() > MAX_STATIC_IMAGE_BYTES && quality > 20) {
                    outStream.reset()
                    quality = (quality - 10).coerceAtLeast(20)
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outStream)
                }
                if (outStream.size() > MAX_STATIC_IMAGE_BYTES) {
                    return@withContext null
                }

                PreparedChatImage(
                    bytes = outStream.toByteArray(),
                    fileName = "$base.jpg",
                    contentType = "image/jpeg",
                    width = outW,
                    height = outH,
                )
            } finally {
                bitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

private fun scaleBitmapLanczos3(
    src: Bitmap,
    dstW: Int,
    dstH: Int,
): Bitmap {
    val srcW = src.width
    val srcH = src.height
    if (srcW == dstW && srcH == dstH) return src

    val srcPixels = IntArray(srcW * srcH)
    src.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)

    val hCoeffs = buildLanczosCoeffs(srcW, dstW)
    val tempPixels = IntArray(dstW * srcH)
    for (y in 0 until srcH) {
        val srcRowOffset = y * srcW
        val dstRowOffset = y * dstW
        for (x in 0 until dstW) {
            val tapStart = hCoeffs.starts[x]
            val tapCount = hCoeffs.counts[x]
            val wOffset = hCoeffs.weightOffsets[x]
            var a = 0f
            var r = 0f
            var g = 0f
            var b = 0f
            for (k in 0 until tapCount) {
                val w = hCoeffs.weights[wOffset + k]
                val p = srcPixels[srcRowOffset + tapStart + k]
                a += ((p ushr 24) and 0xFF) * w
                r += ((p ushr 16) and 0xFF) * w
                g += ((p ushr 8) and 0xFF) * w
                b += (p and 0xFF) * w
            }
            tempPixels[dstRowOffset + x] = packArgb(a, r, g, b)
        }
    }

    val vCoeffs = buildLanczosCoeffs(srcH, dstH)
    val dstPixels = IntArray(dstW * dstH)
    for (y in 0 until dstH) {
        val tapStart = vCoeffs.starts[y]
        val tapCount = vCoeffs.counts[y]
        val wOffset = vCoeffs.weightOffsets[y]
        val dstRowOffset = y * dstW
        for (x in 0 until dstW) {
            var a = 0f
            var r = 0f
            var g = 0f
            var b = 0f
            for (k in 0 until tapCount) {
                val w = vCoeffs.weights[wOffset + k]
                val p = tempPixels[(tapStart + k) * dstW + x]
                a += ((p ushr 24) and 0xFF) * w
                r += ((p ushr 16) and 0xFF) * w
                g += ((p ushr 8) and 0xFF) * w
                b += (p and 0xFF) * w
            }
            dstPixels[dstRowOffset + x] = packArgb(a, r, g, b)
        }
    }

    return Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888).apply {
        setPixels(dstPixels, 0, dstW, 0, 0, dstW, dstH)
    }
}

private class Lanczos1DCoeffs(
    val starts: IntArray,
    val counts: IntArray,
    val weightOffsets: IntArray,
    val weights: FloatArray,
)

private fun buildLanczosCoeffs(
    srcSize: Int,
    dstSize: Int,
): Lanczos1DCoeffs {
    val a = 3.0
    val scale = dstSize.toDouble() / srcSize.toDouble()
    val filterScale = if (scale < 1.0) scale else 1.0
    val support = a / filterScale
    val maxTaps = (ceil(support * 2.0).toInt() + 2).coerceAtLeast(1)

    val starts = IntArray(dstSize)
    val counts = IntArray(dstSize)
    val weightOffsets = IntArray(dstSize)
    val weights = FloatArray(dstSize * maxTaps)
    var cursor = 0

    for (dstIdx in 0 until dstSize) {
        val center = (dstIdx + 0.5) / scale - 0.5
        val left = floor(center - support).toInt().coerceAtLeast(0)
        val right = ceil(center + support).toInt().coerceAtMost(srcSize - 1)
        val count = (right - left + 1).coerceAtLeast(1)

        starts[dstIdx] = left
        counts[dstIdx] = count
        weightOffsets[dstIdx] = cursor

        var sum = 0.0
        for (i in 0 until count) {
            val x = ((left + i) - center) * filterScale
            val w = lanczosKernel(x, a)
            weights[cursor + i] = w.toFloat()
            sum += w
        }
        if (sum > 0.0) {
            val inv = (1.0 / sum).toFloat()
            for (i in 0 until count) {
                weights[cursor + i] *= inv
            }
        }
        cursor += count
    }

    return Lanczos1DCoeffs(starts, counts, weightOffsets, weights)
}

private fun lanczosKernel(
    x: Double,
    a: Double,
): Double {
    val ax = abs(x)
    if (ax < 1e-7) return 1.0
    if (ax >= a) return 0.0
    val pix = PI * ax
    return (sin(pix) / pix) * (sin(pix / a) / (pix / a))
}

private fun packArgb(
    a: Float,
    r: Float,
    g: Float,
    b: Float,
): Int {
    val ia = a.roundToInt().coerceIn(0, 255)
    val ir = r.roundToInt().coerceIn(0, 255)
    val ig = g.roundToInt().coerceIn(0, 255)
    val ib = b.roundToInt().coerceIn(0, 255)
    return (ia shl 24) or (ir shl 16) or (ig shl 8) or ib
}

private fun readBytesWithLimit(
    input: InputStream,
    maxBytes: Int,
): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val read = input.read(buf)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buf, 0, read)
    }
    return out.toByteArray()
}

private fun queryDisplayName(
    context: Context,
    uri: Uri,
): String =
    try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
            }.orEmpty()
    } catch (_: Exception) {
        ""
    }

/**
 * 聊天图片消息气泡。
 */
@Composable
fun ChatImageBubble(
    msg: PrivateMessageItem,
    maxWidth: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val md = msg.metaData
    val previewUrl =
        md?.picUrl?.takeIf { it.startsWith("http", ignoreCase = true) }
            ?: md?.url?.takeIf { it.startsWith("http", ignoreCase = true) }
            ?: ""
    val aspectRatio =
        if (md != null && md.width > 0 && md.height > 0) {
            (md.width.toFloat() / md.height.toFloat()).coerceIn(0.45f, 2.2f)
        } else {
            1f
        }
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier =
            modifier
                .widthIn(min = 120.dp, max = maxWidth.coerceAtMost(220.dp))
                .heightIn(min = 80.dp, max = 240.dp)
                .aspectRatio(aspectRatio, matchHeightConstraintsFirst = aspectRatio < 0.75f)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = previewUrl,
            contentDescription = "图片消息",
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
    }
}

/**
 * 浏览历史消息时浮于列表底部的回底提示胶囊。
 */
@Composable
fun NewMessagesScrollPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shadowElevation = 3.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "新消息",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_down),
                contentDescription = "回到底部",
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
