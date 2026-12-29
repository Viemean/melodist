package org.melodist.playback

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.LyricParser
import org.melodist.api.MusicApiService
import org.melodist.api.getLyrics
import org.melodist.data.LocalMusicManager
import org.melodist.data.LyricCacheManager
import org.melodist.data.WebDavManager
import org.melodist.model.LyricLine
import org.melodist.model.Song
import java.io.File

class PlaybackLyricsCoordinator(
    private val scope: CoroutineScope,
    private val apiService: MusicApiService,
    private val currentSongProvider: () -> Song?,
    private val onLyricsUpdated: (List<LyricLine>) -> Unit,
    private val onOffsetCalibrated: (Long) -> Unit,
    private val onLyricsLoadedBroadcast: (Pair<Song, List<LyricLine>>) -> Unit,
    private val onSongMetadataUpdated: (Song) -> Unit = {},
) {
    private var lyricLoadJob: Job? = null

    fun loadLyricsForSong(song: Song) {
        lyricLoadJob?.cancel()
        val memoryCached = LyricCacheManager.getMemoryCachedLyrics(song.songMid)
        if (memoryCached != null && memoryCached.isNotEmpty()) {
            onLyricsUpdated(memoryCached)
        } else {
            onLyricsUpdated(emptyList())
        }
        val cachedOffset = LyricCacheManager.getLyricOffsetMs(song.songMid)
        onOffsetCalibrated(cachedOffset)

        lyricLoadJob =
            scope.launch(Dispatchers.IO) {
                try {
                    if (memoryCached.isNullOrEmpty()) {
                        val diskCached = LyricCacheManager.getLyrics(song.songMid)
                        if (!diskCached.isNullOrEmpty()) {
                            deliverLyricsIfCurrent(song, diskCached)
                        }
                    }
                    if (song.songMid.startsWith("webdav_")) {
                        val lrcText = WebDavManager.getSongLyrics(song)
                        val baseLyrics =
                            if (!lrcText.isNullOrBlank()) {
                                LyricParser.parseMergedLyrics(lrcText, null)
                            } else {
                                emptyList()
                            }
                        if (currentSongProvider()?.songMid == song.songMid && baseLyrics.isNotEmpty()) {
                            val current = LyricCacheManager.getLyrics(song.songMid).orEmpty()
                            if (LyricCacheManager.isBetterQuality(baseLyrics, current)) {
                                LyricCacheManager.saveLyrics(song.songMid, baseLyrics)
                                deliverLyricsIfCurrent(song, baseLyrics)
                            }
                        }
                        val server = WebDavManager.getActiveServer()
                        val relativeHref = song.mediaMid.ifBlank { song.localFilePath ?: "" }
                        val validFile =
                            if (server != null && relativeHref.isNotBlank()) {
                                WebDavManager.fetchAudioSliceSample(server, relativeHref)
                            } else {
                                null
                            }

                        val matched = LocalLyricAutoMatcher.matchSongAssetsAsync(song, validFile, baseLyrics)
                        val effectiveSong = matched?.updatedSong ?: song
                        if (matched?.updatedSong != null && currentSongProvider()?.songMid == song.songMid) {
                            Log.i("MelodistPlayback", "Applied auto-matched metadata/cover for WebDAV song: ${effectiveSong.name}")
                            deliverSongMetadataIfCurrent(song.songMid, effectiveSong)
                        }
                        val matchedLyrics = matched?.lyrics
                        if (matchedLyrics != null && matchedLyrics.isNotEmpty() && currentSongProvider()?.songMid == song.songMid) {
                            Log.i("MelodistPlayback", "Applied auto-matched lyrics for WebDAV song: ${effectiveSong.name}")
                            val current = LyricCacheManager.getLyrics(song.songMid).orEmpty()
                            if (LyricCacheManager.isBetterQuality(matchedLyrics, current)) {
                                LyricCacheManager.saveLyrics(song.songMid, matchedLyrics)
                                deliverLyricsIfCurrent(effectiveSong, matchedLyrics)
                            }
                        }
                        if (!LyricCacheManager.hasLyricOffsetRecord(song.songMid)) {
                            val calibratedOffset = LocalLyricAutoMatcher.calibrateOffsetAsync(song, validFile)
                            deliverOffsetIfCurrent(song.songMid, calibratedOffset)
                        } else {
                            deliverOffsetIfCurrent(song.songMid, LyricCacheManager.getLyricOffsetMs(song.songMid))
                        }
                    } else if (!song.localFilePath.isNullOrBlank() || song.isLocal) {
                        val lrcText = LocalMusicManager.getSongLyrics(song)
                        val baseLyrics =
                            if (!lrcText.isNullOrBlank()) {
                                LyricParser.parseMergedLyrics(lrcText, null)
                            } else {
                                emptyList()
                            }
                        if (currentSongProvider()?.songMid == song.songMid && baseLyrics.isNotEmpty()) {
                            val current = LyricCacheManager.getLyrics(song.songMid).orEmpty()
                            if (LyricCacheManager.isBetterQuality(baseLyrics, current)) {
                                LyricCacheManager.saveLyrics(song.songMid, baseLyrics)
                                deliverLyricsIfCurrent(song, baseLyrics)
                            }
                        }
                        val path = song.localFilePath
                        val directFile = if (!path.isNullOrBlank()) File(path.removePrefix("file://")) else null
                        val validFile = if (directFile != null && directFile.exists() && directFile.isFile) directFile else null
                        val matched = LocalLyricAutoMatcher.matchSongAssetsAsync(song, validFile, baseLyrics)
                        val effectiveSong = matched?.updatedSong ?: song
                        if (matched?.updatedSong != null && currentSongProvider()?.songMid == song.songMid) {
                            Log.i("MelodistPlayback", "Applied auto-matched metadata/cover for local song: ${effectiveSong.name}")
                            deliverSongMetadataIfCurrent(song.songMid, effectiveSong)
                        }
                        val matchedLyrics = matched?.lyrics
                        if (matchedLyrics != null && matchedLyrics.isNotEmpty() && currentSongProvider()?.songMid == song.songMid) {
                            Log.i("MelodistPlayback", "Applied auto-matched lyrics for local song: ${effectiveSong.name}")
                            val current = LyricCacheManager.getLyrics(song.songMid).orEmpty()
                            if (LyricCacheManager.isBetterQuality(matchedLyrics, current)) {
                                LyricCacheManager.saveLyrics(song.songMid, matchedLyrics)
                                deliverLyricsIfCurrent(effectiveSong, matchedLyrics)
                            }
                        }
                        if (!LyricCacheManager.hasLyricOffsetRecord(song.songMid)) {
                            val calibratedOffset = LocalLyricAutoMatcher.calibrateOffsetAsync(song, validFile)
                            deliverOffsetIfCurrent(song.songMid, calibratedOffset)
                        } else {
                            deliverOffsetIfCurrent(song.songMid, LyricCacheManager.getLyricOffsetMs(song.songMid))
                        }
                    } else {
                        val onlineLyrics =
                            apiService.getLyrics(
                                song.songMid,
                                song.songId,
                                songName = song.name,
                                singer = song.singer,
                            )
                        if (currentSongProvider()?.songMid == song.songMid && onlineLyrics.isNotEmpty()) {
                            val current = LyricCacheManager.getLyrics(song.songMid).orEmpty()
                            if (current.isEmpty() || LyricCacheManager.isBetterQuality(onlineLyrics, current)) {
                                LyricCacheManager.saveLyrics(song.songMid, onlineLyrics)
                                deliverLyricsIfCurrent(song, onlineLyrics)
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w("MelodistPlayback", "Error loading lyrics for ${song.name}", e)
                }
            }
    }

    fun setExternalLyrics(
        songMid: String,
        lyrics: List<LyricLine>,
        currentLyrics: List<LyricLine>,
        isCurrentSong: Boolean,
    ) {
        if (songMid.isBlank() || lyrics.isEmpty()) return
        if (LyricCacheManager.isBetterQuality(lyrics, currentLyrics)) {
            if (isCurrentSong) {
                onLyricsUpdated(lyrics)
            }
            LyricCacheManager.saveLyrics(songMid, lyrics, isRemoteSynced = true)
        }
    }

    suspend fun prefetchLyrics(song: Song) {
        if (song.songMid.isBlank()) return
        val cached = LyricCacheManager.getLyrics(song.songMid)
        if (!cached.isNullOrEmpty()) return

        try {
            if (song.songMid.startsWith("webdav_")) {
                val lrcText = WebDavManager.getSongLyrics(song)
                if (!lrcText.isNullOrBlank()) {
                    val baseLyrics = LyricParser.parseMergedLyrics(lrcText, null)
                    if (baseLyrics.isNotEmpty()) {
                        LyricCacheManager.saveLyrics(song.songMid, baseLyrics)
                    }
                }
            } else if (!song.localFilePath.isNullOrBlank() || song.isLocal) {
                val lrcText = LocalMusicManager.getSongLyrics(song)
                if (!lrcText.isNullOrBlank()) {
                    val baseLyrics = LyricParser.parseMergedLyrics(lrcText, null)
                    if (baseLyrics.isNotEmpty()) {
                        LyricCacheManager.saveLyrics(song.songMid, baseLyrics)
                    }
                }
            } else {
                val onlineLyrics =
                    apiService.getLyrics(
                        song.songMid,
                        song.songId,
                        songName = song.name,
                        singer = song.singer,
                    )
                if (onlineLyrics.isNotEmpty()) {
                    LyricCacheManager.saveLyrics(song.songMid, onlineLyrics)
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("MelodistPlayback", "Error prefetching lyrics for ${song.name}", e)
        }
    }

    private suspend fun deliverLyricsIfCurrent(
        song: Song,
        lyrics: List<LyricLine>,
    ) {
        withContext(Dispatchers.Main.immediate) {
            if (currentSongProvider()?.songMid == song.songMid) {
                onLyricsUpdated(lyrics)
                onLyricsLoadedBroadcast(song to lyrics)
            }
        }
    }

    private suspend fun deliverSongMetadataIfCurrent(
        songMid: String,
        updatedSong: Song,
    ) {
        withContext(Dispatchers.Main.immediate) {
            if (currentSongProvider()?.songMid == songMid) {
                onSongMetadataUpdated(updatedSong)
            }
        }
    }

    private suspend fun deliverOffsetIfCurrent(
        songMid: String,
        offsetMs: Long,
    ) {
        withContext(Dispatchers.Main.immediate) {
            if (currentSongProvider()?.songMid == songMid) {
                onOffsetCalibrated(offsetMs)
            }
        }
    }

    fun cancel() {
        lyricLoadJob?.cancel()
    }
}
