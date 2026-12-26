package org.melodist.mobile.ui.mv

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getMvDetail
import org.melodist.api.getMvUrls
import org.melodist.data.MvDeviceCapability
import org.melodist.data.MvSettingsManager
import org.melodist.model.MvDetail
import org.melodist.model.MvStreamOption
import org.melodist.model.MvUrlsResult
import org.melodist.playback.PlaybackManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.melodist.core.ui.R as CoreUiR

data class MvPlayerLaunchArgs(
    val vid: String,
    val title: String = "",
    val artist: String = "",
    val coverUrl: String = "",
)

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MvPlayerScreen(
    args: MvPlayerLaunchArgs,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onFullscreenChange: (Boolean) -> Unit = {},
    isClosing: Boolean = false,
) {
    val context = LocalContext.current
    val currentOnFullscreenChange by rememberUpdatedState(onFullscreenChange)
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val apiService = remember { MusicApiService() }

    remember(context) {
        MvSettingsManager.init(context)
        true
    }

    var isFullscreen by remember { mutableStateOf(false) }
    var isLoadingData by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var forceAvcFallback by remember(args.vid) { mutableStateOf(false) }

    var urlsResult by remember(args.vid) { mutableStateOf<MvUrlsResult?>(null) }
    var mvDetail by remember(args.vid) { mutableStateOf<MvDetail?>(null) }
    var currentStream by remember(args.vid) { mutableStateOf<MvStreamOption?>(null) }
    var currentUrlIndex by remember(args.vid) { mutableIntStateOf(0) }

    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(true) }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var bufferedPositionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekSliderPos by remember { mutableLongStateOf(0L) }
    val sliderState = remember { SliderState(0f) }
    val sliderInteractionSource = remember { MutableInteractionSource() }
    var draggingFraction by remember { mutableFloatStateOf(0f) }
    var showControls by remember { mutableStateOf(true) }
    var showQualityMenu by remember { mutableStateOf(false) }
    var controlsTouchNonce by remember { mutableIntStateOf(0) }

    // 独立轻量化视频播放器，纯内存缓冲并与音频 PlaybackService 管线隔离
    val exoPlayer =
        remember(context) {
            val loadControl =
                DefaultLoadControl
                    .Builder()
                    .setBufferDurationsMs(15_000, 30_000, 1_200, 2_500)
                    .setTargetBufferBytes(32 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build()
            val audioAttributes =
                AudioAttributes
                    .Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build()
            val renderersFactory =
                DefaultRenderersFactory(context.applicationContext)
                    .setEnableDecoderFallback(true)
                    .setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                        val codecs =
                            MediaCodecSelector.DEFAULT.getDecoderInfos(
                                mimeType,
                                requiresSecureDecoder,
                                requiresTunnelingDecoder,
                            )
                        val (goldfish, others) = codecs.partition { it.name.startsWith("c2.goldfish.", ignoreCase = true) }
                        others + goldfish
                    }
            ExoPlayer
                .Builder(context.applicationContext, renderersFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
                .apply {
                    playWhenReady = !isClosing && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                }
        }

    // 进入 MV 播放时暂停当前音乐播放
    LaunchedEffect(args.vid) {
        if (PlaybackManager.isPlaying.value) {
            PlaybackManager.pause()
        }
    }

    LaunchedEffect(isFullscreen) {
        currentOnFullscreenChange(isFullscreen)
    }

    LaunchedEffect(isClosing) {
        if (isClosing) {
            exoPlayer.pause()
        }
    }

    // 切换全屏横屏与沉浸式系统栏
    DisposableEffect(isFullscreen, activity) {
        val window = activity?.window
        if (activity != null && window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (isFullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }

    // 离开 MV 页面时恢复竖屏方向与系统栏并释放播放器
    DisposableEffect(exoPlayer, activity) {
        val listener =
            object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    isBuffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        durationMs = exoPlayer.duration.coerceAtLeast(0L)
                        loadError = null
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val isDecoderError =
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                    val stream = currentStream
                    if (isDecoderError && !forceAvcFallback && stream?.format == 265) {
                        forceAvcFallback = true
                        return
                    }
                    if (stream != null && currentUrlIndex + 1 < stream.urls.size) {
                        val nextIndex = currentUrlIndex + 1
                        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
                        currentUrlIndex = nextIndex
                        exoPlayer.setMediaItem(MediaItem.fromUri(stream.urls[nextIndex]))
                        exoPlayer.seekTo(resumePos)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = !isClosing && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        return
                    }
                    val fallbackStream =
                        if (stream != null) {
                            urlsResult
                                ?.streams
                                ?.firstOrNull { it.fileType < stream.fileType && it.urls.isNotEmpty() }
                        } else {
                            null
                        }
                    if (fallbackStream != null) {
                        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
                        currentStream = fallbackStream
                        currentUrlIndex = 0
                        exoPlayer.setMediaItem(MediaItem.fromUri(fallbackStream.urls[0]))
                        exoPlayer.seekTo(resumePos)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = !isClosing && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    } else {
                        isBuffering = false
                        loadError = "视频播放失败（${error.errorCodeName}）"
                    }
                }
            }
        exoPlayer.addListener(listener)

        val lifecycleObserver =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) {
                    exoPlayer.pause()
                }
            }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            activity?.let { act ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                act.window?.let { win ->
                    WindowCompat.getInsetsController(win, win.decorView).show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
    }

    // 拉取 MV 直链与元数据
    LaunchedEffect(args.vid, reloadNonce, forceAvcFallback) {
        isLoadingData = true
        loadError = null
        coroutineScope {
            val urlsDeferred =
                async(Dispatchers.IO) {
                    val hevc = !forceAvcFallback && MvDeviceCapability.supportsHevc
                    val dv = !forceAvcFallback && MvDeviceCapability.resolveSupportsDolbyVision(context)
                    apiService.getMvUrls(
                        vid = args.vid,
                        preferHevc = hevc,
                        supportDolbyVision = dv,
                    )
                }
            val detailDeferred = async { apiService.getMvDetail(args.vid) }
            val urls = urlsDeferred.await()
            val detail = detailDeferred.await()
            urlsResult = urls
            mvDetail = detail

            val preferred = MvSettingsManager.getEffectivePreferredFileType(UserSession.isLoggedIn)
            val chosen = urls?.selectStream(preferred)
            if (chosen == null || chosen.urls.isEmpty()) {
                isLoadingData = false
                isBuffering = false
                loadError =
                    if (urls?.requiresAuthForHigherQuality == true && !UserSession.isLoggedIn) {
                        "该 MV 需要登录后播放"
                    } else {
                        "未获取到可用的 MV 播放地址"
                    }
            } else {
                currentStream = chosen
                currentUrlIndex = 0
                exoPlayer.setMediaItem(MediaItem.fromUri(chosen.urls[0]))
                exoPlayer.prepare()
                exoPlayer.playWhenReady = !isClosing && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                isLoadingData = false
            }
        }
    }

    // 播放进度轮询
    LaunchedEffect(exoPlayer) {
        while (true) {
            if (!isSeeking) {
                currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                bufferedPositionMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration
                if (dur > 0L) {
                    durationMs = dur
                    sliderState.value = (currentPositionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                }
            }
            delay(350L)
        }
    }

    // 控条自动隐藏
    LaunchedEffect(showControls, isPlaying, showQualityMenu, isSeeking, controlsTouchNonce) {
        if (showControls && isPlaying && !showQualityMenu && !isSeeking) {
            delay(3500L)
            showControls = false
        }
    }

    fun switchQuality(option: MvStreamOption) {
        showQualityMenu = false
        MvSettingsManager.setPreferredFileType(option.fileType)
        if (option.fileType == currentStream?.fileType || option.urls.isEmpty()) return
        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val shouldPlay = exoPlayer.playWhenReady
        currentStream = option
        currentUrlIndex = 0
        loadError = null
        isBuffering = true
        exoPlayer.setMediaItem(MediaItem.fromUri(option.urls[0]))
        exoPlayer.seekTo(resumePos)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = shouldPlay
    }

    BackHandler(enabled = isFullscreen) {
        isFullscreen = false
    }

    val displayTitle = mvDetail?.title?.ifBlank { args.title } ?: args.title.ifBlank { "MV" }
    val displayArtist = mvDetail?.singer?.ifBlank { args.artist } ?: args.artist
    val availableStreams = urlsResult?.streams.orEmpty()

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(if (isFullscreen) Color.Black else MaterialTheme.colorScheme.background),
    ) {
        val videoContainerModifier =
            if (isFullscreen) {
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            } else {
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black)
                    .statusBarsPadding()
                    .aspectRatio(16f / 9f)
            }

        Box(
            modifier =
                videoContainerModifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    showControls = !showControls
                    controlsTouchNonce++
                },
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        keepScreenOn = true
                        layoutParams =
                            FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                    view.keepScreenOn = isPlaying
                },
                onRelease = { view ->
                    view.keepScreenOn = false
                    view.player = null
                },
                modifier = Modifier.fillMaxSize(),
            )

            // 加载 / 缓冲指示
            if ((isLoadingData || isBuffering) && loadError == null) {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .size(40.dp),
                    strokeWidth = 3.dp,
                )
            }

            // 错误重试覆盖层
            if (loadError != null) {
                Column(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = loadError.orEmpty(),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { reloadNonce++ }) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_refresh),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("重试", color = Color.White)
                    }
                }
            }

            // 叠加播放控条
            androidx.compose.animation.AnimatedVisibility(
                visible = showControls || loadError != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // 顶部栏
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent),
                                    ),
                                ).padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                if (isFullscreen) {
                                    isFullscreen = false
                                } else {
                                    exoPlayer.pause()
                                    onBack()
                                }
                            },
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_arrow_back),
                                contentDescription = "返回",
                                tint = Color.White,
                            )
                        }

                        Text(
                            text = displayTitle,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )

                        if (availableStreams.isNotEmpty()) {
                            Box {
                                Surface(
                                    onClick = {
                                        showQualityMenu = true
                                        controlsTouchNonce++
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    color = Color.Black.copy(alpha = 0.45f),
                                ) {
                                    Text(
                                        text =
                                            currentStream?.let { stream ->
                                                if (stream.isHevc) "${stream.label} · HEVC" else stream.label
                                            } ?: "清晰度",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                                DropdownMenu(
                                    expanded = showQualityMenu,
                                    onDismissRequest = { showQualityMenu = false },
                                ) {
                                    availableStreams.forEach { option ->
                                        val selected = option.fileType == currentStream?.fileType
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = formatStreamMenuLabel(option),
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                )
                                            },
                                            trailingIcon =
                                                if (selected) {
                                                    {
                                                        Icon(
                                                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_check),
                                                            contentDescription = null,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                } else {
                                                    null
                                                },
                                            onClick = { switchQuality(option) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 中央播放/暂停按钮（MD3E 形变）
                    if (!isLoadingData && !isBuffering && loadError == null) {
                        val playButtonCorner by animateDpAsState(
                            targetValue = if (isPlaying) 18.dp else 28.dp,
                            animationSpec =
                                spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                            label = "mv_play_corner",
                        )
                        Surface(
                            onClick = {
                                if (exoPlayer.isPlaying) {
                                    exoPlayer.pause()
                                } else {
                                    if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                        exoPlayer.seekTo(0L)
                                    }
                                    exoPlayer.play()
                                }
                                controlsTouchNonce++
                            },
                            shape = RoundedCornerShape(playButtonCorner),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.90f),
                            modifier =
                                Modifier
                                    .align(Alignment.Center)
                                    .size(56.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector =
                                        if (isPlaying) {
                                            ImageVector.vectorResource(
                                                CoreUiR.drawable.ic_rounded_pause,
                                            )
                                        } else {
                                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow)
                                        },
                                    contentDescription = if (isPlaying) "暂停" else "播放",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }
                    }

                    // 底部进度条与全屏切换
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                                    ),
                                ).padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val shownPos = if (isSeeking) seekSliderPos else currentPositionMs
                        val accentColor = MaterialTheme.colorScheme.primary
                        val bufferedFraction =
                            if (durationMs > 0L) {
                                (bufferedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                        Text(
                            text = formatMvTime(shownPos),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Slider(
                            state = sliderState,
                            onValueChange = { fraction ->
                                isSeeking = true
                                draggingFraction = fraction
                                seekSliderPos = (fraction * durationMs).toLong()
                                controlsTouchNonce++
                            },
                            onValueChangeFinished = {
                                exoPlayer.seekTo(seekSliderPos)
                                currentPositionMs = seekSliderPos
                                isSeeking = false
                            },
                            interactionSource = sliderInteractionSource,
                            colors =
                                SliderDefaults.colors(
                                    thumbColor = accentColor,
                                    activeTrackColor = Color.Transparent,
                                    inactiveTrackColor = Color.Transparent,
                                ),
                            thumb = { _ -> },
                            track = { _ ->
                                val density = LocalDensity.current
                                val isPressed by sliderInteractionSource.collectIsPressedAsState()
                                val isEngaged = isPressed || isSeeking
                                val thumbRadius by animateDpAsState(
                                    targetValue = if (isEngaged) 7.5.dp else 5.dp,
                                    animationSpec =
                                        spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    label = "mv_slider_thumb",
                                )
                                val thumbRadiusPx = with(density) { thumbRadius.toPx() }
                                val trackHeightPx = with(density) { 4.dp.toPx() }

                                Canvas(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(24.dp),
                                ) {
                                    val fraction = (if (isSeeking) draggingFraction else sliderState.value).coerceIn(0f, 1f)
                                    val centerY = size.height / 2f
                                    val activeWidth = size.width * fraction
                                    val bufferedWidth = size.width * bufferedFraction

                                    drawLine(
                                        color = Color.White.copy(alpha = 0.24f),
                                        start = Offset(0f, centerY),
                                        end = Offset(size.width, centerY),
                                        strokeWidth = trackHeightPx,
                                        cap = StrokeCap.Round,
                                    )
                                    if (bufferedWidth > 0f) {
                                        drawLine(
                                            color = Color.White.copy(alpha = 0.42f),
                                            start = Offset(0f, centerY),
                                            end = Offset(bufferedWidth, centerY),
                                            strokeWidth = trackHeightPx,
                                            cap = StrokeCap.Round,
                                        )
                                    }
                                    if (activeWidth > 0f) {
                                        drawLine(
                                            color = accentColor,
                                            start = Offset(0f, centerY),
                                            end = Offset(activeWidth, centerY),
                                            strokeWidth = trackHeightPx,
                                            cap = StrokeCap.Round,
                                        )
                                    }
                                    drawCircle(
                                        color = Color.White,
                                        radius = thumbRadiusPx,
                                        center = Offset(activeWidth.coerceIn(0f, size.width), centerY),
                                    )
                                }
                            },
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .padding(horizontal = 10.dp),
                        )
                        Text(
                            text = formatMvTime(durationMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        IconButton(
                            onClick = {
                                isFullscreen = !isFullscreen
                                controlsTouchNonce++
                            },
                        ) {
                            Icon(
                                imageVector =
                                    if (isFullscreen) {
                                        ImageVector.vectorResource(
                                            CoreUiR.drawable.ic_rounded_fullscreen_exit,
                                        )
                                    } else {
                                        ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_fullscreen)
                                    },
                                contentDescription = if (isFullscreen) "退出全屏" else "全屏播放",
                                tint = Color.White,
                            )
                        }
                    }
                }
            }
        }

        // 竖屏下方 MD3E 信息区
        if (!isFullscreen) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = displayTitle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )

                        if (displayArtist.isNotBlank()) {
                            Text(
                                text = displayArtist,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        val metaParts =
                            buildList {
                                val playCount = mvDetail?.playCount ?: 0L
                                if (playCount > 0L) {
                                    add("${formatPlayCount(playCount)} 次播放")
                                }
                                val pubDate = mvDetail?.publishTimeSeconds ?: 0L
                                if (pubDate > 0L) {
                                    add(formatPublishDate(pubDate))
                                }
                                currentStream?.let { stream ->
                                    add(stream.label)
                                    if (stream.isHevc) {
                                        add("HEVC")
                                    }
                                }
                            }
                        if (metaParts.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                metaParts.forEach { tag ->
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                                    ) {
                                        Text(
                                            text = tag,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val desc = mvDetail?.desc.orEmpty().trim()
                if (desc.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "简介",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = desc,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatStreamMenuLabel(option: MvStreamOption): String {
    val codecPart = if (option.isHevc) " HEVC" else ""
    if (option.fileSize <= 0L) return "${option.label}$codecPart"
    val sizeMb = option.fileSize / (1024.0 * 1024.0)
    return String.format(Locale.US, "%s%s (%.1fMB)", option.label, codecPart, sizeMb)
}

private fun formatMvTime(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

private fun formatPlayCount(count: Long): String =
    when {
        count >= 100_000_000L -> String.format(Locale.US, "%.1f亿", count / 100_000_000.0)
        count >= 10_000L -> String.format(Locale.US, "%.1f万", count / 10_000.0)
        else -> count.toString()
    }

private fun formatPublishDate(epochSeconds: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochSeconds * 1000L))

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
