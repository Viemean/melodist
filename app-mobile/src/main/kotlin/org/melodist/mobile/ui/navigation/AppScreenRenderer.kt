package org.melodist.mobile.ui.navigation

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.melodist.mobile.ui.acr.AcrMobileUiState
import org.melodist.mobile.ui.album.AlbumDetailScreen
import org.melodist.mobile.ui.album.FavoriteAlbumsScreen
import org.melodist.mobile.ui.artist.ArtistDetailScreen
import org.melodist.mobile.ui.playlist.PlaylistDetailScreen
import org.melodist.mobile.ui.recent.RecentAlbumsScreen
import org.melodist.mobile.ui.recent.RecentPlaylistsScreen
import org.melodist.mobile.ui.search.SearchScreen
import org.melodist.mobile.ui.search.SearchScreenState

internal sealed interface AppScreen {
    val depth: Int
    val saveableKey: String

    data object Home : AppScreen {
        override val depth: Int = 0
        override val saveableKey: String = "screen_home"
    }

    data object Search : AppScreen {
        override val depth: Int = 1
        override val saveableKey: String = "screen_search"
    }

    data class Detail(
        val destination: ScreenDestination,
        override val depth: Int,
    ) : AppScreen {
        override val saveableKey: String
            get() = "screen_detail_${depth}_$destination"
    }
}

@Composable
internal fun RenderAppScreen(
    screen: AppScreen,
    innerPadding: PaddingValues,
    navController: AppNavigationController,
    onSearchClick: () -> Unit,
    onBackFromSearch: () -> Unit,
    searchState: SearchScreenState,
    onOpenSettings: () -> Unit,
    onOpenLogin: () -> Unit,
    onOpenPlayer: () -> Unit,
    acrUiState: AcrMobileUiState,
    acrElapsedSecondsFlow: StateFlow<Float>? = null,
    acrSuccessData: MobileAcrSuccessData?,
    onActivateAcr: () -> Unit,
    onCancelAcr: () -> Unit,
    onCloseAcr: () -> Unit,
    onExpandAcr: () -> Unit,
    onPlayAcrCard: () -> Unit,
    onCollapseAcrCard: () -> Unit,
    onAcrCardInteractionChange: (Boolean) -> Unit,
    showAcrResultCard: Boolean,
    listenTogetherInvite: org.melodist.mobile.notification.IncomingListenTogetherInvite? = null,
    showListenTogetherPill: Boolean = false,
    showListenTogetherCard: Boolean = false,
    onJoinListenTogether: () -> Unit = {},
    onPrepareJoinListenTogether: () -> Unit = {},
    onCloseListenTogether: () -> Unit = {},
    onCollapseListenTogetherCard: () -> Unit = {},
    onListenTogetherCardInteractionChange: (Boolean) -> Unit = {},
    pagerState: PagerState,
    chipScrollState: ScrollState,
    coroutineScope: CoroutineScope,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        when (screen) {
            is AppScreen.Home -> {
                AppHomeContent(
                    innerPadding = innerPadding,
                    navController = navController,
                    onSearchClick = onSearchClick,
                    onOpenSettings = onOpenSettings,
                    onOpenLogin = onOpenLogin,
                    onOpenPlayer = onOpenPlayer,
                    acrUiState = acrUiState,
                    acrElapsedSecondsFlow = acrElapsedSecondsFlow,
                    acrSuccessData = acrSuccessData,
                    onActivateAcr = onActivateAcr,
                    onCancelAcr = onCancelAcr,
                    onCloseAcr = onCloseAcr,
                    onExpandAcr = onExpandAcr,
                    onPlayAcrCard = onPlayAcrCard,
                    onCollapseAcrCard = onCollapseAcrCard,
                    onAcrCardInteractionChange = onAcrCardInteractionChange,
                    showAcrResultCard = showAcrResultCard,
                    listenTogetherInvite = listenTogetherInvite,
                    showListenTogetherPill = showListenTogetherPill,
                    showListenTogetherCard = showListenTogetherCard,
                    onJoinListenTogether = onJoinListenTogether,
                    onPrepareJoinListenTogether = onPrepareJoinListenTogether,
                    onCloseListenTogether = onCloseListenTogether,
                    onCollapseListenTogetherCard = onCollapseListenTogetherCard,
                    onListenTogetherCardInteractionChange = onListenTogetherCardInteractionChange,
                    pagerState = pagerState,
                    chipScrollState = chipScrollState,
                    coroutineScope = coroutineScope,
                )
            }

            is AppScreen.Search -> {
                SearchScreen(
                    contentPadding = innerPadding,
                    onBack = onBackFromSearch,
                    searchState = searchState,
                    onOpenPlayer = onOpenPlayer,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                )
            }

            is AppScreen.Detail -> {
                when (val currentScreen = screen.destination) {
                    is ScreenDestination.PlaylistDetail -> {
                        PlaylistDetailScreen(
                            playlist = currentScreen.playlist,
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                        )
                    }

                    is ScreenDestination.ArtistDetail -> {
                        ArtistDetailScreen(
                            artistMid = currentScreen.artistMid,
                            artistName = currentScreen.artistName,
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                        )
                    }

                    is ScreenDestination.AlbumDetail -> {
                        AlbumDetailScreen(
                            albumMid = currentScreen.albumMid,
                            albumName = currentScreen.albumName,
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                        )
                    }

                    is ScreenDestination.FavoriteAlbums -> {
                        FavoriteAlbumsScreen(
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                            onAlbumClick = { album ->
                                navController.navigateToAlbum(album.mid, album.name)
                            },
                        )
                    }

                    is ScreenDestination.RecentAlbums -> {
                        RecentAlbumsScreen(
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                            onAlbumClick = { albumMid, albumName ->
                                navController.navigateToAlbum(albumMid, albumName)
                            },
                        )
                    }

                    is ScreenDestination.RecentPlaylists -> {
                        RecentPlaylistsScreen(
                            contentPadding = innerPadding,
                            onBack = { navController.navigateBack() },
                            onPlaylistClick = { playlist ->
                                navController.navigateToPlaylist(playlist)
                            },
                        )
                    }
                }
            }
        }
    }
}
