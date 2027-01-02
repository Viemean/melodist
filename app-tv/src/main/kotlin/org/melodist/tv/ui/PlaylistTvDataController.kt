package org.melodist.tv.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getAlbumSongs
import org.melodist.api.getFavoriteAlbums
import org.melodist.api.getFavoriteSongsDetail
import org.melodist.api.getGuessRecommendSongs
import org.melodist.api.getPlaylistSongs
import org.melodist.api.getPlaylists
import org.melodist.data.DailyRecommendCacheManager
import org.melodist.data.MillionRecommendCacheManager
import org.melodist.data.RecentPlaybackManager
import org.melodist.data.UserLibraryCacheManager
import org.melodist.model.Album
import org.melodist.model.Playlist
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.playlist.PlaylistScreenCache

/**
 * TV 端歌单详情页数据控制器，负责首屏加载、云端差分同步、后台全量补齐与分页加载。
 */
internal class PlaylistTvDataController(
    private val cacheKey: String,
    private val categoryId: String,
    private val dirId: Long,
    private val tid: Long,
    private val isFav: Boolean,
    private val albumMid: String,
    initialCoverUrl: String,
    initialSongs: List<Song>,
    private val hasValidCache: Boolean,
    private val apiService: MusicApiService,
    private val coroutineScope: CoroutineScope,
) {
    var playlistSongs by mutableStateOf(if (hasValidCache) PlaylistScreenCache.songs else initialSongs)
    var userPlaylists by mutableStateOf<List<Playlist>>(emptyList())
    var userAlbums by mutableStateOf<List<Album>>(emptyList())
    var totalCount by mutableIntStateOf(if (hasValidCache) PlaylistScreenCache.totalCount else 0)
    var currentPage by mutableIntStateOf(1)
    var hasMore by mutableStateOf(if (hasValidCache) PlaylistScreenCache.hasMore else false)
    var isLoading by mutableStateOf(!hasValidCache && initialSongs.isEmpty())
    var isLoadingMore by mutableStateOf(false)
    var loadError by mutableStateOf<String?>(null)
    var lockedCoverUrl by mutableStateOf(
        if (hasValidCache && PlaylistScreenCache.lockedCoverUrl.isNotBlank()) {
            PlaylistScreenCache.lockedCoverUrl
        } else {
            initialCoverUrl
        },
    )
    var lockedAlbumMid by mutableStateOf(
        if (hasValidCache && PlaylistScreenCache.lockedAlbumMid.isNotBlank()) {
            PlaylistScreenCache.lockedAlbumMid
        } else {
            albumMid
        },
    )

    private var syncJob: Job? = null

    fun saveToCache(
        list: List<Song>,
        total: Int,
        more: Boolean,
    ) {
        val finalCover = if (lockedCoverUrl.isNotBlank()) lockedCoverUrl else (list.firstOrNull()?.coverUrl.orEmpty())
        val finalMid = if (lockedAlbumMid.isNotBlank()) lockedAlbumMid else (list.firstOrNull()?.albumMid.orEmpty())
        if (lockedCoverUrl.isBlank() && finalCover.isNotBlank()) lockedCoverUrl = finalCover
        if (lockedAlbumMid.isBlank() && finalMid.isNotBlank()) lockedAlbumMid = finalMid
        PlaylistScreenCache.save(cacheKey, list, total, more, finalCover, finalMid)
    }

    fun onFavoriteToggled(
        song: Song,
        isFavorite: Boolean,
    ) {
        PlaylistScreenCache.onSongFavoriteChanged(song, isFavorite)
        val current = playlistSongs.toMutableList()
        current.removeAll { it.songMid == song.songMid || (song.songId > 0 && it.songId == song.songId) }
        if (isFavorite) {
            current.add(0, song)
            totalCount++
            if (song.coverUrl.isNotBlank()) {
                lockedCoverUrl = song.coverUrl
            }
        } else {
            totalCount = (totalCount - 1).coerceAtLeast(0)
        }
        playlistSongs = current
    }

    fun syncFullPlaylistToPlayback(selectedPlaylistIndex: Int) {
        if (!hasMore && totalCount <= playlistSongs.size) return
        if (syncJob?.isActive == true) return

        syncJob =
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    var p = currentPage + 1
                    var more = true
                    while (more && UserSession.isLoggedIn) {
                        when (categoryId) {
                            "favorites" -> {
                                val res = apiService.getFavoriteSongsDetail(page = p, pageSize = 100)
                                if (res.songs.isNotEmpty()) {
                                    withContext(Dispatchers.Main) {
                                        val existingMids = playlistSongs.map { it.songMid }.toSet()
                                        val toAdd =
                                            res.songs
                                                .filter { it.songMid.isBlank() || it.songMid !in existingMids }
                                                .distinctBy { it.songMid.ifBlank { it.songId.toString() } }
                                        if (toAdd.isNotEmpty()) {
                                            playlistSongs = playlistSongs + toAdd
                                        }
                                        currentPage = p
                                        hasMore = res.hasMore
                                        saveToCache(playlistSongs, totalCount, hasMore)

                                        val curQueue = PlaybackManager.playlist.value
                                        if (toAdd.isNotEmpty() &&
                                            PlaybackManager.queueTag.value == cacheKey &&
                                            curQueue.isNotEmpty() &&
                                            playlistSongs.any {
                                                it.songMid == curQueue.firstOrNull()?.songMid ||
                                                    it.songMid == PlaybackManager.currentSong.value?.songMid
                                            }
                                        ) {
                                            PlaybackManager.appendPlaylist(toAdd, targetTag = cacheKey)
                                        }
                                        PlaybackManager.addFavoriteSongMids(res.songs.map { it.songMid })
                                    }
                                    p++
                                    more = res.hasMore
                                } else {
                                    more = false
                                    withContext(Dispatchers.Main) { hasMore = false }
                                }
                            }

                            "playlists", "playlist_detail" -> {
                                val cur = userPlaylists.getOrNull(selectedPlaylistIndex)
                                val targetDirId = if (dirId > 0L) dirId else cur?.dirId ?: 0L
                                val targetTid = if (tid > 0L) tid else cur?.tid ?: 0L
                                val targetIsFav = if (dirId > 0L || tid > 0L) isFav else cur?.isFav ?: false
                                if (targetDirId > 0L || targetTid > 0L) {
                                    val moreSongs =
                                        apiService.getPlaylistSongs(
                                            dirId = targetDirId,
                                            tid = targetTid,
                                            isFav = targetIsFav,
                                            page = p,
                                            pageSize = 100,
                                        )
                                    if (moreSongs.isNotEmpty()) {
                                        withContext(Dispatchers.Main) {
                                            val existingMids = playlistSongs.map { it.songMid }.toSet()
                                            val toAdd =
                                                moreSongs
                                                    .filter { it.songMid.isBlank() || it.songMid !in existingMids }
                                                    .distinctBy { it.songMid.ifBlank { it.songId.toString() } }
                                            if (toAdd.isNotEmpty()) {
                                                playlistSongs = playlistSongs + toAdd
                                            }
                                            currentPage = p
                                            hasMore = moreSongs.size >= 100
                                            saveToCache(playlistSongs, totalCount, hasMore)

                                            val curQueue = PlaybackManager.playlist.value
                                            if (toAdd.isNotEmpty() &&
                                                curQueue.isNotEmpty() &&
                                                playlistSongs.any {
                                                    it.songMid == curQueue.firstOrNull()?.songMid ||
                                                        it.songMid == PlaybackManager.currentSong.value?.songMid
                                                }
                                            ) {
                                                PlaybackManager.appendPlaylist(toAdd)
                                            }
                                        }
                                        p++
                                        more = moreSongs.size >= 100
                                    } else {
                                        more = false
                                        withContext(Dispatchers.Main) { hasMore = false }
                                    }
                                } else {
                                    more = false
                                }
                            }

                            else -> {
                                more = false
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e("MelodistPlaylist", "Failed to sync full playlist", e)
                }
            }
    }

    fun loadMoreSongs(selectedPlaylistIndex: Int) {
        if (!hasMore || isLoading || isLoadingMore || syncJob?.isActive == true || !UserSession.isLoggedIn) return
        isLoadingMore = true
        coroutineScope.launch {
            try {
                when (categoryId) {
                    "favorites" -> {
                        val nextPage = currentPage + 1
                        val favResult = apiService.getFavoriteSongsDetail(page = nextPage, pageSize = 100)
                        if (favResult.songs.isNotEmpty()) {
                            val existingMids = playlistSongs.map { it.songMid }.toSet()
                            val toAdd =
                                favResult.songs
                                    .filter { it.songMid.isBlank() || it.songMid !in existingMids }
                                    .distinctBy { it.songMid.ifBlank { it.songId.toString() } }
                            if (toAdd.isNotEmpty()) {
                                playlistSongs = playlistSongs + toAdd
                            }
                            PlaybackManager.addFavoriteSongMids(favResult.songs.map { it.songMid })
                            currentPage = nextPage
                            hasMore = favResult.hasMore
                            if (favResult.total > 0) totalCount = favResult.total
                        } else {
                            hasMore = false
                        }
                    }

                    "radar" -> {
                        val moreSongs = apiService.getGuessRecommendSongs(count = 20)
                        val existingMids = playlistSongs.map { it.songMid }.toSet()
                        val newSongs = moreSongs.filter { it.songMid.isNotBlank() && !existingMids.contains(it.songMid) }
                        if (newSongs.isNotEmpty()) {
                            playlistSongs = playlistSongs + newSongs
                        } else {
                            hasMore = false
                        }
                    }

                    "playlists", "playlist_detail" -> {
                        val cur = userPlaylists.getOrNull(selectedPlaylistIndex)
                        val targetDirId = if (dirId > 0L) dirId else cur?.dirId ?: 0L
                        val targetTid = if (tid > 0L) tid else cur?.tid ?: 0L
                        val targetIsFav = if (dirId > 0L || tid > 0L) isFav else cur?.isFav ?: false
                        if (targetDirId > 0L || targetTid > 0L) {
                            val nextPage = currentPage + 1
                            val moreSongs =
                                apiService.getPlaylistSongs(
                                    dirId = targetDirId,
                                    tid = targetTid,
                                    isFav = targetIsFav,
                                    page = nextPage,
                                    pageSize = 100,
                                )
                            if (moreSongs.isNotEmpty()) {
                                val existingMids = playlistSongs.map { it.songMid }.toSet()
                                val toAdd =
                                    moreSongs
                                        .filter { it.songMid.isBlank() || it.songMid !in existingMids }
                                        .distinctBy { it.songMid.ifBlank { it.songId.toString() } }
                                if (toAdd.isNotEmpty()) {
                                    playlistSongs = playlistSongs + toAdd
                                }
                                currentPage = nextPage
                                hasMore = moreSongs.size >= 100
                                saveToCache(playlistSongs, totalCount, hasMore)

                                val curQueue = PlaybackManager.playlist.value
                                if (toAdd.isNotEmpty() &&
                                    curQueue.isNotEmpty() &&
                                    playlistSongs.any {
                                        it.songMid == curQueue.firstOrNull()?.songMid ||
                                            it.songMid == PlaybackManager.currentSong.value?.songMid
                                    }
                                ) {
                                    PlaybackManager.appendPlaylist(toAdd)
                                }
                            } else {
                                hasMore = false
                            }
                        } else {
                            hasMore = false
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("PlaylistScreenMode", "Operation failed", e)
            } finally {
                isLoadingMore = false
            }
        }
    }

    suspend fun loadInitialCategory(
        effectScope: CoroutineScope,
        initialSongs: List<Song>,
        isReturning: Boolean,
        selectedPlaylistIndex: Int,
        selectedAlbumIndex: Int,
    ) {
        syncJob?.cancel()
        syncJob = null
        if (!UserSession.isLoggedIn) {
            playlistSongs = emptyList()
            userPlaylists = emptyList()
            userAlbums = emptyList()
            isLoading = false
            return
        }

        if (hasValidCache && isReturning) {
            playlistSongs = PlaylistScreenCache.songs
            totalCount = PlaylistScreenCache.totalCount
            hasMore = PlaylistScreenCache.hasMore
            isLoading = false
            return
        }

        isLoading = true
        currentPage = 1
        loadError = null

        try {
            when (categoryId) {
                "favorites" -> {
                    val cachedFavs = UserLibraryCacheManager.favoriteSongsFlow.value
                    if (cachedFavs.isNotEmpty()) {
                        playlistSongs = cachedFavs
                        totalCount = cachedFavs.size
                        hasMore = false
                        saveToCache(cachedFavs, cachedFavs.size, false)
                        PlaybackManager.addFavoriteSongMids(cachedFavs.map { it.songMid })
                        effectScope.launch {
                            runPlaylistSync {
                                val updated = UserLibraryCacheManager.probeAndSyncFavoritesFirstPage(apiService)
                                if (updated != cachedFavs && updated.isNotEmpty()) {
                                    playlistSongs = updated
                                    totalCount = updated.size
                                    saveToCache(updated, updated.size, false)
                                    PlaybackManager.addFavoriteSongMids(updated.map { it.songMid })
                                }
                            }
                        }
                    } else {
                        val favSongs = UserLibraryCacheManager.loadFavoriteSongs(apiService, forceRefresh = false)
                        playlistSongs = favSongs
                        totalCount = favSongs.size
                        hasMore = false
                        saveToCache(favSongs, favSongs.size, false)
                        if (favSongs.isNotEmpty()) {
                            PlaybackManager.addFavoriteSongMids(favSongs.map { it.songMid })
                        }
                    }
                }

                "daily" -> {
                    val cachedData = DailyRecommendCacheManager.recommendFlow.value
                    val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                    val songs =
                        if (DailyRecommendCacheManager.isCacheValidInCycle(cachedData, currentUin)) {
                            cachedData.songs
                        } else {
                            DailyRecommendCacheManager.loadRecommendSongs(apiService).songs
                        }
                    playlistSongs = songs
                    totalCount = songs.size
                    hasMore = false
                    saveToCache(songs, songs.size, false)
                }

                "radar" -> {
                    val radarSongs = apiService.getGuessRecommendSongs(count = 30)
                    playlistSongs = radarSongs
                    totalCount = radarSongs.size
                    hasMore = true
                }

                "million" -> {
                    val cachedData = MillionRecommendCacheManager.resultFlow.value
                    val songs =
                        if (cachedData.songs.isNotEmpty()) {
                            cachedData.songs
                        } else {
                            MillionRecommendCacheManager.refresh(apiService, forceRefresh = false)
                            MillionRecommendCacheManager.resultFlow.value.songs
                        }
                    playlistSongs = songs
                    totalCount = songs.size
                    hasMore = false
                    saveToCache(songs, songs.size, false)
                }

                "recent" -> {
                    val recents = RecentPlaybackManager.recentSongsFlow.value
                    playlistSongs = recents
                    totalCount = recents.size
                    hasMore = false
                    saveToCache(recents, recents.size, false)
                    if (UserSession.isLoggedIn) {
                        effectScope.launch {
                            runPlaylistSync {
                                RecentPlaybackManager.syncFromCloud(force = false)
                                val updated = RecentPlaybackManager.recentSongsFlow.value
                                if (updated.isNotEmpty()) {
                                    playlistSongs = updated
                                    totalCount = updated.size
                                    saveToCache(updated, updated.size, false)
                                }
                            }
                        }
                    }
                }

                "playlists", "playlist_detail" -> {
                    val activePlaylist =
                        if (dirId > 0L || tid > 0L) {
                            null
                        } else {
                            if (userPlaylists.isEmpty()) {
                                userPlaylists =
                                    UserLibraryCacheManager.libraryFlow.value.playlists
                                        .filterNot { it.isMyFavorite }
                                        .ifEmpty { apiService.getPlaylists().filterNot { it.isMyFavorite } }
                            }
                            userPlaylists.getOrNull(selectedPlaylistIndex)
                        }

                    val targetDirId = if (dirId > 0L) dirId else activePlaylist?.dirId ?: 0L
                    val targetTid = if (tid > 0L) tid else activePlaylist?.tid ?: 0L
                    val targetIsFav = if (dirId > 0L || tid > 0L) isFav else activePlaylist?.isFav ?: false
                    val targetCount = if (activePlaylist != null) activePlaylist.songCount else 0

                    if (targetDirId > 0L || targetTid > 0L) {
                        val cached = UserLibraryCacheManager.getCachedPlaylistSongs(targetDirId, targetTid)
                        if (cached != null && cached.isNotEmpty()) {
                            playlistSongs = cached
                            totalCount = if (targetCount > 0) targetCount else cached.size
                            hasMore = false
                            saveToCache(cached, totalCount, false)
                            effectScope.launch {
                                runPlaylistSync {
                                    val synced =
                                        UserLibraryCacheManager.probeAndSyncPlaylistFirstPage(
                                            apiService,
                                            targetDirId,
                                            targetTid,
                                            targetIsFav,
                                            targetCount,
                                        )
                                    if (synced != cached && synced.isNotEmpty()) {
                                        playlistSongs = synced
                                        totalCount = synced.size
                                        saveToCache(synced, synced.size, false)
                                    }
                                }
                            }
                        } else {
                            delay(150L)
                            val firstPage =
                                apiService.getPlaylistSongs(
                                    dirId = targetDirId,
                                    tid = targetTid,
                                    isFav = targetIsFav,
                                    page = 1,
                                    pageSize = 100,
                                )
                            val mayHaveMore =
                                firstPage.size >= 100 &&
                                    (targetCount <= 0 || firstPage.size < targetCount)
                            playlistSongs = firstPage
                            totalCount = if (targetCount > 0) targetCount else firstPage.size
                            currentPage = 1
                            hasMore = mayHaveMore
                            if (!mayHaveMore) {
                                UserLibraryCacheManager.savePlaylistSongsCache(
                                    targetDirId,
                                    targetTid,
                                    firstPage,
                                    firstPage.size,
                                )
                                saveToCache(firstPage, totalCount, false)
                            } else {
                                saveToCache(firstPage, totalCount, true)
                                syncJob =
                                    coroutineScope.launch(Dispatchers.IO) {
                                        var p = 2
                                        var more = true
                                        while (more && coroutineContext[Job]?.isActive != false) {
                                            val moreSongs =
                                                apiService.getPlaylistSongs(
                                                    dirId = targetDirId,
                                                    tid = targetTid,
                                                    isFav = targetIsFav,
                                                    page = p,
                                                    pageSize = 100,
                                                )
                                            if (moreSongs.isEmpty()) break
                                            more = moreSongs.size >= 100
                                            withContext(Dispatchers.Main) {
                                                val existingMids = playlistSongs.map { it.songMid }.toSet()
                                                val toAdd =
                                                    moreSongs.filter {
                                                        it.songMid.isNotBlank() && !existingMids.contains(it.songMid)
                                                    }
                                                if (toAdd.isNotEmpty()) {
                                                    playlistSongs = playlistSongs + toAdd
                                                    val curQueue = PlaybackManager.playlist.value
                                                    if (curQueue.isNotEmpty() &&
                                                        playlistSongs.any {
                                                            it.songMid == curQueue.firstOrNull()?.songMid ||
                                                                it.songMid == PlaybackManager.currentSong.value?.songMid
                                                        }
                                                    ) {
                                                        PlaybackManager.appendPlaylist(toAdd)
                                                    }
                                                }
                                                currentPage = p
                                                hasMore = more
                                            }
                                            p++
                                        }
                                        withContext(Dispatchers.Main) {
                                            hasMore = false
                                            totalCount = playlistSongs.size
                                            UserLibraryCacheManager.savePlaylistSongsCache(
                                                targetDirId,
                                                targetTid,
                                                playlistSongs,
                                                playlistSongs.size,
                                            )
                                            saveToCache(playlistSongs, playlistSongs.size, false)
                                        }
                                    }
                            }
                        }
                    } else {
                        playlistSongs = emptyList()
                        hasMore = false
                    }
                }

                "collections", "album_detail" -> {
                    if (albumMid.isNotBlank()) {
                        val aSongs = apiService.getAlbumSongs(albumMid)
                        playlistSongs = aSongs
                        totalCount = aSongs.size
                        hasMore = false
                    } else {
                        var albums = userAlbums
                        if (albums.isEmpty()) {
                            albums = apiService.getFavoriteAlbums()
                            userAlbums = albums
                        }
                        val active = albums.getOrNull(selectedAlbumIndex)
                        if (active != null) {
                            val aSongs = apiService.getAlbumSongs(active.mid)
                            playlistSongs = aSongs
                            totalCount = aSongs.size
                            hasMore = false
                        } else {
                            playlistSongs = emptyList()
                            hasMore = false
                        }
                    }
                }

                else -> {
                    if (initialSongs.isNotEmpty()) {
                        playlistSongs = initialSongs
                        totalCount = initialSongs.size
                    }
                    hasMore = false
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e("MelodistPlaylist", "Failed to load category $categoryId", e)
            loadError = e.message
        } finally {
            isLoading = false
            if (playlistSongs.isNotEmpty()) {
                saveToCache(playlistSongs, totalCount, hasMore)
            }
        }
    }
}

private suspend fun runPlaylistSync(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        Log.w("PlaylistTvScreen", "Background playlist sync failed", e)
    }
}
