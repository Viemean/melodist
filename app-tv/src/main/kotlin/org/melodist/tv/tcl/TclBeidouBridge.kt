package org.melodist.tv.tcl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.data.AppSettingsManager
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.playback.PlaybackMediaItemFactory
import java.io.File

/**
 * 灵控桌面（T-UI / Beidou）媒体元数据与实时歌词、进度同步桥接。
 */
object TclBeidouBridge {
    private const val META_DATA_ALBUM_PIC = "META_DATA_ALBUM_PIC"
    private const val KEY_SONG_PIC_BITMAP = "BEIDOU_METADATA_KEY_SONG_PIC_BITMAP"
    private const val KEY_HAS_LYRICS = "BEIDOU_METADATA_KET_HAS_LYRICS"
    private const val EVENT_ON_POSITION = "onPosition"
    private const val EVENT_ON_LYRIC_ROW_CHANGE = "onLyricRowChange"
    private const val KEY_LYRIC_CONTENT = "lyricContent"

    private const val MAX_ART_SIDE_PX = 256

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedArtMid: String? = null

    @Volatile
    private var cachedArtBitmap: Bitmap? = null

    fun clearCachedArt() {
        cachedArtMid = null
        cachedArtBitmap = null
    }

    fun init() {
        if (initialized) return
        initialized = true

        PlaybackMediaItemFactory.extraMetadataProvider = { song, lyrics ->
            buildBeidouExtras(song, lyrics)
        }

        // 后台异步预解码本地封面并限制尺寸，避免主线程 I/O 与 Binder 事务超限
        scope.launch {
            PlaybackManager.currentSong
                .map { song -> song?.let { it.songMid to it.coverUrl } }
                .distinctUntilChanged()
                .collect { pair ->
                    if (pair == null) return@collect
                    val (songMid, coverUrl) = pair
                    if (!coverUrl.startsWith("file://")) return@collect
                    if (cachedArtMid == songMid && cachedArtBitmap?.isRecycled == false) return@collect
                    decodeAndRefreshMetadata(songMid, coverUrl)
                }
        }

        // 同步秒级播放进度至灵控桌面音乐卡片
        scope.launch {
            PlaybackManager.currentPositionMs
                .map { (it / 1000L).toInt().coerceAtLeast(0) }
                .distinctUntilChanged()
                .collect { posSec ->
                    if (PlaybackManager.isPlaying.value) {
                        PlaybackManager.sendLegacySessionEvent(
                            EVENT_ON_POSITION,
                            Bundle().apply { putInt(EVENT_ON_POSITION, posSec) },
                        )
                    }
                }
        }

        // 同步当前高亮歌词行至灵控桌面音乐卡片
        scope.launch {
            combine(
                PlaybackManager.lyrics,
                PlaybackManager.currentPositionMs,
                AppSettingsManager.settings
                    .map { it.showBilingualLyrics && it.islandLyricTransOnly }
                    .distinctUntilChanged(),
            ) { lyrics, posMs, translationOnly ->
                findCurrentLyricLine(lyrics, posMs, translationOnly)
            }.distinctUntilChanged()
                .collect { lineText ->
                    if (!lineText.isNullOrBlank()) {
                        PlaybackManager.sendLegacySessionEvent(
                            EVENT_ON_LYRIC_ROW_CHANGE,
                            Bundle().apply {
                                putStringArrayList(KEY_LYRIC_CONTENT, arrayListOf(lineText))
                            },
                        )
                    }
                }
        }
    }

    private fun buildBeidouExtras(
        song: Song,
        lyrics: List<LyricLine>,
    ): Bundle =
        Bundle().apply {
            if (song.singer.isNotBlank()) {
                putString(MediaMetadata.METADATA_KEY_AUTHOR, song.singer)
            }
            val coverUrl = song.coverUrl
            if (coverUrl.startsWith("http://") || coverUrl.startsWith("https://")) {
                putString(META_DATA_ALBUM_PIC, coverUrl)
                putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, coverUrl)
            } else if (coverUrl.startsWith("file://")) {
                getCachedLocalBitmap(song.songMid, coverUrl)?.let { bitmap ->
                    putParcelable(KEY_SONG_PIC_BITMAP, bitmap)
                }
            }
            putLong(KEY_HAS_LYRICS, if (lyrics.isNotEmpty()) 1L else 0L)
        }

    private fun getCachedLocalBitmap(
        songMid: String,
        fileUri: String,
    ): Bitmap? {
        if (cachedArtMid == songMid && cachedArtBitmap?.isRecycled == false) {
            return cachedArtBitmap
        }
        scope.launch {
            decodeAndRefreshMetadata(songMid, fileUri)
        }
        return null
    }

    private suspend fun decodeAndRefreshMetadata(
        songMid: String,
        fileUri: String,
    ) {
        val decoded =
            withContext(Dispatchers.IO) {
                decodeLocalBitmapBounded(songMid, fileUri)
            } ?: return
        if (decoded.isRecycled) return
        withContext(Dispatchers.Main) {
            val currentSong = PlaybackManager.currentSong.value ?: return@withContext
            if (currentSong.songMid == songMid) {
                PlaybackManager.updateCurrentMediaMetadata(currentSong)
            }
        }
    }

    private fun decodeLocalBitmapBounded(
        songMid: String,
        fileUri: String,
    ): Bitmap? {
        if (cachedArtMid == songMid && cachedArtBitmap?.isRecycled == false) {
            return cachedArtBitmap
        }
        val path = fileUri.removePrefix("file://").substringBefore('?')
        val file = File(path)
        if (!file.exists() || file.length() !in 1..(2 * 1024 * 1024)) {
            return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        if (maxSide <= 0) return null
        var sampleSize = 1
        while (maxSide / sampleSize > MAX_ART_SIDE_PX * 2) {
            sampleSize *= 2
        }
        val opts =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        val decoded = BitmapFactory.decodeFile(path, opts) ?: return null
        val finalBitmap =
            if (maxOf(decoded.width, decoded.height) > MAX_ART_SIDE_PX) {
                val scale = MAX_ART_SIDE_PX.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
                val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { scaled ->
                    if (scaled !== decoded) {
                        decoded.recycle()
                    }
                }
            } else {
                decoded
            }
        cachedArtMid = songMid
        cachedArtBitmap = finalBitmap
        return finalBitmap
    }

    private fun findCurrentLyricLine(
        lyrics: List<LyricLine>,
        posMs: Long,
        translationOnly: Boolean,
    ): String? {
        val idx = if (lyrics.isEmpty()) -1 else lyrics.indexOfLast { it.timestampMs <= posMs }
        return if (idx < 0) {
            null
        } else {
            val line = lyrics[idx]
            if (translationOnly) {
                line.transText.trim().ifBlank { line.text }
            } else {
                line.text
            }
        }
    }
}
