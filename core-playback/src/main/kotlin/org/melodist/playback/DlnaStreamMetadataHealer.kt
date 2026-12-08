package org.melodist.playback

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.melodist.api.AudioMetadataParser
import org.melodist.api.LyricParser
import org.melodist.api.MusicApiService
import org.melodist.api.WebDavService
import org.melodist.api.acr.AcousticRecognizeClient
import org.melodist.api.getLyrics
import org.melodist.data.AppSettingsManager
import org.melodist.data.CoverCompressor
import org.melodist.data.LyricCacheManager
import org.melodist.data.pipeline.AudioMetadataPipeline
import org.melodist.model.LyricLine
import org.melodist.model.Song
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * DLNA 流媒体元数据与歌词补全器。
 * 依次尝试读取音频流内嵌标签/封面/歌词与 ACR 声学识别，并回写至当前播放状态。
 */
internal class DlnaStreamMetadataHealer(
    private val scope: CoroutineScope,
    private val apiService: MusicApiService,
    private val getAppContext: () -> Context?,
    private val getCurrentSong: () -> Song?,
    private val setCurrentSong: (Song) -> Unit,
    private val getCurrentLyrics: () -> List<LyricLine>,
    private val onLyricsUpdated: (List<LyricLine>) -> Unit,
    private val onOffsetCalibrated: (Long) -> Unit,
    private val onUpdateMediaMetadata: (Song) -> Unit,
    private val onLoadLyricsForSong: (Song) -> Unit,
) {
    private val acrClient = AcousticRecognizeClient()
    private val httpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

    private var healJob: Job? = null

    fun triggerHeal(
        song: Song,
        streamUrl: String,
        hasExplicitMetadata: Boolean,
    ) {
        healJob?.cancel()
        healJob =
            scope.launch(Dispatchers.IO) {
                val ctx = getAppContext() ?: return@launch
                var sampleFile: File? = null
                try {
                    val needsMetadata = !hasExplicitMetadata || isArtistMissing(song.singer)
                    val needsCover = song.coverUrl.isBlank() && song.rawCoverUrl.isBlank()
                    val autoMatchLyrics = AppSettingsManager.settings.value.enableAutoMatchLyrics

                    if (!needsMetadata && !needsCover && !autoMatchLyrics) return@launch

                    sampleFile = downloadStreamSample(ctx, song.songMid, streamUrl)
                    if (sampleFile == null || !sampleFile.exists() || sampleFile.length() < MIN_SAMPLE_BYTES) {
                        return@launch
                    }
                    if (getCurrentSong()?.songMid != song.songMid) return@launch

                    var workingSong = song
                    var embeddedLyricsText: String? = null
                    var extractedCoverPath: String? = null

                    val headerBytes = readHeaderBytes(sampleFile)
                    val parsedHeader = AudioMetadataParser.parse(headerBytes)
                    embeddedLyricsText =
                        parsedHeader.lyrics?.takeIf { it.isNotBlank() }
                            ?: WebDavService.extractEmbeddedLyricsFromBytes(headerBytes)

                    val retrieverMeta = extractWithRetriever(sampleFile)
                    val tagTitle = parsedHeader.title?.trim()?.ifBlank { null } ?: retrieverMeta?.title?.trim()?.ifBlank { null }
                    val tagArtist = parsedHeader.artist?.trim()?.ifBlank { null } ?: retrieverMeta?.artist?.trim()?.ifBlank { null }
                    val tagAlbum = parsedHeader.album?.trim()?.ifBlank { null } ?: retrieverMeta?.album?.trim()?.ifBlank { null }
                    val pictureBytes = parsedHeader.pictureBytes ?: retrieverMeta?.pictureBytes

                    if (needsCover && pictureBytes != null && pictureBytes.isNotEmpty()) {
                        extractedCoverPath = saveCoverToCache(ctx, workingSong.songMid, pictureBytes)
                    }

                    workingSong =
                        applyMetadataPatch(
                            base = workingSong,
                            replaceTitle = !hasExplicitMetadata,
                            newTitle = tagTitle,
                            newArtist = tagArtist,
                            newAlbum = tagAlbum,
                            newCoverUrl = extractedCoverPath,
                        )

                    val parsedEmbeddedLyrics =
                        if (!embeddedLyricsText.isNullOrBlank()) {
                            LyricParser.parseMergedLyrics(embeddedLyricsText, null)
                        } else {
                            emptyList()
                        }

                    applySongUpdateIfCurrent(workingSong, parsedEmbeddedLyrics)

                    val stillNeedsMetadata = isArtistMissing(workingSong.singer) || workingSong.name.isBlank()
                    val stillNeedsCover = workingSong.coverUrl.isBlank() && workingSong.rawCoverUrl.isBlank()
                    val shouldRunAcr = autoMatchLyrics || stillNeedsMetadata || stillNeedsCover

                    if (shouldRunAcr) {
                        val acrMatched =
                            runAcrRecognitionAndEnrich(
                                baseSong = workingSong,
                                sampleFile = sampleFile,
                            )
                        val stillNeedsLyrics =
                            autoMatchLyrics &&
                                (parsedEmbeddedLyrics.isEmpty() || LyricParser.isPlaceholderLyrics(parsedEmbeddedLyrics))
                        if (!acrMatched && !stillNeedsMetadata && stillNeedsLyrics) {
                            withContext(Dispatchers.Main) {
                                if (getCurrentSong()?.songMid == workingSong.songMid) {
                                    onLoadLyricsForSong(workingSong)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "DLNA metadata heal failed for ${song.songMid}", e)
                } finally {
                    try {
                        sampleFile?.delete()
                    } catch (e: Exception) {
                        Log.d(TAG, "Failed to delete DLNA sample file", e)
                    }
                }
            }
    }

    private suspend fun runAcrRecognitionAndEnrich(
        baseSong: Song,
        sampleFile: File,
    ): Boolean {
        val sliceResult = AudioSliceExtractor.extractSliceWithTime(sampleFile) ?: return false
        val acrResult = acrClient.search(sliceResult.feature)
        if (!acrResult.success || acrResult.song == null || acrResult.inlier < MIN_ACR_INLIER) {
            Log.d(
                TAG,
                "ACR did not match DLNA stream: inlier=${acrResult.inlier}, error=${acrResult.errorMessage}",
            )
            return false
        }

        val acrSong = acrResult.song!!
        val officialMid = acrSong.songMid
        val acrCover =
            acrSong.coverUrl
                .ifBlank {
                    acrSong.albumMid
                        .takeIf { it.isNotBlank() }
                        ?.let { MusicApiService.getAlbumCoverUrl(it) }
                        .orEmpty()
                }.ifBlank { null }

        val enrichedSong =
            baseSong.copy(
                name = acrSong.name.ifBlank { baseSong.name },
                singer = acrSong.singer.ifBlank { baseSong.singer },
                album = acrSong.album.ifBlank { baseSong.album },
                coverUrl = acrCover ?: baseSong.coverUrl,
                rawCoverUrl = acrCover ?: baseSong.rawCoverUrl,
                albumMid = acrSong.albumMid.ifBlank { baseSong.albumMid },
            )

        var officialLyrics: List<LyricLine> = emptyList()
        if (officialMid.isNotBlank()) {
            val fetched =
                try {
                    apiService.getLyrics(officialMid)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to fetch official lyrics for mid=$officialMid", e)
                    emptyList()
                }
            if (fetched.isNotEmpty() && !LyricParser.isPlaceholderLyrics(fetched)) {
                officialLyrics = fetched
                val calculatedOffset = Math.round((acrResult.offsetSeconds - sliceResult.startSeconds) * 1000.0)
                val finalOffset = if (abs(calculatedOffset) < 150L) 0L else calculatedOffset
                LyricCacheManager.saveLyricOffsetMs(baseSong.songMid, finalOffset)
                withContext(Dispatchers.Main) {
                    if (getCurrentSong()?.songMid == baseSong.songMid) {
                        onOffsetCalibrated(finalOffset)
                    }
                }
            }
        }

        applySongUpdateIfCurrent(enrichedSong, officialLyrics, forceReplaceLyrics = true)
        Log.i(TAG, "ACR enriched DLNA track: ${enrichedSong.name} - ${enrichedSong.singer} (mid=$officialMid)")
        return true
    }

    private suspend fun applySongUpdateIfCurrent(
        updatedSong: Song,
        newLyrics: List<LyricLine>,
        forceReplaceLyrics: Boolean = false,
    ) {
        withContext(Dispatchers.Main) {
            val current = getCurrentSong() ?: return@withContext
            if (current.songMid != updatedSong.songMid) return@withContext

            if (updatedSong != current) {
                setCurrentSong(updatedSong)
                onUpdateMediaMetadata(updatedSong)
            }
            if (newLyrics.isNotEmpty() && (forceReplaceLyrics || LyricCacheManager.isBetterQuality(newLyrics, getCurrentLyrics()))) {
                onLyricsUpdated(newLyrics)
                LyricCacheManager.saveLyrics(updatedSong.songMid, newLyrics)
            }
        }
    }

    private fun applyMetadataPatch(
        base: Song,
        replaceTitle: Boolean,
        newTitle: String?,
        newArtist: String?,
        newAlbum: String?,
        newCoverUrl: String?,
        newAlbumMid: String? = null,
    ): Song {
        val nextName =
            if ((replaceTitle || base.name.isBlank()) && !newTitle.isNullOrBlank()) {
                newTitle
            } else {
                base.name
            }
        val nextArtist =
            if (isArtistMissing(base.singer) && !newArtist.isNullOrBlank()) {
                newArtist
            } else {
                base.singer
            }
        val nextAlbum =
            if (base.album.isBlank() && !newAlbum.isNullOrBlank()) {
                newAlbum
            } else {
                base.album
            }
        val nextCover =
            if (base.coverUrl.isBlank() && !newCoverUrl.isNullOrBlank()) {
                newCoverUrl
            } else {
                base.coverUrl
            }
        val nextRawCover =
            if (base.rawCoverUrl.isBlank() && !newCoverUrl.isNullOrBlank()) {
                newCoverUrl
            } else {
                base.rawCoverUrl
            }
        val nextAlbumMid =
            if (base.albumMid.isBlank() && !newAlbumMid.isNullOrBlank()) {
                newAlbumMid
            } else {
                base.albumMid
            }
        return base.copy(
            name = nextName,
            singer = nextArtist,
            album = nextAlbum,
            coverUrl = nextCover,
            rawCoverUrl = nextRawCover,
            albumMid = nextAlbumMid,
        )
    }

    private fun extractWithRetriever(file: File): org.melodist.data.pipeline.ParsedAudioMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            AudioMetadataPipeline.parseFromRetriever(
                retriever = retriever,
                fallbackTitle = "",
                fallbackArtist = "",
                fallbackAlbum = "",
            )
        } catch (e: Exception) {
            Log.d(TAG, "Retriever failed for ${file.name}", e)
            null
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                Log.d(TAG, "Failed to release MediaMetadataRetriever", e)
            }
        }
    }

    private fun saveCoverToCache(
        ctx: Context,
        songMid: String,
        bytes: ByteArray,
    ): String? =
        try {
            val coverDir = File(ctx.cacheDir, "dlna_covers").apply { mkdirs() }
            val safeName = songMid.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val target = File(coverDir, "$safeName.webp")
            val ok = CoverCompressor.compressToWebp(bytes, target)
            if (ok && target.exists() && target.length() > 0L) {
                "file://${target.absolutePath}?t=${System.currentTimeMillis()}"
            } else {
                val rawTarget = File(coverDir, "$safeName.jpg")
                rawTarget.writeBytes(bytes)
                "file://${rawTarget.absolutePath}?t=${System.currentTimeMillis()}"
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cache DLNA embedded cover", e)
            null
        }

    private fun downloadStreamSample(
        ctx: Context,
        songMid: String,
        streamUrl: String,
    ): File? {
        val sampleDir = File(ctx.cacheDir, "dlna_samples").apply { mkdirs() }
        val ext =
            streamUrl
                .substringBefore('?')
                .substringAfterLast('/', "")
                .substringAfterLast('.', "")
                .lowercase()
                .takeIf { it in SUPPORTED_EXTS } ?: "audio"
        val safeName = songMid.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val outFile = File(sampleDir, "${safeName}_${System.currentTimeMillis()}.$ext")

        val request =
            Request
                .Builder()
                .url(streamUrl)
                .addHeader("Range", "bytes=0-${MAX_SAMPLE_BYTES - 1}")
                .build()
        return try {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (total < MAX_SAMPLE_BYTES) {
                            val toRead = minOf(buf.size.toLong(), MAX_SAMPLE_BYTES - total).toInt()
                            val n = input.read(buf, 0, toRead)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            total += n
                        }
                    }
                }
            }
            outFile
        } catch (e: Exception) {
            try {
                outFile.delete()
            } catch (deleteErr: Exception) {
                Log.d(TAG, "Failed to delete partial DLNA sample", deleteErr)
            }
            Log.w(TAG, "Failed to sample DLNA stream: $streamUrl", e)
            null
        }
    }

    private fun readHeaderBytes(file: File): ByteArray {
        val len = file.length().coerceAtMost(HEADER_READ_BYTES).toInt()
        if (len <= 0) return ByteArray(0)
        val buffer = ByteArray(len)
        file.inputStream().use { fis ->
            var read = 0
            while (read < len) {
                val r = fis.read(buffer, read, len - read)
                if (r <= 0) break
                read += r
            }
            return if (read == len) buffer else buffer.copyOf(read)
        }
    }

    private fun isArtistMissing(artist: String): Boolean = artist.isBlank() || artist == "DLNA 投屏" || artist == "未知歌手" || artist == "Unknown"

    companion object {
        private const val TAG = "DlnaMetadataHealer"
        private const val MIN_ACR_INLIER = 15
        private const val MIN_SAMPLE_BYTES = 32 * 1024L
        private const val HEADER_READ_BYTES = 512 * 1024L
        private const val MAX_SAMPLE_BYTES = 4 * 1024 * 1024L
        private val SUPPORTED_EXTS = setOf("mp3", "flac", "wav", "m4a", "mp4", "aac", "ogg", "opus")
    }
}
