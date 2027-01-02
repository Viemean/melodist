package org.melodist.mobile.connect

import android.util.Log
import kotlinx.coroutines.CancellationException
import org.melodist.api.MusicApiService
import org.melodist.api.getLyrics
import org.melodist.api.getPlayUrl
import org.melodist.connect.model.AudioSourceDescriptor
import org.melodist.connect.model.AudioSourceType
import org.melodist.connect.model.LyricsSyncPayload
import org.melodist.data.LocalMusicManager
import org.melodist.data.LyricCacheManager
import org.melodist.data.WebDavManager
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import java.io.File

/**
 * 远程投屏与接管场景的媒体源解析器，负责转换本地、WebDAV 与离线代理的流地址及歌词载荷。
 */
internal object RemoteMediaSourceResolver {
    private const val TAG = "RemoteMediaSourceResolver"

    fun prepareSongForTv(
        song: Song,
        streamServer: LocalAudioStreamServer?,
        isOfflineMode: Boolean,
    ): Song {
        val server = streamServer ?: return resolveWebDavCoverLocally(song)
        var updated = resolveWebDavCoverLocally(song)
        val coverUrl = updated.coverUrl
        if (coverUrl.isNotBlank()) {
            if (coverUrl.startsWith("file://") || coverUrl.startsWith("/")) {
                updated = updated.copy(coverUrl = server.buildLocalCoverUrl(coverUrl))
            } else if (isOfflineMode && (coverUrl.startsWith("http://") || coverUrl.startsWith("https://"))) {
                updated = updated.copy(coverUrl = server.buildProxyStreamUrl(coverUrl))
            }
        }
        val isTrueLocal = updated.isLocal || updated.songMid.startsWith("local_")
        val isWebDavSong = updated.isWebDav || updated.songMid.startsWith("webdav_")
        if (isTrueLocal) {
            if (updated.mediaMid.startsWith("http://") || updated.mediaMid.startsWith("https://")) {
                return updated
            }
            val localPath =
                updated.localFilePath.takeIf { !it.isNullOrBlank() }
                    ?: LocalMusicManager
                        .getScannedSongs()
                        .find { it.songMid == song.songMid }
                        ?.localFilePath
            if (!localPath.isNullOrBlank()) {
                val streamUrl = server.buildLocalAudioStreamUrl(localPath)
                updated =
                    updated.copy(
                        localFilePath = localPath,
                        mediaMid = streamUrl,
                    )
            }
        } else if (isWebDavSong) {
            if (!updated.mediaMid.startsWith("http://") && !updated.mediaMid.startsWith("https://")) {
                val serverId = updated.songMid.removePrefix("webdav_").substringBeforeLast('_')
                val href = updated.mediaMid.ifBlank { updated.localFilePath.orEmpty() }
                if (serverId.isNotBlank() && href.isNotBlank()) {
                    val streamUrl = server.buildWebDavStreamUrl(serverId, href)
                    updated = updated.copy(mediaMid = streamUrl)
                }
            }
        } else {
            if (updated.localFilePath != null) {
                updated = updated.copy(localFilePath = null)
            }
        }
        return updated
    }

    fun resolveWebDavCoverLocally(song: Song): Song {
        if (!song.isWebDav) return song
        val coverUrl = song.coverUrl
        if (coverUrl.startsWith("http://") || coverUrl.startsWith("https://")) {
            return song
        }
        if (coverUrl.startsWith("file://")) {
            val f = File(coverUrl.removePrefix("file://"))
            if (f.exists() && f.length() > 0L) return song
        }
        val serverId = song.songMid.removePrefix("webdav_").substringBeforeLast('_')
        val href = song.mediaMid.ifBlank { song.localFilePath.orEmpty() }
        val servers = WebDavManager.getServers()
        val server =
            servers.find { it.id == serverId }
                ?: WebDavManager.getActiveServer()
                ?: servers.firstOrNull()
                ?: return song
        if (href.isNotBlank()) {
            val cachedCover = WebDavManager.getSongCoverPath(server.id, href)
            if (!cachedCover.isNullOrBlank()) {
                return song.copy(coverUrl = cachedCover)
            }
        }
        return song
    }

    suspend fun resolveAudioSource(
        song: Song,
        streamServer: LocalAudioStreamServer?,
        isOfflineMode: Boolean,
        apiService: MusicApiService,
        qualityTier: AudioQualityTier? = null,
    ): AudioSourceDescriptor {
        if (song.mediaMid.startsWith("http://") || song.mediaMid.startsWith("https://")) {
            return AudioSourceDescriptor(
                sourceType = AudioSourceType.STREAM_PROXY,
                streamUrl = song.mediaMid,
            )
        }
        val isTrueLocal = song.isLocal || song.songMid.startsWith("local_")
        val filePath =
            song.localFilePath
                ?: if (isTrueLocal) {
                    LocalMusicManager
                        .getScannedSongs()
                        .find { it.songMid == song.songMid }
                        ?.localFilePath
                } else {
                    null
                }

        if (isTrueLocal && !filePath.isNullOrBlank() && streamServer != null) {
            return AudioSourceDescriptor(
                sourceType = AudioSourceType.STREAM_PROXY,
                streamUrl = streamServer.buildLocalAudioStreamUrl(filePath),
            )
        }

        if (song.isWebDav && streamServer != null) {
            val serverId = song.songMid.removePrefix("webdav_").substringBeforeLast('_')
            val href = song.mediaMid.ifBlank { song.localFilePath.orEmpty() }
            if (serverId.isNotBlank() && href.isNotBlank()) {
                return AudioSourceDescriptor(
                    sourceType = AudioSourceType.STREAM_PROXY,
                    streamUrl = streamServer.buildWebDavStreamUrl(serverId, href),
                )
            }
        }

        if (isOfflineMode && streamServer != null) {
            val cachedPath = song.localFilePath?.takeIf { File(it).exists() }
            if (!cachedPath.isNullOrBlank()) {
                return AudioSourceDescriptor(
                    sourceType = AudioSourceType.STREAM_PROXY,
                    streamUrl = streamServer.buildLocalAudioStreamUrl(cachedPath),
                )
            }
            try {
                val targetTier = qualityTier ?: AudioQualityTier.SQ
                val res = apiService.getPlayUrl(song.songMid, mediaMid = song.mediaMid, preferredTier = targetTier)
                val targetUrl = res.url
                if (!targetUrl.isNullOrBlank()) {
                    return AudioSourceDescriptor(
                        sourceType = AudioSourceType.STREAM_PROXY,
                        streamUrl = streamServer.buildProxyStreamUrl(targetUrl),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to resolve online stream proxy for TV", e)
            }
        }

        return AudioSourceDescriptor(sourceType = AudioSourceType.DIRECT_API)
    }

    suspend fun loadLyricsSyncPayload(
        song: Song,
        apiService: MusicApiService,
    ): LyricsSyncPayload? {
        val cached = LyricCacheManager.getLyrics(song.songMid)
        val lyrics =
            if (!cached.isNullOrEmpty()) {
                cached
            } else if (!song.isLocal && !song.songMid.startsWith("local_") && !song.isWebDav) {
                val fetched = apiService.getLyrics(song.songMid, song.songId, songName = song.name, singer = song.singer)
                if (fetched.isNotEmpty()) {
                    LyricCacheManager.saveLyrics(song.songMid, fetched)
                }
                fetched
            } else {
                emptyList()
            }
        return if (lyrics.isNotEmpty()) {
            LyricsSyncPayload(
                songMid = song.songMid,
                title = song.name,
                singer = song.singer,
                lyrics = lyrics,
            )
        } else {
            null
        }
    }
}
