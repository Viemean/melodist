package org.melodist.tv.ui.playlist

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.playback.SleepTimerManager
import org.melodist.tv.ui.components.BottomPlayerBar
import org.melodist.tv.ui.components.CenterAlignedKaraokeLyricsView
import org.melodist.tv.ui.theme.MelodistColors
import android.view.KeyEvent as AndroidKeyEvent

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PlaylistTvLyricsOverlay(
    visible: Boolean,
    themeHighlightColor: Color,
    modifier: Modifier = Modifier,
) {
    val transitionProgress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (visible) 300 else 200),
        label = "PlaylistLyricsTransition",
    )
    val lyrics by PlaybackManager.lyrics.collectAsState()
    val isPlaybackLoading by PlaybackManager.isLoading.collectAsState()

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        if (visible || transitionProgress > 0f) {
                            placeable.place(0, 0)
                        }
                    }
                }.graphicsLayer {
                    alpha = transitionProgress
                    translationX = 30f * (1f - transitionProgress)
                }.focusProperties {
                    canFocus = visible
                    onEnter = { if (!visible) cancelFocusChange() }
                }.focusGroup(),
        contentAlignment = Alignment.Center,
    ) {
        if (lyrics.isNotEmpty()) {
            val currentSong by PlaybackManager.currentSong.collectAsState()
            val lyricsCurrentPositionMs =
                if (visible) {
                    PlaybackManager.currentPositionMs.collectAsState().value
                } else {
                    0L
                }
            CenterAlignedKaraokeLyricsView(
                lyrics = lyrics,
                currentPositionMs = lyricsCurrentPositionMs,
                highlightColor = themeHighlightColor,
                songMid = currentSong?.songMid.orEmpty(),
            )
        } else if (isPlaybackLoading) {
            Text(
                text = "正在拉取直链与同步歌词...",
                color = MelodistColors.TextSecondary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
            )
        } else {
            Text(
                text = "暂无同步歌词",
                color = MelodistColors.TextMuted,
                fontSize = 18.sp,
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PlaylistTvBottomBar(
    visible: Boolean,
    surfaceColor: Color,
    accentColor: Color,
    horizontalSafePadding: Dp,
    activePlayingSong: Song?,
    onTimerClick: () -> Unit = {},
    onFavoriteClick: () -> Unit,
    onPrevClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onLoopClick: () -> Unit,
    onQualityClick: () -> Unit,
    onFullscreenClick: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onQueueClick: () -> Unit,
    onDownPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val barAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = 150),
        label = "PlaylistBottomBarAlpha",
    )
    val durationMs by PlaybackManager.durationMs.collectAsState()
    val isPlaying by PlaybackManager.isPlaying.collectAsState()
    val favoriteSongMids by PlaybackManager.favoriteSongMids.collectAsState()
    val loopMode by PlaybackManager.loopMode.collectAsState()
    val selectedTier by PlaybackManager.currentTier.collectAsState()
    val playlist by PlaybackManager.playlist.collectAsState()
    val isTimerActive by SleepTimerManager.isTimerActive.collectAsState()

    val canFavorite = PlaybackManager.isSongFavoriteSupported(activePlayingSong)
    val totalDurationMs =
        if (durationMs > 0L) {
            durationMs
        } else {
            activePlayingSong?.durationSeconds?.toLong()?.times(1000L) ?: 240000L
        }
    val canChangeQuality = !PlaybackManager.isPureLocalOrWebDavSong(activePlayingSong)

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        if (visible || barAlpha > 0f) {
                            placeable.place(0, 0)
                        }
                    }
                }.graphicsLayer {
                    alpha = barAlpha
                }.focusProperties {
                    canFocus = visible
                    onEnter = { if (!visible) cancelFocusChange() }
                },
    ) {
        BottomPlayerBar(
            modifier = Modifier.fillMaxWidth(),
            surfaceColor = surfaceColor,
            accentColor = accentColor,
            horizontalPadding = horizontalSafePadding,
            progressMsProvider = { PlaybackManager.currentPositionMs.value },
            durationMs = totalDurationMs,
            isPlaying = isPlaying,
            isFavorite = activePlayingSong?.songMid in favoriteSongMids,
            canFavorite = canFavorite,
            isTimerActive = isTimerActive,
            onTimerClick = onTimerClick,
            loopMode = loopMode.label,
            qualityLabel = AudioQualityTier.getBadge(selectedTier),
            canChangeQuality = canChangeQuality,
            onFavoriteClick = onFavoriteClick,
            onPrevClick = onPrevClick,
            onPlayPauseClick = onPlayPauseClick,
            onNextClick = onNextClick,
            onLoopClick = onLoopClick,
            onQualityClick = onQualityClick,
            onFullscreenClick = onFullscreenClick,
            onSeekBy = onSeekBy,
            autoRequestFocus = visible,
            queueCount = playlist.size,
            onQueueClick = onQueueClick,
            onDownPress = onDownPress,
        )
    }
}

@Composable
fun PlaylistTvFullscreenRestoreOverlay(
    visible: Boolean,
    onWakeControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (visible) {
        val restoreRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            restoreRequester.requestFocus()
        }
        Box(
            modifier =
                modifier
                    .fillMaxSize()
                    .focusRequester(restoreRequester)
                    .focusable()
                    .onPreviewKeyEvent { event ->
                        if (event.key == Key.Back || event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_BACK) {
                            false
                        } else if (event.type == KeyEventType.KeyDown) {
                            onWakeControls()
                            true
                        } else {
                            true
                        }
                    }.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        onWakeControls()
                    },
        )
    }
}
