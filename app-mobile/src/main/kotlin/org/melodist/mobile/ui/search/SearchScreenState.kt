package org.melodist.mobile.ui.search

import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.search
import org.melodist.data.SearchKeywordHistoryManager
import org.melodist.model.Album
import org.melodist.model.Artist
import org.melodist.model.Playlist
import org.melodist.model.Song
import org.melodist.model.UserSummary
import org.melodist.playback.QueuePaginationSource

enum class SearchTab(
    val title: String,
) {
    Song("歌曲"),
    Playlist("歌单"),
    Album("专辑"),
    Artist("歌手"),
    User("用户"),
}

class SearchScreenState {
    val queryState = TextFieldState()
    var query by mutableStateOf("")
    var currentTab by mutableStateOf(SearchTab.Song)
    var historyKeywords by mutableStateOf(SearchKeywordHistoryManager.getKeywords())

    val songListState = LazyListState()
    val playlistListState = LazyListState()
    val albumListState = LazyListState()
    val artistListState = LazyListState()
    val userListState = LazyListState()

    var songResults by mutableStateOf<List<Song>>(emptyList())
    var playlistResults by mutableStateOf<List<Playlist>>(emptyList())
    var albumResults by mutableStateOf<List<Album>>(emptyList())
    var artistResults by mutableStateOf<List<Artist>>(emptyList())
    var userResults by mutableStateOf<List<UserSummary>>(emptyList())

    var songPage by mutableIntStateOf(1)
    var playlistPage by mutableIntStateOf(1)
    var albumPage by mutableIntStateOf(1)
    var artistPage by mutableIntStateOf(1)
    var userPage by mutableIntStateOf(1)

    var hasMoreSongs by mutableStateOf(true)
    var hasMorePlaylists by mutableStateOf(true)
    var hasMoreAlbums by mutableStateOf(true)
    var hasMoreArtists by mutableStateOf(true)
    var hasMoreUsers by mutableStateOf(true)

    var isLoadingMoreSongs by mutableStateOf(false)
    var isLoadingMorePlaylists by mutableStateOf(false)
    var isLoadingMoreAlbums by mutableStateOf(false)
    var isLoadingMoreArtists by mutableStateOf(false)
    var isLoadingMoreUsers by mutableStateOf(false)

    var activeQuery by mutableStateOf("")
    var loadedTabs by mutableStateOf<Set<SearchTab>>(emptySet())
    var isLoading by mutableStateOf(false)
    val preloadedUserPlaylists = mutableMapOf<String, List<Playlist>>()
    var hasSearched by mutableStateOf(false)
    var suggestions by mutableStateOf<List<String>>(emptyList())
    var showSuggestions by mutableStateOf(false)
    var focusAndSelectOnEntry by mutableStateOf(false)

    fun clearSearch() {
        query = ""
        queryState.clearText()
        hasSearched = false
        activeQuery = ""
        suggestions = emptyList()
        showSuggestions = false
        songResults = emptyList()
        playlistResults = emptyList()
        albumResults = emptyList()
        artistResults = emptyList()
        userResults = emptyList()
        loadedTabs = emptySet()
        songPage = 1
        playlistPage = 1
        albumPage = 1
        artistPage = 1
        userPage = 1
        hasMoreSongs = true
        hasMorePlaylists = true
        hasMoreAlbums = true
        hasMoreArtists = true
        hasMoreUsers = true
        isLoadingMoreSongs = false
        isLoadingMorePlaylists = false
        isLoadingMoreAlbums = false
        isLoadingMoreArtists = false
        isLoadingMoreUsers = false
    }

    fun reset() {
        clearSearch()
        currentTab = SearchTab.Song
    }
}

internal class SearchSongPaginationSource(
    private val searchState: SearchScreenState,
    private val apiService: MusicApiService,
    private val targetQuery: String,
) : QueuePaginationSource {
    override val hasMore: Boolean
        get() = searchState.hasMoreSongs && searchState.activeQuery == targetQuery

    override val isLoadingMore: Boolean
        get() = searchState.isLoadingMoreSongs

    override suspend fun loadMore(): List<Song> {
        if (searchState.isLoadingMoreSongs ||
            !searchState.hasMoreSongs ||
            searchState.isLoading ||
            targetQuery.isBlank() ||
            searchState.activeQuery != targetQuery
        ) {
            return emptyList()
        }
        searchState.isLoadingMoreSongs = true
        val nextPage = searchState.songPage + 1
        val nextList =
            withContext(Dispatchers.IO) {
                try {
                    apiService.search(targetQuery, page = nextPage, pageSize = 30)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SearchScreen", "Failed to load more songs for query: $targetQuery, page: $nextPage", e)
                    emptyList()
                }
            }
        val newUnique =
            if (nextList.isEmpty()) {
                searchState.hasMoreSongs = false
                emptyList()
            } else {
                val existingMids = searchState.songResults.map { it.songMid }.toSet()
                val filtered = nextList.filter { it.songMid !in existingMids }
                if (filtered.isEmpty() || nextList.size < 30) {
                    searchState.hasMoreSongs = false
                }
                filtered
            }
        if (newUnique.isNotEmpty()) {
            searchState.songResults = searchState.songResults + newUnique
            searchState.songPage = nextPage
        }
        searchState.isLoadingMoreSongs = false
        return newUnique
    }
}
