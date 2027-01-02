package org.melodist.tv.ui

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getGuessRecommendSongs
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.components.HomeCoreTracksRow
import org.melodist.tv.ui.components.NowPlayingHeroCard
import org.melodist.tv.ui.components.TopNavBar
import org.melodist.tv.ui.theme.MonetColorExtractor
import org.melodist.tv.ui.theme.rememberTvWindowMetrics

sealed interface HomeFocusTarget {
    data class TopNav(
        val index: Int,
    ) : HomeFocusTarget

    data object HeroCard : HomeFocusTarget

    data class CoreCard(
        val index: Int,
    ) : HomeFocusTarget

    data class FeedCard(
        val index: Int,
    ) : HomeFocusTarget
}

object HomeFocusMemory {
    var lastTarget: HomeFocusTarget = HomeFocusTarget.TopNav(0)
    var lastCoreIndex: Int = 0
    var lastFeedIndex: Int = 0
    var hasUserNavigated: Boolean = false
    var scrollPosition: Int = 0
}

@Composable
fun HomeTvScreen(
    currentSong: Song? = null,
    surfaceColor: Color = MonetColorExtractor.DefaultSurfaceColor,
    onNavigateToPlayer: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToAcr: () -> Unit = {},
    onNavigateToSearch: () -> Unit = {},
    onNavigateToWebDav: () -> Unit = {},
    onNavigateToLocalMusic: () -> Unit = {},
    onNavigateToConnect: () -> Unit = {},
    onNavigateToDetail: (String) -> Unit = {},
) {
    val metrics = rememberTvWindowMetrics()

    val playingSong by PlaybackManager.currentSong.collectAsState()
    val isPlaying by PlaybackManager.isPlaying.collectAsState()
    val loopMode by PlaybackManager.loopMode.collectAsState()
    val currentTier by PlaybackManager.currentTier.collectAsState()
    val durationMs by PlaybackManager.durationMs.collectAsState()
    val favoriteCount by UserSession.favoriteSongCount.collectAsState()
    val connectedPhone by org.melodist.tv.connect.TvConnectManager.connectedDevice
        .collectAsState()

    var selectedNavIndex by remember {
        mutableIntStateOf(
            (HomeFocusMemory.lastTarget as? HomeFocusTarget.TopNav)?.index ?: 0,
        )
    }
    val favoriteSongMids by PlaybackManager.favoriteSongMids.collectAsState()
    val displaySong = playingSong ?: currentSong
    val isFavorite =
        remember(displaySong, favoriteSongMids) {
            val mid = displaySong?.songMid
            mid != null && favoriteSongMids.contains(mid)
        }

    val navTabRequesters = remember { List(7) { FocusRequester() } }
    val coreCardRequesters = remember { List(7) { FocusRequester() } }
    val feedCardRequesters = remember { List(6) { FocusRequester() } }
    val coreRowRequester = remember { FocusRequester() }
    val feedRowRequester = remember { FocusRequester() }
    val heroCardRequester = remember { FocusRequester() }
    val heroButtonsRequester = remember { FocusRequester() }

    val initialCoreIndex =
        remember {
            (HomeFocusMemory.lastTarget as? HomeFocusTarget.CoreCard)?.index
                ?: HomeFocusMemory.lastCoreIndex
        }
    val initialFeedIndex =
        remember {
            (HomeFocusMemory.lastTarget as? HomeFocusTarget.FeedCard)?.index
                ?: HomeFocusMemory.lastFeedIndex
        }

    val scrollState = rememberScrollState(initial = HomeFocusMemory.scrollPosition)
    var hasFeedRowFocused by remember { mutableStateOf(HomeFocusMemory.lastTarget is HomeFocusTarget.FeedCard) }
    val isFeedRowVisible by remember(scrollState) {
        derivedStateOf { hasFeedRowFocused || scrollState.value > 80 }
    }

    LaunchedEffect(scrollState) {
        snapshotFlow { scrollState.value }.collect { value ->
            if (value > 0 || HomeFocusMemory.hasUserNavigated) {
                HomeFocusMemory.scrollPosition = value
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!HomeFocusMemory.hasUserNavigated) {
            try {
                navTabRequesters.firstOrNull()?.requestFocus()
            } catch (_: Exception) {
            }
        } else {
            try {
                when (val target = HomeFocusMemory.lastTarget) {
                    is HomeFocusTarget.TopNav -> {
                        navTabRequesters.getOrNull(target.index)?.requestFocus()
                            ?: navTabRequesters.firstOrNull()?.requestFocus()
                    }

                    is HomeFocusTarget.HeroCard -> {
                        heroCardRequester.requestFocus()
                    }

                    is HomeFocusTarget.CoreCard -> {
                        coreCardRequesters.getOrNull(target.index)?.requestFocus()
                            ?: coreCardRequesters.firstOrNull()?.requestFocus()
                    }

                    is HomeFocusTarget.FeedCard -> {
                        feedCardRequesters.getOrNull(target.index)?.requestFocus()
                            ?: feedCardRequesters.firstOrNull()?.requestFocus()
                    }
                }
            } catch (_: Exception) {
                try {
                    navTabRequesters.firstOrNull()?.requestFocus()
                } catch (_: Exception) {
                }
            }
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var isRadarLoading by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(
                        horizontal = metrics.horizontalSafePadding,
                        vertical = metrics.verticalSafePadding,
                    ),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            TopNavBar(
                selectedIndex = selectedNavIndex,
                downFocusRequester = heroCardRequester,
                tabRequesters = navTabRequesters,
                onTabFocused = { index ->
                    selectedNavIndex = index
                    HomeFocusMemory.lastTarget = HomeFocusTarget.TopNav(index)
                    HomeFocusMemory.hasUserNavigated = true
                },
                onItemSelected = { index ->
                    when (index) {
                        1 -> onNavigateToWebDav()
                        2 -> onNavigateToLocalMusic()
                        3 -> onNavigateToConnect()
                        4 -> onNavigateToAcr()
                        5 -> onNavigateToSearch()
                        6 -> onNavigateToSettings()
                        else -> selectedNavIndex = index
                    }
                },
            )

            // 正在播放 Hero 展台
            NowPlayingHeroCard(
                song = playingSong ?: currentSong,
                cardHeight = metrics.heroCardHeight,
                surfaceColor = surfaceColor,
                isPlaying = isPlaying,
                isFavorite = isFavorite,
                canFavorite = PlaybackManager.isSongFavoriteSupported(playingSong ?: currentSong),
                currentTier = currentTier,
                connectedPhoneName = connectedPhone?.name,
                durationMs = durationMs,
                cardFocusRequester = heroCardRequester,
                upFocusRequester = navTabRequesters.getOrNull(selectedNavIndex) ?: navTabRequesters.firstOrNull(),
                downFocusRequester = coreRowRequester,
                buttonsFocusRequester = heroButtonsRequester,
                onFocusChangedCallback = {
                    HomeFocusMemory.lastTarget = HomeFocusTarget.HeroCard
                    HomeFocusMemory.hasUserNavigated = true
                },
                onCardClick = onNavigateToPlayer,
                onPlayPauseClick = { PlaybackManager.togglePlayPause() },
                onFavoriteClick = { PlaybackManager.toggleCurrentSongFavorite() },
            )

            // 推荐与分类轨道
            HomeCoreTracksRow(
                cardWidth = metrics.trackCardWidth,
                favoriteCount = favoriteCount,
                isRowVisible = true,
                trackFocusRequester = coreRowRequester,
                upFocusRequester = heroCardRequester,
                downFocusRequester = feedRowRequester,
                cardRequesters = coreCardRequesters,
                initialFocusedIndex = initialCoreIndex,
                onCardFocused = { index ->
                    HomeFocusMemory.lastTarget = HomeFocusTarget.CoreCard(index)
                    HomeFocusMemory.lastCoreIndex = index
                    HomeFocusMemory.hasUserNavigated = true
                },
                onCardClick = { category -> onNavigateToDetail(category) },
                onPlayRadar = { songs ->
                    if (PlaybackManager.isRadioMode.value && PlaybackManager.currentSong.value != null) {
                        onNavigateToPlayer()
                        return@HomeCoreTracksRow
                    }
                    val availableSongs = songs.ifEmpty { org.melodist.tv.ui.components.HomeCardsCache.radarSongs }
                    if (availableSongs.isNotEmpty()) {
                        PlaybackManager.setPlaylist(availableSongs, 0, isRadio = true)
                        onNavigateToPlayer()
                    } else if (!isRadarLoading) {
                        isRadarLoading = true
                        android.widget.Toast
                            .makeText(context, "正在获取猜你喜欢推荐...", android.widget.Toast.LENGTH_SHORT)
                            .show()
                        coroutineScope.launch {
                            try {
                                val fetched = MusicApiService.shared.getGuessRecommendSongs(count = 30)
                                if (fetched.isNotEmpty()) {
                                    PlaybackManager.setPlaylist(fetched, 0, isRadio = true)
                                    onNavigateToPlayer()
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.w("TopNav", "Operation failed", e)
                            } finally {
                                isRadarLoading = false
                            }
                        }
                    }
                },
            )

            // 推荐轨道（包含“听 xxx 的也喜欢听”轮换与就地播放）
            org.melodist.tv.ui.components.FeedRecommendRow(
                cardWidth = metrics.trackCardWidth,
                isRowVisible = isFeedRowVisible,
                rowFocusRequester = feedRowRequester,
                upFocusRequester = coreRowRequester,
                cardRequesters = feedCardRequesters,
                initialFocusedIndex = initialFeedIndex,
                onCardFocused = { index ->
                    hasFeedRowFocused = true
                    HomeFocusMemory.lastTarget = HomeFocusTarget.FeedCard(index)
                    HomeFocusMemory.lastFeedIndex = index
                    HomeFocusMemory.hasUserNavigated = true
                },
                onPlaySong = { songs, startIndex ->
                    PlaybackManager.setPlaylist(songs, startIndex, isRadio = false)
                },
            )
        }
    }
}
