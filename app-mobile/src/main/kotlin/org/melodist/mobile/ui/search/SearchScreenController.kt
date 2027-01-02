package org.melodist.mobile.ui.search

import android.content.Context
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.QqMusicLinkParser
import org.melodist.api.getPlaylistDetail
import org.melodist.api.getSongDetail
import org.melodist.api.getUserPlaylistsByEuin
import org.melodist.api.getUserPlaylistsByUin
import org.melodist.api.resolveShortShareLink
import org.melodist.api.searchAlbums
import org.melodist.api.searchArtists
import org.melodist.api.searchPlaylists
import org.melodist.api.searchSongsDetailed
import org.melodist.api.searchUsers
import org.melodist.data.SearchKeywordHistoryManager
import org.melodist.mobile.ui.navigation.AppNavigationController
import org.melodist.model.Playlist
import org.melodist.model.UserSummary
import org.melodist.playback.ListenTogetherManager
import org.melodist.playback.PlaybackManager

/**
 * 搜索页数据加载与分页控制器，负责链接直达解析、多 Tab 首次检索和触底分页。
 */
internal class SearchScreenController(
    private val state: SearchScreenState,
    private val apiService: MusicApiService,
    private val scope: CoroutineScope,
) {
    private val searchJobs = mutableMapOf<SearchTab, Job>()
    private val loadMoreJobs = mutableMapOf<SearchTab, Job>()

    fun isSearchJobActive(tab: SearchTab): Boolean = searchJobs[tab]?.isActive == true

    suspend fun loadUserPlaylists(user: UserSummary): List<Playlist> {
        val cacheKey = user.encryptUin.ifBlank { user.uin }
        state.preloadedUserPlaylists[cacheKey]?.let { return it }
        val loaded =
            withContext(Dispatchers.IO) {
                val uinNum = user.uin.toLongOrNull() ?: 0L
                when {
                    user.encryptUin.isNotBlank() -> apiService.getUserPlaylistsByEuin(user.encryptUin)
                    uinNum > 0L -> apiService.getUserPlaylistsByUin(uinNum)
                    else -> emptyList()
                }
            }
        if (cacheKey.isNotBlank()) {
            state.preloadedUserPlaylists[cacheKey] = loaded
        }
        return loaded
    }

    fun tryHandleDirectLink(
        trimmed: String,
        context: Context,
        navController: AppNavigationController,
        onOpenPlayer: () -> Unit,
    ): Boolean {
        val initialParsed = QqMusicLinkParser.parse(trimmed)
        if (initialParsed !is QqMusicLinkParser.ParsedInput.ShortShareLink &&
            initialParsed !is QqMusicLinkParser.ParsedInput.ListenTogether &&
            initialParsed !is QqMusicLinkParser.ParsedInput.PlaylistLink &&
            initialParsed !is QqMusicLinkParser.ParsedInput.SongMidLink &&
            initialParsed !is QqMusicLinkParser.ParsedInput.SongIdLink &&
            initialParsed !is QqMusicLinkParser.ParsedInput.AlbumMidLink &&
            initialParsed !is QqMusicLinkParser.ParsedInput.ArtistMidLink
        ) {
            return false
        }

        scope.launch {
            val resolvedInput =
                if (initialParsed is QqMusicLinkParser.ParsedInput.ShortShareLink) {
                    val expandedUrl = withContext(Dispatchers.IO) { apiService.resolveShortShareLink(initialParsed.url) }
                    QqMusicLinkParser.parse(expandedUrl)
                } else {
                    initialParsed
                }

            when (resolvedInput) {
                is QqMusicLinkParser.ParsedInput.PlaylistLink -> {
                    val detail =
                        withContext(Dispatchers.IO) {
                            apiService.getPlaylistDetail(
                                dirId = 0L,
                                tid = resolvedInput.playlistId,
                                isFav = true,
                                page = 1,
                                pageSize = 1,
                            )
                        }
                    val targetPlaylist =
                        detail?.playlist
                            ?: Playlist(
                                dirId = resolvedInput.playlistId,
                                name = "歌单 ${resolvedInput.playlistId}",
                                songCount = 0,
                                tid = resolvedInput.playlistId,
                                isFav = true,
                            )
                    navController.navigateToPlaylist(targetPlaylist)
                }

                is QqMusicLinkParser.ParsedInput.SongMidLink -> {
                    val song = withContext(Dispatchers.IO) { apiService.getSongDetail(songMid = resolvedInput.songMid) }
                    if (song != null) {
                        PlaybackManager.playSong(song)
                        onOpenPlayer()
                    } else {
                        Toast.makeText(context, "未找到该歌曲", Toast.LENGTH_SHORT).show()
                    }
                }

                is QqMusicLinkParser.ParsedInput.SongIdLink -> {
                    val song = withContext(Dispatchers.IO) { apiService.getSongDetail(songId = resolvedInput.songId) }
                    if (song != null) {
                        PlaybackManager.playSong(song)
                        onOpenPlayer()
                    } else {
                        Toast.makeText(context, "未找到该歌曲", Toast.LENGTH_SHORT).show()
                    }
                }

                is QqMusicLinkParser.ParsedInput.AlbumMidLink -> {
                    navController.navigateToAlbum(resolvedInput.albumMid)
                }

                is QqMusicLinkParser.ParsedInput.ArtistMidLink -> {
                    navController.navigateToArtist(resolvedInput.artistMid)
                }

                is QqMusicLinkParser.ParsedInput.ListenTogether -> {
                    val (showId, encUin, songId) = ListenTogetherManager.resolveRoomTarget(resolvedInput.rawText)
                    if (showId.isBlank()) {
                        Toast.makeText(context, "未识别到有效的一起听链接或房间号", Toast.LENGTH_SHORT).show()
                    } else if (ListenTogetherManager.isSelfCreatedRoom(showId, encUin)) {
                        Toast.makeText(context, "请不要输入自己创建的房间", Toast.LENGTH_SHORT).show()
                    } else {
                        ListenTogetherManager
                            .joinRoom(showId, encUin, songId)
                            .onSuccess {
                                Toast.makeText(context, "成功加入一起听", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(context, "加入失败: ${it.message}", Toast.LENGTH_SHORT).show()
                            }
                    }
                }

                else -> {
                    Toast.makeText(context, "暂不支持该分享链接，请在浏览器打开后复制完整链接", Toast.LENGTH_SHORT).show()
                }
            }
        }
        return true
    }

    fun executeTabSearch(
        trimmed: String,
        targetTab: SearchTab,
        forceNoCorrection: Boolean,
        navController: AppNavigationController,
    ) {
        val initialParsed = QqMusicLinkParser.parse(trimmed)
        SearchKeywordHistoryManager.recordKeyword(trimmed)
        state.historyKeywords = SearchKeywordHistoryManager.getKeywords()

        val isNewQuery = trimmed != state.activeQuery
        if (isNewQuery) {
            state.activeQuery = trimmed
            state.songResults = emptyList()
            state.songVersionsByMid = emptyMap()
            state.expandedVersionMids = emptySet()
            state.songCorrectedQuery = ""
            state.disableSongCorrection = forceNoCorrection
            state.playlistResults = emptyList()
            state.albumResults = emptyList()
            state.artistResults = emptyList()
            state.userResults = emptyList()
            state.loadedTabs = emptySet()
            state.hasSearched = true

            state.songPage = 1
            state.playlistPage = 1
            state.albumPage = 1
            state.artistPage = 1
            state.userPage = 1
            state.hasMoreSongs = true
            state.hasMorePlaylists = true
            state.hasMoreAlbums = true
            state.hasMoreArtists = true
            state.hasMoreUsers = true
        } else if (forceNoCorrection && targetTab == SearchTab.Song) {
            state.disableSongCorrection = true
            state.songCorrectedQuery = ""
            state.songResults = emptyList()
            state.songVersionsByMid = emptyMap()
            state.expandedVersionMids = emptySet()
            state.loadedTabs = state.loadedTabs - SearchTab.Song
        }

        state.currentTab = targetTab
        if (targetTab in state.loadedTabs) return

        searchJobs[targetTab]?.cancel()
        loadMoreJobs[targetTab]?.cancel()
        searchJobs[targetTab] =
            scope.launch {
                state.isLoading = true
                state.hasSearched = true
                try {
                    when (targetTab) {
                        SearchTab.Song -> {
                            state.songPage = 1
                            val pageResult =
                                withContext(Dispatchers.IO) {
                                    apiService.searchSongsDetailed(
                                        query = trimmed,
                                        page = 1,
                                        pageSize = 30,
                                        disableCorrection = state.disableSongCorrection,
                                    )
                                }
                            if (state.activeQuery != trimmed) return@launch
                            state.songResults = pageResult.items.map { it.song }.distinctBy { it.songMid }
                            state.songVersionsByMid =
                                pageResult.items
                                    .filter { it.otherVersions.isNotEmpty() }
                                    .associate { it.song.songMid to it.otherVersions }
                            state.songCorrectedQuery = if (state.disableSongCorrection) "" else pageResult.correctedQuery
                            state.hasMoreSongs = pageResult.hasMore && state.songResults.isNotEmpty()
                        }

                        SearchTab.Playlist -> {
                            state.playlistPage = 1
                            val list =
                                withContext(Dispatchers.IO) {
                                    apiService.searchPlaylists(trimmed, page = 1, pageSize = 30)
                                }
                            if (state.activeQuery != trimmed) return@launch
                            state.playlistResults = list.distinctBy { it.dirId }
                            state.hasMorePlaylists = list.size >= 30
                        }

                        SearchTab.Album -> {
                            state.albumPage = 1
                            val list =
                                withContext(Dispatchers.IO) {
                                    apiService.searchAlbums(trimmed, page = 1, pageSize = 30)
                                }
                            if (state.activeQuery != trimmed) return@launch
                            state.albumResults = list.distinctBy { it.mid.ifBlank { it.id.toString() } }
                            state.hasMoreAlbums = list.size >= 30
                        }

                        SearchTab.Artist -> {
                            state.artistPage = 1
                            val list =
                                withContext(Dispatchers.IO) {
                                    apiService.searchArtists(trimmed, page = 1, pageSize = 30)
                                }
                            if (state.activeQuery != trimmed) return@launch
                            state.artistResults = list.distinctBy { it.mid.ifBlank { it.id.toString() } }
                            state.hasMoreArtists = list.size >= 30
                        }

                        SearchTab.User -> {
                            state.userPage = 1
                            val numeric = initialParsed as? QqMusicLinkParser.ParsedInput.NumericId
                            if (numeric != null) {
                                val outcome =
                                    withContext(Dispatchers.IO) {
                                        val userPlDeferred = async { apiService.getUserPlaylistsByUin(numeric.id) }
                                        val publicPlDeferred =
                                            async {
                                                apiService.getPlaylistDetail(
                                                    dirId = 0L,
                                                    tid = numeric.id,
                                                    isFav = true,
                                                    page = 1,
                                                    pageSize = 1,
                                                )
                                            }
                                        val userPls = userPlDeferred.await()
                                        if (userPls.isNotEmpty()) {
                                            Triple(userPls, null, emptyList<UserSummary>())
                                        } else {
                                            val publicPl = publicPlDeferred.await()?.playlist
                                            if (publicPl != null) {
                                                Triple(emptyList(), publicPl, emptyList())
                                            } else {
                                                Triple(emptyList(), null, apiService.searchUsers(trimmed, page = 1, pageSize = 30))
                                            }
                                        }
                                    }
                                if (state.activeQuery != trimmed) return@launch
                                val (userPls, publicPl, users) = outcome
                                if (userPls.isNotEmpty()) {
                                    val uinStr = numeric.id.toString()
                                    state.preloadedUserPlaylists[uinStr] = userPls
                                    state.userResults =
                                        listOf(
                                            UserSummary(
                                                name = "QQ $uinStr",
                                                uin = uinStr,
                                                avatarUrl = userPls.firstOrNull { it.picUrl.isNotBlank() }?.thumbnailPicUrl.orEmpty(),
                                                playlistCount = userPls.size,
                                            ),
                                        )
                                    state.hasMoreUsers = false
                                } else if (publicPl != null) {
                                    navController.navigateToPlaylist(publicPl)
                                    state.userResults = emptyList()
                                    state.hasMoreUsers = false
                                } else {
                                    state.userResults = users
                                    state.hasMoreUsers = users.size >= 30
                                }
                            } else {
                                val list =
                                    withContext(Dispatchers.IO) {
                                        apiService.searchUsers(trimmed, page = 1, pageSize = 30)
                                    }
                                if (state.activeQuery != trimmed) return@launch
                                state.userResults = list
                                state.hasMoreUsers = list.size >= 30
                            }
                        }
                    }
                    if (state.activeQuery == trimmed) {
                        state.loadedTabs = state.loadedTabs + targetTab
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SearchScreen", "Search failed for query: $trimmed, tab: $targetTab", e)
                } finally {
                    if (state.activeQuery == trimmed || searchJobs[targetTab] == kotlin.coroutines.coroutineContext[Job]) {
                        state.isLoading = false
                    }
                }
            }
    }

    fun loadMorePlaylists() {
        val targetQuery = state.activeQuery
        if (state.isLoadingMorePlaylists || !state.hasMorePlaylists || state.isLoading || targetQuery.isBlank()) return
        loadMoreJobs[SearchTab.Playlist]?.cancel()
        loadMoreJobs[SearchTab.Playlist] =
            scope.launch {
                state.isLoadingMorePlaylists = true
                try {
                    val nextPage = state.playlistPage + 1
                    val nextList =
                        withContext(Dispatchers.IO) {
                            try {
                                apiService.searchPlaylists(targetQuery, page = nextPage, pageSize = 30)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("SearchScreen", "Failed to load more playlists for query: $targetQuery, page: $nextPage", e)
                                emptyList()
                            }
                        }
                    if (state.activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        state.hasMorePlaylists = false
                    } else {
                        val existingIds = state.playlistResults.map { it.dirId }.toSet()
                        val newUnique = nextList.filter { it.dirId !in existingIds }.distinctBy { it.dirId }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            state.hasMorePlaylists = false
                        }
                        state.playlistResults = state.playlistResults + newUnique
                        state.playlistPage = nextPage
                    }
                } finally {
                    state.isLoadingMorePlaylists = false
                }
            }
    }

    fun loadMoreAlbums() {
        val targetQuery = state.activeQuery
        if (state.isLoadingMoreAlbums || !state.hasMoreAlbums || state.isLoading || targetQuery.isBlank()) return
        loadMoreJobs[SearchTab.Album]?.cancel()
        loadMoreJobs[SearchTab.Album] =
            scope.launch {
                state.isLoadingMoreAlbums = true
                try {
                    val nextPage = state.albumPage + 1
                    val nextList =
                        withContext(Dispatchers.IO) {
                            try {
                                apiService.searchAlbums(targetQuery, page = nextPage, pageSize = 30)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("SearchScreen", "Failed to load more albums for query: $targetQuery, page: $nextPage", e)
                                emptyList()
                            }
                        }
                    if (state.activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        state.hasMoreAlbums = false
                    } else {
                        val existingMids = state.albumResults.map { it.mid.ifBlank { it.id.toString() } }.toSet()
                        val newUnique =
                            nextList
                                .filter { it.mid.ifBlank { it.id.toString() } !in existingMids }
                                .distinctBy { it.mid.ifBlank { it.id.toString() } }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            state.hasMoreAlbums = false
                        }
                        state.albumResults = state.albumResults + newUnique
                        state.albumPage = nextPage
                    }
                } finally {
                    state.isLoadingMoreAlbums = false
                }
            }
    }

    fun loadMoreArtists() {
        val targetQuery = state.activeQuery
        if (state.isLoadingMoreArtists || !state.hasMoreArtists || state.isLoading || targetQuery.isBlank()) return
        loadMoreJobs[SearchTab.Artist]?.cancel()
        loadMoreJobs[SearchTab.Artist] =
            scope.launch {
                state.isLoadingMoreArtists = true
                try {
                    val nextPage = state.artistPage + 1
                    val nextList =
                        withContext(Dispatchers.IO) {
                            try {
                                apiService.searchArtists(targetQuery, page = nextPage, pageSize = 30)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("SearchScreen", "Failed to load more artists for query: $targetQuery, page: $nextPage", e)
                                emptyList()
                            }
                        }
                    if (state.activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        state.hasMoreArtists = false
                    } else {
                        val existingMids = state.artistResults.map { it.mid.ifBlank { it.id.toString() } }.toSet()
                        val newUnique =
                            nextList
                                .filter { it.mid.ifBlank { it.id.toString() } !in existingMids }
                                .distinctBy { it.mid.ifBlank { it.id.toString() } }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            state.hasMoreArtists = false
                        }
                        state.artistResults = state.artistResults + newUnique
                        state.artistPage = nextPage
                    }
                } finally {
                    state.isLoadingMoreArtists = false
                }
            }
    }

    fun loadMoreUsers() {
        val targetQuery = state.activeQuery
        if (state.isLoadingMoreUsers || !state.hasMoreUsers || state.isLoading || targetQuery.isBlank()) return
        if (QqMusicLinkParser.parse(targetQuery) is QqMusicLinkParser.ParsedInput.NumericId) {
            state.hasMoreUsers = false
            return
        }
        loadMoreJobs[SearchTab.User]?.cancel()
        loadMoreJobs[SearchTab.User] =
            scope.launch {
                state.isLoadingMoreUsers = true
                try {
                    val nextPage = state.userPage + 1
                    val nextList =
                        withContext(Dispatchers.IO) {
                            try {
                                apiService.searchUsers(targetQuery, page = nextPage, pageSize = 30)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("SearchScreen", "Failed to load more users for query: $targetQuery, page: $nextPage", e)
                                emptyList()
                            }
                        }
                    if (state.activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        state.hasMoreUsers = false
                    } else {
                        val existingKeys = state.userResults.map { it.encryptUin.ifBlank { it.uin.ifBlank { it.name } } }.toSet()
                        val newUnique = nextList.filter { it.encryptUin.ifBlank { it.uin.ifBlank { it.name } } !in existingKeys }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            state.hasMoreUsers = false
                        }
                        state.userResults = state.userResults + newUnique
                        state.userPage = nextPage
                    }
                } finally {
                    state.isLoadingMoreUsers = false
                }
            }
    }
}
