package org.melodist.mobile.origin

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.tencent.qqmusic.third.api.contract.IQQMusicApiCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.melodist.api.MusicApiService
import org.melodist.api.search
import org.melodist.data.DailyRecommendCacheManager
import org.melodist.data.LocalMusicManager
import org.melodist.data.UserLibraryCacheManager
import org.melodist.data.download.DownloadManager
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager

/**
 * OriginOS 跨进程歌单、歌曲列表、语音播放与搜索命令处理器。
 */
internal class QQMusicLibrarySearchHandler(
    private val context: Context,
    private val scope: CoroutineScope,
    private val apiService: MusicApiService,
    private val runOnMain: (() -> Unit) -> Unit,
) {
    @Volatile
    var lastSearchResults: List<Song> = emptyList()
        private set

    @Volatile
    var lastFetchedSongList: List<Song> = emptyList()
        private set

    fun handleGetFolderList(params: Bundle?): Bundle {
        val folderType = params?.getInt("folderType", 0) ?: 0
        val favSongs = UserLibraryCacheManager.favoriteSongsFlow.value
        val localSongs =
            (DownloadManager.completedTasks.value.map { it.song } + LocalMusicManager.getScannedSongs())
                .distinctBy { it.songMid.ifBlank { it.songId.toString() } }
        val dailySongs = DailyRecommendCacheManager.recommendFlow.value.songs

        val array = JSONArray()
        when (folderType) {
            0 -> {
                array.put(
                    QQMusicDataConverter.buildFolderJson(
                        id = "fav_folder_101",
                        title = "我喜欢",
                        subTitle = "${favSongs.size}首",
                        type = 1,
                        picUrl = favSongs.firstOrNull()?.let { QQMusicDataConverter.resolveCoverUri(context, it) } ?: "",
                        isSongFolder = true,
                    ),
                )
                array.put(
                    QQMusicDataConverter.buildFolderJson(
                        id = "local_100",
                        title = "本地音乐",
                        subTitle = "${localSongs.size}首",
                        type = 100,
                        picUrl = localSongs.firstOrNull()?.let { QQMusicDataConverter.resolveCoverUri(context, it) } ?: "",
                        isSongFolder = true,
                    ),
                )
                array.put(
                    QQMusicDataConverter.buildFolderJson(
                        id = "recommend_103",
                        title = "每日推荐",
                        subTitle = "${if (dailySongs.isNotEmpty()) dailySongs.size else 30}首",
                        type = 3,
                        picUrl = dailySongs.firstOrNull()?.let { QQMusicDataConverter.resolveCoverUri(context, it) } ?: "",
                        isSongFolder = true,
                    ),
                )
            }

            1 -> {
                array.put(
                    QQMusicDataConverter.buildFolderJson(
                        id = "fav_folder_101",
                        title = "我喜欢",
                        subTitle = "${favSongs.size}首",
                        type = 1,
                        picUrl = favSongs.firstOrNull()?.let { QQMusicDataConverter.resolveCoverUri(context, it) } ?: "",
                        isSongFolder = true,
                    ),
                )
            }

            3 -> {
                array.put(
                    QQMusicDataConverter.buildFolderJson(
                        id = "recommend_103",
                        title = "每日推荐",
                        subTitle = "${if (dailySongs.isNotEmpty()) dailySongs.size else 30}首",
                        type = 3,
                        picUrl = dailySongs.firstOrNull()?.let { QQMusicDataConverter.resolveCoverUri(context, it) } ?: "",
                        isSongFolder = true,
                    ),
                )
            }

            100 -> {
                array.put(
                    QQMusicDataConverter.buildFolderJson(
                        id = "local_100",
                        title = "本地音乐",
                        subTitle = "${localSongs.size}首",
                        type = 100,
                        picUrl = localSongs.firstOrNull()?.let { QQMusicDataConverter.resolveCoverUri(context, it) } ?: "",
                        isSongFolder = true,
                    ),
                )
            }
        }

        return Bundle().apply {
            putInt("code", 0)
            putString("data", array.toString())
            putBoolean("hasMore", false)
        }
    }

    fun handleGetSongList(params: Bundle?): Bundle {
        val songs =
            resolveSongListFromMemory(params) ?: try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(2000L) {
                        loadSongListAsync(params)
                    }.orEmpty()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load song list synchronously", e)
                emptyList()
            }
        lastFetchedSongList = songs
        val page = params?.getInt("page", 0) ?: 0
        return buildBoundedSongListBundle(songs, page = page)
    }

    fun handleGetSongListAsync(
        params: Bundle?,
        callback: IQQMusicApiCallback,
    ) {
        val page = params?.getInt("page", 0) ?: 0
        val memorySongs = resolveSongListFromMemory(params)
        if (memorySongs != null) {
            lastFetchedSongList = memorySongs
            val result = buildBoundedSongListBundle(memorySongs, page = page)
            try {
                callback.onReturn(result)
            } catch (e: Exception) {
                Log.e(TAG, "Callback invocation failed for getSongList", e)
            }
            return
        }

        scope.launch(Dispatchers.IO) {
            val songs =
                try {
                    withTimeoutOrNull(3500L) {
                        loadSongListAsync(params)
                    }.orEmpty()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load song list asynchronously", e)
                    emptyList()
                }
            lastFetchedSongList = songs
            val result = buildBoundedSongListBundle(songs, page = page)
            try {
                callback.onReturn(result)
            } catch (e: Exception) {
                Log.e(TAG, "Callback invocation failed for getSongList", e)
            }
        }
    }

    fun handleVoicePlay(params: Bundle?) {
        val query =
            when {
                params?.containsKey("query") == true -> params.getString("query").orEmpty()
                params?.containsKey("keyword") == true -> params.getString("keyword").orEmpty()
                params?.containsKey("songName") == true -> params.getString("songName").orEmpty()
                params?.containsKey("song") == true -> params.getString("song").orEmpty()
                params?.containsKey("searchKey") == true -> params.getString("searchKey").orEmpty()
                params?.containsKey("key") == true -> params.getString("key").orEmpty()
                params?.containsKey("intent") == true -> params.getString("intent").orEmpty()
                else -> ""
            }.trim()

        Log.i(TAG, "handleVoicePlay query='$query'")
        if (query.isBlank()) {
            runOnMain { PlaybackManager.play() }
            return
        }

        val localSong =
            PlaybackManager.playlist.value.find { it.name.contains(query, ignoreCase = true) || it.singer.contains(query, ignoreCase = true) }
                ?: UserLibraryCacheManager.favoriteSongsFlow.value.find {
                    it.name.contains(query, ignoreCase = true) ||
                        it.singer.contains(query, ignoreCase = true)
                }
                ?: LocalMusicManager.getScannedSongs().find { it.name.contains(query, ignoreCase = true) || it.singer.contains(query, ignoreCase = true) }

        if (localSong != null) {
            runOnMain {
                PlaybackManager.playSong(localSong)
            }
            return
        }

        scope.launch {
            try {
                val results = apiService.search(query, page = 1, pageSize = 20)
                if (results.isNotEmpty()) {
                    runOnMain {
                        PlaybackManager.setPlaylist(results, startIndex = 0)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "handleVoicePlay search failed for query=$query", e)
            }
        }
    }

    fun handleSearchAsync(
        params: Bundle?,
        callback: IQQMusicApiCallback,
    ) {
        val query = extractSearchQuery(params)
        scope.launch(Dispatchers.IO) {
            try {
                val songs = performSongSearch(query)
                val result = buildSearchResultBundle(songs)
                callback.onReturn(result)
            } catch (e: Exception) {
                Log.e(TAG, "Search async failed for query=$query", e)
                val result =
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", "[]")
                        putInt("count", 0)
                        putBoolean("hasMore", false)
                    }
                try {
                    callback.onReturn(result)
                } catch (ce: Exception) {
                    Log.e(TAG, "Callback invocation failed", ce)
                }
            }
        }
    }

    fun handleSearchSync(params: Bundle?): Bundle {
        val query = extractSearchQuery(params)
        val songs =
            try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(2500L) {
                        performSongSearch(query, onlineTimeoutMs = 2000L)
                    }.orEmpty()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Search sync failed for query=$query", e)
                emptyList()
            }
        return buildSearchResultBundle(songs)
    }

    private fun resolveSongListFromMemory(params: Bundle?): List<Song>? {
        val folderType = params?.getInt("folderType", -1) ?: -1
        val folderId = params?.getString("folderId") ?: ""
        return when {
            folderType == 1 || folderType == 101 || folderType == 201 ||
                folderId == "fav_folder_101" || folderId == "1" -> {
                UserLibraryCacheManager.favoriteSongsFlow.value
                    .takeIf { it.isNotEmpty() }
            }

            folderType == 100 || folderId == "100" || folderId == "local_100" -> {
                val downloaded = DownloadManager.completedTasks.value.map { it.song }
                val scanned = LocalMusicManager.getScannedSongs()
                (downloaded + scanned)
                    .distinctBy { it.songMid.ifBlank { it.songId.toString() } }
                    .takeIf { it.isNotEmpty() }
            }

            folderType == 3 || folderType == 103 || folderId == "recommend_103" || folderId == "3" -> {
                DailyRecommendCacheManager.recommendFlow.value.songs
                    .takeIf { it.isNotEmpty() }
            }

            else -> {
                PlaybackManager.playlist.value
            }
        }
    }

    private suspend fun loadSongListAsync(params: Bundle?): List<Song> {
        val folderType = params?.getInt("folderType", -1) ?: -1
        val folderId = params?.getString("folderId") ?: ""
        val appCtx = context.applicationContext
        return when {
            folderType == 1 || folderType == 101 || folderType == 201 ||
                folderId == "fav_folder_101" || folderId == "1" -> {
                UserLibraryCacheManager.init(appCtx)
                UserLibraryCacheManager.ensureFavoriteSongsLoadedFromDisk()
                val cached = UserLibraryCacheManager.favoriteSongsFlow.value
                if (cached.isNotEmpty()) {
                    cached
                } else {
                    UserLibraryCacheManager.loadFavoriteSongs(apiService)
                }
            }

            folderType == 100 || folderId == "100" || folderId == "local_100" -> {
                LocalMusicManager.init(appCtx)
                DownloadManager.init(appCtx)
                val downloaded = DownloadManager.completedTasks.value.map { it.song }
                val scanned = LocalMusicManager.getScannedSongs()
                (downloaded + scanned).distinctBy { it.songMid.ifBlank { it.songId.toString() } }
            }

            folderType == 3 || folderType == 103 || folderId == "recommend_103" || folderId == "3" -> {
                DailyRecommendCacheManager.init(appCtx)
                DailyRecommendCacheManager.ensureLoadedFromDisk()
                val cached = DailyRecommendCacheManager.recommendFlow.value.songs
                if (cached.isNotEmpty()) {
                    cached
                } else {
                    DailyRecommendCacheManager
                        .loadRecommendSongs(apiService)
                        .songs
                        .ifEmpty {
                            UserLibraryCacheManager.init(appCtx)
                            UserLibraryCacheManager.ensureFavoriteSongsLoadedFromDisk()
                            UserLibraryCacheManager.favoriteSongsFlow.value
                        }
                }
            }

            else -> {
                PlaybackManager.playlist.value
            }
        }
    }

    private suspend fun performSongSearch(
        query: String,
        onlineTimeoutMs: Long = 3500L,
    ): List<Song> {
        lastFetchedSongList = emptyList()
        if (query.isBlank()) {
            val fallback =
                PlaybackManager.playlist.value.ifEmpty {
                    UserLibraryCacheManager.favoriteSongsFlow.value
                }
            lastSearchResults = fallback
            return fallback
        }

        val localMatches =
            (
                PlaybackManager.playlist.value +
                    UserLibraryCacheManager.favoriteSongsFlow.value +
                    LocalMusicManager.getScannedSongs()
            ).filter { it.name.contains(query, ignoreCase = true) || it.singer.contains(query, ignoreCase = true) }
                .distinctBy { it.songMid.ifBlank { it.songId.toString() } }

        val onlineResults =
            try {
                withTimeoutOrNull(onlineTimeoutMs) {
                    apiService.search(query, page = 1, pageSize = 30)
                }.orEmpty()
            } catch (e: Exception) {
                Log.w(TAG, "Online search failed for query=$query", e)
                emptyList()
            }

        val combined =
            if (onlineResults.isNotEmpty()) {
                (onlineResults + localMatches)
                    .distinctBy { it.songMid.ifBlank { it.songId.toString() } }
                    .take(30)
            } else {
                localMatches.take(30)
            }
        lastSearchResults = combined
        return combined
    }

    private fun extractSearchQuery(params: Bundle?): String {
        if (params == null) return ""
        val keys = listOf("keyword", "search_key", "searchKey", "query", "songName", "song", "key", "content")
        for (key in keys) {
            val value = params.getString(key)
            if (!value.isNullOrBlank()) {
                return value.trim()
            }
        }
        return ""
    }

    private fun buildSearchResultBundle(songs: List<Song>): Bundle = buildBoundedSongListBundle(songs, page = 0, includeCount = true)

    fun buildBoundedSongListBundle(
        songs: List<Song>,
        page: Int = 0,
        includeCount: Boolean = false,
    ): Bundle {
        val safePage = page.coerceAtLeast(0)
        val startIndex = safePage * SONG_LIST_PAGE_SIZE
        val array = JSONArray()
        if (startIndex < songs.size) {
            var approxBytes = 2
            val endLimit = minOf(startIndex + SONG_LIST_PAGE_SIZE, songs.size)
            for (i in startIndex until endLimit) {
                val itemObj = QQMusicDataConverter.buildSongJsonObject(context, songs[i])
                val itemSize = itemObj.toString().toByteArray(Charsets.UTF_8).size + 1
                if (array.length() > 0 && approxBytes + itemSize > MAX_BINDER_SONG_LIST_BYTES) {
                    break
                }
                array.put(itemObj)
                approxBytes += itemSize
            }
        }
        val hasMore = array.length() > 0 && (startIndex + array.length()) < songs.size
        return Bundle().apply {
            putInt("code", 0)
            putString("data", array.toString())
            if (includeCount) {
                putInt("count", array.length())
            }
            putBoolean("hasMore", hasMore)
        }
    }

    companion object {
        private const val TAG = "MelodistQQMusicDispatcher"
        private const val SONG_LIST_PAGE_SIZE = 100
        private const val MAX_BINDER_SONG_LIST_BYTES = 256 * 1024
    }
}
