package org.melodist.mobile.ui.connect

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.connect.util.QrCodeUtils
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt
import org.melodist.core.ui.R as CoreUiR

@Composable
fun QrScannerDialog(
    onDismissRequest: () -> Unit,
    onQrDecoded: (String) -> Unit,
) {
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
    }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { isGranted ->
            hasCameraPermission = isGranted
        }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(android.Manifest.permission.CAMERA)
        }
    }

    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var currentZoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoomRatio by remember { mutableFloatStateOf(1f) }
    var hasFlashUnit by remember { mutableStateOf(false) }
    var isTorchOn by remember { mutableStateOf(false) }
    var focusIndicatorPos by remember { mutableStateOf<Offset?>(null) }

    LaunchedEffect(focusIndicatorPos) {
        if (focusIndicatorPos != null) {
            delay(850)
            focusIndicatorPos = null
        }
    }

    val coroutineScope = rememberCoroutineScope()

    // 从相册选图识别
    val pickImageLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.GetContent(),
        ) { uri: Uri? ->
            if (uri != null) {
                coroutineScope.launch {
                    try {
                        val text = withContext(Dispatchers.IO) { decodeQrFromGalleryUri(context, uri) }
                        if (!text.isNullOrBlank()) {
                            onQrDecoded(text)
                            onDismissRequest()
                        } else {
                            android.widget.Toast
                                .makeText(context, "未能在图片中识别出有效二维码", android.widget.Toast.LENGTH_SHORT)
                                .show()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.widget.Toast
                            .makeText(context, "解析图片失败: ${e.message}", android.widget.Toast.LENGTH_SHORT)
                            .show()
                    }
                }
            }
        }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black),
        ) {
            if (hasCameraPermission) {
                CameraPreviewView(
                    modifier = Modifier.fillMaxSize(),
                    onCameraBound = { camera ->
                        cameraRef = camera
                        hasFlashUnit = camera.cameraInfo.hasFlashUnit()
                        val zState = camera.cameraInfo.zoomState.value
                        maxZoomRatio = zState?.maxZoomRatio ?: 1f
                        currentZoomRatio = zState?.zoomRatio ?: 1f
                    },
                    onZoomChanged = { ratio ->
                        currentZoomRatio = ratio
                    },
                    onTapFocus = { pos ->
                        focusIndicatorPos = pos
                    },
                    onQrScanned = { result ->
                        onQrDecoded(result)
                        onDismissRequest()
                    },
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(32.dp),
                    ) {
                        Text(
                            text = "需要相机权限以扫描设备二维码",
                            color = Color.White,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Button(onClick = { permissionLauncher.launch(android.Manifest.permission.CAMERA) }) {
                            Text("授予权限")
                        }
                    }
                }
            }

            // 现代极简圆角取景框
            ModernScannerOverlay(
                modifier = Modifier.fillMaxSize(),
            )

            // 点击对焦圆环反馈
            val density = LocalDensity.current
            AnimatedVisibility(
                visible = focusIndicatorPos != null,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                focusIndicatorPos?.let { pos ->
                    val halfSizePx = with(density) { 28.dp.toPx() }
                    Canvas(
                        modifier =
                            Modifier
                                .offset {
                                    IntOffset(
                                        (pos.x - halfSizePx).roundToInt(),
                                        (pos.y - halfSizePx).roundToInt(),
                                    )
                                }.size(56.dp),
                    ) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.9f),
                            style = Stroke(width = 1.8.dp.toPx()),
                        )
                    }
                }
            }

            // 顶栏：关闭按钮与标题
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onDismissRequest,
                    modifier =
                        Modifier
                            .size(40.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close), contentDescription = "关闭", tint = Color.White)
                }

                Text(
                    text = "扫码连接",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                )

                Spacer(modifier = Modifier.size(40.dp))
            }

            // 底部：快捷变焦胶囊 + 相册 / 手电筒操作栏
            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (hasCameraPermission && maxZoomRatio > 1.2f) {
                    val zoomPresets =
                        remember(maxZoomRatio) {
                            buildList {
                                add(1f)
                                if (maxZoomRatio >= 2f) add(2f)
                                if (maxZoomRatio >= 3f) add(3f)
                            }
                        }
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = Color.Black.copy(alpha = 0.5f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            zoomPresets.forEach { preset ->
                                val isSelected = abs(currentZoomRatio - preset) < 0.25f
                                Surface(
                                    onClick = {
                                        val clamped = preset.coerceAtMost(maxZoomRatio)
                                        cameraRef?.cameraControl?.setZoomRatio(clamped)
                                        currentZoomRatio = clamped
                                    },
                                    shape = CircleShape,
                                    color = if (isSelected) Color.White else Color.Transparent,
                                ) {
                                    Text(
                                        text = "${preset.toInt()}x",
                                        color = if (isSelected) Color.Black else Color.White.copy(alpha = 0.85f),
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ScannerActionCircle(
                        icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_image),
                        label = "相册",
                        active = false,
                        onClick = { pickImageLauncher.launch("image/*") },
                    )
                    if (hasCameraPermission && hasFlashUnit) {
                        ScannerActionCircle(
                            icon =
                                if (isTorchOn) {
                                    ImageVector.vectorResource(
                                        CoreUiR.drawable.ic_rounded_flashlight_on,
                                    )
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_flashlight_off)
                                },
                            label = if (isTorchOn) "关闭照明" else "轻触照亮",
                            active = isTorchOn,
                            onClick = {
                                val next = !isTorchOn
                                isTorchOn = next
                                cameraRef?.cameraControl?.enableTorch(next)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerActionCircle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = if (active) Color.White else Color.Black.copy(alpha = 0.5f),
            modifier = Modifier.size(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (active) Color.Black else Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun CameraPreviewView(
    modifier: Modifier = Modifier,
    onCameraBound: (Camera) -> Unit,
    onZoomChanged: (Float) -> Unit,
    onTapFocus: (Offset) -> Unit,
    onQrScanned: (String) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val isScanned = remember { AtomicBoolean(false) }
    val isDisposed = remember { AtomicBoolean(false) }
    var boundCameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed.set(true)
            boundCameraProvider?.unbindAll()
            boundCameraProvider = null
            cameraExecutor.shutdown()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val previewView =
                PreviewView(ctx).apply {
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }

            var boundCamera: Camera? = null

            val scaleDetector =
                ScaleGestureDetector(
                    ctx,
                    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        override fun onScale(detector: ScaleGestureDetector): Boolean {
                            val camera = boundCamera ?: return false
                            val zoomState = camera.cameraInfo.zoomState.value ?: return false
                            val nextRatio =
                                (zoomState.zoomRatio * detector.scaleFactor)
                                    .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
                            camera.cameraControl.setZoomRatio(nextRatio)
                            onZoomChanged(nextRatio)
                            return true
                        }
                    },
                )

            previewView.setOnTouchListener { view, event ->
                scaleDetector.onTouchEvent(event)
                if (!scaleDetector.isInProgress && event.action == MotionEvent.ACTION_UP) {
                    val camera = boundCamera
                    if (camera != null) {
                        val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                        val action =
                            FocusMeteringAction
                                .Builder(point, FocusMeteringAction.FLAG_AF)
                                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                .build()
                        camera.cameraControl.startFocusAndMetering(action)
                        onTapFocus(Offset(event.x, event.y))
                    }
                    view.performClick()
                }
                true
            }

            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener({
                if (isDisposed.get()) return@addListener
                val cameraProvider = cameraProviderFuture.get()
                boundCameraProvider = cameraProvider

                val preview =
                    Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }

                val imageAnalysis =
                    ImageAnalysis
                        .Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                val reader = MultiFormatReader()

                imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    if (isScanned.get()) {
                        imageProxy.close()
                        return@setAnalyzer
                    }

                    val text = decodeImageProxy(imageProxy, reader)
                    if (!text.isNullOrBlank() && isScanned.compareAndSet(false, true)) {
                        ContextCompat.getMainExecutor(ctx).execute {
                            onQrScanned(text)
                        }
                    }
                    imageProxy.close()
                }

                try {
                    cameraProvider.unbindAll()
                    val camera =
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            imageAnalysis,
                        )
                    boundCamera = camera
                    onCameraBound(camera)

                    // 自动触发一次中心区域对焦，加速远距离二维码识别
                    previewView.post {
                        if (previewView.width > 0 && previewView.height > 0) {
                            val centerPoint =
                                previewView.meteringPointFactory.createPoint(
                                    previewView.width / 2f,
                                    previewView.height / 2f,
                                )
                            val action =
                                FocusMeteringAction
                                    .Builder(centerPoint, FocusMeteringAction.FLAG_AF)
                                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                    .build()
                            camera.cameraControl.startFocusAndMetering(action)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("QrScannerView", "Failed to bind camera preview lifecycle", e)
                }
            }, ContextCompat.getMainExecutor(ctx))

            previewView
        },
    )
}

private fun decodeQrFromGalleryUri(
    context: Context,
    uri: Uri,
): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    }
    var sampleSize = 1
    val maxDim = 1280
    while (bounds.outWidth / (sampleSize * 2) >= maxDim || bounds.outHeight / (sampleSize * 2) >= maxDim) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val bitmap =
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null
    return try {
        QrCodeUtils.decodeQrFromBitmap(bitmap)
    } finally {
        bitmap.recycle()
    }
}

private fun decodeImageProxy(
    image: ImageProxy,
    reader: MultiFormatReader,
): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val data = ByteArray(buffer.remaining())
    buffer.get(data)

    val width = image.width
    val height = image.height

    return try {
        val source =
            PlanarYUVLuminanceSource(
                data,
                width,
                height,
                0,
                0,
                width,
                height,
                false,
            )
        val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
        val result = reader.decodeWithState(binaryBitmap)
        result.text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}

@Composable
private fun ModernScannerOverlay(modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        val scanBoxSize = size.minDimension * 0.68f
        val left = (size.width - scanBoxSize) / 2f
        val top = (size.height - scanBoxSize) / 2f
        val cornerRadiusPx = 24.dp.toPx()

        // 半透明遮罩
        drawRect(
            color = Color.Black.copy(alpha = 0.45f),
            size = size,
        )

        // 镂空圆角取景窗
        drawRoundRect(
            color = Color.Transparent,
            topLeft = Offset(left, top),
            size = Size(scanBoxSize, scanBoxSize),
            cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
            blendMode = BlendMode.Clear,
        )

        // 取景框边框
        drawRoundRect(
            color = Color.White.copy(alpha = 0.3f),
            topLeft = Offset(left, top),
            size = Size(scanBoxSize, scanBoxSize),
            cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
            style = Stroke(width = 1.dp.toPx()),
        )

        // 四角圆弧指示
        val arcSize = Size(cornerRadiusPx * 2f, cornerRadiusPx * 2f)
        val stroke = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
        val arcColor = Color.White

        // 左上
        drawArc(
            color = arcColor,
            startAngle = 180f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(left, top),
            size = arcSize,
            style = stroke,
        )
        // 右上
        drawArc(
            color = arcColor,
            startAngle = 270f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(left + scanBoxSize - cornerRadiusPx * 2f, top),
            size = arcSize,
            style = stroke,
        )
        // 右下
        drawArc(
            color = arcColor,
            startAngle = 0f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(left + scanBoxSize - cornerRadiusPx * 2f, top + scanBoxSize - cornerRadiusPx * 2f),
            size = arcSize,
            style = stroke,
        )
        // 左下
        drawArc(
            color = arcColor,
            startAngle = 90f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(left, top + scanBoxSize - cornerRadiusPx * 2f),
            size = arcSize,
            style = stroke,
        )
    }
}
