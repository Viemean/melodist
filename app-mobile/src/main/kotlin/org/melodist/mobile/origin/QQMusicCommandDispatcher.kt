package org.melodist.mobile.origin

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.tencent.qqmusic.third.api.contract.IQQMusicApi
import com.tencent.qqmusic.third.api.contract.IQQMusicApiCallback
import com.tencent.qqmusic.third.api.contract.IQQMusicApiEventListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.melodist.api.MusicApiService
import org.melodist.api.search
import org.melodist.data.DailyRecommendCacheManager
import org.melodist.data.LocalMusicManager
import org.melodist.data.LyricCacheManager
import org.melodist.data.UserLibraryCacheManager
import org.melodist.data.download.DownloadManager
import org.melodist.model.Song
import org.melodist.playback.PlaybackLoopMode
import org.melodist.playback.PlaybackManager

/**
 * QQ 音乐 AIDL 接口请求的分发与业务路由器。
 */
class QQMusicCommandDispatcher(
    private val context: Context,
    private val scope: CoroutineScope,
    private val eventNotifier: QQMusicEventNotifier,
) : IQQMusicApi.Stub() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val apiService = MusicApiService.shared
    private val librarySearchHandler =
        QQMusicLibrarySearchHandler(
            context = context,
            scope = scope,
            apiService = apiService,
            runOnMain = ::runOnMain,
        )

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    override fun execute(
        action: String?,
        params: Bundle?,
    ): Bundle {
        val callingUid = Binder.getCallingUid()
        val callingPid = Binder.getCallingPid()
        val callingPkg = context.packageManager.getNameForUid(callingUid)
        val isHighFrequencyAction =
            action == "getCurrTime" ||
                action == "getTotalTime" ||
                action == "isFavouriteMid"
        if (!isHighFrequencyAction) {
            Log.i(TAG, "execute: action=$action, callingUid=$callingUid, callingPid=$callingPid, callingPkg=$callingPkg, params=$params")
        }
        val act = action ?: return Bundle().apply { putInt("code", -1) }

        return try {
            when (act) {
                "hi" -> {
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", "hello")
                    }
                }

                "search" -> {
                    handleSearchSync(params)
                }

                "voicePlay", "voiceShortcut", "playBySongName", "playByQuery" -> {
                    handleVoicePlay(params)
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", "success")
                        putString("msg", "success")
                    }
                }

                "getPlaybackState" -> {
                    val currSong = PlaybackManager.currentSong.value
                    val state =
                        if (currSong == null) {
                            QQMusicDataConverter.PLAY_STATUS_STOPPED
                        } else if (PlaybackManager.isPlaying.value) {
                            QQMusicDataConverter.PLAY_STATUS_STARTED
                        } else {
                            QQMusicDataConverter.PLAY_STATUS_PAUSED
                        }
                    Bundle().apply {
                        putInt("code", 0)
                        putInt("data", state)
                        putInt("playState", state)
                    }
                }

                "getCurrentSong" -> {
                    val songJson = QQMusicDataConverter.buildSongJson(context, PlaybackManager.currentSong.value)
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", songJson)
                        putString("playSong", songJson)
                        putString("song", songJson)
                    }
                }

                "getCurrTime" -> {
                    val pos = PlaybackManager.currentPositionMs.value
                    val posInt = pos.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                    Bundle().apply {
                        putInt("code", 0)
                        putLong("data", pos)
                        putInt("dataInt", posInt)
                        putLong("time", pos)
                        putInt("timeInt", posInt)
                        putLong("currTime", pos)
                        putInt("currTimeInt", posInt)
                        putLong("position", pos)
                        putInt("positionInt", posInt)
                    }
                }

                "getTotalTime" -> {
                    val dur = PlaybackManager.durationMs.value
                    Bundle().apply {
                        putInt("code", 0)
                        putLong("data", dur)
                        putLong("time", dur)
                    }
                }

                "getLyricWithId" -> {
                    val requestedSongId = extractSongIdFromParams(params)
                    var lyrics = PlaybackManager.lyrics.value
                    val curr = PlaybackManager.currentSong.value
                    val targetMid =
                        if (requestedSongId.isNotBlank() && curr != null &&
                            (QQMusicDataConverter.resolveSongId(curr) == requestedSongId || curr.songMid == requestedSongId)
                        ) {
                            curr.songMid
                        } else if (requestedSongId.isNotBlank()) {
                            requestedSongId
                        } else {
                            curr?.songMid.orEmpty()
                        }
                    if (lyrics.isEmpty() && targetMid.isNotBlank()) {
                        lyrics = LyricCacheManager.getLyrics(targetMid).orEmpty()
                    }
                    val lrcText = QQMusicDataConverter.formatLyricsToLrc(lyrics)
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", lrcText)
                    }
                }

                "resume", "playMusic", "play", "resumeMusic" -> {
                    runOnMain { PlaybackManager.play() }
                    Bundle().apply { putInt("code", 0) }
                }

                "pause", "pauseMusic", "stopMusic" -> {
                    runOnMain { PlaybackManager.pause() }
                    Bundle().apply { putInt("code", 0) }
                }

                "playNext", "skipToNext" -> {
                    runOnMain { PlaybackManager.playNext() }
                    Bundle().apply { putInt("code", 0) }
                }

                "playPrevious", "skipToPrevious" -> {
                    runOnMain { PlaybackManager.playPrevious() }
                    Bundle().apply { putInt("code", 0) }
                }

                "playSongIdAtIndex", "playSongMidAtIndex" -> {
                    handlePlaySongAtIndex(params, defaultIndex = -1)
                    Bundle().apply { putInt("code", 0) }
                }

                "playSongId", "playSongMid" -> {
                    handlePlaySongAtIndex(params, defaultIndex = 0)
                    Bundle().apply { putInt("code", 0) }
                }

                "seekPos", "seek" -> {
                    val pos =
                        when {
                            params?.containsKey("pos") == true -> params.getLong("pos", -1L)
                            params?.containsKey("position") == true -> params.getLong("position", -1L)
                            else -> -1L
                        }
                    val finalPos =
                        if (pos >= 0L) {
                            pos
                        } else {
                            (params?.getInt("pos", 0) ?: 0).toLong()
                        }
                    runOnMain {
                        PlaybackManager.seekTo(finalPos)
                    }
                    Bundle().apply { putInt("code", 0) }
                }

                "seekForward" -> {
                    val delta = params?.getLong("time", 0L) ?: 0L
                    runOnMain {
                        val target = PlaybackManager.currentPositionMs.value + delta
                        PlaybackManager.seekTo(target)
                    }
                    Bundle().apply { putInt("code", 0) }
                }

                "seekBack" -> {
                    val delta = params?.getLong("time", 0L) ?: 0L
                    runOnMain {
                        val target = (PlaybackManager.currentPositionMs.value - delta).coerceAtLeast(0L)
                        PlaybackManager.seekTo(target)
                    }
                    Bundle().apply { putInt("code", 0) }
                }

                "addToFavourite" -> {
                    handleFavoriteChange(params, isAdd = true)
                    Bundle().apply { putInt("code", 0) }
                }

                "removeFromFavourite" -> {
                    handleFavoriteChange(params, isAdd = false)
                    Bundle().apply { putInt("code", 0) }
                }

                "isFavouriteMid" -> {
                    val midList = params?.getStringArrayList("midList")
                    val singleMid = params?.getString("mid") ?: params?.getString("songMid")
                    val boolArray =
                        when {
                            !midList.isNullOrEmpty() -> {
                                BooleanArray(midList.size) { i ->
                                    isSongFavoriteByIdentifier(midList[i])
                                }
                            }

                            !singleMid.isNullOrBlank() -> {
                                booleanArrayOf(isSongFavoriteByIdentifier(singleMid))
                            }

                            else -> {
                                val isFav = PlaybackManager.isSongFavorite(PlaybackManager.currentSong.value?.songMid)
                                booleanArrayOf(isFav)
                            }
                        }
                    Bundle().apply {
                        putInt("code", 0)
                        putBooleanArray("data", boolArray)
                    }
                }

                "getFavouriteFolderId", "getFavoriteFolderId" -> {
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", "fav_folder_101")
                    }
                }

                "getFolderList" -> {
                    handleGetFolderList(params)
                }

                "getPlayList" -> {
                    val page = params?.getInt("page", 0) ?: 0
                    buildBoundedSongListBundle(PlaybackManager.playlist.value, page = page)
                }

                "getSongList", "getUserSongList" -> {
                    handleGetSongList(params)
                }

                "getPlayMode", "getLoopMode" -> {
                    val mode = QQMusicDataConverter.convertLoopModeToQQMode(PlaybackManager.loopMode.value)
                    Bundle().apply {
                        putInt("code", 0)
                        putInt("data", mode)
                        putInt("playMode", mode)
                    }
                }

                "setPlayMode", "setLoopMode", "switchPlayMode" -> {
                    handleSetPlayMode(params)
                }

                "requestAuth" -> {
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", "")
                    }
                }

                "getLoginState" -> {
                    val state = if (org.melodist.api.UserSession.isLoggedIn) 2 else 0
                    Bundle().apply {
                        putInt("code", 0)
                        putInt("data", state)
                    }
                }

                "isQQMusicForeground" -> {
                    val fg = if (org.melodist.data.AppLifecycleManager.isForeground.value) 1 else 0
                    Bundle().apply {
                        putInt("code", 0)
                        putInt("data", fg)
                    }
                }

                else -> {
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", "")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing action: $act", e)
            Bundle().apply {
                putInt("code", -1)
                putString("msg", e.message ?: "Unknown error")
            }
        }
    }

    override fun executeAsync(
        action: String?,
        params: Bundle?,
        callback: IQQMusicApiCallback?,
    ) {
        Log.i(TAG, "executeAsync: action=$action, params=$params")
        if (action == "getLyricWithId" && callback != null) {
            val requestedSongId = extractSongIdFromParams(params)
            scope.launch(Dispatchers.IO) {
                var lyrics = PlaybackManager.lyrics.value
                val currSong = PlaybackManager.currentSong.value
                val targetMid =
                    if (requestedSongId.isNotBlank() && currSong != null &&
                        (QQMusicDataConverter.resolveSongId(currSong) == requestedSongId || currSong.songMid == requestedSongId)
                    ) {
                        currSong.songMid
                    } else if (requestedSongId.isNotBlank()) {
                        requestedSongId
                    } else {
                        currSong?.songMid.orEmpty()
                    }

                if (lyrics.isEmpty() && targetMid.isNotBlank()) {
                    lyrics = LyricCacheManager.getLyrics(targetMid).orEmpty()
                }
                if (lyrics.isEmpty()) {
                    withTimeoutOrNull(2500L) {
                        PlaybackManager.lyrics.first { it.isNotEmpty() }
                    }?.let {
                        lyrics = it
                    }
                }
                val lrcText = QQMusicDataConverter.formatLyricsToLrc(lyrics)
                val result =
                    Bundle().apply {
                        putInt("code", 0)
                        putString("data", lrcText)
                    }
                try {
                    callback.onReturn(result)
                } catch (e: Exception) {
                    Log.e(TAG, "Error invoking callback for getLyricWithId", e)
                }
            }
            return
        }

        if (action == "search" && callback != null) {
            handleSearchAsync(params, callback)
            return
        }

        if ((action == "getSongList" || action == "getUserSongList") && callback != null) {
            handleGetSongListAsync(params, callback)
            return
        }

        val result = execute(action, params)
        if (callback != null) {
            try {
                callback.onReturn(result)
            } catch (e: Exception) {
                Log.e(TAG, "Error invoking callback for action: $action", e)
            }
        }
    }

    override fun registerEventListener(
        events: MutableList<String>?,
        listener: IQQMusicApiEventListener?,
    ): Bundle = eventNotifier.registerEventListener(events, listener)

    override fun unregisterEventListener(
        events: MutableList<String>?,
        listener: IQQMusicApiEventListener?,
    ): Bundle = eventNotifier.unregisterEventListener(listener)

    private fun extractSongIdFromParams(params: Bundle?): String =
        when {
            params?.containsKey("songId") == true -> params.getString("songId").orEmpty()
            params?.containsKey("song_id") == true -> params.getString("song_id").orEmpty()
            params?.containsKey("id") == true -> params.getString("id").orEmpty()
            else -> ""
        }

    private fun handlePlaySongAtIndex(
        params: Bundle?,
        defaultIndex: Int = -1,
    ) {
        val index =
            when {
                params?.containsKey("index") == true -> params.getInt("index", defaultIndex)
                params?.containsKey("playIndex") == true -> params.getInt("playIndex", defaultIndex)
                params?.containsKey("musicIndex") == true -> params.getInt("musicIndex", defaultIndex)
                else -> defaultIndex
            }
        val midList = params?.getStringArrayList("midList")
        val songIdList = params?.getStringArrayList("songIdList")
        val singleId =
            params?.getString("mid")
                ?: params?.getString("songMid")
                ?: params?.getString("songId")
        val targetIdentifiers =
            midList
                ?: songIdList
                ?: singleId?.takeIf { it.isNotBlank() }?.let { arrayListOf(it) }

        runOnMain {
            if (index >= 0) {
                val fetchedList = librarySearchHandler.lastFetchedSongList
                val dailySongs = DailyRecommendCacheManager.recommendFlow.value.songs
                val currentPlaylist = PlaybackManager.playlist.value
                val favSongs = UserLibraryCacheManager.favoriteSongsFlow.value
                val localSongs = LocalMusicManager.getScannedSongs()
                val downloadSongs = DownloadManager.completedTasks.value.map { it.song }

                fun findSongByIdentifier(id: String): Song? =
                    fetchedList.find { matchesSongIdentifier(it, id) }
                        ?: dailySongs.find { matchesSongIdentifier(it, id) }
                        ?: favSongs.find { matchesSongIdentifier(it, id) }
                        ?: currentPlaylist.find { matchesSongIdentifier(it, id) }
                        ?: localSongs.find { matchesSongIdentifier(it, id) }
                        ?: downloadSongs.find { matchesSongIdentifier(it, id) }
                        ?: librarySearchHandler.lastSearchResults.find { matchesSongIdentifier(it, id) }

                fun isSameSong(
                    a: Song?,
                    b: Song?,
                ): Boolean {
                    if (a == null || b == null) return false
                    return a.songMid == b.songMid ||
                        QQMusicDataConverter.resolveSongId(a) == QQMusicDataConverter.resolveSongId(b)
                }

                if (!targetIdentifiers.isNullOrEmpty()) {
                    val matchedList = targetIdentifiers.mapNotNull { findSongByIdentifier(it) }
                    if (matchedList.isNotEmpty()) {
                        val safeIndex = index.coerceIn(0, matchedList.size - 1)
                        val currSong = PlaybackManager.currentSong.value
                        val isPlayingCurrent = isSameSong(matchedList[safeIndex], currSong)
                        val targetIndex =
                            if (isPlayingCurrent && matchedList.size > 1) {
                                (safeIndex + 1) % matchedList.size
                            } else {
                                safeIndex
                            }
                        val fullMatch = resolveFullPlaylistIfSubset(matchedList, matchedList[targetIndex])
                        if (fullMatch != null) {
                            PlaybackManager.setPlaylist(fullMatch.first, startIndex = fullMatch.second)
                        } else {
                            PlaybackManager.setPlaylist(matchedList, startIndex = targetIndex)
                        }
                    } else {
                        Log.w(TAG, "handlePlaySongAtIndex: no songs matched for ${targetIdentifiers.size} identifiers")
                    }
                    return@runOnMain
                }

                if (index < currentPlaylist.size) {
                    val currSong = PlaybackManager.currentSong.value
                    val isPlayingCurrent = isSameSong(currentPlaylist[index], currSong)
                    val targetIndex =
                        if (isPlayingCurrent && currentPlaylist.size > 1) {
                            (index + 1) % currentPlaylist.size
                        } else {
                            index
                        }
                    PlaybackManager.playSong(currentPlaylist[targetIndex])
                }
            }
        }
    }

    private fun handleFavoriteChange(
        params: Bundle?,
        isAdd: Boolean,
    ) {
        val midList = params?.getStringArrayList("midList")
        val singleMid =
            when {
                params?.containsKey("mid") == true -> params.getString("mid")
                params?.containsKey("songMid") == true -> params.getString("songMid")
                else -> null
            }

        runOnMain {
            val currSong = PlaybackManager.currentSong.value
            val normalizedId =
                when {
                    !midList.isNullOrEmpty() -> midList.first().substringBefore('|').trim()
                    !singleMid.isNullOrBlank() -> singleMid.substringBefore('|').trim()
                    else -> null
                }
            val targetSong =
                if (!normalizedId.isNullOrBlank()) {
                    if (currSong != null && matchesSongIdentifier(currSong, normalizedId)) {
                        currSong
                    } else {
                        PlaybackManager.playlist.value.find { matchesSongIdentifier(it, normalizedId) }
                            ?: currSong
                    }
                } else {
                    currSong
                }

            if (targetSong != null) {
                val isCurrentFav = PlaybackManager.isSongFavorite(targetSong.songMid)
                Log.i(TAG, "handleFavoriteChange: isAdd=$isAdd, song=${targetSong.name}, currentFav=$isCurrentFav")
                if (isAdd != isCurrentFav) {
                    PlaybackManager.toggleSongFavorite(targetSong)
                    eventNotifier.notifyFavoriteStateChanged(targetSong, isAdd)
                }
            } else {
                Log.w(TAG, "handleFavoriteChange: targetSong is null, midList=$midList, singleMid=$singleMid")
            }
        }
    }

    private fun handleGetFolderList(params: Bundle?): Bundle = librarySearchHandler.handleGetFolderList(params)

    private fun handleGetSongList(params: Bundle?): Bundle = librarySearchHandler.handleGetSongList(params)

    private fun handleGetSongListAsync(
        params: Bundle?,
        callback: IQQMusicApiCallback,
    ) = librarySearchHandler.handleGetSongListAsync(params, callback)

    private fun handleVoicePlay(params: Bundle?) = librarySearchHandler.handleVoicePlay(params)

    private fun handleSetPlayMode(params: Bundle?): Bundle {
        val rawMode = extractPlayModeFromParams(params)
        val targetLoopMode = QQMusicDataConverter.convertQQModeToLoopMode(rawMode)
        runOnMain {
            if (targetLoopMode != null) {
                PlaybackManager.setLoopMode(targetLoopMode)
            } else {
                PlaybackManager.cycleLoopMode()
            }
        }
        val currentQQMode =
            QQMusicDataConverter.convertLoopModeToQQMode(
                targetLoopMode ?: PlaybackManager.loopMode.value,
            )
        return Bundle().apply {
            putInt("code", 0)
            putInt("data", currentQQMode)
            putInt("playMode", currentQQMode)
        }
    }

    private fun extractPlayModeFromParams(params: Bundle?): Int {
        if (params == null) return -1
        val keys = listOf("playMode", "mode", "data", "loopMode")
        for (key in keys) {
            if (!params.containsKey(key)) continue
            val intVal = params.getInt(key, -1)
            if (intVal in 0..2) return intVal
            val strVal = params.getString(key)
            val parsed = strVal?.toIntOrNull()
            if (parsed != null && parsed in 0..2) return parsed
        }
        return -1
    }

    private fun handleSearchAsync(
        params: Bundle?,
        callback: IQQMusicApiCallback,
    ) = librarySearchHandler.handleSearchAsync(params, callback)

    private fun handleSearchSync(params: Bundle?): Bundle = librarySearchHandler.handleSearchSync(params)

    private fun buildBoundedSongListBundle(
        songs: List<Song>,
        page: Int = 0,
        includeCount: Boolean = false,
    ): Bundle = librarySearchHandler.buildBoundedSongListBundle(songs, page = page, includeCount = includeCount)

    private fun matchesSongIdentifier(
        song: Song,
        identifier: String,
    ): Boolean =
        song.songMid == identifier ||
            QQMusicDataConverter.resolveSongId(song) == identifier ||
            (song.songId > 0L && song.songId.toString() == identifier)

    private fun isSongFavoriteByIdentifier(rawIdentifier: String): Boolean {
        val id = rawIdentifier.substringBefore('|').trim()
        if (id.isBlank()) return false
        if (PlaybackManager.isSongFavorite(id)) return true
        val curr = PlaybackManager.currentSong.value
        if (curr != null && matchesSongIdentifier(curr, id)) {
            return PlaybackManager.isSongFavorite(curr.songMid)
        }
        val matched = PlaybackManager.playlist.value.find { matchesSongIdentifier(it, id) }
        return matched != null && PlaybackManager.isSongFavorite(matched.songMid)
    }

    private fun resolveFullPlaylistIfSubset(
        matchedList: List<Song>,
        targetSong: Song,
    ): Pair<List<Song>, Int>? {
        val fullList = librarySearchHandler.lastFetchedSongList
        if (fullList.size <= matchedList.size) return null
        val fullKeys = fullList.mapTo(HashSet(fullList.size)) { songKey(it) }
        if (!matchedList.all { songKey(it) in fullKeys }) return null
        val targetKey = songKey(targetSong)
        val fullIndex = fullList.indexOfFirst { songKey(it) == targetKey }.coerceAtLeast(0)
        return fullList to fullIndex
    }

    private fun songKey(song: Song): String = song.songMid.ifBlank { song.songId.toString() }

    companion object {
        private const val TAG = "MelodistQQMusicDispatcher"
    }
}
