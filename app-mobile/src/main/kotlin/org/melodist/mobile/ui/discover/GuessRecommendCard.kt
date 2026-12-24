package org.melodist.mobile.ui.discover

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.melodist.data.AppLifecycleManager
import org.melodist.data.GuessRecommendCacheManager
import org.melodist.mobile.ui.components.RotatingCardCoordinator
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.core.ui.R as CoreUiR

private const val ROTATION_INTERVAL_MS = 20_000L

@Composable
fun GuessRecommendCard(
    onOpenPlayer: () -> Unit = {},
    isPageVisible: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val guessSongs by GuessRecommendCacheManager.songsFlow.collectAsState()
    val isPlaying by PlaybackManager.isPlaying.collectAsState()
    val isRadioMode by PlaybackManager.isRadioMode.collectAsState()
    val currentSong by PlaybackManager.currentSong.collectAsState()
    val isForeground by AppLifecycleManager.isForeground.collectAsState()

    val rotationState = remember { RotatingCardCoordinator.getOrCreate<Song>("guess_recommend") }
    var activeSongState by remember { mutableStateOf(rotationState.currentItem) }

    LaunchedEffect(guessSongs) {
        if (rotationState.updateSource(guessSongs)) {
            activeSongState = rotationState.currentItem
        }
    }

    LaunchedEffect(isRadioMode, isForeground, isPageVisible, guessSongs) {
        if (isRadioMode || !isForeground || !isPageVisible || guessSongs.size <= 1) return@LaunchedEffect
        while (isActive) {
            delay(ROTATION_INTERVAL_MS)
            rotationState.advance()
            activeSongState = rotationState.currentItem
        }
    }

    val activeSong =
        if (isRadioMode && currentSong != null) {
            currentSong
        } else {
            activeSongState ?: guessSongs.firstOrNull()
        }
    val isCurrentRadioPlaying = isRadioMode && isPlaying

    val primaryColor = MaterialTheme.colorScheme.primary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer

    val triggerPlay: () -> Unit = {
        if (isRadioMode && currentSong != null) {
            if (isPlaying) {
                PlaybackManager.pause()
            } else {
                PlaybackManager.play()
                onOpenPlayer()
            }
        } else {
            val listToPlay = rotationState.shuffledQueue.ifEmpty { guessSongs }
            if (listToPlay.isNotEmpty()) {
                val startIndex =
                    if (activeSong != null) {
                        listToPlay
                            .indexOfFirst {
                                (it.songId > 0 && it.songId == activeSong.songId) ||
                                    (it.songMid.isNotBlank() && it.songMid == activeSong.songMid)
                            }.coerceAtLeast(0)
                    } else {
                        0
                    }
                PlaybackManager.setPlaylist(songs = listToPlay, startIndex = startIndex, isRadio = true)
                onOpenPlayer()
            } else {
                scope.launch {
                    GuessRecommendCacheManager.refresh(forceRefresh = true)
                    val freshList = GuessRecommendCacheManager.songsFlow.value
                    if (freshList.isNotEmpty()) {
                        PlaybackManager.setPlaylist(songs = freshList, startIndex = 0, isRadio = true)
                        onOpenPlayer()
                    }
                }
            }
        }
    }

    HeroRecommendCard(
        badgeText = "猜你喜欢",
        subtitleText =
            if (isRadioMode) {
                if (isPlaying) "正在播放" else "已暂停"
            } else {
                "个性电台"
            },
        title = activeSong?.name ?: "个性推荐曲目",
        caption =
            if (activeSong != null) {
                "${activeSong.singer} · ${activeSong.album.ifBlank { "单曲" }}"
            } else {
                "根据听歌习惯与历史偏好生成"
            },
        coverUrl = activeSong?.coverUrl.orEmpty(),
        badgeIcon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_radio),
        accentColor = primaryColor,
        accentContainerColor = primaryContainer,
        onAccentContainerColor = MaterialTheme.colorScheme.onPrimaryContainer,
        playIcon =
            if (isCurrentRadioPlaying) {
                ImageVector.vectorResource(
                    CoreUiR.drawable.ic_rounded_pause,
                )
            } else {
                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow)
            },
        playContentDescription = if (isCurrentRadioPlaying) "暂停" else "播放",
        onPlayClick = triggerPlay,
        onCardClick = {
            if (isCurrentRadioPlaying) {
                onOpenPlayer()
            } else {
                triggerPlay()
            }
        },
        modifier = modifier,
    )
}
