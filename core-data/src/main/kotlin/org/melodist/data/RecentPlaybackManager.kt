package org.melodist.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.melodist.api.MusicApiService
import org.melodist.api.RecentAlbumItem
import org.melodist.api.RecentDeleteItem
import org.melodist.api.RecentHistoryType
import org.melodist.api.RecentPlaylistItem
import org.melodist.api.UserSession
import org.melodist.api.deleteRecentHistory
import org.melodist.api.deleteRecentHistoryBatch
import org.melodist.api.getRecentAlbums
import org.melodist.api.getRecentPlaylists
import org.melodist.api.getRecentSongs
import org.melodist.model.Song
import java.io.File

@Serializable
data class RecentSongEntry(
    val song: Song,
    val lastTime: Long = System.currentTimeMillis() / 1000,
)

object RecentPlaybackManager {
    private const val TAG = "RecentPlaybackManager"
    const val MAX_RECENT_ITEMS = 500
    const val MOBILE_MAX_RECENT_ITEMS = 1000
    private const val FILE_NAME = "recent_playback_history.json"
    private const val SYNC_META_PREFS = "melodist_recent_sync_meta"
    private const val KEY_SYNCED_UIN = "synced_uin"
    private const val KEY_SONGS_UPDATE_TIME = "songs_update_time"
    private const val KEY_SONGS_REQUEST_CNT = "songs_request_cnt"
    private const val SYNC_THROTTLE_MS = 30_000L
    private const val SAVE_DEBOUNCE_MS = 300L

    private val json = org.melodist.model.MelodistJson.default
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val apiService by lazy { MusicApiService.shared }

    private val _recentSongsFlow = MutableStateFlow<List<Song>>(emptyList())
    val recentSongsFlow: StateFlow<List<Song>> = _recentSongsFlow.asStateFlow()

    private val _recentAlbumsFlow = MutableStateFlow<List<RecentAlbumItem>>(emptyList())
    val recentAlbumsFlow: StateFlow<List<RecentAlbumItem>> = _recentAlbumsFlow.asStateFlow()

    private val _recentPlaylistsFlow = MutableStateFlow<List<RecentPlaylistItem>>(emptyList())
    val recentPlaylistsFlow: StateFlow<List<RecentPlaylistItem>> = _recentPlaylistsFlow.asStateFlow()

    private val _isSyncingFlow = MutableStateFlow(false)
    val isSyncingFlow: StateFlow<Boolean> = _isSyncingFlow.asStateFlow()

    private val entriesLock = Any()
    private var recentEntries = mutableListOf<RecentSongEntry>()
    private var historyFile: File? = null
    private var syncMetaPrefs: SharedPreferences? = null

    @Volatile
    private var maxRecentItems: Int = MAX_RECENT_ITEMS
    private var saveJob: Job? = null
    private var lastSyncTimeMs: Long = 0L
    private var lastSyncedUin: String = ""
    private var songsUpdateTime: Long = 0L
    private var albumsUpdateTime: Long = 0L
    private var playlistsUpdateTime: Long = 0L

    fun getRecentSongEntries(): List<RecentSongEntry> = synchronized(entriesLock) { recentEntries.toList() }

    private fun isOnlineSong(song: Song): Boolean = !song.isLocal && !song.isWebDav && !song.songMid.startsWith("local_") && !song.songMid.startsWith("webdav_")

    fun onAccountChanged(newUin: String) {
        if (newUin == lastSyncedUin && newUin.isNotBlank()) return
        synchronized(entriesLock) {
            recentEntries = recentEntries.filter { !isOnlineSong(it.song) }.toMutableList()
            _recentSongsFlow.value = recentEntries.map { it.song }
        }
        _recentAlbumsFlow.value = emptyList()
        _recentPlaylistsFlow.value = emptyList()
        lastSyncTimeMs = 0L
        lastSyncedUin = newUin
        songsUpdateTime = 0L
        albumsUpdateTime = 0L
        playlistsUpdateTime = 0L
        syncMetaPrefs
            ?.edit()
            ?.putString(KEY_SYNCED_UIN, newUin)
            ?.putLong(KEY_SONGS_UPDATE_TIME, 0L)
            ?.apply()
        saveToDisk(immediate = true)
    }

    fun init(
        context: Context,
        maxRecentItems: Int = MAX_RECENT_ITEMS,
    ) {
        val appContext = context.applicationContext
        val resolvedMax = maxRecentItems.coerceAtLeast(MAX_RECENT_ITEMS)
        this.maxRecentItems = resolvedMax
        historyFile = File(appContext.filesDir, FILE_NAME)
        val prefs = appContext.getSharedPreferences(SYNC_META_PREFS, Context.MODE_PRIVATE)
        syncMetaPrefs = prefs
        lastSyncedUin = prefs.getString(KEY_SYNCED_UIN, "").orEmpty()
        val prevRequestCnt = prefs.getInt(KEY_SONGS_REQUEST_CNT, MAX_RECENT_ITEMS)
        songsUpdateTime =
            if (prevRequestCnt != resolvedMax) {
                prefs
                    .edit()
                    .putInt(KEY_SONGS_REQUEST_CNT, resolvedMax)
                    .putLong(KEY_SONGS_UPDATE_TIME, 0L)
                    .apply()
                0L
            } else {
                prefs.getLong(KEY_SONGS_UPDATE_TIME, 0L)
            }
        loadFromDisk()
    }

    private fun ensureSyncAccount(currentUin: String) {
        if (currentUin != lastSyncedUin) {
            onAccountChanged(currentUin)
        }
    }

    private fun persistSongsUpdateTime(updateTime: Long) {
        songsUpdateTime = updateTime
        syncMetaPrefs
            ?.edit()
            ?.putString(KEY_SYNCED_UIN, lastSyncedUin)
            ?.putLong(KEY_SONGS_UPDATE_TIME, updateTime)
            ?.apply()
    }

    private fun loadFromDisk() {
        scope.launch {
            val file = historyFile ?: return@launch
            if (!file.exists()) return@launch
            try {
                val content = file.readText()
                if (content.isNotBlank()) {
                    val entries =
                        try {
                            json.decodeFromString<List<RecentSongEntry>>(content)
                        } catch (_: Exception) {
                            val legacySongs = json.decodeFromString<List<Song>>(content)
                            val now = System.currentTimeMillis() / 1000
                            legacySongs.mapIndexed { idx, song ->
                                RecentSongEntry(song = song, lastTime = now - (idx + 1) * 3600)
                            }
                        }
                    val loaded = entries.take(maxRecentItems)
                    val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
                    val sanitized =
                        if (!UserSession.isLoggedIn || (lastSyncedUin.isNotBlank() && lastSyncedUin != currentUin)) {
                            loaded.filter { !isOnlineSong(it.song) }
                        } else {
                            loaded
                        }
                    synchronized(entriesLock) {
                        if (recentEntries.isEmpty()) {
                            recentEntries = sanitized.toMutableList()
                        } else {
                            val seenKeys = HashSet<String>(recentEntries.size + sanitized.size)
                            val merged = ArrayList<RecentSongEntry>(maxRecentItems)
                            for (entry in recentEntries) {
                                val key = entry.song.songMid.ifBlank { "${entry.song.name}|${entry.song.singer}" }
                                if (seenKeys.add(key)) merged.add(entry)
                            }
                            for (entry in sanitized) {
                                val key = entry.song.songMid.ifBlank { "${entry.song.name}|${entry.song.singer}" }
                                if (seenKeys.add(key)) merged.add(entry)
                            }
                            recentEntries = merged.take(maxRecentItems).toMutableList()
                        }
                        _recentSongsFlow.value = recentEntries.map { it.song }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Failed to load recent playback history from disk", e)
            }
            if (UserSession.isLoggedIn) {
                syncFromCloud()
            }
        }
    }

    private fun saveToDisk(immediate: Boolean = false) {
        synchronized(entriesLock) {
            saveJob?.cancel()
            saveJob =
                scope.launch {
                    if (!immediate) {
                        delay(SAVE_DEBOUNCE_MS)
                    }
                    val file = historyFile ?: return@launch
                    val snapshot = synchronized(entriesLock) { recentEntries.toList() }
                    try {
                        val content = json.encodeToString(snapshot)
                        JsonCacheFileHelper.writeTextAtomically(file, content, TAG)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Failed to save recent playback history to disk", e)
                    }
                }
        }
    }

    fun recordSong(song: Song) {
        if (song.songMid.isBlank() && song.name.isBlank()) return
        val now = System.currentTimeMillis() / 1000

        synchronized(entriesLock) {
            val current = recentEntries.toMutableList()
            current.removeAll { it.song.songMid.isNotBlank() && it.song.songMid == song.songMid }
            if (song.songMid.isBlank()) {
                current.removeAll { it.song.name == song.name && it.song.singer == song.singer }
            }

            current.add(0, RecentSongEntry(song = song, lastTime = now))
            val trimmed = if (current.size > maxRecentItems) current.take(maxRecentItems) else current
            recentEntries = trimmed.toMutableList()
            _recentSongsFlow.value = recentEntries.map { it.song }
        }
        saveToDisk()
    }

    fun syncFromCloud(
        force: Boolean = false,
        type: RecentHistoryType? = null,
    ) {
        if (!UserSession.isLoggedIn) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastSyncTimeMs) < SYNC_THROTTLE_MS) return

        scope.launch {
            if (_isSyncingFlow.value && !force) return@launch
            _isSyncingFlow.value = true
            try {
                val requestUin = UserSession.profile.uin
                lastSyncTimeMs = now
                ensureSyncAccount(requestUin)
                val shouldSyncSongs = type == null || type == RecentHistoryType.Song
                val shouldSyncAlbums = type == null || type == RecentHistoryType.Album
                val shouldSyncPlaylists = type == null || type == RecentHistoryType.Playlist

                if (shouldSyncSongs) {
                    val hasOnlineSongs =
                        synchronized(entriesLock) {
                            recentEntries.any { isOnlineSong(it.song) }
                        }
                    val reqUpdateTime = if (hasOnlineSongs) songsUpdateTime else 0L
                    val songsResult =
                        apiService.getRecentSongs(
                            updateTime = reqUpdateTime,
                            requestCnt = maxRecentItems,
                        )
                    if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) {
                        return@launch
                    }
                    if (songsResult.notModified) {
                        Log.i("MelodistRecent", "getRecentSongs not modified (updateTime=${songsResult.updateTime})")
                        if (songsResult.updateTime > 0L) {
                            persistSongsUpdateTime(songsResult.updateTime)
                        }
                    } else {
                        Log.i("MelodistRecent", "getRecentSongs returned ${songsResult.items.size} songs")
                        if (songsResult.items.isNotEmpty() || reqUpdateTime == 0L) {
                            synchronized(entriesLock) {
                                val nonOnlineEntries = recentEntries.filter { !isOnlineSong(it.song) }
                                val cloudEntries =
                                    songsResult.items.map {
                                        RecentSongEntry(song = it.song, lastTime = it.lastTime)
                                    }
                                val mergedEntries = mutableListOf<RecentSongEntry>()
                                val seenMids = mutableSetOf<String>()
                                for (entry in nonOnlineEntries + cloudEntries) {
                                    val mid = entry.song.songMid
                                    if (mid.isNotBlank() && seenMids.add(mid)) {
                                        mergedEntries.add(entry)
                                    }
                                }
                                val sorted = mergedEntries.sortedByDescending { it.lastTime }.take(maxRecentItems)
                                recentEntries = sorted.toMutableList()
                                _recentSongsFlow.value = recentEntries.map { it.song }
                            }
                            saveToDisk(immediate = true)
                            if (songsResult.updateTime > 0L) {
                                persistSongsUpdateTime(songsResult.updateTime)
                            }
                        }
                    }
                }

                if (shouldSyncAlbums) {
                    val reqUpdateTime = if (_recentAlbumsFlow.value.isNotEmpty()) albumsUpdateTime else 0L
                    val albumsResult = apiService.getRecentAlbums(updateTime = reqUpdateTime)
                    if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) {
                        return@launch
                    }
                    if (albumsResult.notModified) {
                        Log.i("MelodistRecent", "getRecentAlbums not modified (updateTime=${albumsResult.updateTime})")
                    } else {
                        Log.i("MelodistRecent", "getRecentAlbums returned ${albumsResult.items.size} albums")
                        _recentAlbumsFlow.value = albumsResult.items
                        if (albumsResult.updateTime > 0L) {
                            albumsUpdateTime = albumsResult.updateTime
                        }
                    }
                }

                if (shouldSyncPlaylists) {
                    val reqUpdateTime = if (_recentPlaylistsFlow.value.isNotEmpty()) playlistsUpdateTime else 0L
                    val playlistsResult = apiService.getRecentPlaylists(updateTime = reqUpdateTime)
                    if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) {
                        return@launch
                    }
                    if (playlistsResult.notModified) {
                        Log.i("MelodistRecent", "getRecentPlaylists not modified (updateTime=${playlistsResult.updateTime})")
                    } else {
                        Log.i("MelodistRecent", "getRecentPlaylists returned ${playlistsResult.items.size} playlists")
                        _recentPlaylistsFlow.value = playlistsResult.items
                        if (playlistsResult.updateTime > 0L) {
                            playlistsUpdateTime = playlistsResult.updateTime
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e("MelodistRecent", "syncFromCloud error", e)
            } finally {
                _isSyncingFlow.value = false
            }
        }
    }

    fun removeSong(songMid: String) {
        if (songMid.isBlank()) return
        val target =
            synchronized(entriesLock) {
                val found = recentEntries.find { it.song.songMid == songMid }?.song
                recentEntries.removeAll { it.song.songMid == songMid }
                _recentSongsFlow.value = recentEntries.map { it.song }
                found
            }
        saveToDisk()

        if (target != null &&
            !target.isLocal &&
            !target.isWebDav &&
            !songMid.startsWith("local_") &&
            !songMid.startsWith("webdav_") &&
            UserSession.isLoggedIn
        ) {
            scope.launch {
                try {
                    val id = if (target.songId > 0L) target.songId.toString() else target.songMid
                    apiService.deleteRecentHistory(id, RecentHistoryType.Song)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to delete remote song recent history", e)
                }
            }
        }
    }

    fun removeSongs(songs: List<Song>) {
        if (songs.isEmpty()) return
        val removedMids = songs.map { it.songMid }.toSet()
        synchronized(entriesLock) {
            recentEntries.removeAll { removedMids.contains(it.song.songMid) }
            _recentSongsFlow.value = recentEntries.map { it.song }
        }
        saveToDisk()

        if (UserSession.isLoggedIn) {
            val deleteItems =
                songs
                    .filter { !it.isLocal && !it.isWebDav && !it.songMid.startsWith("local_") && !it.songMid.startsWith("webdav_") }
                    .mapNotNull { song ->
                        val id = if (song.songId > 0L) song.songId.toString() else song.songMid
                        if (id.isNotBlank()) RecentDeleteItem(id = id, type = RecentHistoryType.Song.typeCode) else null
                    }
            if (deleteItems.isNotEmpty()) {
                scope.launch {
                    try {
                        apiService.deleteRecentHistoryBatch(deleteItems)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed to batch delete remote song recent history", e)
                    }
                }
            }
        }
    }

    fun removeAlbum(item: RecentAlbumItem) {
        _recentAlbumsFlow.value = _recentAlbumsFlow.value.filter { it.albumMid != item.albumMid }
        if (UserSession.isLoggedIn) {
            scope.launch {
                try {
                    val id = if (item.albumId > 0L) item.albumId.toString() else item.albumMid
                    apiService.deleteRecentHistory(id, RecentHistoryType.Album)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to delete remote album recent history", e)
                }
            }
        }
    }

    fun removePlaylist(item: RecentPlaylistItem) {
        _recentPlaylistsFlow.value = _recentPlaylistsFlow.value.filter { it.tid != item.tid }
        if (UserSession.isLoggedIn && item.tid > 0L) {
            scope.launch {
                try {
                    apiService.deleteRecentHistory(item.tid.toString(), RecentHistoryType.Playlist)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to delete remote playlist recent history", e)
                }
            }
        }
    }

    fun clear() {
        val current =
            synchronized(entriesLock) {
                val snap = _recentSongsFlow.value
                recentEntries.clear()
                _recentSongsFlow.value = emptyList()
                snap
            }
        persistSongsUpdateTime(0L)
        scope.launch {
            try {
                historyFile?.delete()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to delete local recent history file", e)
            }
            if (UserSession.isLoggedIn) {
                val deleteItems =
                    current
                        .filter { !it.isLocal && !it.isWebDav && !it.songMid.startsWith("local_") && !it.songMid.startsWith("webdav_") }
                        .mapNotNull { song ->
                            val id = if (song.songId > 0L) song.songId.toString() else song.songMid
                            if (id.isNotBlank()) RecentDeleteItem(id = id, type = RecentHistoryType.Song.typeCode) else null
                        }
                if (deleteItems.isNotEmpty()) {
                    try {
                        apiService.deleteRecentHistoryBatch(deleteItems)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed to batch delete remote history on clear", e)
                    }
                }
            }
        }
    }
}
