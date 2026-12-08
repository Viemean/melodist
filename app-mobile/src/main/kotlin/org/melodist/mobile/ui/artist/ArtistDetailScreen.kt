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
import androidx.compose.material.icons.rounded.Search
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
import org.melodist.api.getArtistListenDetail
import org.melodist.api.getArtistListenProgress
import org.melodist.api.getArtistListenSongList
import org.melodist.api.getArtistMedalInfo
import org.melodist.api.getArtistMedalInfoByMedalId
import org.melodist.api.receiveArtistMedal
import org.melodist.data.ArtistAlbumCacheManager
import org.melodist.data.FavoriteArtistsManager
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.mobile.ui.components.FullScreenImageViewer
import org.melodist.mobile.ui.components.landscapeNestedScroll
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.model.Album
import org.melodist.model.ArtistDetail
import org.melodist.model.ArtistListenDetail
import org.melodist.model.ArtistListenProgress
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
    val listenProgress: ArtistListenProgress? = null,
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
    remember(context) {
        FavoriteArtistsManager.init(context)
        true
    }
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
    var showAvatarViewer by remember { mutableStateOf(false) }

    var showMedalSheet by remember { mutableStateOf(false) }
    var showArtistSearchSheet by remember { mutableStateOf(false) }
    var showingAllMedals by remember { mutableStateOf(false) }
    var medalInfo by remember(artistMid) { mutableStateOf<ArtistMedalInfo?>(null) }
    var isLoadingMedal by remember { mutableStateOf(false) }
    var isClaimingMedal by remember { mutableStateOf(false) }
    var allMedals by remember { mutableStateOf<List<ArtistMedalSummary>>(emptyList()) }
    var isLoadingAllMedals by remember { mutableStateOf(false) }

    var listenProgress by remember(artistMid) { mutableStateOf(cachedState?.listenProgress) }
    var showListenProgressSheet by remember { mutableStateOf(false) }
    var listenDetail by remember(artistMid) { mutableStateOf<ArtistListenDetail?>(null) }
    var isLoadingListenDetail by remember { mutableStateOf(false) }
    var isLoadingMoreUnlistened by remember { mutableStateOf(false) }
    var isLoadingMoreListened by remember { mutableStateOf(false) }

    fun openListenProgressSheet() {
        if (!UserSession.isLoggedIn) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        showListenProgressSheet = true
        if (!isLoadingListenDetail) {
            isLoadingListenDetail = listenDetail == null
            scope.launch {
                val latest = withContext(Dispatchers.IO) { apiService.getArtistListenDetail(artistMid) }
                if (latest != null) {
                    listenDetail = latest
                    listenProgress =
                        ArtistListenProgress(
                            listenedCount = latest.listenedCount,
                            totalCount = latest.totalCount,
                            percentText = latest.percentText,
                        )
                }
                isLoadingListenDetail = false
            }
        }
    }

    fun loadMoreListenSongs(type: Int) {
        val current = listenDetail ?: return
        val alreadyLoading = if (type == 1) isLoadingMoreUnlistened else isLoadingMoreListened
        val hasMore = if (type == 1) current.hasMoreUnlistened else current.hasMoreListened
        if (alreadyLoading || !hasMore) return

        val existingList = if (type == 1) current.unlistenedSongs else current.listenedSongs
        if (type == 1) isLoadingMoreUnlistened = true else isLoadingMoreListened = true
        scope.launch {
            val (nextSongs, nextHasMore) =
                withContext(Dispatchers.IO) {
                    apiService.getArtistListenSongList(
                        singerMid = artistMid,
                        type = type,
                        offset = existingList.size,
                    )
                }
            val latest = listenDetail
            if (latest != null) {
                val existingMids = existingList.map { it.songMid }.toSet()
                val appended = nextSongs.filter { it.songMid !in existingMids }
                listenDetail =
                    if (type == 1) {
                        latest.copy(
                            unlistenedSongs = latest.unlistenedSongs + appended,
                            hasMoreUnlistened = nextHasMore && appended.isNotEmpty(),
                        )
                    } else {
                        latest.copy(
                            listenedSongs = latest.listenedSongs + appended,
                            hasMoreListened = nextHasMore && appended.isNotEmpty(),
                        )
                    }
            }
            if (type == 1) isLoadingMoreUnlistened = false else isLoadingMoreListened = false
        }
    }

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
                        listenProgress = listenProgress,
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
    val avatarCandidates =
        remember(artistMid) {
            MusicApiService.getArtistAvatarCandidates(artistMid)
        }
    val rawAvatarCandidates =
        remember(artistMid) {
            MusicApiService.getArtistRawAvatarCandidates(artistMid)
        }

    suspend fun refreshData() {
        if (artistMid.isBlank()) return
        isRefreshing = true
        val detail = ArtistAlbumCacheManager.getArtistDetail(artistMid, forceRefresh = true)
        if (detail != null) {
            artistDetail = detail
            if (detail.totalSongs > 0) totalSongs = maxOf(totalSongs, detail.totalSongs)
            if (detail.totalAlbums > 0) totalAlbums = maxOf(totalAlbums, detail.totalAlbums)
            if (detail.listenProgress != null) {
                listenProgress = detail.listenProgress
            }
        }
        if (contentTab == ArtistContentTab.Songs) {
            val (firstPageSongs, total) =
                ArtistAlbumCacheManager.getArtistSongList(
                    singerMid = artistMid,
                    page = 1,
                    pageSize = 50,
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
                ArtistAlbumCacheManager.getArtistAlbumList(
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
                    if (detail.listenProgress != null) {
                        listenProgress = detail.listenProgress
                    }
                }
            }
            if (UserSession.isLoggedIn && listenProgress == null) {
                val progress = apiService.getArtistListenProgress(artistMid)
                if (progress != null) {
                    listenProgress = progress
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
                ArtistAlbumCacheManager.getArtistSongList(
                    singerMid = artistMid,
                    page = 1,
                    pageSize = 50,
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
                ArtistAlbumCacheManager.getArtistAlbumList(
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
                            ArtistAlbumCacheManager.getArtistSongList(
                                singerMid = artistMid,
                                page = nextPage,
                                pageSize = 50,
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
                    ArtistAlbumCacheManager.getArtistAlbumList(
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
                        if ((artistDetail?.id ?: 0L) > 0L) {
                            IconButton(
                                onClick = { showArtistSearchSheet = true },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = "搜索歌手歌曲",
                                )
                            }
                        }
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
                                    avatarCandidates = avatarCandidates,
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
                                    onAvatarClick = { if (rawAvatarCandidates.isNotEmpty()) showAvatarViewer = true },
                                    listenProgress = listenProgress,
                                    onOpenListenProgress = ::openListenProgressSheet,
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
                                            avatarCandidates = avatarCandidates,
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
                                            onAvatarClick = { if (rawAvatarCandidates.isNotEmpty()) showAvatarViewer = true },
                                            listenProgress = listenProgress,
                                            onOpenListenProgress = ::openListenProgressSheet,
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
                                    avatarCandidates = avatarCandidates,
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
                                    onAvatarClick = { if (rawAvatarCandidates.isNotEmpty()) showAvatarViewer = true },
                                    listenProgress = listenProgress,
                                    onOpenListenProgress = ::openListenProgressSheet,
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
                                        avatarCandidates = avatarCandidates,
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
                                        onAvatarClick = { if (rawAvatarCandidates.isNotEmpty()) showAvatarViewer = true },
                                        listenProgress = listenProgress,
                                        onOpenListenProgress = ::openListenProgressSheet,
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
}
