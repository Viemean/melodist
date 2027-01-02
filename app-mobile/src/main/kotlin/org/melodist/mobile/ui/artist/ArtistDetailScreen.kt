package org.melodist.mobile.ui.artist

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getArtistListenDetail
import org.melodist.api.getArtistListenProgress
import org.melodist.api.getArtistListenSongList
import org.melodist.api.getArtistTabMvList
import org.melodist.data.ArtistAlbumCacheManager
import org.melodist.data.ArtistVersionFilterPrefs
import org.melodist.data.FavoriteArtistsManager
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.mobile.ui.components.FullScreenImageViewer
import org.melodist.mobile.ui.components.MediaInfoBottomSheet
import org.melodist.mobile.ui.components.RotatingCardCoordinator
import org.melodist.mobile.ui.components.landscapeNestedScroll
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.model.Album
import org.melodist.model.ArtistAlbumFilter
import org.melodist.model.ArtistDetail
import org.melodist.model.ArtistListenDetail
import org.melodist.model.ArtistListenProgress
import org.melodist.model.MvItem
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.playback.QueuePaginationSource
import kotlin.math.roundToInt
import org.melodist.core.ui.R as CoreUiR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    artistMid: String,
    artistName: String = "",
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val navController = LocalAppNavigation.current
    val context = LocalContext.current
    remember(context) {
        FavoriteArtistsManager.init(context)
        ArtistVersionFilterPrefs.init(context)
        true
    }
    val apiService = remember { MusicApiService.shared }
    val scope = rememberCoroutineScope()

    val followedMids by FavoriteArtistsManager.followedArtistMids.collectAsState()
    val isFollowed = followedMids.contains(artistMid)
    val globalExcludedVersionIds by ArtistVersionFilterPrefs.excludedVersionIds.collectAsState()

    val cachedState = remember(artistMid) { ArtistMemoryCache.get(artistMid) }

    var contentTab by rememberSaveable { mutableStateOf(cachedState?.contentTab ?: ArtistContentTab.Songs) }
    var isHotOrder by rememberSaveable { mutableStateOf(cachedState?.isHotOrder ?: true) }
    var selectedSongTabId by rememberSaveable { mutableStateOf(cachedState?.selectedSongTabId ?: "song_sing") }
    var selectedAlbumFilterId by rememberSaveable { mutableIntStateOf(cachedState?.selectedAlbumFilterId ?: 0) }
    val contentState =
        remember(artistMid, apiService) {
            ArtistDetailContentState(
                artistMid = artistMid,
                apiService = apiService,
                cachedState = cachedState,
            )
        }
    var albumFilterTypes by contentState::albumFilterTypes
    var showVersionFilterSheet by remember { mutableStateOf(false) }
    var showAlbumFilterMenu by remember { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }

    var artistDetail by contentState::artistDetail
    var songTabStates by contentState::songTabStates
    var albumFilterStates by contentState::albumFilterStates
    var mvTabState by contentState::mvTabState

    var showBriefSheet by remember { mutableStateOf(false) }
    var showAvatarViewer by remember { mutableStateOf(false) }

    var showArtistSearchSheet by remember { mutableStateOf(false) }

    var listenProgress by contentState::listenProgress
    var showListenProgressSheet by remember { mutableStateOf(false) }
    val listenDetail by contentState::listenDetail
    val isLoadingListenDetail by contentState::isLoadingListenDetail
    val isLoadingMoreUnlistened by contentState::isLoadingMoreUnlistened
    val isLoadingMoreListened by contentState::isLoadingMoreListened

    fun openListenProgressSheet() {
        if (!UserSession.isLoggedIn) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        showListenProgressSheet = true
        scope.launch { contentState.refreshListenDetail() }
    }

    fun loadMoreListenSongs(type: Int) {
        scope.launch { contentState.loadMoreListenSongs(type) }
    }

    val songTabs = artistDetail?.songTabs.orEmpty()
    val trackVersions = artistDetail?.trackVersions.orEmpty()
    val isPrimarySongTab = selectedSongTabId == "song_sing" || selectedSongTabId == "song"
    val canFilterVersions = isPrimarySongTab && trackVersions.isNotEmpty()
    val activeExcludedVersions =
        remember(isPrimarySongTab, trackVersions, globalExcludedVersionIds) {
            if (!isPrimarySongTab || globalExcludedVersionIds.isEmpty()) {
                emptyList()
            } else {
                trackVersions.filter { it.version in globalExcludedVersionIds }
            }
        }
    val primaryExcludedVersions =
        remember(trackVersions, globalExcludedVersionIds) {
            if (globalExcludedVersionIds.isEmpty()) {
                emptyList()
            } else {
                trackVersions.filter { it.version in globalExcludedVersionIds }
            }
        }
    val primaryExcludedIds =
        remember(primaryExcludedVersions) {
            primaryExcludedVersions.map { it.version }.toSet()
        }

    val pagerState =
        rememberPagerState(
            initialPage = contentTab.ordinal,
            pageCount = { ArtistContentTab.entries.size },
        )

    LaunchedEffect(pagerState.currentPage) {
        val targetTab = ArtistContentTab.entries[pagerState.currentPage]
        if (contentTab != targetTab) {
            contentTab = targetTab
        }
    }

    fun persistMemoryState() {
        if (artistMid.isNotBlank()) {
            ArtistMemoryCache.save(
                artistMid = artistMid,
                state =
                    ArtistMemoryState(
                        contentTab = contentTab,
                        isHotOrder = isHotOrder,
                        selectedSongTabId = selectedSongTabId,
                        selectedAlbumFilterId = selectedAlbumFilterId,
                        albumFilterTypes = albumFilterTypes,
                        artistDetail = artistDetail,
                        songTabStates = songTabStates,
                        albumFilterStates = albumFilterStates,
                        mvTabState = mvTabState,
                        listenProgress = listenProgress,
                    ),
            )
        }
    }

    DisposableEffect(artistMid) {
        onDispose {
            persistMemoryState()
        }
    }

    val displayName = artistDetail?.name ?: artistName.ifBlank { "歌手详情" }
    val avatarCandidates =
        remember(artistMid) {
            MusicApiService.getArtistAvatarCandidates(artistMid)
        }
    val rawAvatarCandidates =
        remember(artistMid) {
            MusicApiService.getArtistRawAvatarCandidates(artistMid)
        }

    suspend fun loadSongTabFirstPage(
        tabId: String,
        forceRefresh: Boolean = false,
    ) = contentState.loadSongTabFirstPage(
        tabId = tabId,
        isHotOrder = isHotOrder,
        primaryExcludedVersions = primaryExcludedVersions,
        primaryExcludedIds = primaryExcludedIds,
        forceRefresh = forceRefresh,
    )

    suspend fun loadSongTabMore(tabId: String): List<Song> =
        contentState.loadSongTabMore(
            tabId = tabId,
            isHotOrder = isHotOrder,
            primaryExcludedVersions = primaryExcludedVersions,
            primaryExcludedIds = primaryExcludedIds,
        )

    suspend fun loadAlbumFilterFirstPage(
        filterId: Int,
        forceRefresh: Boolean = false,
    ) = contentState.loadAlbumFilterFirstPage(filterId, forceRefresh)

    suspend fun loadAlbumFilterMore(filterId: Int) = contentState.loadAlbumFilterMore(filterId)

    suspend fun loadMvFirstPage(forceRefresh: Boolean = false) = contentState.loadMvFirstPage(forceRefresh)

    suspend fun loadMvMore() = contentState.loadMvMore()

    suspend fun refreshData() {
        if (artistMid.isBlank()) return
        isRefreshing = true
        try {
            val detail = ArtistAlbumCacheManager.getArtistDetail(artistMid, forceRefresh = true)
            if (detail != null) {
                artistDetail = detail
                if (detail.songTabs.isNotEmpty() && detail.songTabs.none { it.tabId == selectedSongTabId }) {
                    selectedSongTabId = detail.songTabs.first().tabId
                }
                if (detail.listenProgress != null) {
                    listenProgress = detail.listenProgress
                }
            }
            when (contentTab) {
                ArtistContentTab.Songs -> loadSongTabFirstPage(selectedSongTabId, forceRefresh = true)
                ArtistContentTab.Albums -> loadAlbumFilterFirstPage(selectedAlbumFilterId, forceRefresh = true)
                ArtistContentTab.Mvs -> loadMvFirstPage(forceRefresh = true)
            }
            persistMemoryState()
        } finally {
            isRefreshing = false
        }
    }

    LaunchedEffect(artistMid) {
        if (artistMid.isNotBlank()) {
            FavoriteArtistsManager.checkStatus(artistMid)
            if (artistDetail == null) {
                val detail = ArtistAlbumCacheManager.getArtistDetail(artistMid)
                if (detail != null) {
                    artistDetail = detail
                    if (detail.songTabs.isNotEmpty() && detail.songTabs.none { it.tabId == selectedSongTabId }) {
                        selectedSongTabId = detail.songTabs.first().tabId
                    }
                    if (detail.listenProgress != null) {
                        listenProgress = detail.listenProgress
                    }
                }
            }
            if (albumFilterTypes.isEmpty() && albumFilterStates[0]?.loaded != true) {
                loadAlbumFilterFirstPage(0)
            }
            if (UserSession.isLoggedIn && listenProgress == null) {
                val progress = apiService.getArtistListenProgress(artistMid)
                if (progress != null) {
                    listenProgress = progress
                }
            }
        }
    }

    val topBarState =
        org.melodist.mobile.ui.components
            .rememberLandscapeCollapsibleTopBarState()

    Scaffold(
        topBar = {
            org.melodist.mobile.ui.components.LandscapeCollapsibleTopBar(visible = topBarState.isVisible) {
                TopAppBar(
                    title = {
                        Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_arrow_back),
                                contentDescription = "返回",
                            )
                        }
                    },
                    actions = {
                        if (contentTab == ArtistContentTab.Songs && canFilterVersions) {
                            IconButton(
                                onClick = { showVersionFilterSheet = true },
                            ) {
                                Icon(
                                    imageVector =
                                        if (activeExcludedVersions.isNotEmpty()) {
                                            ImageVector.vectorResource(
                                                CoreUiR.drawable.ic_rounded_visibility_off,
                                            )
                                        } else {
                                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tune)
                                        },
                                    contentDescription = "版本屏蔽",
                                    tint =
                                        if (activeExcludedVersions.isNotEmpty()) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                )
                            }
                        } else if (contentTab == ArtistContentTab.Albums && albumFilterTypes.size > 1) {
                            Box {
                                IconButton(
                                    onClick = { showAlbumFilterMenu = true },
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tune),
                                        contentDescription = "专辑筛选",
                                        tint =
                                            if (selectedAlbumFilterId != 0) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                    )
                                }
                                DropdownMenu(
                                    expanded = showAlbumFilterMenu,
                                    onDismissRequest = { showAlbumFilterMenu = false },
                                ) {
                                    albumFilterTypes.forEach { filter ->
                                        val isSelected = filter.id == selectedAlbumFilterId
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = filter.title,
                                                    color =
                                                        if (isSelected) {
                                                            MaterialTheme.colorScheme.primary
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurface
                                                        },
                                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                )
                                            },
                                            trailingIcon =
                                                if (isSelected) {
                                                    {
                                                        Icon(
                                                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_check),
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                } else {
                                                    null
                                                },
                                            onClick = {
                                                showAlbumFilterMenu = false
                                                if (filter.id != selectedAlbumFilterId) {
                                                    selectedAlbumFilterId = filter.id
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    },
                )
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier =
            modifier
                .fillMaxSize()
                .landscapeNestedScroll(topBarState),
    ) { scaffoldPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(top = scaffoldPadding.calculateTopPadding()),
        ) {
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = {
                    scope.launch {
                        refreshData()
                    }
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                val headerTotalSongs = artistDetail?.totalSongs ?: 0
                val headerTotalAlbums = artistDetail?.totalAlbums ?: 0
                val profileHeightPxRef = remember(artistMid) { floatArrayOf(0f) }
                var profileOffsetPx by remember(artistMid) { mutableFloatStateOf(0f) }
                val headerNestedScrollConnection =
                    remember(artistMid) {
                        object : NestedScrollConnection {
                            override fun onPreScroll(
                                available: Offset,
                                source: NestedScrollSource,
                            ): Offset {
                                val maxCollapse = profileHeightPxRef[0]
                                if (available.y < 0f && maxCollapse > 0f && profileOffsetPx > -maxCollapse) {
                                    val previous = profileOffsetPx
                                    val updated = (previous + available.y).coerceIn(-maxCollapse, 0f)
                                    profileOffsetPx = updated
                                    return Offset(0f, updated - previous)
                                }
                                return Offset.Zero
                            }

                            override fun onPostScroll(
                                consumed: Offset,
                                available: Offset,
                                source: NestedScrollSource,
                            ): Offset {
                                val maxCollapse = profileHeightPxRef[0]
                                if (available.y > 0f && maxCollapse > 0f && profileOffsetPx < 0f) {
                                    val previous = profileOffsetPx
                                    val updated = (previous + available.y).coerceIn(-maxCollapse, 0f)
                                    profileOffsetPx = updated
                                    return Offset(0f, updated - previous)
                                }
                                return Offset.Zero
                            }
                        }
                    }

                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .nestedScroll(headerNestedScrollConnection),
                ) {
                    ArtistProfileSection(
                        avatarCandidates = avatarCandidates,
                        displayName = displayName,
                        totalSongs = headerTotalSongs,
                        songCount = 0,
                        brief = artistDetail?.brief.orEmpty(),
                        onBriefClick = { showBriefSheet = true },
                        totalAlbums = headerTotalAlbums,
                        onAvatarClick = { if (rawAvatarCandidates.isNotEmpty()) showAvatarViewer = true },
                        listenProgress = listenProgress,
                        onOpenListenProgress = ::openListenProgressSheet,
                        modifier =
                            Modifier
                                .clipToBounds()
                                .draggable(
                                    orientation = Orientation.Vertical,
                                    state =
                                        rememberDraggableState { delta ->
                                            val maxCollapse = profileHeightPxRef[0]
                                            if (maxCollapse > 0f) {
                                                profileOffsetPx = (profileOffsetPx + delta).coerceIn(-maxCollapse, 0f)
                                            }
                                        },
                                ).layout { measurable, constraints ->
                                    val placeable =
                                        measurable.measure(
                                            constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
                                        )
                                    val fullHeight = placeable.height
                                    profileHeightPxRef[0] = fullHeight.toFloat()
                                    val clampedOffset = profileOffsetPx.coerceIn(-fullHeight.toFloat(), 0f)
                                    val visibleHeight = (fullHeight + clampedOffset).roundToInt().coerceIn(0, fullHeight)
                                    layout(placeable.width, visibleHeight) {
                                        placeable.placeRelative(0, clampedOffset.roundToInt())
                                    }
                                },
                    )

                    ArtistControlsBar(
                        contentTab = contentTab,
                        onTabChange = { targetTab ->
                            contentTab = targetTab
                            val targetPage = targetTab.ordinal
                            if (pagerState.currentPage != targetPage) {
                                scope.launch { pagerState.animateScrollToPage(targetPage) }
                            }
                        },
                        isHotOrder = isHotOrder,
                        onOrderChange = { isHotOrder = it },
                        isFollowed = isFollowed,
                        onToggleFollow = { FavoriteArtistsManager.toggleFollow(artistMid) },
                    )

                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f),
                    ) { page ->
                        when (page) {
                            0 -> {
                                val tabId = selectedSongTabId
                                val isPagePrimary = tabId == "song_sing" || tabId == "song"
                                val waitingVersions =
                                    isPagePrimary && globalExcludedVersionIds.isNotEmpty() && artistDetail == null
                                val tabState = songTabStates[tabId] ?: ArtistSongTabPageState(isLoading = true)
                                val pageListState =
                                    remember(artistMid, tabId) {
                                        RotatingCardCoordinator.getOrCreateLazyListState("artist_songs_${artistMid}_$tabId")
                                    }
                                val pagePaginationSource =
                                    remember(artistMid, tabId, isHotOrder, primaryExcludedIds) {
                                        object : QueuePaginationSource {
                                            override val hasMore: Boolean
                                                get() = songTabStates[tabId]?.hasMore ?: false
                                            override val isLoadingMore: Boolean
                                                get() = songTabStates[tabId]?.isLoadingMore ?: false

                                            override suspend fun loadMore(): List<Song> = loadSongTabMore(tabId)
                                        }
                                    }

                                LaunchedEffect(artistMid, tabId, isHotOrder, primaryExcludedIds, waitingVersions) {
                                    if (!waitingVersions) {
                                        loadSongTabFirstPage(tabId)
                                    }
                                }

                                val shouldLoadMore by remember(pageListState) {
                                    derivedStateOf {
                                        val totalCount = pageListState.layoutInfo.totalItemsCount
                                        val lastVisibleIndex =
                                            pageListState.layoutInfo.visibleItemsInfo
                                                .lastOrNull()
                                                ?.index ?: 0
                                        totalCount > 0 && lastVisibleIndex >= totalCount - 5
                                    }
                                }
                                LaunchedEffect(shouldLoadMore, tabState.hasMore, tabState.isLoading, tabState.isLoadingMore) {
                                    if (shouldLoadMore && tabState.hasMore && !tabState.isLoading && !tabState.isLoadingMore) {
                                        scope.launch { loadSongTabMore(tabId) }
                                    }
                                }

                                if ((!tabState.loaded || tabState.isLoading) && tabState.songs.isEmpty()) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator()
                                    }
                                } else {
                                    CommonSongList(
                                        songs = tabState.songs,
                                        state = pageListState,
                                        paginationSource = pagePaginationSource,
                                        enableFilter = (artistDetail?.id ?: 0L) > 0L,
                                        onFilterClick = { showArtistSearchSheet = true },
                                        contentPadding =
                                            PaddingValues(
                                                bottom = contentPadding.calculateBottomPadding() + 16.dp,
                                            ),
                                        onSongClick = { list, index ->
                                            PlaybackManager.setPlaylist(
                                                list,
                                                startIndex = index,
                                                paginationSource = pagePaginationSource,
                                            )
                                        },
                                        footerItems = {
                                            if (tabState.songs.isEmpty() && !tabState.isLoading) {
                                                item(key = "empty_songs_$tabId") {
                                                    Box(
                                                        modifier =
                                                            Modifier
                                                                .fillMaxWidth()
                                                                .padding(vertical = 48.dp, horizontal = 24.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text =
                                                                if (isPagePrimary && primaryExcludedVersions.isNotEmpty()) {
                                                                    "当前屏蔽条件下暂无歌曲"
                                                                } else {
                                                                    "暂无歌曲"
                                                                },
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                            if (tabState.isLoadingMore) {
                                                item(key = "loading_more_songs_$tabId") {
                                                    Box(
                                                        modifier =
                                                            Modifier
                                                                .fillMaxWidth()
                                                                .padding(16.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(24.dp),
                                                            strokeWidth = 2.dp,
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                            }

                            1 -> {
                                val filterId = selectedAlbumFilterId
                                val filterState = albumFilterStates[filterId] ?: ArtistAlbumFilterPageState(isLoading = true)
                                val pageListState =
                                    remember(artistMid, filterId) {
                                        RotatingCardCoordinator.getOrCreateLazyListState("artist_albums_${artistMid}_$filterId")
                                    }

                                LaunchedEffect(artistMid, filterId) {
                                    loadAlbumFilterFirstPage(filterId)
                                }

                                val shouldLoadMore by remember(pageListState) {
                                    derivedStateOf {
                                        val totalCount = pageListState.layoutInfo.totalItemsCount
                                        val lastVisibleIndex =
                                            pageListState.layoutInfo.visibleItemsInfo
                                                .lastOrNull()
                                                ?.index ?: 0
                                        totalCount > 0 && lastVisibleIndex >= totalCount - 5
                                    }
                                }
                                LaunchedEffect(shouldLoadMore, filterState.hasMore, filterState.isLoading, filterState.isLoadingMore) {
                                    if (shouldLoadMore && filterState.hasMore && !filterState.isLoading && !filterState.isLoadingMore) {
                                        scope.launch { loadAlbumFilterMore(filterId) }
                                    }
                                }

                                if ((!filterState.loaded || filterState.isLoading) && filterState.albums.isEmpty()) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator()
                                    }
                                } else {
                                    LazyColumn(
                                        state = pageListState,
                                        contentPadding =
                                            PaddingValues(
                                                bottom = contentPadding.calculateBottomPadding() + 16.dp,
                                            ),
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        if (filterState.albums.isEmpty()) {
                                            item(key = "empty_albums_$filterId") {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 48.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        text = "暂无专辑",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        } else {
                                            items(
                                                count = filterState.albums.size,
                                                key = { index ->
                                                    val a = filterState.albums[index]
                                                    "${a.mid.ifBlank { a.id.toString() }}_$index"
                                                },
                                            ) { index ->
                                                val album = filterState.albums[index]
                                                AlbumListItem(
                                                    album = album,
                                                    onClick = {
                                                        navController.navigateToAlbum(album.mid, album.name)
                                                    },
                                                )
                                            }
                                            if (filterState.isLoadingMore) {
                                                item(key = "loading_more_albums_$filterId") {
                                                    Box(
                                                        modifier =
                                                            Modifier
                                                                .fillMaxWidth()
                                                                .padding(16.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(24.dp),
                                                            strokeWidth = 2.dp,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            else -> {
                                val mvListState =
                                    remember(artistMid) {
                                        RotatingCardCoordinator.getOrCreateLazyListState("artist_mv_$artistMid")
                                    }
                                LaunchedEffect(artistMid) {
                                    loadMvFirstPage()
                                }
                                val shouldLoadMoreMvs by remember(mvListState) {
                                    derivedStateOf {
                                        val totalCount = mvListState.layoutInfo.totalItemsCount
                                        val lastVisibleIndex =
                                            mvListState.layoutInfo.visibleItemsInfo
                                                .lastOrNull()
                                                ?.index ?: 0
                                        totalCount > 0 && lastVisibleIndex >= totalCount - 5
                                    }
                                }
                                LaunchedEffect(shouldLoadMoreMvs, mvTabState.hasMore, mvTabState.isLoading, mvTabState.isLoadingMore) {
                                    if (shouldLoadMoreMvs && mvTabState.hasMore && !mvTabState.isLoading && !mvTabState.isLoadingMore) {
                                        scope.launch { loadMvMore() }
                                    }
                                }
                                if ((!mvTabState.loaded || mvTabState.isLoading) && mvTabState.mvs.isEmpty()) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator()
                                    }
                                } else {
                                    LazyColumn(
                                        state = mvListState,
                                        contentPadding =
                                            PaddingValues(
                                                bottom = contentPadding.calculateBottomPadding() + 16.dp,
                                            ),
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        itemsIndexed(mvTabState.mvs, key = { index, mv -> "${mv.vid}_$index" }) { _, mv ->
                                            MvListItem(
                                                mv = mv,
                                                onClick = {
                                                    navController.navigateToMv(
                                                        vid = mv.vid,
                                                        title = mv.title,
                                                        artist = displayName,
                                                        coverUrl = mv.coverUrl,
                                                    )
                                                },
                                            )
                                        }
                                        if (mvTabState.mvs.isEmpty() && !mvTabState.isLoading) {
                                            item(key = "empty_mvs") {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 48.dp, horizontal = 24.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        text = "暂无 MV",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                        if (mvTabState.isLoadingMore) {
                                            item(key = "loading_more_mvs") {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(16.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(24.dp),
                                                        strokeWidth = 2.dp,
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
    }

    if (showBriefSheet) {
        val briefText = artistDetail?.brief?.trim().orEmpty()
        if (briefText.isNotBlank()) {
            val detailItems =
                buildList {
                    add("歌手：" to displayName)
                    val songsTotal = artistDetail?.totalSongs ?: 0
                    if (songsTotal > 0) add("单曲：" to "${songsTotal}首")
                    val albumsTotal = artistDetail?.totalAlbums ?: 0
                    if (albumsTotal > 0) add("专辑：" to "${albumsTotal}张")
                }
            MediaInfoBottomSheet(
                title = "歌手简介",
                items = detailItems,
                description = briefText,
                descriptionLabel = "歌手简介：",
                shareText = if (artistMid.isNotBlank()) "https://y.qq.com/n/ryqq/singer/$artistMid" else "",
                onDismissRequest = { showBriefSheet = false },
            )
        } else {
            showBriefSheet = false
        }
    }

    if (showAvatarViewer && rawAvatarCandidates.isNotEmpty()) {
        FullScreenImageViewer(
            imageUrl = rawAvatarCandidates.first(),
            candidates = rawAvatarCandidates,
            title = "保存头像",
            subTitle = displayName,
            filePrefix = "artist_$displayName",
            saveTipText = "是否保存当前歌手头像到系统相册？",
            onDismissRequest = { showAvatarViewer = false },
        )
    }

    if (showListenProgressSheet) {
        ArtistListenProgressBottomSheet(
            artistName = displayName,
            detail = listenDetail,
            isLoading = isLoadingListenDetail,
            isLoadingMoreUnlistened = isLoadingMoreUnlistened,
            isLoadingMoreListened = isLoadingMoreListened,
            onLoadMoreUnlistened = { loadMoreListenSongs(1) },
            onLoadMoreListened = { loadMoreListenSongs(2) },
            onPlaySongs = { list, index ->
                PlaybackManager.setPlaylist(list, startIndex = index)
            },
            onDismissRequest = { showListenProgressSheet = false },
        )
    }

    if (showArtistSearchSheet) {
        val targetSingerId = artistDetail?.id ?: 0L
        if (targetSingerId > 0L) {
            ArtistSongSearchBottomSheet(
                singerId = targetSingerId,
                artistName = displayName,
                apiService = apiService,
                onDismiss = { showArtistSearchSheet = false },
            )
        } else {
            showArtistSearchSheet = false
        }
    }

    if (showVersionFilterSheet && trackVersions.isNotEmpty()) {
        val currentArtistVersionIds = remember(trackVersions) { trackVersions.map { it.version }.toSet() }
        val currentArtistExcludedIds =
            remember(currentArtistVersionIds, globalExcludedVersionIds) {
                globalExcludedVersionIds intersect currentArtistVersionIds
            }
        ArtistVersionFilterSheet(
            versions = trackVersions,
            excludedVersionIds = currentArtistExcludedIds,
            onApply = { updatedIds ->
                if (updatedIds != currentArtistExcludedIds) {
                    ArtistVersionFilterPrefs.updateForAvailableVersions(
                        availableVersionIds = currentArtistVersionIds,
                        selectedExcludedIds = updatedIds,
                    )
                }
            },
            onDismissRequest = { showVersionFilterSheet = false },
        )
    }
}
