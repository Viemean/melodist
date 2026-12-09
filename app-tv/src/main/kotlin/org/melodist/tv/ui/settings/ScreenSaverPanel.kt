package org.melodist.tv.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.*
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import org.melodist.api.MusicApiService
import org.melodist.data.AppSettingsManager
import org.melodist.data.ScreenSaverBrightness
import org.melodist.data.ScreenSaverTimeout
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.components.Button
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import org.melodist.tv.ui.theme.MonetColorExtractor
import org.melodist.tv.ui.theme.resolveTvHighlightColor
import org.melodist.tv.ui.theme.resolveTvMonetColors
import org.melodist.ui.lyrics.ContinuousKaraokeText
import org.melodist.ui.monet.MonetSeed
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ScreenSaverPanel(menuRequester: FocusRequester) {
    val settings by AppSettingsManager.settings.collectAsState()
    val scrollState = rememberScrollState()
    var isPreviewing by remember { mutableStateOf(false) }

    if (isPreviewing) {
        ScreenSaverOverlay(
            enablePixelShift = settings.enablePixelShift,
            onDismiss = { isPreviewing = false },
        )
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingPanelHeader(title = "屏幕保护")

        // 自动进入屏保闲置时长
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "自动进入屏保时间",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ScreenSaverTimeout.entries.forEachIndexed { index, timeout ->
                    val isSelected = (settings.screenSaverTimeout == timeout)
                    val btnModifier =
                        Modifier
                            .weight(1f)
                            .then(if (index == 0) Modifier.focusProperties { left = menuRequester } else Modifier)

                    Button(
                        onClick = { AppSettingsManager.updateScreenSaverTimeout(timeout) },
                        modifier = btnModifier,
                        shape =
                            ButtonDefaults.shape(
                                shape = MelodistShapes.ButtonCorner,
                                focusedShape = MelodistShapes.ButtonCorner,
                            ),
                        colors =
                            ButtonDefaults.colors(
                                containerColor =
                                    if (isSelected) {
                                        MelodistColors.AccentGreen.copy(
                                            alpha = 0.22f,
                                        )
                                    } else {
                                        Color.White.copy(alpha = 0.05f)
                                    },
                                focusedContainerColor = Color.White,
                                contentColor = if (isSelected) MelodistColors.AccentGreen else Color.White,
                                focusedContentColor = Color.Black,
                            ),
                        border =
                            ButtonDefaults.border(
                                border =
                                    Border(
                                        border =
                                            if (isSelected) {
                                                BorderStroke(1.5.dp, MelodistColors.AccentGreen)
                                            } else {
                                                BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                                            },
                                        shape = MelodistShapes.ButtonCorner,
                                    ),
                                focusedBorder =
                                    Border(
                                        border = BorderStroke(2.dp, MelodistColors.FocusTeal),
                                        shape = MelodistShapes.ButtonCorner,
                                    ),
                            ),
                        scale = ButtonDefaults.scale(focusedScale = 1.04f),
                        contentPadding = PaddingValues(vertical = 10.dp),
                    ) {
                        Text(
                            text = timeout.label,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 屏保显示亮度调节
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "屏保显示亮度",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ScreenSaverBrightness.entries.forEachIndexed { index, brightness ->
                    val isSelected = (settings.screenSaverBrightness == brightness)
                    val btnModifier =
                        Modifier
                            .weight(1f)
                            .then(if (index == 0) Modifier.focusProperties { left = menuRequester } else Modifier)

                    Button(
                        onClick = { AppSettingsManager.updateScreenSaverBrightness(brightness) },
                        modifier = btnModifier,
                        shape =
                            ButtonDefaults.shape(
                                shape = MelodistShapes.ButtonCorner,
                                focusedShape = MelodistShapes.ButtonCorner,
                            ),
                        colors =
                            ButtonDefaults.colors(
                                containerColor =
                                    if (isSelected) {
                                        MelodistColors.AccentGreen.copy(
                                            alpha = 0.22f,
                                        )
                                    } else {
                                        Color.White.copy(alpha = 0.05f)
                                    },
                                focusedContainerColor = Color.White,
                                contentColor = if (isSelected) MelodistColors.AccentGreen else Color.White,
                                focusedContentColor = Color.Black,
                            ),
                        border =
                            ButtonDefaults.border(
                                border =
                                    Border(
                                        border =
                                            if (isSelected) {
                                                BorderStroke(1.5.dp, MelodistColors.AccentGreen)
                                            } else {
                                                BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                                            },
                                        shape = MelodistShapes.ButtonCorner,
                                    ),
                                focusedBorder =
                                    Border(
                                        border = BorderStroke(2.dp, MelodistColors.FocusTeal),
                                        shape = MelodistShapes.ButtonCorner,
                                    ),
                            ),
                        scale = ButtonDefaults.scale(focusedScale = 1.04f),
                        contentPadding = PaddingValues(vertical = 10.dp),
                    ) {
                        Text(
                            text = brightness.label,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // OLED 防烧屏像素微移开关
        SettingSwitchCard(
            title = "OLED 像素微移",
            checked = settings.enablePixelShift,
            menuRequester = menuRequester,
            onToggle = {
                AppSettingsManager.updateEnablePixelShift(!settings.enablePixelShift)
            },
        )

        // 音乐播放中允许进入屏保开关 (移除多余描述)
        SettingSwitchCard(
            title = "音频播放期间允许进入屏保",
            checked = settings.enableScreenSaverDuringPlayback,
            menuRequester = menuRequester,
            onToggle = {
                AppSettingsManager.updateEnableScreenSaverDuringPlayback(!settings.enableScreenSaverDuringPlayback)
            },
        )

        // 熄屏显示实时歌词开关
        SettingSwitchCard(
            title = "熄屏显示实时歌词",
            checked = settings.enableScreenSaverLyrics,
            menuRequester = menuRequester,
            onToggle = {
                AppSettingsManager.updateEnableScreenSaverLyrics(!settings.enableScreenSaverLyrics)
            },
        )

        // 立即预览屏保按钮
        Button(
            onClick = { isPreviewing = true },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .focusProperties { left = menuRequester },
            shape =
                ButtonDefaults.shape(
                    shape = MelodistShapes.ButtonCorner,
                    focusedShape = MelodistShapes.ButtonCorner,
                ),
            colors =
                ButtonDefaults.colors(
                    containerColor = Color.White.copy(alpha = 0.06f),
                    focusedContainerColor = Color.White,
                    contentColor = Color.White,
                    focusedContentColor = Color.Black,
                ),
            border =
                ButtonDefaults.border(
                    border =
                        Border(
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                            shape = MelodistShapes.ButtonCorner,
                        ),
                    focusedBorder =
                        Border(
                            border = BorderStroke(2.dp, MelodistColors.FocusTeal),
                            shape = MelodistShapes.ButtonCorner,
                        ),
                ),
            scale = ButtonDefaults.scale(focusedScale = 1.02f),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "立即预览屏幕保护效果",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Text(
            text = "提示：自动亮度支持根据电视环境光传感器在暗室与亮室间自适应切换（无光感机型保持标准亮度）；若电视系统级屏保仍覆盖了应用屏保，可在电视系统设置的“显示”或“屏保”中关闭系统屏保。",
            fontSize = 12.sp,
            color = Color.White.copy(alpha = 0.5f),
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
fun ScreenSaverOverlay(
    enablePixelShift: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val settings by AppSettingsManager.settings.collectAsState()

    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // 环境光传感器自适应与迟滞防抖
    var isAmbientDark by remember { mutableStateOf(false) }
    var hasLightSensor by remember { mutableStateOf(false) }
    DisposableEffect(settings.screenSaverBrightness) {
        if (settings.screenSaverBrightness == ScreenSaverBrightness.Auto) {
            val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
            hasLightSensor = (lightSensor != null)

            if (lightSensor != null) {
                val listener =
                    object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent?) {
                            val lux = event?.values?.getOrNull(0) ?: return
                            // 迟滞门限：低于 40 lux 判定为暗室/拉窗帘，高于 70 lux 判定为开灯/白天
                            if (lux < 40f) {
                                isAmbientDark = true
                            } else if (lux > 70f) {
                                isAmbientDark = false
                            }
                        }

                        override fun onAccuracyChanged(
                            sensor: Sensor?,
                            accuracy: Int,
                        ) {}
                    }
                sensorManager.registerListener(listener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL)
                onDispose {
                    sensorManager.unregisterListener(listener)
                }
            } else {
                onDispose {}
            }
        } else {
            onDispose {}
        }
    }

    val targetBrightnessAlpha =
        when (settings.screenSaverBrightness) {
            ScreenSaverBrightness.Auto -> {
                if (hasLightSensor && isAmbientDark) {
                    ScreenSaverBrightness.Soft.alpha
                } else {
                    ScreenSaverBrightness.Standard.alpha
                }
            }

            ScreenSaverBrightness.Soft -> {
                ScreenSaverBrightness.Soft.alpha
            }

            ScreenSaverBrightness.Standard -> {
                ScreenSaverBrightness.Standard.alpha
            }

            ScreenSaverBrightness.Bright -> {
                ScreenSaverBrightness.Bright.alpha
            }
        }
    val animatedBrightnessAlpha by animateFloatAsState(
        targetValue = targetBrightnessAlpha,
        animationSpec = tween(durationMillis = 600),
        label = "screenSaverBrightnessAlpha",
    )

    BackHandler {
        onDismiss()
    }

    val currentSong by PlaybackManager.currentSong.collectAsState()
    val lyrics by PlaybackManager.lyrics.collectAsState()
    val currentPositionMs by PlaybackManager.currentPositionMs.collectAsState()
    val lyricOffsetMs by PlaybackManager.currentLyricOffsetMs.collectAsState()

    val effectivePositionMs = currentPositionMs + lyricOffsetMs
    val activeLine =
        remember(lyrics, effectivePositionMs) {
            if (lyrics.isEmpty()) {
                null
            } else {
                lyrics.lastOrNull { it.timestampMs <= effectivePositionMs }
            }
        }
    val currentLineElapsedMs =
        remember(activeLine, effectivePositionMs) {
            if (activeLine != null) {
                (effectivePositionMs - activeLine.timestampMs).coerceAtLeast(0L)
            } else {
                0L
            }
        }

    var canDismiss by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(600L) // 按键防抖延迟
        canDismiss = true
    }

    val focusRequester = remember { FocusRequester() }

    val shiftCoordinates =
        remember {
            listOf(
                IntOffset(0, 0),
                IntOffset(2, 0),
                IntOffset(4, 0),
                IntOffset(6, 0),
                IntOffset(6, 2),
                IntOffset(6, 4),
                IntOffset(6, 6),
                IntOffset(4, 6),
                IntOffset(2, 6),
                IntOffset(0, 6),
                IntOffset(-2, 6),
                IntOffset(-4, 6),
                IntOffset(-6, 6),
                IntOffset(-6, 4),
                IntOffset(-6, 2),
                IntOffset(-6, 0),
                IntOffset(-6, -2),
                IntOffset(-6, -4),
                IntOffset(-6, -6),
                IntOffset(-4, -6),
                IntOffset(-2, -6),
                IntOffset(0, -6),
                IntOffset(2, -6),
                IntOffset(4, -6),
                IntOffset(6, -6),
                IntOffset(6, -4),
                IntOffset(6, -2),
                IntOffset(4, -2),
                IntOffset(2, -2),
            )
        }
    var currentCoordinateIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(enablePixelShift) {
        if (!enablePixelShift) {
            currentCoordinateIndex = 0
            return@LaunchedEffect
        }
        while (true) {
            delay(60_000L) // 每 60 秒微调一次坐标
            currentCoordinateIndex = (currentCoordinateIndex + 1) % shiftCoordinates.size
        }
    }
    val animatedPixelOffset by animateIntOffsetAsState(
        targetValue = if (enablePixelShift) shiftCoordinates[currentCoordinateIndex] else IntOffset.Zero,
        animationSpec = tween(durationMillis = 150, easing = LinearEasing),
        label = "pixelShift",
    )

    var hourStr by remember { mutableStateOf("") }
    var minuteStr by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val hourSdf = SimpleDateFormat("HH", Locale.getDefault())
        val minuteSdf = SimpleDateFormat("mm", Locale.getDefault())
        while (true) {
            val now = Date()
            hourStr = hourSdf.format(now)
            minuteStr = minuteSdf.format(now)
            delay(1000L)
        }
    }

    // 提取专辑主色与辅色
    val effectiveCoverUrl =
        remember(currentSong) {
            currentSong?.coverUrl?.ifBlank { null }
                ?: currentSong?.albumMid?.takeIf { it.isNotBlank() }?.let {
                    MusicApiService.getAlbumCoverUrl(it)
                }
        }

    var albumColors by remember(effectiveCoverUrl, currentSong?.songMid) {
        mutableStateOf(
            ScreenSaverColorExtractor.getCachedColors(effectiveCoverUrl)
                ?: ScreenSaverColorExtractor.fallbackColors(currentSong?.name ?: currentSong?.songMid),
        )
    }

    LaunchedEffect(effectiveCoverUrl, currentSong?.songMid) {
        albumColors =
            ScreenSaverColorExtractor.extractColors(
                context = context,
                coverUrl = effectiveCoverUrl,
                fallbackKey = currentSong?.name ?: currentSong?.songMid,
            )
    }

    val animatedTimeColor by animateColorAsState(
        targetValue = albumColors.timeColor,
        animationSpec = tween(durationMillis = 800),
        label = "albumTimeColor",
    )
    val animatedLyricHighlightColor by animateColorAsState(
        targetValue = albumColors.lyricHighlightColor,
        animationSpec = tween(durationMillis = 800),
        label = "albumLyricColor",
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
            ),
    ) {
        LaunchedEffect(Unit) {
            try {
                focusRequester.requestFocus()
            } catch (_: IllegalStateException) {
            }
        }
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .focusRequester(focusRequester)
                    .focusable()
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown) {
                            if (canDismiss) {
                                onDismiss()
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    }.padding(horizontal = 48.dp, vertical = 32.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .offset { animatedPixelOffset }
                        .alpha(animatedBrightnessAlpha),
                contentAlignment = Alignment.Center,
            ) {
                val song = currentSong
                val clockFontSize = if (song != null) 126.sp else 170.sp
                val dotSize = if (song != null) 10.dp else 14.dp
                val dotSpacing = if (song != null) 24.dp else 32.dp
                val dotHorizontalPadding = if (song != null) 10.dp else 14.dp
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // 时间文本
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = hourStr,
                            fontSize = clockFontSize,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraLight,
                            color = animatedTimeColor,
                            letterSpacing = 4.sp,
                        )
                        Column(
                            modifier = Modifier.padding(horizontal = dotHorizontalPadding),
                            verticalArrangement = Arrangement.spacedBy(dotSpacing),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(dotSize)
                                        .clip(CircleShape)
                                        .background(animatedTimeColor),
                            )
                            Box(
                                modifier =
                                    Modifier
                                        .size(dotSize)
                                        .clip(CircleShape)
                                        .background(animatedTimeColor),
                            )
                        }
                        Text(
                            text = minuteStr,
                            fontSize = clockFontSize,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraLight,
                            color = animatedTimeColor,
                            letterSpacing = 4.sp,
                        )
                    }

                    // 当前正在播放的曲目信息
                    if (song != null) {
                        val currentActiveLine = activeLine
                        val showLyricsSlot = settings.enableScreenSaverLyrics
                        Spacer(modifier = Modifier.height(if (showLyricsSlot) 34.dp else 44.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            modifier =
                                Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)), RoundedCornerShape(14.dp))
                                    .padding(horizontal = 22.dp, vertical = 14.dp),
                        ) {
                            if (song.coverUrl.isNotBlank()) {
                                AsyncImage(
                                    model = song.coverUrl,
                                    contentDescription = null,
                                    modifier =
                                        Modifier
                                            .size(68.dp)
                                            .clip(RoundedCornerShape(10.dp)),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = song.name,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White.copy(alpha = 0.9f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = song.singer,
                                    fontSize = 14.sp,
                                    color = Color.White.copy(alpha = 0.5f),
                                    maxLines = 1,
                                )
                            }
                        }

                        if (showLyricsSlot) {
                            Spacer(modifier = Modifier.height(28.dp))
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth(0.92f)
                                        .heightIn(min = 108.dp)
                                        .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                if (currentActiveLine != null) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        val fontSp = settings.effectiveLyricTitleSp.sp
                                        val transFontSp = (settings.effectiveLyricTitleSp * 0.75f).sp
                                        val lineHeightSp = (settings.effectiveLyricTitleSp * 1.40f).sp
                                        val transLineHeightSp = (settings.effectiveLyricTitleSp * 1.05f).sp

                                        if (currentActiveLine.isWordSynced && settings.enableWordByWordAnim) {
                                            ContinuousKaraokeText(
                                                line = currentActiveLine,
                                                currentLineElapsedMs = currentLineElapsedMs,
                                                highlightColor = animatedLyricHighlightColor,
                                                defaultTextColor = Color.White.copy(alpha = 0.60f),
                                                fontSize = fontSp,
                                                lineHeight = lineHeightSp,
                                                textAlign = TextAlign.Center,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        } else {
                                            Text(
                                                text = currentActiveLine.text,
                                                color = animatedLyricHighlightColor,
                                                fontSize = fontSp,
                                                fontWeight = FontWeight.Bold,
                                                textAlign = TextAlign.Center,
                                                lineHeight = lineHeightSp,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }

                                        if (currentActiveLine.hasRomaji && settings.showRomajiLyrics) {
                                            Text(
                                                text = currentActiveLine.romaText,
                                                color = animatedLyricHighlightColor.copy(alpha = 0.68f),
                                                fontSize = (transFontSp.value * 0.92f).sp,
                                                fontWeight = FontWeight.Normal,
                                                textAlign = TextAlign.Center,
                                                lineHeight = (transLineHeightSp.value * 0.92f).sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }

                                        if (currentActiveLine.hasTranslation && settings.showBilingualLyrics) {
                                            Text(
                                                text = currentActiveLine.transText,
                                                color = animatedLyricHighlightColor.copy(alpha = 0.80f),
                                                fontSize = transFontSp,
                                                fontWeight = FontWeight.SemiBold,
                                                textAlign = TextAlign.Center,
                                                lineHeight = transLineHeightSp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal data class ScreenSaverPalette(
    val timeColor: Color,
    val lyricHighlightColor: Color,
)

internal object ScreenSaverColorExtractor {
    private val cache = android.util.LruCache<String, ScreenSaverPalette>(128)

    private val presetHues = listOf(212f, 32f, 258f, 162f, 0f, 220f)

    fun fallbackColors(key: String? = null): ScreenSaverPalette {
        val index =
            if (!key.isNullOrBlank()) {
                Math.floorMod(key.hashCode(), presetHues.size)
            } else {
                val hour =
                    java.util.Calendar
                        .getInstance()
                        .get(java.util.Calendar.HOUR_OF_DAY)
                Math.floorMod(hour / 4, presetHues.size)
            }
        val hue = presetHues[index]
        return buildTonalPalette(hue = hue, baseSaturation = 0.42f)
    }

    fun getCachedColors(coverUrl: String?): ScreenSaverPalette? {
        if (coverUrl.isNullOrBlank()) return null
        cache.get(coverUrl)?.let { return it }
        val seed = MonetColorExtractor.getCachedSeed(coverUrl) ?: return null
        if (seed.isMonochrome) return null
        return fromSeed(seed).also { cache.put(coverUrl, it) }
    }

    suspend fun extractColors(
        context: Context,
        coverUrl: String?,
        fallbackKey: String? = null,
    ): ScreenSaverPalette {
        if (coverUrl.isNullOrBlank()) {
            return fallbackColors(fallbackKey)
        }
        cache.get(coverUrl)?.let { return it }

        val seed = MonetColorExtractor.extractSeedFromUrl(context, coverUrl)
        if (seed == null || seed.isMonochrome) {
            return fallbackColors(fallbackKey)
        }

        return fromSeed(seed).also { cache.put(coverUrl, it) }
    }

    private fun fromSeed(seed: MonetSeed): ScreenSaverPalette {
        val surfaceColor = resolveTvMonetColors(seed).surfaceColor
        val lyricHighlightColor = resolveTvHighlightColor(surfaceColor)
        val timeSat = (seed.saturation * 0.85f).coerceIn(0.32f, 0.54f)
        val timeColor = Color(android.graphics.Color.HSVToColor(floatArrayOf(seed.hue, timeSat, 0.90f)))
        return ScreenSaverPalette(
            timeColor = timeColor,
            lyricHighlightColor = lyricHighlightColor,
        )
    }

    private fun buildTonalPalette(
        hue: Float,
        baseSaturation: Float,
    ): ScreenSaverPalette {
        val lyricSat = (baseSaturation * 1.15f).coerceIn(0.40f, 0.68f)
        val timeSat = (baseSaturation * 0.85f).coerceIn(0.32f, 0.54f)
        return ScreenSaverPalette(
            timeColor = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, timeSat, 0.90f))),
            lyricHighlightColor = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, lyricSat, 0.94f))),
        )
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
