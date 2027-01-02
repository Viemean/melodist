package org.melodist.playback

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.melodist.api.LocalMatchQuery
import org.melodist.api.MusicApiService
import org.melodist.api.acr.AcousticRecognizeClient
import org.melodist.api.acr.AcousticRecognizeResult
import org.melodist.api.getLyrics
import org.melodist.api.matchLocalSong
import org.melodist.api.search
import org.melodist.data.cache.CacheDirs
import org.melodist.model.LyricLine
import org.melodist.model.Song
import org.melodist.model.WordSpan
import java.io.File
import java.security.MessageDigest

@Serializable
data class CachedMatchedLyric(
    val songMid: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumMid: String = "",
    val coverUrl: String = "",
    val matchedTimeMs: Long,
    val cacheVersion: Int = 1,
    val lyricLines: List<CachedLyricLine> = emptyList(),
)

@Serializable
data class CachedLyricLine(
    val timestampMs: Long,
    val text: String,
    val transText: String = "",
    val romaText: String = "",
    val words: List<WordSpan> = emptyList(),
) {
    /**
     * 将当前缓存歌词行模型转换为标准歌词实体。
     *
     * @return 转换后的 LyricLine 对象
     */
    fun toLyricLine(): LyricLine = LyricLine(timestampMs, text, transText, romaText, words)
}

data class LocalMatchedAssets(
    val updatedSong: Song? = null,
    val lyrics: List<LyricLine>? = null,
)

/**
 * 本地与 WebDAV 音乐词图与元数据匹配器。
 * 采用文本初筛与音频切片声学指纹 (ACR) 双轨级联机制，
 * 自动匹配在线逐字歌词、补全缺失专辑封面并修正缺失/未知/错误的歌曲信息，
 * 结果持久化至应用私有缓存目录。
 */
object LocalLyricAutoMatcher {
    private const val TAG = "LocalLyricAutoMatcher"
    private const val CURRENT_CACHE_VERSION = 2
    private const val MIN_ACR_INLIER = 15
    private const val RETRY_SLICE_START_SECONDS = 45L
    private const val RETRY_GAP_MS = 300L
    private val json = org.melodist.model.MelodistJson.default
    private val acrClient = AcousticRecognizeClient()
    private val apiService = MusicApiService.shared

    private val UNKNOWN_GENERIC_VALUES =
        setOf(
            "未知",
            "unknown",
            "<unknown>",
            "none",
            "null",
            "n/a",
            "na",
            "untitled",
        )

    private val UNKNOWN_ARTIST_VALUES =
        UNKNOWN_GENERIC_VALUES +
            setOf(
                "未知歌手",
                "未知艺术家",
                "unknown artist",
                "various",
                "various artists",
                "va",
            )

    private val UNKNOWN_ALBUM_VALUES =
        UNKNOWN_GENERIC_VALUES +
            setOf(
                "未知专辑",
                "unknown album",
                "本地音乐",
                "本地歌曲",
                "webdav",
                "music",
                "download",
                "downloads",
                "storage",
                "emulated",
                "0",
                "cloudmusic",
                "qqmusic",
                "netease",
            )

    private val UNKNOWN_TITLE_VALUES =
        UNKNOWN_GENERIC_VALUES +
            setOf(
                "未知歌曲",
                "未知标题",
                "未知曲目",
                "unknown title",
                "unknown track",
            )

    private val AUDIO_EXT_REGEX =
        Regex("""\.(flac|mp3|wav|m4a|aac|ogg|ape|dsf|dff|opus|wma|alac|aiff)$""", RegexOption.IGNORE_CASE)
    private val TRACK_PREFIX_REGEX =
        Regex("""^(\d{1,3}[\.\s\-_]+|[Tt]rack\s*\d{1,3}[\.\s\-_]*|CD\s*\d+[\.\s\-_]+)""")
    private val GENERIC_TRACK_TITLE_REGEX =
        Regex("""^(track|audio|song|music|rec|recording)?\s*[-_#]?\s*\d{1,4}$""", RegexOption.IGNORE_CASE)

    private var appContext: Context? = null
    private var cacheDir: File? = null

    private suspend fun recognizeLocalSlice(audioFile: File): Pair<AudioSliceResult, AcousticRecognizeResult>? {
        val primarySlice = AudioSliceExtractor.extractSliceWithTime(audioFile) ?: return null
        val primaryResult = acrClient.search(primarySlice.feature)
        if (primaryResult.success && !primaryResult.song?.songMid.isNullOrBlank() && primaryResult.inlier >= MIN_ACR_INLIER) {
            return primarySlice to primaryResult
        }

        // 长前奏或极弱渐入场景，尝试中段 (45s) 单次兜底切片
        val retrySlice = AudioSliceExtractor.extractSliceWithTime(audioFile, preferredStartSeconds = RETRY_SLICE_START_SECONDS) ?: return null
        delay(RETRY_GAP_MS)
        val retryResult = acrClient.search(retrySlice.feature)
        return if (retryResult.success && !retryResult.song?.songMid.isNullOrBlank() && retryResult.inlier >= MIN_ACR_INLIER) {
            retrySlice to retryResult
        } else {
            null
        }
    }

    /**
     * 初始化本地词图自动匹配器并准备磁盘私有缓存目录。
     *
     * @param context 应用上下文对象
     */
    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (cacheDir == null) {
            cacheDir = File(appCtx.cacheDir, CacheDirs.MATCHED_LYRICS).apply { mkdirs() }
        }
    }

    private fun getSafeCacheDir(): File? {
        val dir = cacheDir ?: appContext?.cacheDir?.let { File(it, CacheDirs.MATCHED_LYRICS) } ?: return null
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    internal fun isCoverMissing(song: Song): Boolean = song.coverUrl.isBlank() && song.rawCoverUrl.isBlank()

    internal fun isUnknownOrMissingArtist(artist: String): Boolean {
        val trimmed = artist.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains('\uFFFD')) return true
        return trimmed.lowercase() in UNKNOWN_ARTIST_VALUES
    }

    internal fun isUnknownOrMissingAlbum(album: String): Boolean {
        val trimmed = album.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains('\uFFFD')) return true
        return trimmed.lowercase() in UNKNOWN_ALBUM_VALUES
    }

    internal fun isSuspiciousTitle(
        title: String,
        artist: String,
    ): Boolean {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains('\uFFFD')) return true
        val lower = trimmed.lowercase()
        if (lower in UNKNOWN_TITLE_VALUES) return true
        if (AUDIO_EXT_REGEX.containsMatchIn(trimmed)) return true
        if (GENERIC_TRACK_TITLE_REGEX.matches(trimmed)) return true
        if (TRACK_PREFIX_REGEX.containsMatchIn(trimmed)) return true
        if (isUnknownOrMissingArtist(artist) && (trimmed.contains(" - ") || trimmed.contains(" — "))) return true
        return false
    }

    internal fun needsMetadataRepair(song: Song): Boolean =
        isCoverMissing(song) ||
            isUnknownOrMissingArtist(song.singer) ||
            isUnknownOrMissingAlbum(song.album) ||
            isSuspiciousTitle(song.name, song.singer)

    internal fun needsLyricMatching(currentLyrics: List<LyricLine>): Boolean {
        val isPlaceholder =
            currentLyrics.isEmpty() ||
                (currentLyrics.size == 1 && (currentLyrics[0].text.contains("暂无歌词") || currentLyrics[0].text.isBlank())) ||
                org.melodist.api.LyricParser
                    .isPlaceholderLyrics(currentLyrics)
        if (isPlaceholder) return true
        // 始终尝试将非逐字歌词升级为官方逐字歌词
        return currentLyrics.none { it.isWordSynced }
    }

    /**
     * 判断本地/WebDAV 歌曲是否需要执行词图与信息自动匹配。
     */
    fun needsMatching(
        song: Song,
        currentLyrics: List<LyricLine>,
    ): Boolean {
        val settings = org.melodist.data.AppSettingsManager.settings.value
        if (!settings.enableAutoMatchLyrics) return false
        return needsLyricMatching(currentLyrics) || needsMetadataRepair(song)
    }

    internal fun applyMatchedMetadata(
        song: Song,
        matchedTitle: String,
        matchedArtist: String,
        matchedAlbum: String,
        matchedAlbumMid: String,
        matchedCoverUrl: String,
    ): Song? {
        val resolvedCover =
            matchedCoverUrl.ifBlank {
                matchedAlbumMid
                    .takeIf { it.isNotBlank() }
                    ?.let { MusicApiService.getAlbumCoverUrl(it) }
                    .orEmpty()
            }

        val newName =
            if (isSuspiciousTitle(song.name, song.singer) && matchedTitle.isNotBlank()) {
                matchedTitle
            } else {
                song.name
            }
        val newSinger =
            if (isUnknownOrMissingArtist(song.singer) && matchedArtist.isNotBlank()) {
                matchedArtist
            } else {
                song.singer
            }
        val newAlbum =
            if (isUnknownOrMissingAlbum(song.album) && matchedAlbum.isNotBlank()) {
                matchedAlbum
            } else {
                song.album
            }
        val newAlbumMid =
            if (song.albumMid.isBlank() && matchedAlbumMid.isNotBlank()) {
                matchedAlbumMid
            } else {
                song.albumMid
            }
        val newCoverUrl =
            if (isCoverMissing(song) && resolvedCover.isNotBlank()) {
                resolvedCover
            } else {
                song.coverUrl
            }
        val newRawCoverUrl =
            if (isCoverMissing(song) && resolvedCover.isNotBlank()) {
                resolvedCover
            } else {
                song.rawCoverUrl
            }

        val updated =
            song.copy(
                name = newName,
                singer = newSinger,
                album = newAlbum,
                albumMid = newAlbumMid,
                coverUrl = newCoverUrl,
                rawCoverUrl = newRawCoverUrl,
            )
        return if (updated != song) updated else null
    }

    /**
     * 异步为本地或 WebDAV 歌曲匹配逐字歌词、封面及缺失/错误的歌曲信息。
     *
     * @param song 当前播放歌曲
     * @param audioFile 可读的本地音频文件或已缓存的 WebDAV 文件
     * @param currentLyrics 当前已装载的本地歌词
     * @return 匹配结果（包含需更新的歌曲元数据与/或在线歌词），无需匹配或未命中则返回 null
     */
    suspend fun matchSongAssetsAsync(
        song: Song,
        audioFile: File?,
        currentLyrics: List<LyricLine>,
    ): LocalMatchedAssets? =
        withContext(Dispatchers.IO) {
            if (!needsMatching(song, currentLyrics)) {
                return@withContext null
            }

            val cacheKey = getCacheKey(song)
            val cached = readFromPrivateCache(cacheKey)
            if (cached != null && cached.cacheVersion >= CURRENT_CACHE_VERSION) {
                val updatedSong =
                    applyMatchedMetadata(
                        song = song,
                        matchedTitle = cached.title,
                        matchedArtist = cached.artist,
                        matchedAlbum = cached.album,
                        matchedAlbumMid = cached.albumMid,
                        matchedCoverUrl = cached.coverUrl,
                    )
                val cachedLyrics = cached.lyricLines.map { it.toLyricLine() }.takeIf { it.isNotEmpty() }
                if (updatedSong != null || cachedLyrics != null) {
                    Log.i(TAG, "Loaded matched assets from private cache for: ${song.name}")
                    return@withContext LocalMatchedAssets(updatedSong = updatedSong, lyrics = cachedLyrics)
                }
            }

            var matchedSong: Song? = null
            val cleanTitle = cleanTrackNumber(song.name)
            val hasReliableTitle = cleanTitle.isNotBlank() && cleanTitle.lowercase() !in UNKNOWN_TITLE_VALUES && !GENERIC_TRACK_TITLE_REGEX.matches(cleanTitle)
            val artist = if (!isUnknownOrMissingArtist(song.singer)) song.singer.trim() else ""
            val album = if (!isUnknownOrMissingAlbum(song.album)) song.album.trim() else ""

            // 通道 0：官方本地元数据精准匹配（CID=205361338，免解码结合时长/专辑/文件名匹配）
            if (hasReliableTitle) {
                try {
                    val candidate =
                        apiService.matchLocalSong(
                            LocalMatchQuery(
                                keyId = 1,
                                title = cleanTitle,
                                artist = artist,
                                album = album,
                                durationSeconds = song.durationSeconds,
                                fileName = audioFile?.name.orEmpty(),
                                filePath = audioFile?.absolutePath ?: song.localFilePath.orEmpty(),
                            ),
                        )
                    if (candidate != null && candidate.songMid.isNotBlank()) {
                        matchedSong = candidate
                        Log.i(TAG, "Local metadata matched: ${candidate.name} - ${candidate.singer} (mid=${candidate.songMid})")
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Local metadata match failed for: ${song.name}", e)
                }
            }

            // 通道 1：快速文本搜索试探 (若标签清晰完整)
            if (matchedSong == null && hasReliableTitle && artist.isNotBlank()) {
                try {
                    val query = "$cleanTitle $artist"
                    val candidates = apiService.search(query, page = 1, pageSize = 5)
                    if (candidates.isNotEmpty()) {
                        val best =
                            candidates.firstOrNull { cand ->
                                cand.name.contains(cleanTitle, ignoreCase = true) || cleanTitle.contains(cand.name, ignoreCase = true)
                            } ?: candidates.first()
                        matchedSong = best
                        Log.i(TAG, "Text search matched: ${best.name} - ${best.singer} (mid=${best.songMid})")
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Text search probe failed for: ${song.name}", e)
                }
            }

            // 通道 2：若文本通道未命中，执行音频切片声学指纹识别 (ACR)
            if (matchedSong == null && audioFile != null && audioFile.exists() && audioFile.length() > 64 * 1024L) {
                try {
                    Log.i(TAG, "Invoking audio slice ACR for: ${audioFile.name}")
                    val matched = recognizeLocalSlice(audioFile)
                    if (matched != null) {
                        val (sliceResult, acrResult) = matched
                        val acrSong = acrResult.song!!
                        matchedSong = acrSong
                        Log.i(
                            TAG,
                            "ACR successfully identified: ${acrSong.name} - ${acrSong.singer} (mid=${acrSong.songMid}, inlier=${acrResult.inlier})",
                        )

                        val calculatedOffset = Math.round((acrResult.offsetSeconds - sliceResult.startSeconds) * 1000.0)
                        val finalOffset = if (kotlin.math.abs(calculatedOffset) < 150L) 0L else calculatedOffset
                        org.melodist.data.LyricCacheManager
                            .saveLyricOffsetMs(song.songMid, finalOffset)
                        Log.i(TAG, "ACR auto-calibrated lyric offset for ${song.name}: ${finalOffset}ms")
                    } else {
                        Log.w(TAG, "ACR returned no confident match for: ${audioFile.name}")
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Error performing ACR on ${audioFile.name}", e)
                }
            }

            val resolved = matchedSong ?: return@withContext null
            val resolvedCover =
                resolved.coverUrl.ifBlank {
                    resolved.albumMid
                        .takeIf { it.isNotBlank() }
                        ?.let { MusicApiService.getAlbumCoverUrl(it) }
                        .orEmpty()
                }
            val updatedSong =
                applyMatchedMetadata(
                    song = song,
                    matchedTitle = resolved.name,
                    matchedArtist = resolved.singer,
                    matchedAlbum = resolved.album,
                    matchedAlbumMid = resolved.albumMid,
                    matchedCoverUrl = resolvedCover,
                )

            var finalLyrics: List<LyricLine>? = null
            if (needsLyricMatching(currentLyrics) && resolved.songMid.isNotBlank()) {
                try {
                    val officialLyrics =
                        apiService.getLyrics(
                            songMid = resolved.songMid,
                            songId = resolved.songId,
                            songName = resolved.name,
                            singer = resolved.singer,
                        )
                    if (officialLyrics.isNotEmpty() &&
                        !org.melodist.api.LyricParser
                            .isPlaceholderLyrics(officialLyrics)
                    ) {
                        val currentIsPlaceholder =
                            currentLyrics.isEmpty() ||
                                org.melodist.api.LyricParser
                                    .isPlaceholderLyrics(currentLyrics)
                        val officialIsWordSynced = officialLyrics.any { it.isWordSynced }
                        if (officialIsWordSynced ||
                            currentIsPlaceholder ||
                            org.melodist.data.LyricCacheManager
                                .isBetterQuality(officialLyrics, currentLyrics)
                        ) {
                            finalLyrics = officialLyrics
                        }
                    } else if (officialLyrics.isNotEmpty()) {
                        Log.i(TAG, "Official lyrics is placeholder/instrumental, discarding")
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to fetch official lyrics for mid=${resolved.songMid}", e)
                }
            }

            if (updatedSong != null || finalLyrics != null) {
                saveToPrivateCache(
                    cacheKey = cacheKey,
                    songMid = resolved.songMid,
                    title = resolved.name,
                    artist = resolved.singer,
                    album = resolved.album,
                    albumMid = resolved.albumMid,
                    coverUrl = resolvedCover,
                    lyrics = finalLyrics.orEmpty(),
                )
                return@withContext LocalMatchedAssets(updatedSong = updatedSong, lyrics = finalLyrics)
            }

            return@withContext null
        }

    /**
     * 为本地或 WebDAV 歌曲自动校准官方歌词时间轴偏移量 (Offset in milliseconds)
     * 针对本地音频存在片头静音削减/母带版本差异的情况 (如 5:08 本地文件 vs 5:11 官方数字版)
     * 计算规则：
     * - 若已有校准记录则直接返回 (0 网络开销)
     * - 若本地音频文件存在，提取切片声学指纹与精确起始秒数送入 ACR
     * - 毫秒级差分计算: offsetMs = ((acrOffset - sliceStart) * 1000).toLong()
     * - 误差小于 150ms 保存为 0ms；反之持久化 offsetMs 供歌词平移
     */
    suspend fun calibrateOffsetAsync(
        song: Song,
        audioFile: File?,
    ): Long =
        withContext(Dispatchers.IO) {
            if (!song.isLocal && song.localFilePath.isNullOrBlank() && !song.songMid.startsWith("webdav_")) {
                return@withContext 0L
            }

            if (org.melodist.data.LyricCacheManager
                    .hasLyricOffsetRecord(song.songMid)
            ) {
                return@withContext org.melodist.data.LyricCacheManager
                    .getLyricOffsetMs(song.songMid)
            }

            if (audioFile == null || !audioFile.exists() || !audioFile.canRead() || audioFile.length() < 32 * 1024L) {
                return@withContext 0L
            }

            try {
                Log.i(TAG, "Starting automatic lyric offset calibration for: ${song.name}")
                val matched = recognizeLocalSlice(audioFile)
                if (matched != null) {
                    val (sliceResult, acrResult) = matched
                    val calculatedOffset = Math.round((acrResult.offsetSeconds - sliceResult.startSeconds) * 1000.0)
                    val finalOffset = if (kotlin.math.abs(calculatedOffset) < 150L) 0L else calculatedOffset
                    org.melodist.data.LyricCacheManager
                        .saveLyricOffsetMs(song.songMid, finalOffset)
                    Log.i(
                        TAG,
                        "Successfully calibrated lyric offset for ${song.name}: ${finalOffset}ms (officialOffset=${acrResult.offsetSeconds}s, localStart=${sliceResult.startSeconds}s, inlier=${acrResult.inlier})",
                    )
                    return@withContext finalOffset
                } else {
                    Log.w(TAG, "ACR offset calibration returned no confident match for: ${song.name}, recording 0ms")
                    org.melodist.data.LyricCacheManager
                        .saveLyricOffsetMs(song.songMid, 0L)
                    return@withContext 0L
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to calibrate lyric offset for ${song.name}", e)
                return@withContext 0L
            }
        }

    private fun getCacheKey(song: Song): String {
        val raw = song.localFilePath ?: song.mediaMid.ifBlank { song.songMid }
        return md5(raw)
    }

    private fun md5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun readFromPrivateCache(cacheKey: String): CachedMatchedLyric? {
        val dir = getSafeCacheDir() ?: return null
        val file = File(dir, "$cacheKey.json")
        if (!file.exists() || !file.canRead()) return null

        return try {
            val raw = file.readText(Charsets.UTF_8)
            json.decodeFromString<CachedMatchedLyric>(raw)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read cached match assets: ${file.name}", e)
            null
        }
    }

    private fun saveToPrivateCache(
        cacheKey: String,
        songMid: String,
        title: String,
        artist: String,
        album: String,
        albumMid: String,
        coverUrl: String,
        lyrics: List<LyricLine>,
    ) {
        val dir = getSafeCacheDir() ?: return
        try {
            val file = File(dir, "$cacheKey.json")
            file.parentFile?.mkdirs()
            val cached =
                CachedMatchedLyric(
                    songMid = songMid,
                    title = title,
                    artist = artist,
                    album = album,
                    albumMid = albumMid,
                    coverUrl = coverUrl,
                    matchedTimeMs = System.currentTimeMillis(),
                    cacheVersion = CURRENT_CACHE_VERSION,
                    lyricLines =
                        lyrics.map {
                            CachedLyricLine(
                                timestampMs = it.timestampMs,
                                text = it.text,
                                transText = it.transText,
                                romaText = it.romaText,
                                words = it.words,
                            )
                        },
                )
            file.writeText(json.encodeToString(cached), Charsets.UTF_8)
            Log.i(TAG, "Saved matched assets to private cache: ${file.absolutePath}")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save matched assets cache", e)
        }
    }

    /**
     * 去除诸如 "01. ", "02 - ", "Track 01" 等音轨前缀与音频扩展名
     */
    private fun cleanTrackNumber(name: String): String {
        var clean = name.trim().replace(AUDIO_EXT_REGEX, "")
        clean = clean.replace(Regex("""^\d{1,3}[\.\s\-_]+"""), "")
        clean = clean.replace(Regex("""^[Tt]rack\s*\d{1,3}[\.\s\-_]*"""), "")
        return clean.trim()
    }
}
