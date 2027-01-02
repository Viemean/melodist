package org.melodist.mobile.ui.artist

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.getArtistListenDetail
import org.melodist.api.getArtistListenSongList
import org.melodist.api.getArtistTabMvList
import org.melodist.data.ArtistAlbumCacheManager
import org.melodist.model.Album
import org.melodist.model.ArtistAlbumFilter
import org.melodist.model.ArtistDetail
import org.melodist.model.ArtistListenDetail
import org.melodist.model.ArtistListenProgress
import org.melodist.model.ArtistTrackVersion
import org.melodist.model.MvItem
import org.melodist.model.Song

enum class ArtistContentTab {
    Songs,
    Albums,
    Mvs,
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

/**
 * 歌手详情页数据状态与分页加载器，负责歌曲/专辑/MV 分页以及听歌进度明细拉取。
 */
internal class ArtistDetailContentState(
    private val artistMid: String,
    private val apiService: MusicApiService,
    cachedState: ArtistMemoryState?,
) {
    var artistDetail by mutableStateOf(cachedState?.artistDetail)
    var albumFilterTypes by mutableStateOf(cachedState?.albumFilterTypes.orEmpty())
    var songTabStates by mutableStateOf(cachedState?.songTabStates.orEmpty())
    var albumFilterStates by mutableStateOf(cachedState?.albumFilterStates.orEmpty())
    var mvTabState by mutableStateOf(cachedState?.mvTabState ?: ArtistMvTabPageState())
    var listenProgress by mutableStateOf(cachedState?.listenProgress)
    var listenDetail by mutableStateOf<ArtistListenDetail?>(null)
    var isLoadingListenDetail by mutableStateOf(false)
    var isLoadingMoreUnlistened by mutableStateOf(false)
    var isLoadingMoreListened by mutableStateOf(false)

    suspend fun refreshListenDetail() {
        if (isLoadingListenDetail || artistMid.isBlank()) return
        isLoadingListenDetail = listenDetail == null
        try {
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
        } finally {
            isLoadingListenDetail = false
        }
    }

    suspend fun loadMoreListenSongs(type: Int) {
        val current = listenDetail ?: return
        val alreadyLoading = if (type == 1) isLoadingMoreUnlistened else isLoadingMoreListened
        val hasMore = if (type == 1) current.hasMoreUnlistened else current.hasMoreListened
        if (alreadyLoading || !hasMore) return

        val existingList = if (type == 1) current.unlistenedSongs else current.listenedSongs
        if (type == 1) isLoadingMoreUnlistened = true else isLoadingMoreListened = true
        try {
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
        } finally {
            if (type == 1) isLoadingMoreUnlistened = false else isLoadingMoreListened = false
        }
    }

    suspend fun loadSongTabFirstPage(
        tabId: String,
        isHotOrder: Boolean,
        primaryExcludedVersions: List<ArtistTrackVersion>,
        primaryExcludedIds: Set<Int>,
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
            val tabCount =
                artistDetail
                    ?.songTabs
                    .orEmpty()
                    .firstOrNull { it.tabId == tabId }
                    ?.count ?: 0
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

    suspend fun loadSongTabMore(
        tabId: String,
        isHotOrder: Boolean,
        primaryExcludedVersions: List<ArtistTrackVersion>,
        primaryExcludedIds: Set<Int>,
    ): List<Song> {
        val current = songTabStates[tabId] ?: return emptyList()
        if (current.isLoadingMore || current.isLoading || !current.hasMore || artistMid.isBlank()) return emptyList()
        val isTabPrimary = tabId == "song_sing" || tabId == "song"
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
                    isHotOrder = isHotOrder,
                    excludedVersions = requestExcludedVersions,
                )
            val latest = songTabStates[tabId] ?: current
            if (latest.loadedHotOrder != isHotOrder || latest.loadedExcludedIds != requestExcludedIds) {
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
}
