package org.melodist.mobile.ui.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.QqMusicLinkParser
import org.melodist.api.UserSession
import org.melodist.api.getPlaylistDetail
import org.melodist.api.getSmartBoxResult
import org.melodist.api.getSongDetail
import org.melodist.api.getUserPlaylistsByEuin
import org.melodist.api.getUserPlaylistsByUin
import org.melodist.api.resolveShortShareLink
import org.melodist.api.searchAlbums
import org.melodist.api.searchArtists
import org.melodist.api.searchLyrics
import org.melodist.api.searchPlaylists
import org.melodist.api.searchSongsDetailed
import org.melodist.api.searchUsers
import org.melodist.data.FavoriteArtistsManager
import org.melodist.data.SearchKeywordHistoryManager
import org.melodist.data.UserLibraryCacheManager
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.model.Album
import org.melodist.model.Artist
import org.melodist.model.Playlist
import org.melodist.model.SmartBoxDirectType
import org.melodist.model.SmartBoxResult
import org.melodist.model.Song
import org.melodist.model.UserSummary
import org.melodist.playback.ListenTogetherManager
import org.melodist.playback.PlaybackManager
import org.melodist.playback.QueuePaginationSource

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun SearchScreen(
    contentPadding: PaddingValues,
    onBack: (() -> Unit)? = null,
    searchState: SearchScreenState = remember { SearchScreenState() },
    onOpenPlayer: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val apiService = remember { MusicApiService() }
    val navController = LocalAppNavigation.current

    LaunchedEffect(searchState.focusAndSelectOnEntry) {
        if (searchState.focusAndSelectOnEntry || (!searchState.hasSearched && searchState.query.isBlank())) {
            kotlinx.coroutines.delay(120)
            try {
                if (searchState.queryState.text.isNotEmpty()) {
                    searchState.queryState.edit { selectAll() }
                }
                focusRequester.requestFocus()
                keyboardController?.show()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("SearchTab", "Operation failed", e)
            } finally {
                searchState.focusAndSelectOnEntry = false
            }
        }
    }

    LaunchedEffect(searchState.queryState) {
        snapshotFlow { searchState.queryState.text.toString() }
            .collect {
                searchState.query = it
            }
    }

    LaunchedEffect(searchState.queryState) {
        snapshotFlow {
            searchState.queryState.text
                .toString()
                .trim()
        }.debounce(250L)
            .distinctUntilChanged()
            .collectLatest { trimmed ->
                if (trimmed.isEmpty() || trimmed == searchState.activeQuery) {
                    searchState.smartBoxResult = SmartBoxResult()
                    searchState.showSuggestions = false
                } else {
                    val result =
                        withContext(Dispatchers.IO) {
                            apiService.getSmartBoxResult(trimmed)
                        }
                    val currentTrimmed =
                        searchState.queryState.text
                            .toString()
                            .trim()
                    if (currentTrimmed == trimmed && trimmed != searchState.activeQuery) {
                        searchState.smartBoxResult = result
                        searchState.showSuggestions = !result.isEmpty
                    }
                }
            }
    }

    var query by searchState::query
    var currentTab by searchState::currentTab
    var historyKeywords by searchState::historyKeywords

    val songListState = searchState.songListState
    val lyricListState = searchState.lyricListState
    val playlistListState = searchState.playlistListState
    val albumListState = searchState.albumListState
    val artistListState = searchState.artistListState
    val userListState = searchState.userListState

    var songResults by searchState::songResults
    var songVersionsByMid by searchState::songVersionsByMid
    var expandedVersionMids by searchState::expandedVersionMids
    var songCorrectedQuery by searchState::songCorrectedQuery
    var disableSongCorrection by searchState::disableSongCorrection
    var lyricResults by searchState::lyricResults
    var playlistResults by searchState::playlistResults
    var albumResults by searchState::albumResults
    var artistResults by searchState::artistResults
    var userResults by searchState::userResults

    var songPage by searchState::songPage
    var lyricPage by searchState::lyricPage
    var playlistPage by searchState::playlistPage
    var albumPage by searchState::albumPage
    var artistPage by searchState::artistPage
    var userPage by searchState::userPage

    var hasMoreSongs by searchState::hasMoreSongs
    var hasMoreLyrics by searchState::hasMoreLyrics
    var hasMorePlaylists by searchState::hasMorePlaylists
    var hasMoreAlbums by searchState::hasMoreAlbums
    var hasMoreArtists by searchState::hasMoreArtists
    var hasMoreUsers by searchState::hasMoreUsers

    var isLoadingMoreSongs by searchState::isLoadingMoreSongs
    var isLoadingMoreLyrics by searchState::isLoadingMoreLyrics
    var isLoadingMorePlaylists by searchState::isLoadingMorePlaylists
    var isLoadingMoreAlbums by searchState::isLoadingMoreAlbums
    var isLoadingMoreArtists by searchState::isLoadingMoreArtists
    var isLoadingMoreUsers by searchState::isLoadingMoreUsers

    var activeQuery by searchState::activeQuery
    var loadedTabs by searchState::loadedTabs
    var isLoading by searchState::isLoading
    var hasSearched by searchState::hasSearched

    var showUserPlaylistsSheet by remember { mutableStateOf(false) }
    var userSheetTitle by remember { mutableStateOf("") }
    var userSheetPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var isLoadingUserSheet by remember { mutableStateOf(false) }
    val preloadedUserPlaylists = searchState.preloadedUserPlaylists

    val libraryData by UserLibraryCacheManager.libraryFlow.collectAsState()
    val searchContext = LocalContext.current
    remember(searchContext) {
        FavoriteArtistsManager.init(searchContext)
        SearchKeywordHistoryManager.init(searchContext)
        historyKeywords = SearchKeywordHistoryManager.getKeywords()
        true
    }
    val followedArtistMids by FavoriteArtistsManager.followedArtistMids.collectAsState()
    var selectedPlaylistForAction by remember { mutableStateOf<Playlist?>(null) }
    var selectedAlbumForAction by remember { mutableStateOf<Album?>(null) }
    var selectedArtistForAction by remember { mutableStateOf<Artist?>(null) }

    fun openUserPlaylistsSheet(user: UserSummary) {
        userSheetTitle = user.name
        val cacheKey = user.encryptUin.ifBlank { user.uin }
        val preloaded = preloadedUserPlaylists[cacheKey]
        if (preloaded != null) {
            userSheetPlaylists = preloaded
            isLoadingUserSheet = false
            showUserPlaylistsSheet = true
            return
        }
        userSheetPlaylists = emptyList()
        isLoadingUserSheet = true
        showUserPlaylistsSheet = true
        scope.launch {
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
                preloadedUserPlaylists[cacheKey] = loaded
            }
            userSheetPlaylists = loaded
            isLoadingUserSheet = false
        }
    }

    val searchJobs = remember { mutableMapOf<SearchTab, kotlinx.coroutines.Job>() }
    val loadMoreJobs = remember { mutableMapOf<SearchTab, kotlinx.coroutines.Job>() }

    fun executeSearch(
        targetKeyword: String,
        targetTab: SearchTab,
        forceNoCorrection: Boolean = false,
    ) {
        val trimmed = targetKeyword.trim()
        if (trimmed.isBlank()) return

        focusManager.clearFocus()
        searchState.showSuggestions = false
        searchState.smartBoxResult = SmartBoxResult()

        val initialParsed = QqMusicLinkParser.parse(trimmed)
        if (initialParsed is QqMusicLinkParser.ParsedInput.ShortShareLink ||
            initialParsed is QqMusicLinkParser.ParsedInput.ListenTogether ||
            initialParsed is QqMusicLinkParser.ParsedInput.PlaylistLink ||
            initialParsed is QqMusicLinkParser.ParsedInput.SongMidLink ||
            initialParsed is QqMusicLinkParser.ParsedInput.SongIdLink ||
            initialParsed is QqMusicLinkParser.ParsedInput.AlbumMidLink ||
            initialParsed is QqMusicLinkParser.ParsedInput.ArtistMidLink
        ) {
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
            return
        }

        SearchKeywordHistoryManager.recordKeyword(trimmed)
        historyKeywords = SearchKeywordHistoryManager.getKeywords()

        val isNewQuery = trimmed != activeQuery
        if (isNewQuery) {
            activeQuery = trimmed
            songResults = emptyList()
            songVersionsByMid = emptyMap()
            expandedVersionMids = emptySet()
            songCorrectedQuery = ""
            disableSongCorrection = forceNoCorrection
            lyricResults = emptyList()
            playlistResults = emptyList()
            albumResults = emptyList()
            artistResults = emptyList()
            userResults = emptyList()
            loadedTabs = emptySet()
            hasSearched = true

            songPage = 1
            lyricPage = 1
            playlistPage = 1
            albumPage = 1
            artistPage = 1
            userPage = 1
            hasMoreSongs = true
            hasMoreLyrics = true
            hasMorePlaylists = true
            hasMoreAlbums = true
            hasMoreArtists = true
            hasMoreUsers = true
        } else if (forceNoCorrection && targetTab == SearchTab.Song) {
            disableSongCorrection = true
            songCorrectedQuery = ""
            songResults = emptyList()
            songVersionsByMid = emptyMap()
            expandedVersionMids = emptySet()
            loadedTabs = loadedTabs - SearchTab.Song
        }

        currentTab = targetTab
        if (targetTab in loadedTabs) return

        searchJobs[targetTab]?.cancel()
        loadMoreJobs[targetTab]?.cancel()
        searchJobs[targetTab] =
            scope.launch {
                isLoading = true
                hasSearched = true
                try {
                    when (targetTab) {
                        SearchTab.Song -> {
                            songPage = 1
                            val pageResult =
                                withContext(Dispatchers.IO) {
                                    apiService.searchSongsDetailed(
                                        query = trimmed,
                                        page = 1,
                                        pageSize = 30,
                                        disableCorrection = disableSongCorrection,
                                    )
                                }
                            if (activeQuery != trimmed) return@launch
                            songResults = pageResult.items.map { it.song }.distinctBy { it.songMid }
                            songVersionsByMid =
                                pageResult.items
                                    .filter { it.otherVersions.isNotEmpty() }
                                    .associate { it.song.songMid to it.otherVersions }
                            songCorrectedQuery = if (disableSongCorrection) "" else pageResult.correctedQuery
                            hasMoreSongs = pageResult.hasMore && songResults.isNotEmpty()
                        }

                        SearchTab.Lyric -> {
                            lyricPage = 1
                            val pageResult =
                                withContext(Dispatchers.IO) {
                                    apiService.searchLyrics(trimmed, page = 1, pageSize = 30)
                                }
                            if (activeQuery != trimmed) return@launch
                            lyricResults = pageResult.items.distinctBy { it.song.songMid }
                            hasMoreLyrics = pageResult.hasMore && lyricResults.isNotEmpty()
                        }

                        SearchTab.Playlist -> {
                            playlistPage = 1
                            val list =
                                withContext(Dispatchers.IO) {
                                    apiService.searchPlaylists(trimmed, page = 1, pageSize = 30)
                                }
                            if (activeQuery != trimmed) return@launch
                            playlistResults = list.distinctBy { it.dirId }
                            hasMorePlaylists = list.size >= 30
                        }

                        SearchTab.Album -> {
                            albumPage = 1
                            val list =
                                withContext(Dispatchers.IO) {
                                    apiService.searchAlbums(trimmed, page = 1, pageSize = 30)
                                }
                            if (activeQuery != trimmed) return@launch
                            albumResults = list.distinctBy { it.mid.ifBlank { it.id.toString() } }
                            hasMoreAlbums = list.size >= 30
                        }

                        SearchTab.Artist -> {
                            artistPage = 1
                            val list =
                                withContext(Dispatchers.IO) {
                                    apiService.searchArtists(trimmed, page = 1, pageSize = 30)
                                }
                            if (activeQuery != trimmed) return@launch
                            artistResults = list.distinctBy { it.mid.ifBlank { it.id.toString() } }
                            hasMoreArtists = list.size >= 30
                        }

                        SearchTab.User -> {
                            userPage = 1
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
                                if (activeQuery != trimmed) return@launch
                                val (userPls, publicPl, users) = outcome
                                if (userPls.isNotEmpty()) {
                                    val uinStr = numeric.id.toString()
                                    preloadedUserPlaylists[uinStr] = userPls
                                    userResults =
                                        listOf(
                                            UserSummary(
                                                name = "QQ $uinStr",
                                                uin = uinStr,
                                                avatarUrl = userPls.firstOrNull { it.picUrl.isNotBlank() }?.thumbnailPicUrl.orEmpty(),
                                                playlistCount = userPls.size,
                                            ),
                                        )
                                    hasMoreUsers = false
                                } else if (publicPl != null) {
                                    navController.navigateToPlaylist(publicPl)
                                    userResults = emptyList()
                                    hasMoreUsers = false
                                } else {
                                    userResults = users
                                    hasMoreUsers = users.size >= 30
                                }
                            } else {
                                val list =
                                    withContext(Dispatchers.IO) {
                                        apiService.searchUsers(trimmed, page = 1, pageSize = 30)
                                    }
                                if (activeQuery != trimmed) return@launch
                                userResults = list
                                hasMoreUsers = list.size >= 30
                            }
                        }
                    }
                    if (activeQuery == trimmed) {
                        loadedTabs = loadedTabs + targetTab
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SearchScreen", "Search failed for query: $trimmed, tab: $targetTab", e)
                } finally {
                    if (activeQuery == trimmed || searchJobs[targetTab] == kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]) {
                        isLoading = false
                    }
                }
            }
    }

    val searchQueuePaginationSource =
        remember(activeQuery, searchState, apiService) {
            if (activeQuery.isNotBlank()) {
                SearchSongPaginationSource(
                    searchState = searchState,
                    apiService = apiService,
                    targetQuery = activeQuery,
                )
            } else {
                null
            }
        }

    fun loadMoreSongs() {
        if (isLoadingMoreSongs || !hasMoreSongs || isLoading || activeQuery.isBlank()) return
        scope.launch {
            searchQueuePaginationSource?.loadMore()
        }
    }

    fun loadMoreLyrics() {
        val targetQuery = activeQuery
        if (isLoadingMoreLyrics || !hasMoreLyrics || isLoading || targetQuery.isBlank()) return
        loadMoreJobs[SearchTab.Lyric]?.cancel()
        loadMoreJobs[SearchTab.Lyric] =
            scope.launch {
                isLoadingMoreLyrics = true
                try {
                    val nextPage = lyricPage + 1
                    val pageResult =
                        withContext(Dispatchers.IO) {
                            try {
                                apiService.searchLyrics(targetQuery, page = nextPage, pageSize = 30)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("SearchScreen", "Failed to load more lyrics for query: $targetQuery, page: $nextPage", e)
                                null
                            }
                        }
                    if (activeQuery != targetQuery) return@launch
                    val nextItems = pageResult?.items.orEmpty()
                    if (nextItems.isEmpty()) {
                        hasMoreLyrics = false
                    } else {
                        val existingMids = lyricResults.map { it.song.songMid }.toSet()
                        val newUnique = nextItems.filter { it.song.songMid !in existingMids }.distinctBy { it.song.songMid }
                        if (newUnique.isEmpty() || pageResult?.hasMore == false) {
                            hasMoreLyrics = false
                        }
                        lyricResults = lyricResults + newUnique
                        lyricPage = nextPage
                    }
                } finally {
                    isLoadingMoreLyrics = false
                }
            }
    }

    fun loadMorePlaylists() {
        val targetQuery = activeQuery
        if (isLoadingMorePlaylists || !hasMorePlaylists || isLoading || targetQuery.isBlank()) return
        loadMoreJobs[SearchTab.Playlist]?.cancel()
        loadMoreJobs[SearchTab.Playlist] =
            scope.launch {
                isLoadingMorePlaylists = true
                try {
                    val nextPage = playlistPage + 1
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
                    if (activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        hasMorePlaylists = false
                    } else {
                        val existingIds = playlistResults.map { it.dirId }.toSet()
                        val newUnique = nextList.filter { it.dirId !in existingIds }.distinctBy { it.dirId }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            hasMorePlaylists = false
                        }
                        playlistResults = playlistResults + newUnique
                        playlistPage = nextPage
                    }
                } finally {
                    isLoadingMorePlaylists = false
                }
            }
    }

    fun loadMoreAlbums() {
        val targetQuery = activeQuery
        if (isLoadingMoreAlbums || !hasMoreAlbums || isLoading || targetQuery.isBlank()) return
        loadMoreJobs[SearchTab.Album]?.cancel()
        loadMoreJobs[SearchTab.Album] =
            scope.launch {
                isLoadingMoreAlbums = true
                try {
                    val nextPage = albumPage + 1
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
                    if (activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        hasMoreAlbums = false
                    } else {
                        val existingMids = albumResults.map { it.mid.ifBlank { it.id.toString() } }.toSet()
                        val newUnique =
                            nextList
                                .filter { it.mid.ifBlank { it.id.toString() } !in existingMids }
                                .distinctBy { it.mid.ifBlank { it.id.toString() } }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            hasMoreAlbums = false
                        }
                        albumResults = albumResults + newUnique
                        albumPage = nextPage
                    }
                } finally {
                    isLoadingMoreAlbums = false
                }
            }
    }

    fun loadMoreArtists() {
        val targetQuery = activeQuery
        if (isLoadingMoreArtists || !hasMoreArtists || isLoading || targetQuery.isBlank()) return
        loadMoreJobs[SearchTab.Artist]?.cancel()
        loadMoreJobs[SearchTab.Artist] =
            scope.launch {
                isLoadingMoreArtists = true
                try {
                    val nextPage = artistPage + 1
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
                    if (activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        hasMoreArtists = false
                    } else {
                        val existingMids = artistResults.map { it.mid.ifBlank { it.id.toString() } }.toSet()
                        val newUnique =
                            nextList
                                .filter { it.mid.ifBlank { it.id.toString() } !in existingMids }
                                .distinctBy { it.mid.ifBlank { it.id.toString() } }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            hasMoreArtists = false
                        }
                        artistResults = artistResults + newUnique
                        artistPage = nextPage
                    }
                } finally {
                    isLoadingMoreArtists = false
                }
            }
    }

    fun loadMoreUsers() {
        val targetQuery = activeQuery
        if (isLoadingMoreUsers || !hasMoreUsers || isLoading || targetQuery.isBlank()) return
        if (QqMusicLinkParser.parse(targetQuery) is QqMusicLinkParser.ParsedInput.NumericId) {
            hasMoreUsers = false
            return
        }
        loadMoreJobs[SearchTab.User]?.cancel()
        loadMoreJobs[SearchTab.User] =
            scope.launch {
                isLoadingMoreUsers = true
                try {
                    val nextPage = userPage + 1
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
                    if (activeQuery != targetQuery) return@launch
                    if (nextList.isEmpty()) {
                        hasMoreUsers = false
                    } else {
                        val existingKeys = userResults.map { it.encryptUin.ifBlank { it.uin.ifBlank { it.name } } }.toSet()
                        val newUnique = nextList.filter { it.encryptUin.ifBlank { it.uin.ifBlank { it.name } } !in existingKeys }
                        if (newUnique.isEmpty() || nextList.size < 30) {
                            hasMoreUsers = false
                        }
                        userResults = userResults + newUnique
                        userPage = nextPage
                    }
                } finally {
                    isLoadingMoreUsers = false
                }
            }
    }

    LaunchedEffect(songListState, hasMoreSongs, isLoadingMoreSongs, isLoading) {
        snapshotFlow {
            val layoutInfo = songListState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - 4
        }.collect { shouldLoadMore ->
            if (shouldLoadMore && hasMoreSongs && !isLoadingMoreSongs && !isLoading && activeQuery.isNotBlank()) {
                loadMoreSongs()
            }
        }
    }

    LaunchedEffect(lyricListState, hasMoreLyrics, isLoadingMoreLyrics, isLoading) {
        snapshotFlow {
            val layoutInfo = lyricListState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - 4
        }.collect { shouldLoadMore ->
            if (shouldLoadMore && hasMoreLyrics && !isLoadingMoreLyrics && !isLoading && activeQuery.isNotBlank()) {
                loadMoreLyrics()
            }
        }
    }

    LaunchedEffect(playlistListState, hasMorePlaylists, isLoadingMorePlaylists, isLoading) {
        snapshotFlow {
            val layoutInfo = playlistListState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - 4
        }.collect { shouldLoadMore ->
            if (shouldLoadMore && hasMorePlaylists && !isLoadingMorePlaylists && !isLoading && activeQuery.isNotBlank()) {
                loadMorePlaylists()
            }
        }
    }

    LaunchedEffect(albumListState, hasMoreAlbums, isLoadingMoreAlbums, isLoading) {
        snapshotFlow {
            val layoutInfo = albumListState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - 4
        }.collect { shouldLoadMore ->
            if (shouldLoadMore && hasMoreAlbums && !isLoadingMoreAlbums && !isLoading && activeQuery.isNotBlank()) {
                loadMoreAlbums()
            }
        }
    }

    LaunchedEffect(artistListState, hasMoreArtists, isLoadingMoreArtists, isLoading) {
        snapshotFlow {
            val layoutInfo = artistListState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - 4
        }.collect { shouldLoadMore ->
            if (shouldLoadMore && hasMoreArtists && !isLoadingMoreArtists && !isLoading && activeQuery.isNotBlank()) {
                loadMoreArtists()
            }
        }
    }

    LaunchedEffect(userListState, hasMoreUsers, isLoadingMoreUsers, isLoading) {
        snapshotFlow {
            val layoutInfo = userListState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - 4
        }.collect { shouldLoadMore ->
            if (shouldLoadMore && hasMoreUsers && !isLoadingMoreUsers && !isLoading && activeQuery.isNotBlank()) {
                loadMoreUsers()
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border =
                        BorderStroke(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        ),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onBack != null) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "返回",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.width(10.dp))
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "搜索",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        BasicTextField(
                            state = searchState.queryState,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .padding(horizontal = 6.dp)
                                    .focusRequester(focusRequester),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle =
                                MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            onKeyboardAction = {
                                executeSearch(searchState.queryState.text.toString(), currentTab)
                            },
                            decorator = { innerTextField ->
                                if (searchState.queryState.text.isEmpty()) {
                                    Text(
                                        text = "搜索歌曲、歌手或专辑...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                    )
                                }
                                innerTextField()
                            },
                        )

                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    searchState.clearSearch()
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = "清除",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                    }
                }
            }

            if (searchState.showSuggestions && !searchState.smartBoxResult.isEmpty) {
                SearchSuggestionsList(
                    smartBoxResult = searchState.smartBoxResult,
                    query = query,
                    bottomPadding = contentPadding.calculateBottomPadding(),
                    onSelectDirectItem = { item ->
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        searchState.showSuggestions = false
                        when {
                            item.type == SmartBoxDirectType.SINGER && item.mid.isNotBlank() -> {
                                navController.navigateToArtist(item.mid, item.title)
                            }

                            item.type == SmartBoxDirectType.ALBUM && item.mid.isNotBlank() -> {
                                navController.navigateToAlbum(item.mid, item.title)
                            }

                            item.type == SmartBoxDirectType.SONG && item.mid.isNotBlank() -> {
                                scope.launch {
                                    val song =
                                        withContext(Dispatchers.IO) {
                                            apiService.getSongDetail(item.mid)
                                        }
                                    if (song != null) {
                                        PlaybackManager.setPlaylist(listOf(song), startIndex = 0)
                                    } else {
                                        searchState.queryState.setTextAndPlaceCursorAtEnd(item.title)
                                        executeSearch(item.title, SearchTab.Song)
                                    }
                                }
                            }

                            else -> {
                                searchState.queryState.setTextAndPlaceCursorAtEnd(item.title)
                                executeSearch(item.title, currentTab)
                            }
                        }
                    },
                    onSelectSuggestion = { suggestion ->
                        searchState.queryState.setTextAndPlaceCursorAtEnd(suggestion)
                        executeSearch(suggestion, currentTab)
                    },
                )
            } else if (!hasSearched) {
                SearchHistoryPanel(
                    historyKeywords = historyKeywords,
                    onClearHistory = {
                        SearchKeywordHistoryManager.clearKeywords()
                        historyKeywords = emptyList()
                    },
                    onSelectKeyword = { keyword ->
                        searchState.queryState.setTextAndPlaceCursorAtEnd(keyword)
                        executeSearch(keyword, SearchTab.Song)
                    },
                    modifier = Modifier.weight(1f),
                )
            } else {
                val pagerState =
                    rememberPagerState(
                        initialPage = currentTab.ordinal,
                        pageCount = { SearchTab.entries.size },
                    )

                LaunchedEffect(pagerState.settledPage, activeQuery) {
                    val settledTab = SearchTab.entries[pagerState.settledPage]
                    currentTab = settledTab
                    if (activeQuery.isNotBlank() && settledTab !in loadedTabs && searchJobs[settledTab]?.isActive != true) {
                        executeSearch(activeQuery, settledTab)
                    }
                }

                LaunchedEffect(currentTab) {
                    if (pagerState.currentPage != currentTab.ordinal) {
                        pagerState.animateScrollToPage(currentTab.ordinal)
                    }
                }

                // 搜索结果顶部 Tab 选择栏（类似主页 FilterChip）
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchTab.entries.forEach { tab ->
                        FilterChip(
                            selected = pagerState.currentPage == tab.ordinal,
                            onClick = {
                                scope.launch {
                                    pagerState.animateScrollToPage(tab.ordinal)
                                }
                            },
                            label = { Text(tab.title, maxLines = 1) },
                            shape = RoundedCornerShape(8.dp),
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                        )
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                ) { page ->
                    val tab = SearchTab.entries[page]
                    if ((isLoading && currentTab == tab) || (activeQuery.isNotBlank() && tab !in loadedTabs)) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    } else {
                        when (tab) {
                            SearchTab.Song -> {
                                if (songResults.isEmpty()) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "未找到相关歌曲",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                } else {
                                    CommonSongList(
                                        songs = songResults,
                                        modifier = Modifier.fillMaxSize(),
                                        state = songListState,
                                        paginationSource = searchQueuePaginationSource,
                                        contentPadding =
                                            PaddingValues(
                                                top = 4.dp,
                                                bottom = contentPadding.calculateBottomPadding() + 16.dp,
                                            ),
                                        headerItems = {
                                            if (songCorrectedQuery.isNotBlank() &&
                                                !songCorrectedQuery.equals(activeQuery, ignoreCase = true) &&
                                                !disableSongCorrection
                                            ) {
                                                item(key = "search_correction_banner") {
                                                    SearchCorrectionBanner(
                                                        correctedQuery = songCorrectedQuery,
                                                        onSearchOriginal = {
                                                            executeSearch(
                                                                targetKeyword = activeQuery,
                                                                targetTab = SearchTab.Song,
                                                                forceNoCorrection = true,
                                                            )
                                                        },
                                                    )
                                                }
                                            }
                                            item(key = "search_results_header") {
                                                Row(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 16.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    val hintSuffix = if (hasMoreSongs) " · 下滑加载更多" else ""
                                                    Text(
                                                        text = "共找到 ${songResults.size} 首歌曲$hintSuffix",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        },
                                        itemExtraContent = { song, onOpenMore ->
                                            val otherVersions = songVersionsByMid[song.songMid].orEmpty()
                                            if (otherVersions.isNotEmpty()) {
                                                val isExpanded = song.songMid in expandedVersionMids
                                                SearchSongVersionsBlock(
                                                    otherVersions = otherVersions,
                                                    expanded = isExpanded,
                                                    onToggleExpand = {
                                                        expandedVersionMids =
                                                            if (isExpanded) {
                                                                expandedVersionMids - song.songMid
                                                            } else {
                                                                expandedVersionMids + song.songMid
                                                            }
                                                    },
                                                    onPlayVersion = { versionSong ->
                                                        PlaybackManager.playSong(versionSong)
                                                        onOpenPlayer()
                                                    },
                                                    onMoreVersion = onOpenMore,
                                                )
                                            }
                                        },
                                        footerItems = {
                                            if (isLoadingMoreSongs) {
                                                item(key = "song_load_more_indicator") {
                                                    Box(
                                                        modifier =
                                                            Modifier
                                                                .fillMaxWidth()
                                                                .padding(vertical = 16.dp),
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

                            SearchTab.Lyric -> {
                                SearchLyricResults(
                                    items = lyricResults,
                                    listState = lyricListState,
                                    hasMore = hasMoreLyrics,
                                    isLoadingMore = isLoadingMoreLyrics,
                                    bottomPadding = contentPadding.calculateBottomPadding(),
                                    onSongClick = { songs, index ->
                                        PlaybackManager.setPlaylist(songs, startIndex = index)
                                        onOpenPlayer()
                                    },
                                )
                            }

                            SearchTab.Playlist -> {
                                SearchPlaylistResults(
                                    playlists = playlistResults,
                                    listState = playlistListState,
                                    hasMore = hasMorePlaylists,
                                    isLoadingMore = isLoadingMorePlaylists,
                                    bottomPadding = contentPadding.calculateBottomPadding(),
                                    onPlaylistClick = { navController.navigateToPlaylist(it) },
                                    onPlaylistAction = { selectedPlaylistForAction = it },
                                )
                            }

                            SearchTab.Album -> {
                                SearchAlbumResults(
                                    albums = albumResults,
                                    listState = albumListState,
                                    hasMore = hasMoreAlbums,
                                    isLoadingMore = isLoadingMoreAlbums,
                                    bottomPadding = contentPadding.calculateBottomPadding(),
                                    onAlbumClick = { navController.navigateToAlbum(it.mid, it.name) },
                                    onAlbumAction = { selectedAlbumForAction = it },
                                )
                            }

                            SearchTab.Artist -> {
                                SearchArtistResults(
                                    artists = artistResults,
                                    listState = artistListState,
                                    hasMore = hasMoreArtists,
                                    isLoadingMore = isLoadingMoreArtists,
                                    bottomPadding = contentPadding.calculateBottomPadding(),
                                    onArtistClick = { navController.navigateToArtist(it.mid, it.name) },
                                    onArtistAction = { selectedArtistForAction = it },
                                )
                            }

                            SearchTab.User -> {
                                SearchUserResults(
                                    users = userResults,
                                    listState = userListState,
                                    hasMore = hasMoreUsers,
                                    isLoadingMore = isLoadingMoreUsers,
                                    bottomPadding = contentPadding.calculateBottomPadding(),
                                    onUserClick = { openUserPlaylistsSheet(it) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showUserPlaylistsSheet) {
            UserPlaylistsBottomSheet(
                title = userSheetTitle,
                isLoading = isLoadingUserSheet,
                playlists = userSheetPlaylists,
                onSelectPlaylist = { pl ->
                    showUserPlaylistsSheet = false
                    navController.navigateToPlaylist(pl)
                },
                onDismissRequest = { showUserPlaylistsSheet = false },
            )
        }

        selectedPlaylistForAction?.let { playlist ->
            val isFavorited =
                libraryData.playlists.any {
                    (playlist.tid > 0L && it.tid == playlist.tid) ||
                        (playlist.dirId > 0L && it.dirId == playlist.dirId)
                }
            val shareText =
                buildString {
                    append(playlist.name)
                    if (playlist.tid > 0L && !playlist.isPrivate) {
                        append("\nhttps://i.y.qq.com/n2/m/share/details/taoge.html?id=${playlist.tid}")
                    }
                }
            SearchMediaActionBottomSheet(
                coverUrl = playlist.thumbnailPicUrl,
                title = playlist.name,
                subtitle = "${playlist.songCount} 首歌曲",
                coverShape = RoundedCornerShape(8.dp),
                shareText = shareText,
                primaryActionLabel = if (isFavorited) "取消收藏歌单" else "收藏歌单",
                primaryActionIcon = if (isFavorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                isPrimaryDestructive = isFavorited,
                onPrimaryAction = {
                    if (!UserSession.isLoggedIn) {
                        Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
                    } else {
                        val newFav = !isFavorited
                        UserLibraryCacheManager.onPlaylistFavoriteToggled(playlist, newFav)
                        Toast.makeText(context, if (newFav) "已收藏歌单" else "已取消收藏歌单", Toast.LENGTH_SHORT).show()
                    }
                    selectedPlaylistForAction = null
                },
                onDismissRequest = { selectedPlaylistForAction = null },
            )
        }

        selectedAlbumForAction?.let { album ->
            val isFavorited =
                libraryData.favoriteAlbums.any {
                    (album.mid.isNotBlank() && it.mid == album.mid) ||
                        (album.id > 0L && it.id == album.id)
                }
            val shareText =
                buildString {
                    append(album.name)
                    if (album.mid.isNotBlank()) {
                        append("\nhttps://y.qq.com/n/ryqq/albumDetail/${album.mid}")
                    }
                }
            val subtitle =
                buildString {
                    if (album.artist.isNotBlank()) append(album.artist)
                    if (album.songCount > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("${album.songCount} 首")
                    }
                }.ifBlank { "专辑" }
            SearchMediaActionBottomSheet(
                coverUrl = album.coverUrl,
                title = album.name,
                subtitle = subtitle,
                coverShape = RoundedCornerShape(8.dp),
                shareText = shareText,
                primaryActionLabel = if (isFavorited) "取消收藏专辑" else "收藏专辑",
                primaryActionIcon = if (isFavorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                isPrimaryDestructive = isFavorited,
                onPrimaryAction = {
                    if (!UserSession.isLoggedIn) {
                        Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
                    } else {
                        val newFav = !isFavorited
                        UserLibraryCacheManager.onAlbumFavoriteToggled(album, newFav)
                        Toast.makeText(context, if (newFav) "已收藏专辑" else "已取消收藏专辑", Toast.LENGTH_SHORT).show()
                    }
                    selectedAlbumForAction = null
                },
                onDismissRequest = { selectedAlbumForAction = null },
            )
        }

        selectedArtistForAction?.let { artist ->
            val isFollowed = artist.mid.isNotBlank() && followedArtistMids.contains(artist.mid)
            val shareText =
                buildString {
                    append(artist.name)
                    if (artist.mid.isNotBlank()) {
                        append("\nhttps://y.qq.com/n/ryqq/singer/${artist.mid}")
                    }
                }
            val subtitle =
                buildString {
                    if (artist.songCount > 0) append("${artist.songCount} 首歌")
                    if (artist.albumCount > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("${artist.albumCount} 张专辑")
                    }
                }.ifBlank { "歌手" }
            SearchMediaActionBottomSheet(
                coverUrl = artist.avatarUrl,
                title = artist.name,
                subtitle = subtitle,
                coverShape = CircleShape,
                shareText = shareText,
                primaryActionLabel = if (isFollowed) "取消关注" else "关注歌手",
                primaryActionIcon = if (isFollowed) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                isPrimaryDestructive = isFollowed,
                onPrimaryAction = {
                    if (!UserSession.isLoggedIn) {
                        Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
                    } else if (artist.mid.isNotBlank()) {
                        val newFollow = FavoriteArtistsManager.toggleFollow(artist.mid)
                        Toast.makeText(context, if (newFollow) "已关注歌手" else "已取消关注", Toast.LENGTH_SHORT).show()
                    }
                    selectedArtistForAction = null
                },
                onDismissRequest = { selectedArtistForAction = null },
            )
        }
    }
}
