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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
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
import org.melodist.api.getAllArtistMedals
import org.melodist.api.getArtistListenDetail
import org.melodist.api.getArtistListenProgress
import org.melodist.api.getArtistListenSongList
import org.melodist.api.getArtistMedalInfo
import org.melodist.api.getArtistMedalInfoByMedalId
import org.melodist.api.getArtistTabMvList
import org.melodist.api.receiveArtistMedal
import org.melodist.data.ArtistAlbumCacheManager
import org.melodist.data.ArtistVersionFilterPrefs
import org.melodist.data.FavoriteArtistsManager
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.mobile.ui.components.FullScreenImageViewer
import org.melodist.mobile.ui.components.RotatingCardCoordinator
import org.melodist.mobile.ui.components.landscapeNestedScroll
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.model.Album
import org.melodist.model.ArtistAlbumFilter
import org.melodist.model.ArtistDetail
import org.melodist.model.ArtistListenDetail
import org.melodist.model.ArtistListenProgress
import org.melodist.model.ArtistMedalInfo
import org.melodist.model.ArtistMedalSummary
import org.melodist.model.ArtistSongTab
import org.melodist.model.MvItem
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.playback.QueuePaginationSource
import kotlin.math.roundToInt

enum class ArtistContentTab {
    Songs,
    Albums,
}

internal data class ArtistSongTabPageState(
    val songs: List<Song> = emptyList(),
    val total: Int = 0,
    val currentPage: Int = 1,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loaded: Boolean = false,
    val loadedHotOrder: Boolean = true,
    val loadedExcludedIds: Set<Int> = emptySet(),
)

internal const val ARTIST_MV_TAB_ID = "mv_video"

internal data class ArtistMvTabPageState(
    val mvs: List<MvItem> = emptyList(),
    val currentPage: Int = 1,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loaded: Boolean = false,
)

internal data class ArtistAlbumFilterPageState(
    val albums: List<Album> = emptyList(),
    val currentPage: Int = 1,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loaded: Boolean = false,
)

internal data class ArtistMemoryState(
    val contentTab: ArtistContentTab = ArtistContentTab.Songs,
    val isHotOrder: Boolean = true,
    val selectedSongTabId: String = "song_sing",
    val selectedAlbumFilterId: Int = 0,
    val albumFilterTypes: List<ArtistAlbumFilter> = emptyList(),
    val artistDetail: ArtistDetail? = null,
    val songTabStates: Map<String, ArtistSongTabPageState> = emptyMap(),
    val albumFilterStates: Map<Int, ArtistAlbumFilterPageState> = emptyMap(),
    val mvTabState: ArtistMvTabPageState = ArtistMvTabPageState(),
    val isBriefExpanded: Boolean = false,
    val listenProgress: ArtistListenProgress? = null,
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
        ArtistVersionFilterPrefs.init(context)
        true
    }
    val apiService = remember { MusicApiService() }
    val scope = rememberCoroutineScope()

    val followedMids by FavoriteArtistsManager.followedArtistMids.collectAsState()
    val isFollowed = followedMids.contains(artistMid)
    val globalExcludedVersionIds by ArtistVersionFilterPrefs.excludedVersionIds.collectAsState()

    val cachedState = remember(artistMid) { ArtistMemoryCache.get(artistMid) }

    var contentTab by rememberSaveable { mutableStateOf(cachedState?.contentTab ?: ArtistContentTab.Songs) }
    var isHotOrder by rememberSaveable { mutableStateOf(cachedState?.isHotOrder ?: true) }
    var selectedSongTabId by rememberSaveable { mutableStateOf(cachedState?.selectedSongTabId ?: "song_sing") }
    var selectedAlbumFilterId by rememberSaveable { mutableIntStateOf(cachedState?.selectedAlbumFilterId ?: 0) }
    var albumFilterTypes by remember(artistMid) { mutableStateOf(cachedState?.albumFilterTypes.orEmpty()) }
    var showVersionFilterSheet by remember { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }

    var artistDetail by remember(artistMid) { mutableStateOf(cachedState?.artistDetail) }
    var songTabStates by remember(artistMid) { mutableStateOf(cachedState?.songTabStates.orEmpty()) }
    var albumFilterStates by remember(artistMid) { mutableStateOf(cachedState?.albumFilterStates.orEmpty()) }
    var mvTabState by remember(artistMid) { mutableStateOf(cachedState?.mvTabState ?: ArtistMvTabPageState()) }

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

    val songTabs = artistDetail?.songTabs.orEmpty()
    val displaySongTabs =
        remember(songTabs, artistDetail?.totalSongs) {
            val baseTabs =
                if (songTabs.isNotEmpty()) {
                    songTabs
                } else {
                    listOf(ArtistSongTab(tabId = "song_sing", name = "歌曲", count = artistDetail?.totalSongs ?: 0))
                }
            listOf(ArtistSongTab(tabId = ARTIST_MV_TAB_ID, name = "MV", count = 0)) + baseTabs
        }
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
            initialPage = if (contentTab == ArtistContentTab.Songs) 0 else 1,
            pageCount = { 2 },
        )

    LaunchedEffect(pagerState.currentPage) {
        val targetTab = if (pagerState.currentPage == 0) ArtistContentTab.Songs else ArtistContentTab.Albums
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
                        isBriefExpanded = isBriefExpanded,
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
    ) {
        if (artistMid.isBlank()) return
        val isTabPrimary = tabId == "song_sing" || tabId == "song"
        val excludedForTab = if (isTabPrimary) primaryExcludedVersions else emptyList()
        val excludedIdsForTab = if (isTabPrimary) primaryExcludedIds else emptySet()
        val existing = songTabStates[tabId]
        if (!forceRefresh &&
            existing != null &&
            existing.loaded &&
            existing.loadedHotOrder == isHotOrder &&
            existing.loadedExcludedIds == excludedIdsForTab
        ) {
            return
        }
        if (existing?.isLoading == true && !forceRefresh) return
        songTabStates =
            songTabStates + (
                tabId to
                    (existing ?: ArtistSongTabPageState()).copy(
                        isLoading = true,
                        isLoadingMore = false,
                    )
            )
        var completed = false
        try {
            val result =
                ArtistAlbumCacheManager.getArtistTabSongList(
                    singerMid = artistMid,
                    tabId = tabId,
                    page = 1,
                    pageSize = 50,
                    isHotOrder = isHotOrder,
                    excludedVersions = excludedForTab,
                    forceRefresh = forceRefresh,
                )
            val tabCount = songTabs.firstOrNull { it.tabId == tabId }?.count ?: 0
            val effectiveTotal =
                when {
                    result.total > 0 -> result.total
                    excludedForTab.isNotEmpty() -> result.songs.size
                    tabCount > 0 -> tabCount
                    else -> artistDetail?.totalSongs ?: result.songs.size
                }
            val dedupedSongs = result.songs.distinctBy { it.songMid }
            songTabStates =
                songTabStates + (
                    tabId to
                        ArtistSongTabPageState(
                            songs = dedupedSongs,
                            total = effectiveTotal,
                            currentPage = 1,
                            hasMore = result.hasMore && dedupedSongs.isNotEmpty(),
                            isLoading = false,
                            isLoadingMore = false,
                            loaded = true,
                            loadedHotOrder = isHotOrder,
                            loadedExcludedIds = excludedIdsForTab,
                        )
                )
            completed = true
        } finally {
            if (!completed) {
                val latest = songTabStates[tabId]
                if (latest != null && latest.isLoading) {
                    songTabStates = songTabStates + (tabId to latest.copy(isLoading = false))
                }
            }
        }
    }

    suspend fun loadSongTabMore(tabId: String): List<Song> {
        val current = songTabStates[tabId] ?: return emptyList()
        if (current.isLoadingMore || current.isLoading || !current.hasMore || artistMid.isBlank()) return emptyList()
        val isTabPrimary = tabId == "song_sing" || tabId == "song"
        val requestHotOrder = isHotOrder
        val requestExcludedVersions = if (isTabPrimary) primaryExcludedVersions else emptyList()
        val requestExcludedIds = if (isTabPrimary) primaryExcludedIds else emptySet()
        songTabStates = songTabStates + (tabId to current.copy(isLoadingMore = true))
        var completed = false
        return try {
            val nextPage = current.currentPage + 1
            val result =
                ArtistAlbumCacheManager.getArtistTabSongList(
                    singerMid = artistMid,
                    tabId = tabId,
                    page = nextPage,
                    pageSize = 50,
                    isHotOrder = requestHotOrder,
                    excludedVersions = requestExcludedVersions,
                )
            val latest = songTabStates[tabId] ?: current
            if (latest.loadedHotOrder != requestHotOrder || latest.loadedExcludedIds != requestExcludedIds) {
                return emptyList()
            }
            val existingMids = latest.songs.map { it.songMid }.toSet()
            val filtered = result.songs.filter { it.songMid !in existingMids }.distinctBy { it.songMid }
            songTabStates =
                songTabStates + (
                    tabId to
                        latest.copy(
                            songs = latest.songs + filtered,
                            total = if (result.total > 0) result.total else latest.total,
                            currentPage = if (result.songs.isNotEmpty()) nextPage else latest.currentPage,
                            hasMore = result.hasMore && result.songs.isNotEmpty(),
                            isLoadingMore = false,
                        )
                )
            completed = true
            filtered
        } finally {
            if (!completed) {
                val latest = songTabStates[tabId]
                if (latest != null && latest.isLoadingMore) {
                    songTabStates = songTabStates + (tabId to latest.copy(isLoadingMore = false))
                }
            }
        }
    }

    suspend fun loadAlbumFilterFirstPage(
        filterId: Int,
        forceRefresh: Boolean = false,
    ) {
        if (artistMid.isBlank()) return
        val existing = albumFilterStates[filterId]
        if (!forceRefresh && existing != null && existing.loaded) {
            return
        }
        if (existing?.isLoading == true && !forceRefresh) return
        albumFilterStates =
            albumFilterStates + (
                filterId to
                    (existing ?: ArtistAlbumFilterPageState()).copy(
                        isLoading = true,
                        isLoadingMore = false,
                    )
            )
        var completed = false
        try {
            val result =
                ArtistAlbumCacheManager.getArtistTabAlbumList(
                    singerMid = artistMid,
                    page = 1,
                    pageSize = 30,
                    filterType = if (filterId <= 0) -1 else filterId,
                    needFilterTypes = albumFilterTypes.isEmpty() || forceRefresh,
                    forceRefresh = forceRefresh,
                )
            if (result.filterTypes.isNotEmpty()) {
                albumFilterTypes = result.filterTypes
            }
            val dedupedAlbums = result.albums.distinctBy { it.mid.ifBlank { it.id.toString() } }
            albumFilterStates =
                albumFilterStates + (
                    filterId to
                        ArtistAlbumFilterPageState(
                            albums = dedupedAlbums,
                            currentPage = 1,
                            hasMore = result.hasMore && dedupedAlbums.isNotEmpty(),
                            isLoading = false,
                            isLoadingMore = false,
                            loaded = true,
                        )
                )
            completed = true
        } finally {
            if (!completed) {
                val latest = albumFilterStates[filterId]
                if (latest != null && latest.isLoading) {
                    albumFilterStates = albumFilterStates + (filterId to latest.copy(isLoading = false))
                }
            }
        }
    }

    suspend fun loadAlbumFilterMore(filterId: Int) {
        val current = albumFilterStates[filterId] ?: return
        if (current.isLoadingMore || current.isLoading || !current.hasMore || artistMid.isBlank()) return
        albumFilterStates = albumFilterStates + (filterId to current.copy(isLoadingMore = true))
        var completed = false
        try {
            val nextPage = current.currentPage + 1
            val result =
                ArtistAlbumCacheManager.getArtistTabAlbumList(
                    singerMid = artistMid,
                    page = nextPage,
                    pageSize = 30,
                    filterType = if (filterId <= 0) -1 else filterId,
                    needFilterTypes = false,
                )
            val latest = albumFilterStates[filterId] ?: current
            val existingMids = latest.albums.map { it.mid }.toSet()
            val filtered = result.albums.filter { it.mid !in existingMids }
            albumFilterStates =
                albumFilterStates + (
                    filterId to
                        latest.copy(
                            albums = latest.albums + filtered,
                            currentPage = if (result.albums.isNotEmpty()) nextPage else latest.currentPage,
                            hasMore = result.hasMore && result.albums.isNotEmpty(),
                            isLoadingMore = false,
                        )
                )
            completed = true
        } finally {
            if (!completed) {
                val latest = albumFilterStates[filterId]
                if (latest != null && latest.isLoadingMore) {
                    albumFilterStates = albumFilterStates + (filterId to latest.copy(isLoadingMore = false))
                }
            }
        }
    }

    suspend fun loadMvFirstPage(forceRefresh: Boolean = false) {
        if (artistMid.isBlank()) return
        if (!forceRefresh && mvTabState.loaded) return
        if (mvTabState.isLoading && !forceRefresh) return
        mvTabState = mvTabState.copy(isLoading = true, isLoadingMore = false)
        var completed = false
        try {
            val result = apiService.getArtistTabMvList(singerMid = artistMid, page = 1, pageSize = 30)
            val dedupedMvs = result.mvs.distinctBy { it.vid }
            mvTabState =
                ArtistMvTabPageState(
                    mvs = dedupedMvs,
                    currentPage = 1,
                    hasMore = result.hasMore && dedupedMvs.isNotEmpty(),
                    isLoading = false,
                    isLoadingMore = false,
                    loaded = true,
                )
            completed = true
        } finally {
            if (!completed && mvTabState.isLoading) {
                mvTabState = mvTabState.copy(isLoading = false)
            }
        }
    }

    suspend fun loadMvMore() {
        val current = mvTabState
        if (current.isLoadingMore || current.isLoading || !current.hasMore || artistMid.isBlank()) return
        mvTabState = current.copy(isLoadingMore = true)
        var completed = false
        try {
            val nextPage = current.currentPage + 1
            val result = apiService.getArtistTabMvList(singerMid = artistMid, page = nextPage, pageSize = 30)
            val latest = mvTabState
            val existingVids = latest.mvs.map { it.vid }.toSet()
            val appended = result.mvs.filter { it.vid !in existingVids }
            mvTabState =
                latest.copy(
                    mvs = latest.mvs + appended,
                    currentPage = if (result.mvs.isNotEmpty()) nextPage else latest.currentPage,
                    hasMore = result.hasMore && appended.isNotEmpty(),
                    isLoadingMore = false,
                )
            completed = true
        } finally {
            if (!completed && mvTabState.isLoadingMore) {
                mvTabState = mvTabState.copy(isLoadingMore = false)
            }
        }
    }

    suspend fun refreshData() {
        if (artistMid.isBlank()) return
        isRefreshing = true
        try {
            val detail = ArtistAlbumCacheManager.getArtistDetail(artistMid, forceRefresh = true)
            if (detail != null) {
                artistDetail = detail
                if (selectedSongTabId != ARTIST_MV_TAB_ID && detail.songTabs.isNotEmpty() && detail.songTabs.none { it.tabId == selectedSongTabId }) {
                    selectedSongTabId = detail.songTabs.first().tabId
                }
                if (detail.listenProgress != null) {
                    listenProgress = detail.listenProgress
                }
            }
            if (contentTab == ArtistContentTab.Songs) {
                if (selectedSongTabId == ARTIST_MV_TAB_ID) {
                    loadMvFirstPage(forceRefresh = true)
                } else {
                    loadSongTabFirstPage(selectedSongTabId, forceRefresh = true)
                }
            } else {
                loadAlbumFilterFirstPage(selectedAlbumFilterId, forceRefresh = true)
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
                    if (selectedSongTabId != ARTIST_MV_TAB_ID && detail.songTabs.isNotEmpty() && detail.songTabs.none { it.tabId == selectedSongTabId }) {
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
                        isBriefExpanded = isBriefExpanded,
                        onToggleBrief = { isBriefExpanded = !isBriefExpanded },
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
                            val targetPage = if (targetTab == ArtistContentTab.Songs) 0 else 1
                            if (pagerState.currentPage != targetPage) {
                                scope.launch { pagerState.animateScrollToPage(targetPage) }
                            }
                        },
                        isHotOrder = isHotOrder,
                        onOrderChange = { isHotOrder = it },
                        isFollowed = isFollowed,
                        onOpenMedal = ::openMedalSheet,
                        onToggleFollow = { FavoriteArtistsManager.toggleFollow(artistMid) },
                        songTabs = displaySongTabs,
                        selectedSongTabId = selectedSongTabId,
                        onSelectSongTab = { tabId ->
                            if (tabId != selectedSongTabId) {
                                selectedSongTabId = tabId
                            }
                        },
                        canFilterVersions = canFilterVersions,
                        excludedVersionCount = activeExcludedVersions.size,
                        onOpenVersionFilter = { showVersionFilterSheet = true },
                        albumFilterTypes = albumFilterTypes,
                        selectedAlbumFilterId = selectedAlbumFilterId,
                        onSelectAlbumFilter = { filterId ->
                            if (filterId != selectedAlbumFilterId) {
                                selectedAlbumFilterId = filterId
                            }
                        },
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
                                if (tabId == ARTIST_MV_TAB_ID) {
                                    val mvListState =
                                        remember(artistMid) {
                                            RotatingCardCoordinator.getOrCreateLazyListState("artist_mv_$artistMid")
                                        }
                                    LaunchedEffect(artistMid, tabId) {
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
                                } else {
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
                            }

                            else -> {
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
