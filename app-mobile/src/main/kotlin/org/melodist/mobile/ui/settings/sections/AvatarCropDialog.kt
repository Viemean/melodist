package org.melodist.mobile.ui.settings.sections

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * 全屏圆形头像裁剪弹窗，支持单指拖动与双指缩放。
 */
@Composable
internal fun AvatarCropDialog(
    bitmap: Bitmap,
    onDismiss: () -> Unit,
    onConfirm: (ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    var isProcessing by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { if (!isProcessing) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black),
        ) {
            val density = LocalDensity.current
            val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val cropMarginPx = with(density) { 28.dp.toPx() }
            val cropDiameter = (min(containerW, containerH) - cropMarginPx * 2f).coerceAtLeast(120f)

            val bitmapW = bitmap.width.toFloat().coerceAtLeast(1f)
            val bitmapH = bitmap.height.toFloat().coerceAtLeast(1f)
            // ContentScale.Fit 在容器中的基础显示尺寸
            val fitScale = min(containerW / bitmapW, containerH / bitmapH)
            val baseDisplayW = bitmapW * fitScale
            val baseDisplayH = bitmapH * fitScale
            // 保证图片短边至少覆盖裁剪圆直径
            val minZoom = max(cropDiameter / baseDisplayW, cropDiameter / baseDisplayH).coerceAtLeast(1f)
            val maxZoom = max(minZoom * MAX_AVATAR_CROP_ZOOM, minZoom + 1f)

            var zoom by remember(bitmap, minZoom) { mutableFloatStateOf(minZoom) }
            var offsetX by remember(bitmap, minZoom) { mutableFloatStateOf(0f) }
            var offsetY by remember(bitmap, minZoom) { mutableFloatStateOf(0f) }

            fun clampOffset(
                x: Float,
                y: Float,
                currentZoom: Float,
            ): Pair<Float, Float> {
                val maxX = ((baseDisplayW * currentZoom - cropDiameter) / 2f).coerceAtLeast(0f)
                val maxY = ((baseDisplayH * currentZoom - cropDiameter) / 2f).coerceAtLeast(0f)
                return x.coerceIn(-maxX, maxX) to y.coerceIn(-maxY, maxY)
            }

            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .pointerInput(bitmap, minZoom, maxZoom, cropDiameter) {
                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                if (isProcessing) return@detectTransformGestures
                                val newZoom = (zoom * gestureZoom).coerceIn(minZoom, maxZoom)
                                val zoomRatio = if (zoom > 0f) newZoom / zoom else 1f
                                val (clampedX, clampedY) =
                                    clampOffset(
                                        x = offsetX * zoomRatio + pan.x,
                                        y = offsetY * zoomRatio + pan.y,
                                        currentZoom = newZoom,
                                    )
                                zoom = newZoom
                                offsetX = clampedX
                                offsetY = clampedY
                            }
                        },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "待裁剪头像",
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = offsetX
                                translationY = offsetY
                            },
                )

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val radius = cropDiameter / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val circlePath =
                        Path().apply {
                            addOval(
                                Rect(
                                    left = center.x - radius,
                                    top = center.y - radius,
                                    right = center.x + radius,
                                    bottom = center.y + radius,
                                ),
                            )
                        }
                    clipPath(circlePath, clipOp = ClipOp.Difference) {
                        drawRect(Color.Black.copy(alpha = 0.62f))
                    }
                    drawCircle(
                        color = Color.White.copy(alpha = 0.9f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }

            Row(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    enabled = !isProcessing,
                    onClick = onDismiss,
                ) {
                    Text("取消", color = Color.White)
                }
                Text(
                    text = "移动和缩放",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                FilledTonalButton(
                    enabled = !isProcessing,
                    onClick = {
                        scope.launch {
                            isProcessing = true
                            val bytes =
                                cropAndCompressAvatar(
                                    source = bitmap,
                                    fitScale = fitScale,
                                    zoom = zoom,
                                    offsetX = offsetX,
                                    offsetY = offsetY,
                                    cropDiameter = cropDiameter,
                                )
                            isProcessing = false
                            if (bytes != null) {
                                onConfirm(bytes)
                            } else {
                                Toast.makeText(context, "头像裁剪失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) {
                    if (isProcessing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("确定")
                    }
                }
            }
        }
    }
}
