package org.melodist.tv.tcl

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.getArtistSongList
import org.melodist.api.getSongDetail
import org.melodist.api.getSongsBySongIds
import org.melodist.api.resolveSongMvVid
import org.melodist.api.search
import org.melodist.api.searchArtists
import org.melodist.model.Song
import org.melodist.playback.PlaybackLoopMode
import org.melodist.playback.PlaybackManager
import org.melodist.tv.TvScreenDestination
import org.melodist.tv.ui.TvMvLaunchArgs
import java.net.URLDecoder

/**
 * 小T助手 `musictv://` 语音点歌与播控指令路由器。
 */
object TclVoiceRouter {
    private const val TAG = "TclVoiceRouter"
    private const val SCHEME_MUSIC_TV = "musictv"

    private const val ACTION_OPEN_MAIN = 0
    private const val ACTION_OPEN_LIKE = 7
    private const val ACTION_SEARCH = 8
    private const val ACTION_OPEN_RECENT_PLAY = 9
    private const val ACTION_OPEN_SETTING = 10
    private const val ACTION_PLAY_SONG = 11
    private const val ACTION_MUSIC_CONTROL = 20
    private const val ACTION_MV_CONTROL = 21

    private const val CONTROL_PLAY = 0
    private const val CONTROL_PAUSE = 1
    private const val CONTROL_PREVIOUS = 2
    private const val CONTROL_NEXT = 3
    private const val CONTROL_OPEN_MV = 4
    private const val CONTROL_ADD_FAVORITE = 5
    private const val CONTROL_REMOVE_FAVORITE = 6
    private const val CONTROL_FAST_FORWARD = 7
    private const val CONTROL_FAST_BACKWARD = 8
    private const val CONTROL_STOP = 9
    private const val CONTROL_SEEK_TO = 10
    private const val CONTROL_SINGLE_CYCLE = 101
    private const val CONTROL_ORDER_PLAY = 103
    private const val CONTROL_RANDOM_PLAY = 105

    data class MvVoiceControlCommand(
        val action: Int,
        val valueSec: Int = 0,
    )

    const val MV_CMD_PLAY = 0
    const val MV_CMD_PAUSE = 1
    const val MV_CMD_FAST_FORWARD = 7
    const val MV_CMD_FAST_BACKWARD = 8
    const val MV_CMD_SEEK_TO = 10

    @Volatile
    var isMvPlayerActive: Boolean = false

    private val _navigationEvents = Channel<TvScreenDestination>(capacity = Channel.BUFFERED)
    val navigationEvents = _navigationEvents.receiveAsFlow()

    private val _mvEvents = Channel<TvMvLaunchArgs>(capacity = Channel.BUFFERED)
    val mvEvents = _mvEvents.receiveAsFlow()

    private val _mvControlEvents = Channel<MvVoiceControlCommand>(capacity = Channel.BUFFERED)
    val mvControlEvents = _mvControlEvents.receiveAsFlow()

    private var voiceSearchJob: kotlinx.coroutines.Job? = null
    private var openMvJob: kotlinx.coroutines.Job? = null

    fun handleIntent(
        intent: Intent?,
        scope: CoroutineScope,
        context: Context? = null,
    ): Boolean {
        val uri = intent?.data ?: return false
        if (uri.scheme != SCHEME_MUSIC_TV || !uri.isHierarchical) return false
        val action = uri.getQueryParameter("action")?.toIntOrNull() ?: return false
        Log.d(TAG, "Handling musictv uri: $uri")
        when (action) {
            ACTION_MUSIC_CONTROL, ACTION_MV_CONTROL -> {
                handleControl(action, uri, scope, context)
            }

            ACTION_SEARCH -> {
                handleSearchAndPlay(uri, intent.extras, isPlaySongAction = false, scope = scope, context = context)
            }

            ACTION_PLAY_SONG -> {
                handleSearchAndPlay(uri, intent.extras, isPlaySongAction = true, scope = scope, context = context)
            }

            ACTION_OPEN_MAIN -> {
                _navigationEvents.trySend(TvScreenDestination.Home)
            }

            ACTION_OPEN_LIKE -> {
                _navigationEvents.trySend(TvScreenDestination.Playlist(categoryId = "favorites"))
            }

            ACTION_OPEN_RECENT_PLAY -> {
                _navigationEvents.trySend(
                    TvScreenDestination.Playlist(
                        categoryId = "recent",
                        title = "最近播放",
                        subtitle = "最近听过的单曲",
                    ),
                )
            }

            ACTION_OPEN_SETTING -> {
                _navigationEvents.trySend(TvScreenDestination.Settings)
            }
        }
        return true
    }

    private fun handleControl(
        action: Int,
        uri: Uri,
        scope: CoroutineScope,
        context: Context?,
    ) {
        val m0 = uri.getQueryParameter("m0")?.toIntOrNull() ?: return
        val m1 = uri.getQueryParameter("m1")?.toIntOrNull() ?: 0
        val routeToMv =
            (action == ACTION_MV_CONTROL || isMvPlayerActive) &&
                (
                    m0 == CONTROL_PLAY || m0 == CONTROL_PAUSE || m0 == CONTROL_STOP || m0 == CONTROL_FAST_FORWARD || m0 == CONTROL_FAST_BACKWARD ||
                        m0 == CONTROL_SEEK_TO
                )
        if (routeToMv) {
            val mappedAction =
                when (m0) {
                    CONTROL_PLAY -> MV_CMD_PLAY
                    CONTROL_PAUSE, CONTROL_STOP -> MV_CMD_PAUSE
                    CONTROL_FAST_FORWARD -> MV_CMD_FAST_FORWARD
                    CONTROL_FAST_BACKWARD -> MV_CMD_FAST_BACKWARD
                    CONTROL_SEEK_TO -> MV_CMD_SEEK_TO
                    else -> m0
                }
            _mvControlEvents.trySend(MvVoiceControlCommand(action = mappedAction, valueSec = m1))
            return
        }
        when (m0) {
            CONTROL_PLAY -> {
                PlaybackManager.play()
            }

            CONTROL_PAUSE, CONTROL_STOP -> {
                PlaybackManager.pause()
            }

            CONTROL_PREVIOUS -> {
                PlaybackManager.playPrevious()
            }

            CONTROL_NEXT -> {
                PlaybackManager.playNext()
            }

            CONTROL_OPEN_MV -> {
                val song = PlaybackManager.currentSong.value ?: return
                if (song.isLocal || song.isWebDav) return
                openMvJob?.cancel()
                openMvJob =
                    scope.launch(Dispatchers.IO) {
                        try {
                            val vid = song.mvVid.ifBlank { MusicApiService.shared.resolveSongMvVid(song.songMid) }
                            withContext(Dispatchers.Main) {
                                if (vid.isNotBlank()) {
                                    _mvEvents.trySend(
                                        TvMvLaunchArgs(
                                            vid = vid,
                                            title = song.name,
                                            artist = song.singer,
                                            coverUrl = song.coverUrl,
                                        ),
                                    )
                                } else if (context != null) {
                                    Toast.makeText(context, "当前歌曲暂无 MV", Toast.LENGTH_SHORT).show()
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.w(TAG, "CONTROL_OPEN_MV failed", e)
                        }
                    }
            }

            CONTROL_ADD_FAVORITE -> {
                PlaybackManager.currentSong.value?.let { song ->
                    if (!PlaybackManager.isSongFavorite(song.songMid)) {
                        PlaybackManager.toggleSongFavorite(song)
                    }
                }
            }

            CONTROL_REMOVE_FAVORITE -> {
                PlaybackManager.currentSong.value?.let { song ->
                    if (PlaybackManager.isSongFavorite(song.songMid)) {
                        PlaybackManager.toggleSongFavorite(song)
                    }
                }
            }

            CONTROL_FAST_FORWARD -> {
                val deltaMs = (if (m1 > 0) m1 else 15) * 1000L
                PlaybackManager.seekTo(PlaybackManager.currentPositionMs.value + deltaMs)
            }

            CONTROL_FAST_BACKWARD -> {
                val deltaMs = (if (m1 > 0) m1 else 15) * 1000L
                PlaybackManager.seekTo((PlaybackManager.currentPositionMs.value - deltaMs).coerceAtLeast(0L))
            }

            CONTROL_SEEK_TO -> {
                PlaybackManager.seekTo(m1.coerceAtLeast(0) * 1000L)
            }

            CONTROL_SINGLE_CYCLE -> {
                PlaybackManager.setLoopMode(PlaybackLoopMode.SingleRepeat)
            }

            CONTROL_ORDER_PLAY -> {
                PlaybackManager.setLoopMode(PlaybackLoopMode.ListRepeat)
            }

            CONTROL_RANDOM_PLAY -> {
                PlaybackManager.setLoopMode(PlaybackLoopMode.Shuffle)
            }
        }
    }

    private const val SEARCH_PAGE_SIZE = 20
    private const val ARTIST_PAGE_SIZE = 50
    private val SONG_MID_REGEX = Regex("^[0-9A-Za-z]{14}$")

    private data class DirectSongTargets(
        val songIds: List<Long> = emptyList(),
        val songMid: String = "",
    ) {
        val isEmpty: Boolean get() = songIds.isEmpty() && songMid.isEmpty()
    }

    private fun handleSearchAndPlay(
        uri: Uri,
        extras: Bundle?,
        isPlaySongAction: Boolean,
        scope: CoroutineScope,
        context: Context?,
    ) {
        val directTargets = extractDirectSongTargets(uri, extras, isPlaySongAction)
        val keyword = extractSearchKeyword(uri, extras, isPlaySongAction)
        if (directTargets.isEmpty && keyword.isEmpty()) {
            if (context != null) {
                Toast.makeText(context, "未获取到点歌关键词", Toast.LENGTH_SHORT).show()
            }
            _navigationEvents.trySend(TvScreenDestination.Search)
            return
        }
        voiceSearchJob?.cancel()
        voiceSearchJob =
            scope.launch(Dispatchers.IO) {
                try {
                    val api = MusicApiService.shared
                    val directSongs =
                        if (!directTargets.isEmpty) {
                            resolveDirectSongs(api, directTargets)
                        } else {
                            emptyList()
                        }
                    if (directSongs.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            if (directSongs.size > 1) {
                                PlaybackManager.setPlaylist(directSongs, startIndex = 0)
                            } else {
                                PlaybackManager.insertAndPlay(directSongs.first())
                            }
                            _navigationEvents.trySend(TvScreenDestination.Player)
                        }
                        return@launch
                    }
                    if (keyword.isEmpty()) {
                        withContext(Dispatchers.Main) {
                            if (context != null) {
                                Toast.makeText(context, "语音点歌未找到歌曲", Toast.LENGTH_SHORT).show()
                            }
                            _navigationEvents.trySend(TvScreenDestination.Search)
                        }
                        return@launch
                    }
                    val songs = api.search(keyword, page = 1, pageSize = SEARCH_PAGE_SIZE)
                    val artistMatches =
                        songs.filter { it.singer.contains(keyword, ignoreCase = true) }
                    val isArtistQuery =
                        songs.isNotEmpty() &&
                            songs.take(5).count { it.singer.contains(keyword, ignoreCase = true) } >= 3 &&
                            !songs.first().name.contains(keyword, ignoreCase = true) &&
                            artistMatches.size >= 3
                    val artistPlaylist =
                        if (isArtistQuery) {
                            resolveArtistSongs(api, keyword, artistMatches)
                        } else {
                            null
                        }
                    withContext(Dispatchers.Main) {
                        if (songs.isNotEmpty()) {
                            if (artistPlaylist != null) {
                                PlaybackManager.setPlaylist(artistPlaylist, startIndex = 0)
                            } else {
                                PlaybackManager.insertAndPlay(songs.first())
                            }
                            _navigationEvents.trySend(TvScreenDestination.Player)
                        } else {
                            if (context != null) {
                                Toast.makeText(context, "语音点歌未找到：$keyword", Toast.LENGTH_SHORT).show()
                            }
                            _navigationEvents.trySend(TvScreenDestination.Search)
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Voice search failed for keyword=$keyword, uri=$uri", e)
                }
            }
    }

    private suspend fun resolveDirectSongs(
        api: MusicApiService,
        targets: DirectSongTargets,
    ): List<Song> {
        if (targets.songMid.isNotEmpty()) {
            val detail = api.getSongDetail(songMid = targets.songMid)
            if (detail != null) return listOf(detail)
        }
        if (targets.songIds.size == 1) {
            val detail = api.getSongDetail(songId = targets.songIds.first())
            if (detail != null) return listOf(detail)
        }
        if (targets.songIds.isNotEmpty()) {
            val batch = api.getSongsBySongIds(targets.songIds)
            if (batch.isNotEmpty()) return batch
        }
        return emptyList()
    }

    private fun extractDirectSongTargets(
        uri: Uri,
        extras: Bundle?,
        isPlaySongAction: Boolean,
    ): DirectSongTargets {
        val midParam =
            listOf("song_mid", "songmid", "songMid", "mid")
                .firstNotNullOfOrNull { param -> getParam(uri, extras, param) }
        if (!midParam.isNullOrBlank()) {
            return DirectSongTargets(songMid = decodeIfEncoded(midParam))
        }
        val idParamNames =
            buildList {
                add("song_id")
                add("songid")
                add("songId")
                add("current")
                add("songlist")
                if (isPlaySongAction) {
                    add("m1")
                    add("m0")
                }
            }
        for (param in idParamNames) {
            val raw = getParam(uri, extras, param) ?: continue
            val decoded = decodeIfEncoded(raw)
            if (SONG_MID_REGEX.matches(decoded)) {
                return DirectSongTargets(songMid = decoded)
            }
            val ids =
                decoded
                    .split(',', ';', '|')
                    .mapNotNull { it.trim().toLongOrNull() }
                    .filter { it >= 1000L }
            if (ids.isNotEmpty()) {
                return DirectSongTargets(songIds = ids)
            }
        }
        return DirectSongTargets()
    }

    private suspend fun resolveArtistSongs(
        api: MusicApiService,
        keyword: String,
        fallbackMatches: List<Song>,
    ): List<Song> {
        val artists = api.searchArtists(keyword, page = 1, pageSize = 5)
        val matchedArtist =
            artists.firstOrNull { it.name.equals(keyword, ignoreCase = true) }
                ?: artists.firstOrNull { it.name.contains(keyword, ignoreCase = true) }
        if (matchedArtist != null) {
            val (singerSongs, _) =
                api.getArtistSongList(
                    singerMid = matchedArtist.mid,
                    page = 1,
                    pageSize = ARTIST_PAGE_SIZE,
                    isHotOrder = true,
                )
            if (singerSongs.isNotEmpty()) {
                return singerSongs
            }
        }
        return fallbackMatches
    }

    private fun extractSearchKeyword(
        uri: Uri,
        extras: Bundle?,
        isPlaySongAction: Boolean,
    ): String {
        val directParams =
            buildList {
                add("search_key")
                add("keyword")
                add("query")
                add("queryText")
                add("key")
                add("m0")
                if (isPlaySongAction) {
                    add("m1")
                }
            }
        val direct =
            directParams.firstNotNullOfOrNull { param ->
                getParam(uri, extras, param)?.takeIf {
                    !it.equals("true", ignoreCase = true) && !it.equals("false", ignoreCase = true)
                }
            }
        if (!direct.isNullOrBlank()) {
            return decodeIfEncoded(direct)
        }
        val singer = (getParam(uri, extras, "singer_name") ?: getParam(uri, extras, "singerName")).orEmpty()
        val song =
            (
                getParam(uri, extras, "song_name")
                    ?: getParam(uri, extras, "songName")
                    ?: getParam(uri, extras, "name")
                    ?: getParam(uri, extras, "title")
            ).orEmpty()
        return listOf(singer, song)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .let(::decodeIfEncoded)
    }

    private fun getParam(
        uri: Uri,
        extras: Bundle?,
        name: String,
    ): String? {
        val queryValue = runCatching { uri.getQueryParameter(name)?.trim() }.getOrNull()
        if (!queryValue.isNullOrEmpty()) return queryValue
        @Suppress("DEPRECATION")
        val extraValue =
            runCatching {
                extras?.get(name)?.toString()?.trim()
            }.getOrNull()
        return extraValue?.takeIf { it.isNotEmpty() }
    }

    private fun decodeIfEncoded(raw: String): String {
        if (!raw.contains('%')) return raw.trim()
        return try {
            URLDecoder.decode(raw, "UTF-8").trim()
        } catch (_: Exception) {
            raw.trim()
        }
    }
}
