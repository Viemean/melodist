package org.melodist.playback

import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.melodist.data.cache.MemoryCacheRegistry
import org.melodist.model.AudioQualityTier
import org.melodist.model.LyricLine
import org.melodist.model.Song
import java.io.File
import java.util.Collections

/**
 * 负责构建 Android Media3 所需的 MediaItem 与 MediaMetadata
 */
object PlaybackMediaItemFactory {
    private const val MAX_ARTWORK_BYTES = 2 * 1024 * 1024L
    private const val ARTWORK_CACHE_CAPACITY = 8

    var extraMetadataProvider: ((song: Song, lyrics: List<LyricLine>) -> Bundle?)? = null

    private val artworkCache: MutableMap<String, ByteArray> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, ByteArray>(ARTWORK_CACHE_CAPACITY, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > ARTWORK_CACHE_CAPACITY
            },
        )

    init {
        MemoryCacheRegistry.register(
            "PlaybackMediaItemFactory.artwork",
            onClear = { artworkCache.clear() },
        )
    }

    internal fun clearArtworkCacheForTest() {
        artworkCache.clear()
    }

    internal fun readLocalArtworkBytes(coverUrl: String): ByteArray? {
        val file = File(coverUrl.removePrefix("file://").substringBefore('?'))
        if (!file.exists()) return null
        val len = file.length()
        if (len !in 1..MAX_ARTWORK_BYTES) return null
        val cacheKey = "${file.absolutePath}|${file.lastModified()}|$len"
        artworkCache[cacheKey]?.let { return it }
        val bytes = file.readBytes()
        artworkCache[cacheKey] = bytes
        return bytes
    }

    fun buildMediaMetadata(
        song: Song,
        remoteDeviceName: String? = null,
        lyrics: List<LyricLine> = emptyList(),
    ): MediaMetadata {
        val albumDesc =
            if (!remoteDeviceName.isNullOrBlank()) {
                val base = if (song.album.isNotBlank()) song.album else "单曲"
                "$base · 正在 $remoteDeviceName 播放"
            } else {
                song.album
            }

        val builder =
            MediaMetadata
                .Builder()
                .setTitle(song.name)
                .setArtist(song.singer)
                .setDisplayTitle(song.name)
                .setAlbumTitle(albumDesc)

        val extras = extraMetadataProvider?.invoke(song, lyrics)
        if (extras != null && !extras.isEmpty) {
            builder.setExtras(extras)
        }

        val coverUrl = song.coverUrl
        if (coverUrl.isNotBlank()) {
            builder.setArtworkUri(Uri.parse(coverUrl))
            if (coverUrl.startsWith("file://")) {
                try {
                    readLocalArtworkBytes(coverUrl)?.let { bytes ->
                        builder.setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    }
                } catch (e: Exception) {
                    Log.w("PlaybackMediaItemFactory", "Operation failed", e)
                }
            }
        }
        return builder.build()
    }

    fun buildMediaItem(
        uri: Uri?,
        song: Song,
        tier: AudioQualityTier? = null,
        lyrics: List<LyricLine> = emptyList(),
    ): MediaItem {
        val builder =
            MediaItem
                .Builder()
                .setMediaId(song.songMid)
                .setCustomCacheKey(MediaCacheManager.getCacheKey(song.songMid, tier))
                .setMediaMetadata(buildMediaMetadata(song, lyrics = lyrics))
        if (uri != null) {
            builder.setUri(uri)
        }
        return builder.build()
    }

    fun buildMediaItemForSong(
        song: Song,
        remoteDeviceName: String? = null,
        lyrics: List<LyricLine> = emptyList(),
    ): MediaItem {
        val uri =
            if (song.coverUrl.isNotBlank()) {
                try {
                    Uri.parse(song.coverUrl)
                } catch (_: Exception) {
                    Uri.EMPTY
                }
            } else {
                Uri.EMPTY
            }
        return MediaItem
            .Builder()
            .setUri(uri)
            .setMediaId(song.songMid)
            .setMediaMetadata(buildMediaMetadata(song, remoteDeviceName, lyrics))
            .build()
    }
}
