package org.melodist.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.addAlbumToFavorite
import org.melodist.api.collectPlaylist
import org.melodist.api.deletePlaylist
import org.melodist.api.getFavoriteAlbums
import org.melodist.api.getFavoriteSongCategories
import org.melodist.api.getFavoriteSongsDetail
import org.melodist.api.getPlaylistSongs
import org.melodist.api.getPlaylists
import org.melodist.api.removeAlbumFromFavorite
import org.melodist.model.Album
import org.melodist.model.FavoriteCategoryResult
import org.melodist.model.Playlist
import org.melodist.model.Song
import java.io.File

private const val FAVORITE_SONGS_CACHE_TTL_MS = 10 * 60 * 1000L

@Serializable
data class UserLibraryData(
    val playlists: List<Playlist> = emptyList(),
    val favoriteCount: Int = 0,
    val favoriteAlbums: List<Album> = emptyList(),
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

@Serializable
data class FavoriteSongsCache(
    val songs: List<Song> = emptyList(),
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

@Serializable
data class FavoriteCategoriesCache(
    val signature: String = "",
    val result: FavoriteCategoryResult = FavoriteCategoryResult(),
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

@Serializable
data class PlaylistSongsCache(
    val songs: List<Song> = emptyList(),
    val totalCount: Int = 0,
    val fetchTimestamp: Long = 0L,
    val accountUin: String = "",
)

object UserLibraryCacheManager {
    private const val TAG = "UserLibraryCache"
    private const val MAX_FAVORITE_PAGES = 200
    private const val CACHE_FILE_NAME = "user_library_cache.json"
    private const val FAV_SONGS_CACHE_FILE_NAME = "favorite_songs_cache.json"
    private const val FAV_CATEGORIES_CACHE_FILE_NAME = "favorite_categories_cache.json"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = org.melodist.model.MelodistJson.default

    private val _libraryFlow = MutableStateFlow(UserLibraryData())
    val libraryFlow: StateFlow<UserLibraryData> = _libraryFlow.asStateFlow()

    private val _isLoadingFlow = MutableStateFlow(false)
    val isLoadingFlow: StateFlow<Boolean> = _isLoadingFlow.asStateFlow()

    private val _favoriteSongsFlow = MutableStateFlow<List<Song>>(emptyList())
    val favoriteSongsFlow: StateFlow<List<Song>> = _favoriteSongsFlow.asStateFlow()

    private val _isFavSongsLoading = MutableStateFlow(false)
    val isFavSongsLoading: StateFlow<Boolean> = _isFavSongsLoading.asStateFlow()

    private val _favoriteCategoriesFlow = MutableStateFlow(FavoriteCategoryResult())
    val favoriteCategoriesFlow: StateFlow<FavoriteCategoryResult> = _favoriteCategoriesFlow.asStateFlow()

    private val _isFavCategoriesLoading = MutableStateFlow(false)
    val isFavCategoriesLoading: StateFlow<Boolean> = _isFavCategoriesLoading.asStateFlow()

    private val _eventFlow = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val eventFlow: SharedFlow<String> = _eventFlow.asSharedFlow()

    private var cacheFile: File? = null
    private var favSongsCacheFile: File? = null
    private var favCategoriesCacheFile: File? = null
    private var playlistCacheDir: File? = null
    private val playlistCacheMap = java.util.concurrent.ConcurrentHashMap<String, PlaylistSongsCache>()
    private val playlistMetadataMemoryCache = TimedLruCache<String, Playlist>(100, 24 * 60 * 60 * 1000L)
    private var isObservingUser = false
    private var periodicRefreshJob: Job? = null

    init {
        org.melodist.data.cache.MemoryCacheRegistry.register(
            "UserLibraryCacheManager.playlistCache",
            onClear = { playlistCacheMap.clear() },
        )
    }

    @Volatile
    private var favSongsDiskLoadJob: Job? = null
    private var favSongsCache = FavoriteSongsCache()
    private var favCategoriesCache = FavoriteCategoriesCache()

    private fun getCacheKey(
        dirId: Long,
        tid: Long,
    ): String = "${dirId}_$tid"

    /**
     * 初始化用户音乐库缓存管理器并加载持久化数据。
     *
     * @param context 应用上下文对象
     */
    fun init(context: Context) {
        if (cacheFile != null) return
        val appContext = context.applicationContext
        cacheFile = File(appContext.cacheDir, CACHE_FILE_NAME)
        favSongsCacheFile = File(appContext.cacheDir, FAV_SONGS_CACHE_FILE_NAME)
        favCategoriesCacheFile = File(appContext.cacheDir, FAV_CATEGORIES_CACHE_FILE_NAME)
        playlistCacheDir = File(appContext.cacheDir, "playlist_cache").apply { mkdirs() }
        loadFromDisk()
        favSongsDiskLoadJob = loadFavSongsFromDisk()
        loadFavCategoriesFromDisk()

        if (!isObservingUser) {
            isObservingUser = true
            scope.launch {
                var lastUin: String? = null
                UserSession.profileFlow.collect { profile ->
                    val currentUin = if (UserSession.isLoggedIn) profile.uin else ""
                    if (lastUin == null) {
                        lastUin = currentUin
                        return@collect
                    }
                    if (currentUin != lastUin) {
                        lastUin = currentUin
                        playlistCacheMap.clear()
                        playlistMetadataMemoryCache.clear()
                        playlistCacheDir?.deleteRecursively()
                        playlistCacheDir?.mkdirs()
                        if (currentUin.isBlank()) {
                            _libraryFlow.value = UserLibraryData()
                            _favoriteSongsFlow.value = emptyList()
                            _favoriteCategoriesFlow.value = FavoriteCategoryResult()
                            favSongsCache = FavoriteSongsCache()
                            favCategoriesCache = FavoriteCategoriesCache()
                            cacheFile?.delete()
                            favSongsCacheFile?.delete()
                            favCategoriesCacheFile?.delete()
                        } else {
                            _libraryFlow.value = UserLibraryData(accountUin = currentUin)
                            _favoriteSongsFlow.value = emptyList()
                            _favoriteCategoriesFlow.value = FavoriteCategoryResult()
                            favSongsCache = FavoriteSongsCache()
                            favCategoriesCache = FavoriteCategoriesCache()
                            cacheFile?.delete()
                            favSongsCacheFile?.delete()
                            favCategoriesCacheFile?.delete()
                            loadLibrary(MusicApiService.shared, forceRefresh = true)
                        }
                    }
                }
            }
        }
    }

    private fun loadFromDisk() {
        scope.launch {
            try {
                val file = cacheFile ?: return@launch
                if (file.exists() && file.length() > 0) {
                    val data = json.decodeFromString<UserLibraryData>(file.readText())
                    val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                    if (data.accountUin == currentUin) {
                        _libraryFlow.value = data
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to load user library cache from disk", e)
            }
        }
    }

    /**
     * 等待启动阶段的收藏歌曲磁盘缓存加载完成。
     */
    suspend fun ensureFavoriteSongsLoadedFromDisk() {
        favSongsDiskLoadJob?.join()
    }

    private fun loadFavSongsFromDisk(): Job =
        scope.launch {
            try {
                val file = favSongsCacheFile ?: return@launch
                if (file.exists() && file.length() > 0) {
                    val cache = json.decodeFromString<FavoriteSongsCache>(file.readText())
                    val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                    if (cache.accountUin == currentUin && cache.songs.isNotEmpty()) {
                        favSongsCache = cache
                        _favoriteSongsFlow.value = cache.songs
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to load favorite songs cache from disk", e)
            }
            startPeriodicRefresh()
        }

    private fun saveToDisk(data: UserLibraryData) {
        scope.launch {
            try {
                val file = cacheFile ?: return@launch
                JsonCacheFileHelper.writeTextAtomically(
                    file,
                    json.encodeToString(UserLibraryData.serializer(), data),
                    TAG,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Failed to save user library cache to disk", e)
            }
        }
    }

    private fun saveFavSongsToDisk(cache: FavoriteSongsCache) {
        scope.launch {
            try {
                val file = favSongsCacheFile ?: return@launch
                JsonCacheFileHelper.writeTextAtomically(
                    file,
                    json.encodeToString(FavoriteSongsCache.serializer(), cache),
                    TAG,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Failed to save favorite songs cache to disk", e)
            }
        }
    }

    /**
     * 检查指定 UIN 当前是否存在未过期的本地音乐库缓存。
     *
     * @param currentUin 用户唯一标识
     * @return 缓存有效且属于当前用户返回 true
     */
    fun hasValidCache(currentUin: String): Boolean {
        val data = _libraryFlow.value
        return data.accountUin == currentUin && (data.playlists.isNotEmpty() || data.favoriteCount > 0)
    }

    /**
     * 检查本地收藏歌曲缓存是否处于有效期内。
     *
     * @return 缓存存在且未过期返回 true
     */
    fun isFavoriteSongsCacheValid(): Boolean {
        val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else return false
        if (favSongsCache.accountUin != currentUin) return false
        if (favSongsCache.songs.isEmpty()) return false
        return System.currentTimeMillis() - favSongsCache.fetchTimestamp < FAVORITE_SONGS_CACHE_TTL_MS
    }

    /**
     * 加载用户收藏歌曲列表，支持本地缓存优先或从网络同步。
     *
     * @param apiService 音乐 API 客户端服务实例
     * @param forceRefresh 是否忽略本地有效缓存强制执行全量网络同步
     * @return 收藏歌曲列表；未登录时返回空列表
     */
    suspend fun loadFavoriteSongs(
        apiService: MusicApiService,
        forceRefresh: Boolean = false,
    ): List<Song> {
        if (!UserSession.isLoggedIn) return emptyList()
        val requestUin = UserSession.profile.uin
        if (!forceRefresh && isFavoriteSongsCacheValid()) return favSongsCache.songs

        return withContext(Dispatchers.IO) {
            _isFavSongsLoading.value = true
            try {
                val allSongs = mutableListOf<Song>()
                var page = 1
                var hasMore = true
                while (hasMore && page <= MAX_FAVORITE_PAGES) {
                    val result = apiService.getFavoriteSongsDetail(page = page, pageSize = 100)
                    if (result.songs.isEmpty()) break
                    allSongs.addAll(result.songs)
                    hasMore = result.hasMore
                    page++
                }
                if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) {
                    return@withContext emptyList()
                }
                val cache =
                    FavoriteSongsCache(
                        songs = allSongs,
                        fetchTimestamp = System.currentTimeMillis(),
                        accountUin = requestUin,
                    )
                favSongsCache = cache
                _favoriteSongsFlow.value = allSongs
                saveFavSongsToDisk(cache)
                allSongs
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to load favorite songs from network", e)
                favSongsCache.songs
            } finally {
                _isFavSongsLoading.value = false
            }
        }
    }

    private fun updateFavoriteCount(
        count: Int,
        uin: String,
    ) {
        val updated =
            _libraryFlow.value.copy(
                favoriteCount = count,
                accountUin = uin,
            )
        _libraryFlow.value = updated
        saveToDisk(updated)
    }

    /**
     * 第一页差分探测与同步 (Top-Page Diff Probe)
     * - 头部新增：仅将新收藏的歌曲追加合并到本地头部，0 后续网络开销
     * - 中间或末尾变动（外部大清理/取消收藏/重排）：触发异步全量拉取
     * - 无变动：仅更新时间戳
     */
    suspend fun probeAndSyncFavoritesFirstPage(apiService: MusicApiService): List<Song> {
        if (!UserSession.isLoggedIn) return emptyList()
        val requestUin = UserSession.profile.uin
        return withContext(Dispatchers.IO) {
            try {
                val firstPageResult = apiService.getFavoriteSongsDetail(page = 1, pageSize = 30)
                if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) {
                    return@withContext emptyList()
                }
                val remoteSongs = firstPageResult.songs
                val remoteTotal = firstPageResult.total
                val localSongs = favSongsCache.songs
                val currentUin = requestUin

                // Case 1: 本地为空但远端有数据 -> 触发全量拉取
                if (localSongs.isEmpty() && remoteSongs.isNotEmpty()) {
                    return@withContext loadFavoriteSongs(apiService, forceRefresh = true)
                }

                // Case 2: 远端为空但本地不为空 -> 说明用户在外部清空了全部喜欢
                if (remoteSongs.isEmpty() && localSongs.isNotEmpty()) {
                    val emptyCache = FavoriteSongsCache(emptyList(), System.currentTimeMillis(), currentUin)
                    favSongsCache = emptyCache
                    _favoriteSongsFlow.value = emptyList()
                    saveFavSongsToDisk(emptyCache)
                    updateFavoriteCount(0, currentUin)
                    return@withContext emptyList()
                }

                val localFirstMid = localSongs.firstOrNull()?.songMid
                val remoteFirstMid = remoteSongs.firstOrNull()?.songMid

                if (localFirstMid == remoteFirstMid) {
                    // 头部第一首相同，进一步比对前 30 首序列
                    val checkCount = minOf(remoteSongs.size, localSongs.size)
                    val isPrefixIdentical =
                        (0 until checkCount).all { i ->
                            remoteSongs[i].songMid == localSongs[i].songMid
                        }
                    if (isPrefixIdentical && (remoteTotal <= 0 || remoteTotal == localSongs.size)) {
                        // Case 3: 完全一致，无任何变更，仅更新时间戳
                        val updatedCache = favSongsCache.copy(fetchTimestamp = System.currentTimeMillis(), accountUin = currentUin)
                        favSongsCache = updatedCache
                        saveFavSongsToDisk(updatedCache)
                        return@withContext localSongs
                    } else {
                        return@withContext loadFavoriteSongs(apiService, forceRefresh = true)
                    }
                }

                // 头部第一首不同，检查是否为“头部新增”
                val localHeadIndexInRemote = remoteSongs.indexOfFirst { it.songMid == localFirstMid }
                if (localHeadIndexInRemote > 0) {
                    // 检查从 localHeadIndexInRemote 开始的连续子序列是否与本地头部吻合
                    val matchLength = minOf(remoteSongs.size - localHeadIndexInRemote, localSongs.size)
                    val isSubsequenceMatch =
                        (0 until matchLength).all { i ->
                            remoteSongs[localHeadIndexInRemote + i].songMid == localSongs[i].songMid
                        }
                    if (isSubsequenceMatch) {
                        // Case 4: 确认为头部新增了 N 首歌
                        val newSongs = remoteSongs.take(localHeadIndexInRemote)
                        val merged = newSongs + localSongs
                        val updatedCache =
                            FavoriteSongsCache(
                                songs = merged,
                                fetchTimestamp = System.currentTimeMillis(),
                                accountUin = currentUin,
                            )
                        favSongsCache = updatedCache
                        _favoriteSongsFlow.value = merged
                        saveFavSongsToDisk(updatedCache)
                        updateFavoriteCount(merged.size, currentUin)
                        return@withContext merged
                    }
                }

                // Case 5: 列表既非完全一致也非头部新增，说明外部发生重排或清理，执行异步全量更新
                loadFavoriteSongs(apiService, forceRefresh = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                favSongsCache.songs
            }
        }
    }

    /**
     * 响应歌曲收藏状态反转事件，同步更新内存缓存。
     *
     * @param song 发生变更的歌曲实体
     * @param isFavorited 变更后的收藏状态（true 为已收藏，false 为已取消收藏）
     */
    fun onFavoriteToggled(
        song: Song,
        isFavorited: Boolean,
    ) {
        // Optimistic local update
        val current = _favoriteSongsFlow.value.toMutableList()
        if (isFavorited) {
            if (current.none { it.songMid == song.songMid }) current.add(0, song)
        } else {
            current.removeAll { it.songMid == song.songMid }
        }
        _favoriteSongsFlow.value = current
        val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
        val updatedCache = favSongsCache.copy(songs = current, fetchTimestamp = System.currentTimeMillis(), accountUin = currentUin)
        favSongsCache = updatedCache
        saveFavSongsToDisk(updatedCache)
        updateFavoriteCount(current.size, currentUin)

        // 延迟 1.5 秒后主动拉取第 1 页进行服务端确认校验
        scope.launch {
            delay(1500)
            if (!UserSession.isLoggedIn) return@launch
            try {
                probeAndSyncFavoritesFirstPage(MusicApiService.shared)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("UserLibraryData", "Operation failed", e)
            }
        }
    }

    /**
     * 响应批量曲目加入歌单事件，增量更新本地歌单曲目缓存。
     *
     * @param dirId 歌单目录 ID
     * @param songs 批量新增曲目列表
     */
    fun onSongsAddedToPlaylist(
        dirId: Long,
        songs: List<Song>,
    ) {
        if (songs.isEmpty()) return
        val currentData = _libraryFlow.value
        val count = songs.size
        val firstCover = songs.firstOrNull()?.thumbnailCoverUrl.orEmpty()
        val updatedPlaylists =
            currentData.playlists.map { playlist ->
                if (playlist.dirId == dirId) {
                    playlist.copy(
                        songCount = playlist.songCount + count,
                        picUrl = playlist.picUrl.ifBlank { firstCover },
                    )
                } else {
                    playlist
                }
            }
        val isMyFav = dirId == 201L
        val updatedData =
            currentData.copy(
                playlists = updatedPlaylists,
                favoriteCount = if (isMyFav) currentData.favoriteCount + count else currentData.favoriteCount,
            )
        _libraryFlow.value = updatedData
        saveToDisk(updatedData)

        if (isMyFav) {
            val currentFavs = _favoriteSongsFlow.value.toMutableList()
            val existingMids = currentFavs.map { it.songMid }.toSet()
            val newSongs = songs.filter { !existingMids.contains(it.songMid) }
            if (newSongs.isNotEmpty()) {
                currentFavs.addAll(0, newSongs)
                _favoriteSongsFlow.value = currentFavs
            }
        } else {
            val tid = currentData.playlists.find { it.dirId == dirId }?.tid ?: 0L
            val cached = getCachedPlaylistSongs(dirId, tid)
            if (cached != null) {
                val existingMids = cached.map { it.songMid }.toSet()
                val newSongs = songs.filter { !existingMids.contains(it.songMid) }
                if (newSongs.isNotEmpty()) {
                    val merged = newSongs + cached
                    savePlaylistSongsCache(dirId, tid, merged, merged.size)
                }
            }
        }

        scope.launch {
            delay(1500)
            if (!UserSession.isLoggedIn) return@launch
            try {
                loadLibrary(MusicApiService.shared, forceRefresh = true)
                if (isMyFav) {
                    loadFavoriteSongs(MusicApiService.shared, forceRefresh = true)
                } else {
                    val tid =
                        _libraryFlow.value.playlists
                            .find { it.dirId == dirId }
                            ?.tid ?: 0L
                    loadPlaylistSongs(MusicApiService.shared, dirId, tid, forceRefresh = true)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("UserLibraryData", "Operation failed", e)
            }
        }
    }

    /**
     * 响应歌单批量移除歌曲事件，同步更新本地缓存与歌曲总数。
     *
     * @param dirId 歌单本地目录标识 ID
     * @param songs 被移除的歌曲实体列表
     */
    fun onSongsRemovedFromPlaylist(
        dirId: Long,
        songs: List<Song>,
    ) {
        if (songs.isEmpty()) return
        val currentData = _libraryFlow.value
        val count = songs.size
        val removedMids = songs.map { it.songMid }.toSet()
        val updatedPlaylists =
            currentData.playlists.map { playlist ->
                if (playlist.dirId == dirId) {
                    playlist.copy(
                        songCount = (playlist.songCount - count).coerceAtLeast(0),
                    )
                } else {
                    playlist
                }
            }
        val isMyFav = dirId == 201L
        val updatedData =
            currentData.copy(
                playlists = updatedPlaylists,
                favoriteCount = if (isMyFav) (currentData.favoriteCount - count).coerceAtLeast(0) else currentData.favoriteCount,
            )
        _libraryFlow.value = updatedData
        saveToDisk(updatedData)

        if (isMyFav) {
            val currentFavs = _favoriteSongsFlow.value.filter { !removedMids.contains(it.songMid) }
            _favoriteSongsFlow.value = currentFavs
        } else {
            val tid = currentData.playlists.find { it.dirId == dirId }?.tid ?: 0L
            val cached = getCachedPlaylistSongs(dirId, tid)
            if (cached != null) {
                val filtered = cached.filter { !removedMids.contains(it.songMid) }
                savePlaylistSongsCache(dirId, tid, filtered, filtered.size)
            }
        }

        scope.launch {
            delay(1500)
            if (!UserSession.isLoggedIn) return@launch
            try {
                loadLibrary(MusicApiService.shared, forceRefresh = true)
                if (isMyFav) {
                    loadFavoriteSongs(MusicApiService.shared, forceRefresh = true)
                } else {
                    val tid =
                        _libraryFlow.value.playlists
                            .find { it.dirId == dirId }
                            ?.tid ?: 0L
                    loadPlaylistSongs(MusicApiService.shared, dirId, tid, forceRefresh = true)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("UserLibraryData", "Operation failed", e)
            }
        }
    }

    /**
     * 响应专辑收藏状态反转事件，同步更新收藏专辑列表。
     *
     * @param album 专辑对象
     * @param isFavorited 变更后的收藏状态
     */
    fun onAlbumFavoriteToggled(
        album: Album,
        isFavorited: Boolean,
    ) {
        val currentData = _libraryFlow.value
        val currentAlbums = currentData.favoriteAlbums.toMutableList()
        if (isFavorited) {
            if (currentAlbums.none { it.mid == album.mid }) {
                currentAlbums.add(0, album)
            }
        } else {
            currentAlbums.removeAll { it.mid == album.mid }
        }
        val updatedData = currentData.copy(favoriteAlbums = currentAlbums)
        _libraryFlow.value = updatedData
        saveToDisk(updatedData)

        val opUin = UserSession.profile.uin
        scope.launch {
            if (!UserSession.isLoggedIn || UserSession.profile.uin != opUin) return@launch
            try {
                val success =
                    if (isFavorited) {
                        MusicApiService.shared.addAlbumToFavorite(album.mid)
                    } else {
                        MusicApiService.shared.removeAlbumFromFavorite(album.mid)
                    }
                if (!UserSession.isLoggedIn || UserSession.profile.uin != opUin) return@launch
                if (!success) {
                    Log.w("UserLibraryData", "Album favorite toggle failed on server, rolling back local cache")
                    rollbackAlbumFavorite(album, isFavorited)
                    _eventFlow.tryEmit(if (isFavorited) "专辑收藏失败，已恢复" else "取消收藏专辑失败，已恢复")
                    return@launch
                }
                delay(1500)
                if (UserSession.profile.uin == opUin) {
                    loadLibrary(MusicApiService.shared, forceRefresh = true)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (UserSession.profile.uin != opUin) return@launch
                Log.w("UserLibraryData", "Operation failed", e)
                rollbackAlbumFavorite(album, isFavorited)
                _eventFlow.tryEmit(if (isFavorited) "专辑收藏失败，已恢复" else "取消收藏专辑失败，已恢复")
            }
        }
    }

    private fun rollbackAlbumFavorite(
        album: Album,
        attemptedFavorited: Boolean,
    ) {
        val rollbackData = _libraryFlow.value
        val rollbackAlbums = rollbackData.favoriteAlbums.toMutableList()
        if (attemptedFavorited) {
            rollbackAlbums.removeAll { it.mid == album.mid }
        } else if (rollbackAlbums.none { it.mid == album.mid }) {
            rollbackAlbums.add(0, album)
        }
        val reverted = rollbackData.copy(favoriteAlbums = rollbackAlbums)
        _libraryFlow.value = reverted
        saveToDisk(reverted)
    }

    /**
     * 响应歌单收藏状态反转事件，同步更新本地收藏歌单列表与云端资产。
     *
     * @param playlist 歌单对象
     * @param isFavorited 变更后的收藏状态
     */
    fun onPlaylistFavoriteToggled(
        playlist: Playlist,
        isFavorited: Boolean,
    ) {
        val currentData = _libraryFlow.value
        val currentPlaylists = currentData.playlists.toMutableList()
        val dissId = if (playlist.tid > 0L) playlist.tid else playlist.dirId
        if (isFavorited) {
            val exists =
                currentPlaylists.any {
                    (playlist.tid > 0L && it.tid == playlist.tid) ||
                        (playlist.dirId > 0L && it.dirId == playlist.dirId) ||
                        (dissId > 0L && (it.tid == dissId || it.dirId == dissId))
                }
            if (!exists) {
                currentPlaylists.add(0, playlist.copy(isFav = true))
            }
        } else {
            currentPlaylists.removeAll {
                (playlist.tid > 0L && it.tid == playlist.tid) ||
                    (playlist.dirId > 0L && it.dirId == playlist.dirId) ||
                    (dissId > 0L && (it.tid == dissId || it.dirId == dissId))
            }
        }
        val updatedData = currentData.copy(playlists = currentPlaylists)
        _libraryFlow.value = updatedData
        saveToDisk(updatedData)

        val opUin = UserSession.profile.uin
        scope.launch {
            if (!UserSession.isLoggedIn || UserSession.profile.uin != opUin) return@launch
            try {
                val success =
                    if (isFavorited) {
                        MusicApiService.shared.collectPlaylist(playlist)
                    } else {
                        MusicApiService.shared.deletePlaylist(playlist)
                    }
                if (!UserSession.isLoggedIn || UserSession.profile.uin != opUin) return@launch
                if (!success) {
                    Log.w("UserLibraryData", "Favorite toggle failed on server, rolling back local cache")
                    rollbackPlaylistFavorite(playlist, dissId, isFavorited)
                    _eventFlow.tryEmit(if (isFavorited) "歌单收藏失败，已恢复" else "取消收藏歌单失败，已恢复")
                    return@launch
                }
                delay(1500)
                if (UserSession.profile.uin == opUin) {
                    loadLibrary(MusicApiService.shared, forceRefresh = true)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (UserSession.profile.uin != opUin) return@launch
                Log.w("UserLibraryData", "Operation failed", e)
                rollbackPlaylistFavorite(playlist, dissId, isFavorited)
                _eventFlow.tryEmit(if (isFavorited) "歌单收藏失败，已恢复" else "取消收藏歌单失败，已恢复")
            }
        }
    }

    private fun rollbackPlaylistFavorite(
        playlist: Playlist,
        dissId: Long,
        attemptedFavorited: Boolean,
    ) {
        val rollbackData = _libraryFlow.value
        val rollbackPlaylists = rollbackData.playlists.toMutableList()
        if (attemptedFavorited) {
            rollbackPlaylists.removeAll {
                (playlist.tid > 0L && it.tid == playlist.tid) ||
                    (playlist.dirId > 0L && it.dirId == playlist.dirId) ||
                    (dissId > 0L && (it.tid == dissId || it.dirId == dissId))
            }
        } else {
            val exists =
                rollbackPlaylists.any {
                    (playlist.tid > 0L && it.tid == playlist.tid) ||
                        (playlist.dirId > 0L && it.dirId == playlist.dirId) ||
                        (dissId > 0L && (it.tid == dissId || it.dirId == dissId))
                }
            if (!exists) {
                rollbackPlaylists.add(0, playlist.copy(isFav = true))
            }
        }
        val reverted = rollbackData.copy(playlists = rollbackPlaylists)
        _libraryFlow.value = reverted
        saveToDisk(reverted)
    }

    private fun startPeriodicRefresh() {
        periodicRefreshJob?.cancel()
        periodicRefreshJob =
            scope.launch {
                while (true) {
                    AppLifecycleManager.awaitForeground()
                    val elapsed = System.currentTimeMillis() - favSongsCache.fetchTimestamp
                    val remaining = FAVORITE_SONGS_CACHE_TTL_MS - elapsed
                    if (remaining > 0) {
                        delay(remaining)
                        continue
                    }
                    if (UserSession.isLoggedIn) {
                        try {
                            probeAndSyncFavoritesFirstPage(MusicApiService.shared)
                            loadLibrary(MusicApiService.shared, forceRefresh = false)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.w("UserLibraryData", "Operation failed", e)
                        }
                    }
                    delay(FAVORITE_SONGS_CACHE_TTL_MS)
                }
            }
    }

    /**
     * 全量加载用户音乐库核心资产（创建歌单、收藏歌单、收藏专辑）。
     *
     * @param apiService 网络 API 实例
     * @param forceRefresh 是否强制自网络刷新
     * @return 包含歌单与专辑集合的用户音乐库对象
     */
    suspend fun loadLibrary(
        apiService: MusicApiService,
        forceRefresh: Boolean = false,
    ): UserLibraryData {
        if (!UserSession.isLoggedIn) {
            val emptyData = UserLibraryData()
            _libraryFlow.value = emptyData
            return emptyData
        }

        val currentUin = UserSession.profile.uin
        val currentData = _libraryFlow.value

        if (!forceRefresh && hasValidCache(currentUin)) {
            return currentData
        }

        return withContext(Dispatchers.IO) {
            _isLoadingFlow.value = true
            try {
                val favRes = apiService.getFavoriteSongsDetail(page = 1, pageSize = 1)
                val lists = apiService.getPlaylists(excludeMyFavorite = true)
                val favAlbums =
                    try {
                        apiService.getFavoriteAlbums()
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed to load favorite albums", e)
                        emptyList()
                    }

                if (!UserSession.isLoggedIn || UserSession.profile.uin != currentUin) {
                    return@withContext _libraryFlow.value
                }
                val newData =
                    UserLibraryData(
                        playlists = lists,
                        favoriteCount = favRes.total,
                        favoriteAlbums = favAlbums,
                        fetchTimestamp = System.currentTimeMillis(),
                        accountUin = currentUin,
                    )
                _libraryFlow.value = newData
                saveToDisk(newData)
                newData
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to load user library from network", e)
                _libraryFlow.value
            } finally {
                _isLoadingFlow.value = false
            }
        }
    }

    private fun getPlaylistCacheFile(
        dirId: Long,
        tid: Long,
    ): File? {
        val dir = playlistCacheDir ?: return null
        return File(dir, "${dirId}_$tid.json")
    }

    /**
     * 从内存或本地磁盘获取指定歌单的曲目缓存包装对象。
     *
     * @param dirId 歌单目录 ID
     * @param tid 歌单全局唯一 ID
     * @return 歌单曲目缓存包装，不存在返回 null
     */
    fun getPlaylistSongsCache(
        dirId: Long,
        tid: Long,
    ): PlaylistSongsCache? {
        val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
        val key = getCacheKey(dirId, tid)
        val inMemory = playlistCacheMap[key]
        if (inMemory != null && inMemory.accountUin == currentUin) {
            return inMemory
        }
        try {
            val file = getPlaylistCacheFile(dirId, tid) ?: return null
            if (file.exists() && file.length() > 0) {
                val cache = json.decodeFromString<PlaylistSongsCache>(file.readText())
                if (cache.accountUin == currentUin) {
                    playlistCacheMap[key] = cache
                    return cache
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("UserLibraryData", "Operation failed", e)
        }
        return null
    }

    /**
     * 快速读取已缓存的歌单曲目列表。
     *
     * @param dirId 歌单目录 ID
     * @param tid 歌单全局唯一 ID
     * @return 缓存的歌曲列表，未命中返回 null
     */
    fun getCachedPlaylistSongs(
        dirId: Long,
        tid: Long,
    ): List<Song>? = getPlaylistSongsCache(dirId, tid)?.songs

    /**
     * 判定指定歌单的曲目缓存是否处于有效期内。
     *
     * @param dirId 歌单目录 ID
     * @param tid 歌单全局唯一 ID
     * @return 缓存未过期返回 true
     */
    fun isPlaylistSongsCacheValid(
        dirId: Long,
        tid: Long,
    ): Boolean {
        val cache = getPlaylistSongsCache(dirId, tid) ?: return false
        if (cache.songs.isEmpty()) return false
        return System.currentTimeMillis() - cache.fetchTimestamp < FAVORITE_SONGS_CACHE_TTL_MS
    }

    /**
     * 持久化保存指定歌单的完整曲目缓存。
     *
     * @param dirId 歌单本地目录标识 ID
     * @param tid 歌单全局唯一 TID
     * @param songs 待缓存的歌曲列表
     * @param totalCount 歌单歌曲总数
     */
    fun savePlaylistSongsCache(
        dirId: Long,
        tid: Long,
        songs: List<Song>,
        totalCount: Int = songs.size,
    ) {
        val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
        val cache =
            PlaylistSongsCache(
                songs = songs,
                totalCount = totalCount,
                fetchTimestamp = System.currentTimeMillis(),
                accountUin = currentUin,
            )
        playlistCacheMap[getCacheKey(dirId, tid)] = cache
        scope.launch {
            try {
                val file = getPlaylistCacheFile(dirId, tid) ?: return@launch
                JsonCacheFileHelper.writeTextAtomically(
                    file,
                    json.encodeToString(PlaylistSongsCache.serializer(), cache),
                    TAG,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Failed to save playlist songs cache to disk: dirId=$dirId, tid=$tid", e)
            }
        }
    }

    /**
     * 获取缓存的歌单元数据对象。
     *
     * @param dirId 歌单目录 ID
     * @param tid 歌单全局唯一 TID
     * @return 命中缓存的 [Playlist] 实体，未命中返回 null
     */
    fun getCachedPlaylistMetadata(
        dirId: Long,
        tid: Long,
    ): Playlist? {
        val dissId = if (tid > 0L) tid else dirId
        val key = "${dirId}_$dissId"
        return playlistMetadataMemoryCache.get(key)
            ?: _libraryFlow.value.playlists.find { (tid > 0L && it.tid == tid) || (dirId > 0L && it.dirId == dirId) }
    }

    /**
     * 写入或更新歌单元数据缓存。
     *
     * @param playlist 待缓存的完整歌单实体
     */
    fun saveCachedPlaylistMetadata(playlist: Playlist) {
        val dissId = if (playlist.tid > 0L) playlist.tid else playlist.dirId
        if (playlist.dirId > 0L || dissId > 0L) {
            playlistMetadataMemoryCache.put("${playlist.dirId}_$dissId", playlist)
        }
    }

    /**
     * 加载指定歌单的完整歌曲列表。
     *
     * @param apiService 音乐 API 客户端服务实例
     * @param dirId 歌单本地目录标识 ID
     * @param tid 歌单全局唯一 TID
     * @param isFav 是否为“我喜欢”特定歌单
     * @param forceRefresh 是否忽略缓存强制全量拉取
     * @param targetTotalCount 预期目标歌曲总数（若大于 0 则在差量拉取时核对基线）
     * @return 歌单内全部歌曲列表
     */
    suspend fun loadPlaylistSongs(
        apiService: MusicApiService,
        dirId: Long,
        tid: Long,
        isFav: Boolean = false,
        forceRefresh: Boolean = false,
        targetTotalCount: Int = 0,
    ): List<Song> {
        if (!forceRefresh && isPlaylistSongsCacheValid(dirId, tid)) {
            val cached = getCachedPlaylistSongs(dirId, tid)
            if (!cached.isNullOrEmpty()) {
                return cached
            }
        }
        return withContext(Dispatchers.IO) {
            val requestUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
            if (forceRefresh) {
                try {
                    val all = fetchAllPlaylistSongs(apiService, dirId, tid, isFav)
                    val activeUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                    if (activeUin != requestUin) {
                        return@withContext emptyList()
                    }
                    savePlaylistSongsCache(dirId, tid, all, all.size)
                    all
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to force refresh playlist songs: dirId=$dirId, tid=$tid", e)
                    getCachedPlaylistSongs(dirId, tid) ?: emptyList()
                }
            } else {
                probeAndSyncPlaylistFirstPage(
                    apiService = apiService,
                    dirId = dirId,
                    tid = tid,
                    isFav = isFav,
                    targetTotalCount = targetTotalCount,
                )
            }
        }
    }

    /**
     * 探测歌单首屏差量并与本地缓存合并对齐。
     *
     * @param apiService 音乐 API 客户端服务实例
     * @param dirId 歌单本地目录标识 ID
     * @param tid 歌单全局唯一 TID
     * @param isFav 是否为“我喜欢”特定歌单
     * @param targetTotalCount 目标歌曲总数
     * @return 对齐合并后的最新歌曲列表
     */
    suspend fun probeAndSyncPlaylistFirstPage(
        apiService: MusicApiService,
        dirId: Long,
        tid: Long,
        isFav: Boolean,
        targetTotalCount: Int = 0,
    ): List<Song> {
        return withContext(Dispatchers.IO) {
            val requestUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""

            fun isSameAccount(): Boolean {
                val activeUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                return activeUin == requestUin
            }
            try {
                val localSongs = getCachedPlaylistSongs(dirId, tid) ?: emptyList()
                val remoteSongs =
                    apiService.getPlaylistSongs(
                        dirId = dirId,
                        tid = tid,
                        isFav = isFav,
                        page = 1,
                        pageSize = 30,
                    )
                if (!isSameAccount()) return@withContext emptyList()

                if (localSongs.isEmpty() && remoteSongs.isNotEmpty()) {
                    val all = fetchAllPlaylistSongs(apiService, dirId, tid, isFav)
                    if (!isSameAccount()) return@withContext emptyList()
                    savePlaylistSongsCache(dirId, tid, all, all.size)
                    return@withContext all
                }

                if (remoteSongs.isEmpty() && localSongs.isNotEmpty()) {
                    savePlaylistSongsCache(dirId, tid, emptyList(), 0)
                    return@withContext emptyList()
                }

                val localFirstMid = localSongs.firstOrNull()?.songMid
                val remoteFirstMid = remoteSongs.firstOrNull()?.songMid

                if (localFirstMid == remoteFirstMid) {
                    val checkCount = minOf(remoteSongs.size, localSongs.size)
                    val isPrefixIdentical =
                        (0 until checkCount).all { i ->
                            remoteSongs[i].songMid == localSongs[i].songMid
                        }
                    if (isPrefixIdentical && (targetTotalCount <= 0 || targetTotalCount == localSongs.size)) {
                        savePlaylistSongsCache(dirId, tid, localSongs, localSongs.size)
                        return@withContext localSongs
                    } else {
                        val all = fetchAllPlaylistSongs(apiService, dirId, tid, isFav)
                        if (!isSameAccount()) return@withContext emptyList()
                        savePlaylistSongsCache(dirId, tid, all, all.size)
                        return@withContext all
                    }
                }

                val localHeadIndexInRemote = remoteSongs.indexOfFirst { it.songMid == localFirstMid }
                if (localHeadIndexInRemote > 0) {
                    val matchLength = minOf(remoteSongs.size - localHeadIndexInRemote, localSongs.size)
                    val isSubsequenceMatch =
                        (0 until matchLength).all { i ->
                            remoteSongs[localHeadIndexInRemote + i].songMid == localSongs[i].songMid
                        }
                    if (isSubsequenceMatch) {
                        val newSongs = remoteSongs.take(localHeadIndexInRemote)
                        val merged = newSongs + localSongs
                        savePlaylistSongsCache(dirId, tid, merged, merged.size)
                        return@withContext merged
                    }
                }

                val all = fetchAllPlaylistSongs(apiService, dirId, tid, isFav)
                if (!isSameAccount()) return@withContext emptyList()
                savePlaylistSongsCache(dirId, tid, all, all.size)
                all
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to probe and sync playlist first page: dirId=$dirId, tid=$tid", e)
                getCachedPlaylistSongs(dirId, tid) ?: emptyList()
            }
        }
    }

    private suspend fun fetchAllPlaylistSongs(
        apiService: MusicApiService,
        dirId: Long,
        tid: Long,
        isFav: Boolean,
    ): List<Song> {
        val all = mutableListOf<Song>()
        var page = 1
        var hasMore = true
        while (hasMore) {
            val songs = apiService.getPlaylistSongs(dirId, tid, isFav, page = page, pageSize = 100)
            if (songs.isEmpty()) break
            all.addAll(songs)
            if (songs.size < 100) {
                hasMore = false
            } else {
                page++
            }
        }
        return all
    }

    private fun computeFavSongsSignature(songs: List<Song>): String {
        val validIds =
            songs
                .asSequence()
                .map { it.songId }
                .filter { it > 0L }
                .toList()
        val head = validIds.take(10).joinToString(",")
        val tail = validIds.takeLast(10).joinToString(",")
        return "${validIds.size}:$head:$tail"
    }

    private fun loadFavCategoriesFromDisk() {
        scope.launch {
            try {
                val file = favCategoriesCacheFile ?: return@launch
                if (file.exists() && file.length() > 0) {
                    val cache = json.decodeFromString<FavoriteCategoriesCache>(file.readText())
                    val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                    if (cache.accountUin == currentUin && !cache.result.isEmpty) {
                        favCategoriesCache = cache
                        _favoriteCategoriesFlow.value = cache.result
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to load favorite categories cache from disk", e)
            }
        }
    }

    private fun saveFavCategoriesToDisk(cache: FavoriteCategoriesCache) {
        scope.launch {
            try {
                val file = favCategoriesCacheFile ?: return@launch
                JsonCacheFileHelper.writeTextAtomically(
                    file,
                    json.encodeToString(FavoriteCategoriesCache.serializer(), cache),
                    TAG,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Failed to save favorite categories cache to disk", e)
            }
        }
    }

    /**
     * 加载“我喜欢”红心歌单的分类信息，按当前曲目列表签名命中持久化缓存。
     */
    suspend fun loadFavoriteCategories(
        apiService: MusicApiService,
        songs: List<Song>,
        forceRefresh: Boolean = false,
    ): FavoriteCategoryResult {
        if (!UserSession.isLoggedIn || songs.isEmpty()) return FavoriteCategoryResult()
        val currentUin = UserSession.profile.uin
        val signature = computeFavSongsSignature(songs)

        if (
            !forceRefresh &&
            favCategoriesCache.accountUin == currentUin &&
            favCategoriesCache.signature == signature &&
            !favCategoriesCache.result.isEmpty
        ) {
            _favoriteCategoriesFlow.value = favCategoriesCache.result
            return favCategoriesCache.result
        }

        if (_isFavCategoriesLoading.value) {
            return _favoriteCategoriesFlow.value
        }

        _isFavCategoriesLoading.value = true
        return try {
            val result = apiService.getFavoriteSongCategories(songs)
            if (!UserSession.isLoggedIn || UserSession.profile.uin != currentUin) {
                return _favoriteCategoriesFlow.value
            }
            if (!result.isEmpty) {
                val newCache =
                    FavoriteCategoriesCache(
                        signature = signature,
                        result = result,
                        fetchTimestamp = System.currentTimeMillis(),
                        accountUin = currentUin,
                    )
                favCategoriesCache = newCache
                _favoriteCategoriesFlow.value = result
                saveFavCategoriesToDisk(newCache)
            }
            result
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Failed to load favorite categories", e)
            _favoriteCategoriesFlow.value
        } finally {
            _isFavCategoriesLoading.value = false
        }
    }
}
