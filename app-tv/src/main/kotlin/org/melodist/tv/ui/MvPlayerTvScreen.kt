package org.melodist.tv.ui

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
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
import org.melodist.tv.screensaver.ScreenSaverManager
import org.melodist.tv.tcl.TclVoiceRouter
import org.melodist.tv.ui.theme.MelodistColors
import java.util.Locale
import org.melodist.core.ui.R as CoreUiR

data class TvMvLaunchArgs(
    val vid: String,
    val title: String = "",
    val artist: String = "",
    val coverUrl: String = "",
)

val LocalTvMvNavigator =
    compositionLocalOf<(TvMvLaunchArgs) -> Unit> {
        {}
    }

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun MvPlayerTvScreen(
    args: TvMvLaunchArgs,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRegisterBackHandler: ((() -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    val currentOnBack by rememberUpdatedState(onBack)
    val lifecycleOwner = LocalLifecycleOwner.current
    val apiService = remember { MusicApiService() }

    remember(context) {
        MvSettingsManager.init(context)
        true
    }

    val rootFocusRequester = remember { FocusRequester() }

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
    var durationMs by remember { mutableLongStateOf(0L) }
    var showOverlay by remember { mutableStateOf(true) }
    var showQualityBar by remember { mutableStateOf(false) }
    var overlayTouchNonce by remember { mutableIntStateOf(0) }

    // 独立轻量化视频播放器，纯内存缓冲并与音频 PlaybackService 管线隔离
    val exoPlayer =
        remember(context) {
            val loadControl =
                DefaultLoadControl
                    .Builder()
                    .setBufferDurationsMs(15_000, 30_000, 1_200, 2_500)
                    .setTargetBufferBytes(24 * 1024 * 1024)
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
                .build()
                .apply {
                    playWhenReady = true
                }
        }

    LaunchedEffect(args.vid) {
        PlaybackManager.pause()
    }

    LaunchedEffect(exoPlayer) {
        TclVoiceRouter.mvControlEvents.collect { cmd ->
            ScreenSaverManager.onUserInteraction()
            when (cmd.action) {
                TclVoiceRouter.MV_CMD_PLAY -> {
                    if (exoPlayer.playbackState == Player.STATE_ENDED) {
                        exoPlayer.seekTo(0L)
                    }
                    exoPlayer.play()
                }

                TclVoiceRouter.MV_CMD_PAUSE -> {
                    exoPlayer.pause()
                }

                TclVoiceRouter.MV_CMD_FAST_FORWARD -> {
                    val deltaMs = (if (cmd.valueSec > 0) cmd.valueSec else 15) * 1000L
                    val maxDur = exoPlayer.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                    exoPlayer.seekTo((exoPlayer.currentPosition + deltaMs).coerceAtMost(maxDur))
                }

                TclVoiceRouter.MV_CMD_FAST_BACKWARD -> {
                    val deltaMs = (if (cmd.valueSec > 0) cmd.valueSec else 15) * 1000L
                    exoPlayer.seekTo((exoPlayer.currentPosition - deltaMs).coerceAtLeast(0L))
                }

                TclVoiceRouter.MV_CMD_SEEK_TO -> {
                    exoPlayer.seekTo(cmd.valueSec.coerceAtLeast(0) * 1000L)
                }
            }
            showOverlay = true
            overlayTouchNonce++
        }
    }

    DisposableEffect(exoPlayer) {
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
                        exoPlayer.playWhenReady = true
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
                        exoPlayer.playWhenReady = true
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
        }
    }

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
                exoPlayer.playWhenReady = true
                isLoadingData = false
            }
        }
    }

    LaunchedEffect(exoPlayer) {
        while (true) {
            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val dur = exoPlayer.duration
            if (dur > 0L) {
                durationMs = dur
            }
            delay(500L)
        }
    }

    LaunchedEffect(showOverlay, isPlaying, showQualityBar, overlayTouchNonce) {
        if (showOverlay && isPlaying && !showQualityBar) {
            delay(4000L)
            showOverlay = false
        }
    }

    val displayTitle = mvDetail?.title?.ifBlank { args.title } ?: args.title.ifBlank { "MV" }
    val displayArtist = mvDetail?.singer?.ifBlank { args.artist } ?: args.artist
    val availableStreams = urlsResult?.streams.orEmpty()
    val qualityFocusRequesters = remember(availableStreams) { List(availableStreams.size) { FocusRequester() } }
    val qualityListState = rememberLazyListState()

    LaunchedEffect(showQualityBar, availableStreams) {
        if (showQualityBar && availableStreams.isNotEmpty()) {
            val idx =
                availableStreams
                    .indexOfFirst { it.fileType == currentStream?.fileType }
                    .coerceAtLeast(0)
            qualityListState.scrollToItem(idx)
            delay(50L)
            try {
                qualityFocusRequesters.getOrNull(idx)?.requestFocus()
            } catch (_: Exception) {
                try {
                    qualityFocusRequesters.firstOrNull()?.requestFocus()
                } catch (_: Exception) {
                }
            }
        } else {
            delay(50L)
            try {
                rootFocusRequester.requestFocus()
            } catch (_: Exception) {
            }
        }
    }

    fun switchQuality(option: MvStreamOption) {
        MvSettingsManager.setPreferredFileType(option.fileType)
        showQualityBar = false
        showOverlay = true
        overlayTouchNonce++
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

    DisposableEffect(onRegisterBackHandler) {
        onRegisterBackHandler?.invoke {
            if (showQualityBar) {
                showQualityBar = false
            } else {
                currentOnBack()
            }
        }
        onDispose { }
    }

    BackHandler {
        if (showQualityBar) {
            showQualityBar = false
        } else {
            onBack()
        }
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(Color.Black)
                .focusRequester(rootFocusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    ScreenSaverManager.onUserInteraction()
                    if (showQualityBar) {
                        if (event.key == Key.DirectionDown || event.key == Key.Back || event.key == Key.Escape) {
                            showQualityBar = false
                            return@onPreviewKeyEvent true
                        }
                        if (event.key == Key.DirectionUp) {
                            return@onPreviewKeyEvent true
                        }
                        return@onPreviewKeyEvent false
                    }
                    when (event.key) {
                        Key.Escape -> {
                            onBack()
                            true
                        }

                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.MediaPlayPause -> {
                            if (loadError != null) {
                                reloadNonce++
                            } else if (exoPlayer.isPlaying) {
                                exoPlayer.pause()
                            } else {
                                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                    exoPlayer.seekTo(0L)
                                }
                                exoPlayer.play()
                            }
                            showOverlay = true
                            overlayTouchNonce++
                            true
                        }

                        Key.DirectionLeft -> {
                            val target = (exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)
                            exoPlayer.seekTo(target)
                            currentPositionMs = target
                            showOverlay = true
                            overlayTouchNonce++
                            true
                        }

                        Key.DirectionRight -> {
                            val maxDur = exoPlayer.duration.coerceAtLeast(0L)
                            val target =
                                if (maxDur > 0L) {
                                    (exoPlayer.currentPosition + 10_000L).coerceAtMost(maxDur)
                                } else {
                                    exoPlayer.currentPosition + 10_000L
                                }
                            exoPlayer.seekTo(target)
                            currentPositionMs = target
                            showOverlay = true
                            overlayTouchNonce++
                            true
                        }

                        Key.DirectionUp, Key.Menu -> {
                            showOverlay = true
                            overlayTouchNonce++
                            if (availableStreams.size > 1) {
                                showQualityBar = true
                            }
                            true
                        }

                        Key.DirectionDown -> {
                            showOverlay = !showOverlay
                            overlayTouchNonce++
                            true
                        }

                        else -> {
                            false
                        }
                    }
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

        if ((isLoadingData || isBuffering) && loadError == null) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(
                    text = "正在缓冲...",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (loadError != null) {
            Column(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = loadError.orEmpty(),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "按确认键重试 · 按返回键退出",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 14.sp,
                )
            }
        }

        AnimatedVisibility(
            visible = showOverlay || showQualityBar || loadError != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 顶部标题与分辨率栏
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopStart)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent),
                                ),
                            ).padding(horizontal = 44.dp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayTitle,
                                color = Color.White,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (displayArtist.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = displayArtist,
                                    color = Color.White.copy(alpha = 0.75f),
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        currentStream?.let { stream ->
                            Box(
                                modifier =
                                    Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.16f))
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = stream.label,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                // 底部进度条与操作提示，清晰度浮层展开时隐藏
                if (!showQualityBar) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomStart)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f)),
                                    ),
                                ).padding(horizontal = 44.dp, vertical = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector =
                                    ImageVector.vectorResource(
                                        if (isPlaying) CoreUiR.drawable.ic_rounded_pause else CoreUiR.drawable.ic_rounded_play_arrow,
                                    ),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = formatTvMvTime(currentPositionMs),
                                color = Color.White,
                                fontSize = 14.sp,
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            val progressFraction =
                                if (durationMs > 0L) {
                                    (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                            Box(
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(Color.White.copy(alpha = 0.28f)),
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth(progressFraction)
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(MelodistColors.FocusTeal),
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = formatTvMvTime(durationMs),
                                color = Color.White.copy(alpha = 0.82f),
                                fontSize = 14.sp,
                            )
                        }

                        Text(
                            text =
                                if (availableStreams.size > 1) {
                                    "确认键 暂停/播放 · 左右键 快进/快退 · 上键/菜单键 切换清晰度 · 返回键 退出"
                                } else {
                                    "确认键 暂停/播放 · 左右键 快进/快退 · 返回键 退出"
                                },
                            color = Color.White.copy(alpha = 0.62f),
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }

        // 独立清晰度切换浮层
        if (showQualityBar && availableStreams.isNotEmpty()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 44.dp, vertical = 32.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xE614171D))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "选择清晰度",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "左右选择 · 确认切换 · 下键/返回关闭",
                            color = Color.White.copy(alpha = 0.62f),
                            fontSize = 13.sp,
                        )
                    }

                    LazyRow(
                        state = qualityListState,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        itemsIndexed(availableStreams, key = { _, opt -> opt.fileType }) { index, option ->
                            val isSelected = option.fileType == currentStream?.fileType
                            val subText =
                                buildList {
                                    if (option.isHevc) add("HEVC")
                                    if (option.fileSize > 0L) {
                                        add(String.format(Locale.US, "%.1fMB", option.fileSize / (1024.0 * 1024.0)))
                                    }
                                }.joinToString(" · ")
                            val itemShape = RoundedCornerShape(12.dp)
                            Button(
                                onClick = { switchQuality(option) },
                                modifier =
                                    Modifier
                                        .focusRequester(qualityFocusRequesters[index])
                                        .width(152.dp)
                                        .height(64.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                shape = ButtonDefaults.shape(shape = itemShape),
                                colors =
                                    ButtonDefaults.colors(
                                        containerColor =
                                            if (isSelected) {
                                                MelodistColors.FocusTeal.copy(alpha = 0.22f)
                                            } else {
                                                Color.White.copy(alpha = 0.10f)
                                            },
                                        contentColor = Color.White,
                                        focusedContainerColor = Color.White,
                                        focusedContentColor = Color.Black,
                                    ),
                                border =
                                    ButtonDefaults.border(
                                        border =
                                            Border(
                                                border =
                                                    BorderStroke(
                                                        1.dp,
                                                        if (isSelected) MelodistColors.FocusTeal else Color.White.copy(alpha = 0.20f),
                                                    ),
                                                shape = itemShape,
                                            ),
                                        focusedBorder =
                                            Border(
                                                border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                                                shape = itemShape,
                                            ),
                                    ),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                                ) {
                                    Text(
                                        text = if (isSelected) "${option.label} ✓" else option.label,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (subText.isNotBlank()) {
                                        Text(
                                            text = subText,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            softWrap = false,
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

private fun formatTvMvTime(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
