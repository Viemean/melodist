package org.melodist.tv.tcl

import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.search
import org.melodist.playback.PlaybackLoopMode
import org.melodist.playback.PlaybackManager
import org.melodist.tv.TvScreenDestination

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

    private const val CONTROL_PLAY = 0
    private const val CONTROL_PAUSE = 1
    private const val CONTROL_PREVIOUS = 2
    private const val CONTROL_NEXT = 3
    private const val CONTROL_FAST_FORWARD = 7
    private const val CONTROL_FAST_BACKWARD = 8
    private const val CONTROL_STOP = 9
    private const val CONTROL_SEEK_TO = 10
    private const val CONTROL_SINGLE_CYCLE = 101
    private const val CONTROL_ORDER_PLAY = 103
    private const val CONTROL_RANDOM_PLAY = 105

    private val _navigationEvents = MutableSharedFlow<TvScreenDestination>(extraBufferCapacity = 4)
    val navigationEvents = _navigationEvents.asSharedFlow()

    fun handleIntent(
        intent: Intent?,
        scope: CoroutineScope,
    ): Boolean {
        val uri = intent?.data ?: return false
        if (uri.scheme != SCHEME_MUSIC_TV) return false
        val action = uri.getQueryParameter("action")?.toIntOrNull() ?: return false
        Log.d(TAG, "Handling musictv uri: $uri")
        when (action) {
            ACTION_MUSIC_CONTROL -> {
                handleControl(uri)
            }

            ACTION_SEARCH, ACTION_PLAY_SONG -> {
                handleSearchAndPlay(uri, scope)
            }

            ACTION_OPEN_MAIN -> {
                _navigationEvents.tryEmit(TvScreenDestination.Home)
            }

            ACTION_OPEN_LIKE -> {
                _navigationEvents.tryEmit(TvScreenDestination.Playlist(categoryId = "favorites"))
            }

            ACTION_OPEN_RECENT_PLAY -> {
                _navigationEvents.tryEmit(
                    TvScreenDestination.Playlist(
                        categoryId = "recent",
                        title = "最近播放",
                        subtitle = "最近听过的单曲",
                    ),
                )
            }

            ACTION_OPEN_SETTING -> {
                _navigationEvents.tryEmit(TvScreenDestination.Settings)
            }
        }
        return true
    }

    private fun handleControl(uri: Uri) {
        val m0 = uri.getQueryParameter("m0")?.toIntOrNull() ?: return
        val m1 = uri.getQueryParameter("m1")?.toIntOrNull() ?: 0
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

    private fun handleSearchAndPlay(
        uri: Uri,
        scope: CoroutineScope,
    ) {
        val keyword = extractSearchKeyword(uri)
        if (keyword.isEmpty()) {
            _navigationEvents.tryEmit(TvScreenDestination.Search)
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val songs = MusicApiService().search(keyword, page = 1, pageSize = 20)
                withContext(Dispatchers.Main) {
                    if (songs.isNotEmpty()) {
                        PlaybackManager.setPlaylist(songs, startIndex = 0)
                        _navigationEvents.tryEmit(TvScreenDestination.Player)
                    } else {
                        _navigationEvents.tryEmit(TvScreenDestination.Search)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Voice search failed for keyword=$keyword", e)
            }
        }
    }

    private fun extractSearchKeyword(uri: Uri): String {
        val direct =
            uri.getQueryParameter("search_key")
                ?: uri.getQueryParameter("keyword")
                ?: uri.getQueryParameter("query")
                ?: uri.getQueryParameter("m0")
        if (!direct.isNullOrBlank()) return direct.trim()
        val singer = uri.getQueryParameter("singer_name").orEmpty().trim()
        val song = uri.getQueryParameter("song_name").orEmpty().trim()
        return listOf(singer, song).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
