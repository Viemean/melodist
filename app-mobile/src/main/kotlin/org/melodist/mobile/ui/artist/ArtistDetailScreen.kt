package org.melodist.mobile.ui.artist

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MilitaryTech
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getAllArtistMedals
import org.melodist.api.getArtistMedalInfo
import org.melodist.api.getArtistMedalInfoByMedalId
import org.melodist.api.receiveArtistMedal
import org.melodist.data.ArtistAlbumCacheManager
import org.melodist.data.FavoriteArtistsManager
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.mobile.ui.components.landscapeNestedScroll
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.model.Album
import org.melodist.model.ArtistDetail
import org.melodist.model.ArtistMedalInfo
import org.melodist.model.ArtistMedalSummary
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.playback.QueuePaginationSource

enum class ArtistContentTab {
    Songs,
    Albums,
}

internal data class ArtistMemoryState(
    val contentTab: ArtistContentTab = ArtistContentTab.Songs,
    val isHotOrder: Boolean = true,
    val artistDetail: ArtistDetail? = null,
    val songs: List<Song> = emptyList(),
    val totalSongs: Int = 0,
    val currentSongPage: Int = 1,
    val hasMoreSongs: Boolean = false,
    val albums: List<Album> = emptyList(),
    val totalAlbums: Int = 0,
    val currentAlbumPage: Int = 1,
    val hasMoreAlbums: Boolean = false,
    val isBriefExpanded: Boolean = false,
    val songScrollIndex: Int = 0,
    val songScrollOffset: Int = 0,
    val albumScrollIndex: Int = 0,
    val albumScrollOffset: Int = 0,
)

internal object ArtistMemoryCache {
    private const val MAX_SIZE = 10
    private val cache =
        object : LinkedHashMap<String, ArtistMemoryState>(MAX_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArtistMemoryState>?): Boolean = size > MAX_SIZE
        }

    @Synchronized
    fun get(artistMid: String): ArtistMemoryState? = cache[artistMid]

    @Synchronized
    fun save(
        artistMid: String,
        state: ArtistMemoryState,
    ) {
        if (artistMid.isNotBlank()) {
            cache[artistMid] = state
        }
    }

    @Synchronized
    fun clear(artistMid: String) {
        cache.remove(artistMid)
    }
}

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
    val apiService = remember { MusicApiService() }
    val scope = rememberCoroutineScope()

    val followedMids by FavoriteArtistsManager.followedArtistMids.collectAsState()
    val isFollowed = followedMids.contains(artistMid)

    val cachedState = remember(artistMid) { ArtistMemoryCache.get(artistMid) }

    var contentTab by rememberSaveable { mutableStateOf(cachedState?.contentTab ?: ArtistContentTab.Songs) }
    var isHotOrder by rememberSaveable { mutableStateOf(cachedState?.isHotOrder ?: true) }
    var isRefreshing by remember { mutableStateOf(false) }

    var artistDetail by remember { mutableStateOf(cachedState?.artistDetail) }
    var songs by remember { mutableStateOf(cachedState?.songs.orEmpty()) }
    var isLoadingSongs by remember { mutableStateOf(cachedState?.songs.isNullOrEmpty()) }
    var isLoadingMoreSongs by remember { mutableStateOf(false) }
    var currentSongPage by rememberSaveable { mutableIntStateOf(cachedState?.currentSongPage ?: 1) }
    var totalSongs by rememberSaveable { mutableIntStateOf(cachedState?.totalSongs ?: 0) }
    var hasMoreSongs by rememberSaveable { mutableStateOf(cachedState?.hasMoreSongs ?: false) }

    var albums by remember { mutableStateOf(cachedState?.albums.orEmpty()) }
    var isLoadingAlbums by remember { mutableStateOf(false) }
    var isLoadingMoreAlbums by remember { mutableStateOf(false) }
    var currentAlbumPage by rememberSaveable { mutableIntStateOf(cachedState?.currentAlbumPage ?: 1) }
    var totalAlbums by rememberSaveable { mutableIntStateOf(cachedState?.totalAlbums ?: 0) }
    var hasMoreAlbums by rememberSaveable { mutableStateOf(cachedState?.hasMoreAlbums ?: false) }

    var isBriefExpanded by rememberSaveable { mutableStateOf(cachedState?.isBriefExpanded ?: false) }

    var showMedalSheet by remember { mutableStateOf(false) }
    var showingAllMedals by remember { mutableStateOf(false) }
    var medalInfo by remember(artistMid) { mutableStateOf<ArtistMedalInfo?>(null) }
    var isLoadingMedal by remember { mutableStateOf(false) }
    var isClaimingMedal by remember { mutableStateOf(false) }
    var allMedals by remember { mutableStateOf<List<ArtistMedalSummary>>(emptyList()) }
    var isLoadingAllMedals by remember { mutableStateOf(false) }

    fun loadAllMedals() {
        showingAllMedals = true
        if (!isLoadingAllMedals) {
            isLoadingAllMedals = allMedals.isEmpty()
            scope.launch {
                val latest = withContext(Dispatchers.IO) { apiService.getAllArtistMedals() }
                if (latest.isNotEmpty() || allMedals.isEmpty()) {
                    allMedals = latest
                }
                isLoadingAllMedals = false
            }
        }
    }

    fun openMedalSheet() {
        if (!UserSession.isLoggedIn) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        showingAllMedals = false
        showMedalSheet = true
        if (!isLoadingMedal) {
            isLoadingMedal = medalInfo == null
            scope.launch {
                val latest = withContext(Dispatchers.IO) { apiService.getArtistMedalInfo(artistMid) }
                if (latest != null || medalInfo == null) {
                    medalInfo = latest
                }
                isLoadingMedal = false
            }
        }
    }

    val songListState =
        rememberLazyListState(
            initialFirstVisibleItemIndex = cachedState?.songScrollIndex ?: 0,
            initialFirstVisibleItemScrollOffset = cachedState?.songScrollOffset ?: 0,
        )
    val albumListState =
        rememberLazyListState(
            initialFirstVisibleItemIndex = cachedState?.albumScrollIndex ?: 0,
            initialFirstVisibleItemScrollOffset = cachedState?.albumScrollOffset ?: 0,
        )

    fun persistMemoryState() {
        if (artistMid.isNotBlank()) {
            ArtistMemoryCache.save(
                artistMid = artistMid,
                state =
                    ArtistMemoryState(
                        contentTab = contentTab,
                        isHotOrder = isHotOrder,
                        artistDetail = artistDetail,
                        songs = songs,
                        totalSongs = totalSongs,
                        currentSongPage = currentSongPage,
                        hasMoreSongs = hasMoreSongs,
                        albums = albums,
                        totalAlbums = totalAlbums,
                        currentAlbumPage = currentAlbumPage,
                        hasMoreAlbums = hasMoreAlbums,
                        isBriefExpanded = isBriefExpanded,
                        songScrollIndex = songListState.firstVisibleItemIndex,
                        songScrollOffset = songListState.firstVisibleItemScrollOffset,
                        albumScrollIndex = albumListState.firstVisibleItemIndex,
                        albumScrollOffset = albumListState.firstVisibleItemScrollOffset,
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
    val avatarUrl =
        remember(artistMid) {
            MusicApiService.getSingerAvatarUrl(artistMid)
        }

    suspend fun refreshData() {
        if (artistMid.isBlank()) return
        isRefreshing = true
        val detail = ArtistAlbumCacheManager.getArtistDetail(artistMid, forceRefresh = true)
        if (detail != null) {
            artistDetail = detail
            if (detail.totalSongs > 0) totalSongs = maxOf(totalSongs, detail.totalSongs)
            if (detail.totalAlbums > 0) totalAlbums = maxOf(totalAlbums, detail.totalAlbums)
        }
        if (contentTab == ArtistContentTab.Songs) {
            val (firstPageSongs, total) =
                ArtistAlbumCacheManager.getSingerSongList(
                    singerMid = artistMid,
                    page = 1,
                    pageSize = 30,
                    isHotOrder = isHotOrder,
                    forceRefresh = true,
                )
            songs = firstPageSongs
            val effectiveSongTotal = maxOf(total, artistDetail?.totalSongs ?: 0, totalSongs)
            totalSongs = effectiveSongTotal
            hasMoreSongs = firstPageSongs.isNotEmpty() && firstPageSongs.size < effectiveSongTotal
            currentSongPage = 1
        } else {
            val (firstPageAlbums, total) =
                ArtistAlbumCacheManager.getSingerAlbumList(
                    singerMid = artistMid,
                    page = 1,
                    pageSize = 30,
                    forceRefresh = true,
                )
            albums = firstPageAlbums
            val effectiveAlbumTotal = maxOf(total, artistDetail?.totalAlbums ?: 0, totalAlbums)
            totalAlbums = effectiveAlbumTotal
            hasMoreAlbums = firstPageAlbums.isNotEmpty() && firstPageAlbums.size < effectiveAlbumTotal
            currentAlbumPage = 1
        }
        persistMemoryState()
        isRefreshing = false
    }

    LaunchedEffect(artistMid) {
        if (artistMid.isNotBlank()) {
            FavoriteArtistsManager.checkStatus(artistMid)
            if (artistDetail == null) {
                val detail = ArtistAlbumCacheManager.getArtistDetail(artistMid)
                if (detail != null) {
                    artistDetail = detail
                    if (detail.totalSongs > 0) totalSongs = maxOf(totalSongs, detail.totalSongs)
                    if (detail.totalAlbums > 0) totalAlbums = maxOf(totalAlbums, detail.totalAlbums)
                }
            }
        }
    }

    LaunchedEffect(artistMid, isHotOrder) {
        if (artistMid.isNotBlank()) {
            if (songs.isNotEmpty() && isHotOrder == cachedState?.isHotOrder) {
                return@LaunchedEffect
            }
            isLoadingSongs = true
            currentSongPage = 1
            val (firstPageSongs, total) =
                ArtistAlbumCacheManager.getSingerSongList(
                    singerMid = artistMid,
                    page = 1,
                    pageSize = 30,
                    isHotOrder = isHotOrder,
                )
            songs = firstPageSongs
            val effectiveSongTotal = maxOf(total, artistDetail?.totalSongs ?: 0, totalSongs)
            totalSongs = effectiveSongTotal
            hasMoreSongs = firstPageSongs.isNotEmpty() && firstPageSongs.size < effectiveSongTotal
            isLoadingSongs = false
        }
    }

    LaunchedEffect(artistMid, contentTab) {
        if (artistMid.isNotBlank() && albums.isEmpty()) {
            if (contentTab == ArtistContentTab.Albums) {
                isLoadingAlbums = true
            }
            val (firstPageAlbums, total) =
                ArtistAlbumCacheManager.getSingerAlbumList(
                    singerMid = artistMid,
                    page = 1,
                    pageSize = 30,
                )
            albums = firstPageAlbums
            val effectiveAlbumTotal = maxOf(total, artistDetail?.totalAlbums ?: 0, totalAlbums)
            totalAlbums = effectiveAlbumTotal
            hasMoreAlbums = firstPageAlbums.isNotEmpty() && firstPageAlbums.size < effectiveAlbumTotal
            currentAlbumPage = 1
            isLoadingAlbums = false
        }
    }

    val shouldLoadMoreSongs by remember {
        derivedStateOf {
            val totalCount = songListState.layoutInfo.totalItemsCount
            val lastVisibleIndex =
                songListState.layoutInfo.visibleItemsInfo
                    .lastOrNull()
                    ?.index ?: 0
            totalCount > 0 && lastVisibleIndex >= totalCount - 5
        }
    }

    val artistSongPaginationSource =
        remember(artistMid, isHotOrder) {
            if (artistMid.isNotBlank()) {
                object : QueuePaginationSource {
                    override val hasMore: Boolean get() = hasMoreSongs
                    override val isLoadingMore: Boolean get() = isLoadingMoreSongs

                    override suspend fun loadMore(): List<Song> {
                        if (isLoadingMoreSongs || isLoadingSongs || !hasMoreSongs || artistMid.isBlank()) return emptyList()
                        isLoadingMoreSongs = true
                        val nextPage = currentSongPage + 1
                        val (nextPageSongs, total) =
                            ArtistAlbumCacheManager.getSingerSongList(
                                singerMid = artistMid,
                                page = nextPage,
                                pageSize = 30,
                                isHotOrder = isHotOrder,
                            )
                        val effectiveSongTotal = maxOf(total, artistDetail?.totalSongs ?: 0, totalSongs)
                        val newUnique =
                            if (nextPageSongs.isNotEmpty()) {
                                val existingMids = songs.map { it.songMid }.toSet()
                                val filtered = nextPageSongs.filter { it.songMid !in existingMids }
                                songs = songs + filtered
                                currentSongPage = nextPage
                                totalSongs = effectiveSongTotal
                                filtered
                            } else {
                                emptyList()
                            }
                        hasMoreSongs = nextPageSongs.isNotEmpty() && songs.size < effectiveSongTotal
                        isLoadingMoreSongs = false
                        return newUnique
                    }
                }
            } else {
                null
            }
        }

    LaunchedEffect(shouldLoadMoreSongs) {
        if (shouldLoadMoreSongs && contentTab == ArtistContentTab.Songs && !isLoadingMoreSongs && !isLoadingSongs && hasMoreSongs && artistMid.isNotBlank()) {
            scope.launch {
                artistSongPaginationSource?.loadMore()
            }
        }
    }

    val shouldLoadMoreAlbums by remember {
        derivedStateOf {
            val totalCount = albumListState.layoutInfo.totalItemsCount
            val lastVisibleIndex =
                albumListState.layoutInfo.visibleItemsInfo
                    .lastOrNull()
                    ?.index ?: 0
            totalCount > 0 && lastVisibleIndex >= totalCount - 5
        }
    }

    LaunchedEffect(shouldLoadMoreAlbums) {
        if (shouldLoadMoreAlbums &&
            contentTab == ArtistContentTab.Albums &&
            !isLoadingMoreAlbums &&
            !isLoadingAlbums &&
            hasMoreAlbums &&
            artistMid.isNotBlank()
        ) {
            scope.launch {
                isLoadingMoreAlbums = true
                val nextPage = currentAlbumPage + 1
                val (nextPageAlbums, total) =
                    ArtistAlbumCacheManager.getSingerAlbumList(
                        singerMid = artistMid,
                        page = nextPage,
                        pageSize = 30,
                    )
                val effectiveAlbumTotal = maxOf(total, artistDetail?.totalAlbums ?: 0, totalAlbums)
                if (nextPageAlbums.isNotEmpty()) {
                    val existingMids = albums.map { it.mid }.toSet()
                    val filtered = nextPageAlbums.filter { it.mid !in existingMids }
                    albums = albums + filtered
                    currentAlbumPage = nextPage
                    totalAlbums = effectiveAlbumTotal
                }
                hasMoreAlbums = nextPageAlbums.isNotEmpty() && albums.size < effectiveAlbumTotal
                isLoadingMoreAlbums = false
            }
        }
    }

    val activeListState = if (contentTab == ArtistContentTab.Songs) songListState else albumListState
    val showTopBarTitle by remember(activeListState) {
        derivedStateOf {
            activeListState.firstVisibleItemIndex > 0 || activeListState.firstVisibleItemScrollOffset > 200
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
                        AnimatedVisibility(
                            visible = showTopBarTitle,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                val targetMid = artistDetail?.mid?.ifBlank { artistMid } ?: artistMid
                                val shareText =
                                    buildString {
                                        append(displayName)
                                        if (targetMid.isNotBlank()) {
                                            append("\nhttps://y.qq.com/n/ryqq/singer/$targetMid")
                                        }
                                    }
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("share", shareText))
                                Toast.makeText(context, "已复制分享链接", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "分享",
                            )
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
                val effectiveDisplaySongs = if (totalSongs > 0) totalSongs else (artistDetail?.totalSongs ?: 0)
                val effectiveDisplayAlbums = if (totalAlbums > 0) totalAlbums else (artistDetail?.totalAlbums ?: 0)

                when (contentTab) {
                    ArtistContentTab.Songs -> {
                        if (isLoadingSongs && songs.isEmpty()) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                ArtistHeader(
                                    avatarUrl = avatarUrl,
                                    displayName = displayName,
                                    totalSongs = effectiveDisplaySongs,
                                    songCount = songs.size,
                                    brief = artistDetail?.brief.orEmpty(),
                                    isBriefExpanded = isBriefExpanded,
                                    onToggleBrief = { isBriefExpanded = !isBriefExpanded },
                                    contentTab = contentTab,
                                    onTabChange = { contentTab = it },
                                    isHotOrder = isHotOrder,
                                    onOrderChange = { isHotOrder = it },
                                    totalAlbums = effectiveDisplayAlbums,
                                    isFollowed = isFollowed,
                                    onOpenMedal = ::openMedalSheet,
                                    onToggleFollow = { FavoriteArtistsManager.toggleFollow(artistMid) },
                                )
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        } else {
                            CommonSongList(
                                songs = songs,
                                state = songListState,
                                paginationSource = artistSongPaginationSource,
                                contentPadding =
                                    PaddingValues(
                                        bottom = contentPadding.calculateBottomPadding() + 16.dp,
                                    ),
                                onSongClick = { list, index ->
                                    PlaybackManager.setPlaylist(
                                        list,
                                        startIndex = index,
                                        paginationSource = artistSongPaginationSource,
                                    )
                                },
                                headerItems = {
                                    item(key = "artist_header") {
                                        ArtistHeader(
                                            avatarUrl = avatarUrl,
                                            displayName = displayName,
                                            totalSongs = effectiveDisplaySongs,
                                            songCount = songs.size,
                                            brief = artistDetail?.brief.orEmpty(),
                                            isBriefExpanded = isBriefExpanded,
                                            onToggleBrief = { isBriefExpanded = !isBriefExpanded },
                                            contentTab = contentTab,
                                            onTabChange = { contentTab = it },
                                            isHotOrder = isHotOrder,
                                            onOrderChange = { isHotOrder = it },
                                            totalAlbums = effectiveDisplayAlbums,
                                            isFollowed = isFollowed,
                                            onOpenMedal = ::openMedalSheet,
                                            onToggleFollow = { FavoriteArtistsManager.toggleFollow(artistMid) },
                                        )
                                    }
                                },
                                footerItems = {
                                    if (isLoadingMoreSongs) {
                                        item(key = "loading_more_songs") {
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

                    ArtistContentTab.Albums -> {
                        if (isLoadingAlbums && albums.isEmpty()) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                ArtistHeader(
                                    avatarUrl = avatarUrl,
                                    displayName = displayName,
                                    totalSongs = effectiveDisplaySongs,
                                    songCount = songs.size,
                                    brief = artistDetail?.brief.orEmpty(),
                                    isBriefExpanded = isBriefExpanded,
                                    onToggleBrief = { isBriefExpanded = !isBriefExpanded },
                                    contentTab = contentTab,
                                    onTabChange = { contentTab = it },
                                    isHotOrder = isHotOrder,
                                    onOrderChange = { isHotOrder = it },
                                    totalAlbums = effectiveDisplayAlbums,
                                    isFollowed = isFollowed,
                                    onOpenMedal = ::openMedalSheet,
                                    onToggleFollow = { FavoriteArtistsManager.toggleFollow(artistMid) },
                                )
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        } else {
                            LazyColumn(
                                state = albumListState,
                                contentPadding =
                                    PaddingValues(
                                        bottom = contentPadding.calculateBottomPadding() + 16.dp,
                                    ),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                item(key = "artist_header") {
                                    ArtistHeader(
                                        avatarUrl = avatarUrl,
                                        displayName = displayName,
                                        totalSongs = effectiveDisplaySongs,
                                        songCount = songs.size,
                                        brief = artistDetail?.brief.orEmpty(),
                                        isBriefExpanded = isBriefExpanded,
                                        onToggleBrief = { isBriefExpanded = !isBriefExpanded },
                                        contentTab = contentTab,
                                        onTabChange = { contentTab = it },
                                        isHotOrder = isHotOrder,
                                        onOrderChange = { isHotOrder = it },
                                        totalAlbums = effectiveDisplayAlbums,
                                        isFollowed = isFollowed,
                                        onOpenMedal = ::openMedalSheet,
                                        onToggleFollow = { FavoriteArtistsManager.toggleFollow(artistMid) },
                                    )
                                }
                                if (albums.isEmpty()) {
                                    item(key = "empty_albums") {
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
                                        count = albums.size,
                                        key = { albums[it].mid.ifBlank { albums[it].id.toString() } },
                                    ) { index ->
                                        val album = albums[index]
                                        AlbumListItem(
                                            album = album,
                                            onClick = {
                                                navController.navigateToAlbum(album.mid, album.name)
                                            },
                                        )
                                    }
                                    if (isLoadingMoreAlbums) {
                                        item(key = "loading_more_albums") {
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

    if (showMedalSheet) {
        ArtistMedalBottomSheet(
            artistName = displayName,
            medalInfo = medalInfo,
            isLoading = isLoadingMedal,
            isClaiming = isClaimingMedal,
            showingAllMedals = showingAllMedals,
            allMedals = allMedals,
            isLoadingAllMedals = isLoadingAllMedals,
            onClaimMedal = { targetMedalId ->
                if (!isClaimingMedal) {
                    isClaimingMedal = true
                    scope.launch {
                        val success = withContext(Dispatchers.IO) { apiService.receiveArtistMedal(targetMedalId) }
                        if (success) {
                            Toast.makeText(context, "领取成功", Toast.LENGTH_SHORT).show()
                            medalInfo = withContext(Dispatchers.IO) { apiService.getArtistMedalInfoByMedalId(targetMedalId) }
                        } else {
                            Toast.makeText(context, "领取失败，请稍后重试", Toast.LENGTH_SHORT).show()
                        }
                        isClaimingMedal = false
                    }
                }
            },
            onOpenAllMedals = ::loadAllMedals,
            onBackToDetail = { showingAllMedals = false },
            onSelectMedal = { summary ->
                if (!isLoadingMedal) {
                    isLoadingMedal = true
                    scope.launch {
                        val info = withContext(Dispatchers.IO) { apiService.getArtistMedalInfoByMedalId(summary.medalId) }
                        if (info != null) {
                            medalInfo = info
                            showingAllMedals = false
                        } else {
                            Toast.makeText(context, "获取勋章详情失败", Toast.LENGTH_SHORT).show()
                        }
                        isLoadingMedal = false
                    }
                }
            },
            onDismissRequest = {
                showMedalSheet = false
                showingAllMedals = false
            },
        )
    }
}

@Composable
private fun ArtistHeader(
    avatarUrl: String,
    displayName: String,
    totalSongs: Int,
    songCount: Int,
    brief: String,
    isBriefExpanded: Boolean,
    onToggleBrief: () -> Unit,
    contentTab: ArtistContentTab,
    onTabChange: (ArtistContentTab) -> Unit,
    isHotOrder: Boolean,
    onOrderChange: (Boolean) -> Unit,
    totalAlbums: Int,
    isFollowed: Boolean,
    onOpenMedal: () -> Unit,
    onToggleFollow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (avatarUrl.isNotBlank()) {
                AsyncImage(
                    model = avatarUrl,
                    contentDescription = displayName,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .size(80.dp)
                            .clip(CircleShape),
                )
            } else {
                Box(
                    modifier =
                        Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp),
                )
                val songCountDisplay = if (totalSongs > 0) totalSongs else songCount
                if (songCountDisplay > 0 || totalAlbums > 0) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (songCountDisplay > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MusicNote,
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "${songCountDisplay}首单曲",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (totalAlbums > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Album,
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "${totalAlbums}张专辑",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (brief.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = brief,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = if (isBriefExpanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClick = onToggleBrief),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = contentTab == ArtistContentTab.Songs,
                    onClick = {
                        if (contentTab == ArtistContentTab.Songs) {
                            onOrderChange(!isHotOrder)
                        } else {
                            onTabChange(ArtistContentTab.Songs)
                        }
                    },
                    label = { Text(if (isHotOrder) "热门" else "最新") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.SwapVert,
                            contentDescription = "切换排序",
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                FilterChip(
                    selected = contentTab == ArtistContentTab.Albums,
                    onClick = {
                        onTabChange(ArtistContentTab.Albums)
                    },
                    label = {
                        Text("专辑")
                    },
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            FilledTonalButton(
                onClick = onOpenMedal,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WorkspacePremium,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("徽章", style = MaterialTheme.typography.labelMedium)
            }

            Spacer(modifier = Modifier.width(6.dp))

            if (isFollowed) {
                FilledTonalButton(
                    onClick = onToggleFollow,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("已关注", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                OutlinedButton(
                    onClick = onToggleFollow,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("关注", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun AlbumListItem(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverUrl =
        remember(album.mid) {
            album.coverUrl.ifBlank {
                if (album.mid.isNotBlank()) MusicApiService.getAlbumCoverUrl(album.mid) else ""
            }
        }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtImage(
            coverUrl = coverUrl,
            contentDescription = album.name,
            modifier = Modifier.size(56.dp),
            shape = RoundedCornerShape(8.dp),
            elevation = 2.dp,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = album.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(4.dp))
            val subtitle =
                buildString {
                    if (album.artist.isNotBlank()) {
                        append(album.artist)
                    }
                    if (album.songCount > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("${album.songCount}首")
                    }
                }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun mapMedalBtnStateText(btnState: Int): String =
    when (btnState) {
        1 -> "佩戴中"
        2 -> "未佩戴"
        3 -> "加速中"
        4 -> "未加速"
        5 -> "关注后领取"
        6, 7, 8 -> "未领取"
        else -> ""
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistMedalBottomSheet(
    artistName: String,
    medalInfo: ArtistMedalInfo?,
    isLoading: Boolean,
    isClaiming: Boolean,
    showingAllMedals: Boolean,
    allMedals: List<ArtistMedalSummary>,
    isLoadingAllMedals: Boolean,
    onClaimMedal: (String) -> Unit,
    onOpenAllMedals: () -> Unit,
    onBackToDetail: () -> Unit,
    onSelectMedal: (ArtistMedalSummary) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            AnimatedContent(
                targetState = showingAllMedals,
                transitionSpec = {
                    (fadeIn(tween(180)) togetherWith fadeOut(tween(140)))
                        .using(SizeTransform(clip = false))
                },
                label = "ArtistMedalSheetTransition",
            ) { showAll ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    when {
                        showAll -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (allMedals.isNotEmpty()) "全部乐迷勋章 (${allMedals.size})" else "全部乐迷勋章",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                TextButton(onClick = onBackToDetail) {
                                    Text("返回")
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            when {
                                isLoadingAllMedals -> {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(160.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                                    }
                                }

                                allMedals.isEmpty() -> {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(140.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "暂无已获得的乐迷勋章",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                else -> {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(3),
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = 520.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp),
                                        contentPadding = PaddingValues(bottom = 12.dp),
                                    ) {
                                        items(allMedals, key = { it.medalId }) { item ->
                                            Column(
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(12.dp))
                                                        .clickable { onSelectMedal(item) }
                                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                AlbumArtImage(
                                                    coverUrl = item.picUrl,
                                                    contentDescription = item.name,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier.size(64.dp),
                                                )
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Text(
                                                    text = item.name,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textAlign = TextAlign.Center,
                                                )
                                                Text(
                                                    text = "Lv.${item.level}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        isLoading -> {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(140.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                            }
                        }

                        medalInfo == null -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = onOpenAllMedals) {
                                    Text("全部勋章")
                                }
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(100.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "该歌手暂未开放乐迷勋章",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        else -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (medalInfo.picUrl.isNotBlank()) {
                                    AlbumArtImage(
                                        coverUrl = medalInfo.picUrl,
                                        contentDescription = medalInfo.name.ifBlank { artistName },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.size(56.dp),
                                    )
                                } else {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.size(56.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Rounded.MilitaryTech,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(28.dp),
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = medalInfo.name.ifBlank { artistName },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val currentAccText =
                                        medalInfo.accTitle
                                            .substringBefore("，")
                                            .substringBefore(",")
                                            .trim()
                                    if (currentAccText.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = currentAccText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                TextButton(onClick = onOpenAllMedals) {
                                    Text("全部勋章")
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            val levelText =
                                if (medalInfo.level > 0) {
                                    if (medalInfo.sectionAlias.isNotBlank()) {
                                        "Lv.${medalInfo.level} · ${medalInfo.sectionAlias}"
                                    } else {
                                        "Lv.${medalInfo.level}"
                                    }
                                } else {
                                    "未获得"
                                }
                            val fanValueText =
                                medalInfo.proportionText.ifBlank {
                                    if (medalInfo.upperLimit > 0) {
                                        "${medalInfo.currentValue}/${medalInfo.upperLimit}"
                                    } else {
                                        "${medalInfo.currentValue}"
                                    }
                                }
                            val stateText = mapMedalBtnStateText(medalInfo.btnState)

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "勋章等级",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = levelText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "乐迷值",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = fanValueText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            if (medalInfo.upperLimit > 0) {
                                Spacer(modifier = Modifier.height(6.dp))
                                val progress = (medalInfo.currentValue.toFloat() / medalInfo.upperLimit.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            if (stateText.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "状态",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = stateText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            if (medalInfo.honors.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "地区排行",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = medalInfo.honors.joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            if (medalInfo.countyRankTitle.isNotBlank() && medalInfo.countyRankText.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = medalInfo.countyRankTitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = medalInfo.countyRankText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            if (medalInfo.followDate.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "关注日期",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = medalInfo.followDate,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            if (medalInfo.stats.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(14.dp))
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 12.dp, horizontal = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                    ) {
                                        medalInfo.stats.forEach { stat ->
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(
                                                    text = stat.value,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = stat.title,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            val showDisabledClaim = medalInfo.btnState == 5
                            val showEnabledClaim = medalInfo.btnState in 6..8
                            if (showDisabledClaim || showEnabledClaim) {
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(
                                    onClick = { onClaimMedal(medalInfo.medalId) },
                                    enabled = showEnabledClaim && !isClaiming,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text =
                                            when {
                                                isClaiming -> "领取中..."
                                                showDisabledClaim -> "关注后领取"
                                                else -> "领取勋章"
                                            },
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
    }
}
