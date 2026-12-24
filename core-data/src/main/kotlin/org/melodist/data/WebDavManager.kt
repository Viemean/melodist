package org.melodist.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.melodist.api.AudioMetadataParser
import org.melodist.api.WebDavService
import org.melodist.data.cache.CacheDirs
import org.melodist.model.Song
import org.melodist.model.WebDavConfig
import org.melodist.model.WebDavServer
import org.melodist.model.WebDavSongCache
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object WebDavManager {
    private const val TAG = "WebDavManager"
    private const val PREF_NAME = "melodist_webdav_config"
    private const val KEY_CONFIG = "config_json"

    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null
    private var cacheDir: File? = null
    private var coversDir: File? = null
    private var lyricsDir: File? = null
    private val json = org.melodist.model.MelodistJson.default
    private val webDavService = WebDavService()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val configLock = Any()
    private val persistLock = Any()
    private val cachedSongsView = ConcurrentHashMap<String, Pair<List<WebDavSongCache>, List<Song>>>()

    @Volatile
    private var inMemoryConfig = WebDavConfig()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (prefs == null) {
            synchronized(configLock) {
                if (prefs != null) return
                prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                cacheDir = File(appCtx.cacheDir, CacheDirs.WEBDAV)
                coversDir = File(appCtx.cacheDir, CacheDirs.COVERS)
                lyricsDir = File(appCtx.cacheDir, CacheDirs.LYRICS)
                loadConfig()
            }
            scope.launch {
                cacheDir?.mkdirs()
                coversDir?.mkdirs()
                lyricsDir?.mkdirs()
            }
        }
    }

    internal fun extractSafeExtension(
        href: String,
        defaultExt: String = "flac",
    ): String {
        val cleanPath = href.substringBefore('?').substringBefore('#')
        val fileName = cleanPath.substringAfterLast('/')
        val dotIndex = fileName.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex == fileName.lastIndex) return defaultExt
        val candidate = fileName.substring(dotIndex + 1).lowercase()
        return if (candidate.length in 1..8 && candidate.all { it.isLetterOrDigit() }) {
            candidate
        } else {
            defaultExt
        }
    }

    internal fun resolveServerForSong(song: Song): WebDavServer? {
        val servers = inMemoryConfig.servers
        if (song.songMid.startsWith("webdav_")) {
            val rest = song.songMid.removePrefix("webdav_")
            val lastUnderscore = rest.lastIndexOf('_')
            if (lastUnderscore > 0) {
                val parsedServerId = rest.substring(0, lastUnderscore)
                servers.find { it.id == parsedServerId }?.let { return it }
            }
        }
        return getActiveServer()
    }

    private inline fun updateConfig(transform: (WebDavConfig) -> WebDavConfig) {
        synchronized(configLock) {
            val current = inMemoryConfig
            val updated = transform(current)
            if (updated === current) return
            inMemoryConfig = updated
            cachedSongsView.clear()
        }
        scheduleSaveConfig()
    }

    fun getSafeCoversDir(): File {
        val folder = coversDir ?: File(appContext?.cacheDir ?: File("/tmp"), CacheDirs.COVERS)
        if (!folder.exists()) folder.mkdirs()
        return folder
    }

    fun getSafeCacheDir(): File {
        val folder = cacheDir ?: File(appContext?.cacheDir ?: File("/tmp"), CacheDirs.WEBDAV)
        if (!folder.exists()) folder.mkdirs()
        return folder
    }

    private fun safeWriteBytes(
        file: File,
        bytes: ByteArray,
    ) {
        file.parentFile?.mkdirs()
        file.outputStream().use { it.write(bytes) }
    }

    private fun loadConfig() {
        val raw = prefs?.getString(KEY_CONFIG, null)
        if (!raw.isNullOrBlank()) {
            try {
                val decoded = json.decodeFromString<WebDavConfig>(raw)
                synchronized(configLock) {
                    inMemoryConfig = decoded
                    cachedSongsView.clear()
                }
            } catch (e: Exception) {
                Log.w("WebDavManager", "Failed to decode WebDavConfig from preferences, resetting to default", e)
                synchronized(configLock) {
                    inMemoryConfig = WebDavConfig()
                    cachedSongsView.clear()
                }
            }
        }
    }

    private fun scheduleSaveConfig() {
        scope.launch {
            synchronized(persistLock) {
                try {
                    val raw = json.encodeToString(inMemoryConfig)
                    prefs?.edit()?.putString(KEY_CONFIG, raw)?.apply()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("WebDavManager", "Operation failed", e)
                }
            }
        }
    }

    fun getServers(): List<WebDavServer> = inMemoryConfig.servers

    fun getActiveServer(): WebDavServer? {
        val cfg = inMemoryConfig
        val activeId = cfg.activeServerId
        return cfg.servers.find { it.id == activeId } ?: cfg.servers.firstOrNull()
    }

    fun setActiveServer(serverId: String) {
        updateConfig { it.copy(activeServerId = serverId) }
    }

    /**
     * 保存或更新 WebDAV 服务器配置，并自动刷新客户端连接池缓存。
     *
     * @param server 待保存的服务器配置实体（若 ID 为空则自动生成唯一标识）
     */
    fun saveServer(server: WebDavServer) {
        val updatedServer =
            if (server.id.isBlank()) {
                server.copy(
                    id =
                        UUID
                            .randomUUID()
                            .toString()
                            .replace("-", "")
                            .take(16),
                )
            } else {
                server
            }
        WebDavService.invalidateClient(updatedServer.id)
        updateConfig { cfg ->
            val currentServers = cfg.servers.toMutableList()
            val existingIndex = currentServers.indexOfFirst { it.id == updatedServer.id }
            if (existingIndex >= 0) {
                currentServers[existingIndex] = updatedServer
            } else {
                currentServers.add(updatedServer)
            }
            val activeId =
                if (cfg.activeServerId.isNullOrBlank()) {
                    updatedServer.id
                } else {
                    cfg.activeServerId
                }
            cfg.copy(servers = currentServers, activeServerId = activeId)
        }
    }

    /**
     * 删除指定的 WebDAV 服务器配置，并在活动服务器被删时重置活动指针。
     *
     * @param serverId 待移除的服务器唯一 ID
     */
    fun removeServer(serverId: String) {
        WebDavService.invalidateClient(serverId)
        updateConfig { cfg ->
            val currentServers = cfg.servers.filterNot { it.id == serverId }
            val newActiveId =
                if (cfg.activeServerId == serverId) {
                    currentServers.firstOrNull()?.id
                } else {
                    cfg.activeServerId
                }
            cfg.copy(servers = currentServers, activeServerId = newActiveId)
        }
    }

    suspend fun resolvePlaybackUrl(
        server: WebDavServer,
        relativeHref: String,
    ): Pair<String, String?> = webDavService.resolvePlaybackUrl(server, relativeHref)

    /**
     * 获取指定 WebDAV 远端音频在本地的专属缓存文件对象。
     *
     * @param serverId 服务器唯一 ID
     * @param relativeHref 资源相对路径
     * @return 确定性的本地缓存 File 实例
     */
    fun getLocalCacheFile(
        serverId: String,
        relativeHref: String,
    ): File {
        val dir = getSafeCacheDir()
        val ext = extractSafeExtension(relativeHref, "flac")
        val cleanName = (serverId + relativeHref).hashCode().toString().replace("-", "n")
        return File(dir, "$cleanName.$ext")
    }

    /**
     * 获取 WebDAV 音频文件的头部切片样本（本地存在完整缓存直接复用，缺失时通过 HTTP Range 拉取前 1.5MB 样本）。
     *
     * @param server 服务器配置实体
     * @param relativeHref 资源相对路径
     * @return 切片样本 File 对象；网络失败或文件过小时返回 null
     */
    suspend fun fetchAudioSliceSample(
        server: WebDavServer,
        relativeHref: String,
    ): File? =
        withContext(Dispatchers.IO) {
            val local = getLocalCacheFile(server.id, relativeHref)
            if (local.exists() && local.length() > 64 * 1024L) return@withContext local

            val ext = extractSafeExtension(relativeHref, "mp3")
            val cleanName = (server.id + relativeHref).hashCode().toString().replace("-", "n")
            val sliceFile = File(getSafeCacheDir(), "slice_$cleanName.$ext")
            if (sliceFile.exists() && sliceFile.length() > 64 * 1024L) return@withContext sliceFile

            try {
                val bytes = webDavService.fetchRangeBytes(server, relativeHref, 0L, 1_572_863L)
                if (bytes != null && bytes.size > 32 * 1024) {
                    val tmpSlice = File(sliceFile.parentFile, "${sliceFile.name}.tmp_${System.nanoTime()}")
                    try {
                        tmpSlice.writeBytes(bytes)
                        if (!tmpSlice.renameTo(sliceFile)) {
                            sliceFile.writeBytes(bytes)
                        }
                    } finally {
                        if (tmpSlice.exists()) tmpSlice.delete()
                    }
                    sliceFile
                } else {
                    null
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to fetch audio slice sample for $relativeHref", e)
                null
            }
        }

    /**
     * 读取音频切片头部字节流，解析并补充歌曲的内嵌 ID3/Vorbis 元数据、封面缩略图与歌词。
     *
     * @param server 服务器配置实体
     * @param rawCache 原始抓取的基础信息缓存
     * @return 富化元数据后的新歌曲缓存实体
     */
    suspend fun enrichSongMetadata(
        server: WebDavServer,
        rawCache: WebDavSongCache,
    ): WebDavSongCache =
        withContext(Dispatchers.IO) {
            var updated = rawCache
            val ext = extractSafeExtension(rawCache.href, "flac")
            val hash = (server.id + rawCache.href).hashCode().toString().replace("-", "n")
            val tmpHdrFile = File(getSafeCacheDir(), "hdr_${hash}_${System.nanoTime()}.$ext")

            try {
                // 请求头部 256KB
                val headerBytes = webDavService.fetchRangeBytes(server, rawCache.href, 0L, 262143L)
                if (headerBytes != null && headerBytes.isNotEmpty()) {
                    // 纯字节解析器提取 FLAC 与 MP3 标签
                    val parsed = AudioMetadataParser.parse(headerBytes)

                    var finalTitle = parsed.title?.ifBlank { null } ?: rawCache.title
                    var finalArtist = parsed.artist?.ifBlank { null } ?: rawCache.artist
                    var finalAlbum = parsed.album?.ifBlank { null } ?: rawCache.album
                    var finalDur = rawCache.duration
                    var coverPath = rawCache.coverPath
                    var rawCoverPath = rawCache.rawCoverPath

                    // 封面处理：扫描阶段压缩 500px WebP 缩略图，覆盖旧图
                    val coversFolder = getSafeCoversDir()
                    val mod = rawCache.lastModified ?: 0L
                    val baseCoverKey = if (mod > 0L) "${hash}_$mod" else hash

                    fun saveWebDavThumbnail(bytes: ByteArray) {
                        try {
                            val oldCover = rawCache.coverPath
                            if (!oldCover.isNullOrBlank()) {
                                val oldFile = File(oldCover)
                                if (oldFile.exists() && oldFile.parentFile == coversFolder) {
                                    oldFile.delete()
                                }
                            }
                            File(coversFolder, "webdav_$hash.webp").takeIf { it.exists() }?.delete()
                        } catch (_: Exception) {
                        }

                        val path =
                            org.melodist.data.pipeline.AudioMetadataPipeline.saveThumbnailWebp(
                                bytes = bytes,
                                folder = coversFolder,
                                baseHash = baseCoverKey,
                                prefix = "webdav_",
                                overwrite = true,
                            )
                        if (path != null) {
                            coverPath = path
                        }
                    }

                    val parsedPicBytes = parsed.pictureBytes
                    val parsedPicOffset = parsed.pictureOffsetInFile
                    val parsedPicLen = parsed.pictureLength

                    if (parsedPicBytes != null && parsedPicBytes.size > 512) {
                        saveWebDavThumbnail(parsedPicBytes)
                    } else if (parsedPicOffset != null &&
                        parsedPicLen != null &&
                        parsedPicLen > 512 &&
                        parsedPicLen <= 8 * 1024 * 1024
                    ) {
                        // 若内嵌封面声明长度超过 256KB，按偏移量拉取完整图片
                        val picStart = parsedPicOffset
                        val picEnd = picStart + parsedPicLen - 1
                        val picBytes = webDavService.fetchRangeBytes(server, rawCache.href, picStart, picEnd)
                        if (picBytes != null && picBytes.size > 512) {
                            saveWebDavThumbnail(picBytes)
                        }
                    }

                    // 降级使用 MediaMetadataRetriever 提取元数据
                    if (finalArtist.isBlank() || finalArtist == "WebDAV 音频" || coverPath.isNullOrBlank() || finalDur == 0) {
                        safeWriteBytes(tmpHdrFile, headerBytes)
                        val retriever = android.media.MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(tmpHdrFile.absolutePath)
                            val meta =
                                org.melodist.data.pipeline.AudioMetadataPipeline.parseFromRetriever(
                                    retriever = retriever,
                                    fallbackTitle = finalTitle,
                                    fallbackArtist = finalArtist,
                                    fallbackAlbum = finalAlbum,
                                )
                            if (meta.title.isNotBlank() && (finalTitle == rawCache.title || finalTitle.isBlank())) {
                                finalTitle = meta.title
                            }
                            if (meta.artist.isNotBlank() && (finalArtist == "WebDAV 音频" || finalArtist.isBlank())) {
                                finalArtist = meta.artist
                            }
                            if (meta.album.isNotBlank() && (finalAlbum == "WebDAV 专辑" || finalAlbum.isBlank())) {
                                finalAlbum = meta.album
                            }
                            if (meta.durationSeconds > 0 && finalDur == 0) {
                                finalDur = meta.durationSeconds
                            }
                            if (coverPath.isNullOrBlank() && meta.pictureBytes != null) {
                                saveWebDavThumbnail(meta.pictureBytes)
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.w("WebDavManager", "Operation failed", e)
                        } finally {
                            try {
                                retriever.release()
                            } catch (e: Exception) {
                                Log.w("WebDavManager", "Operation failed", e)
                            }
                        }
                    }

                    // 嗅探同目录封面图片
                    if (coverPath.isNullOrBlank()) {
                        val parentFolder = rawCache.href.substringBeforeLast('/', "")
                        val folderCoverBytes = webDavService.fetchRemoteCover(server, parentFolder)
                        if (folderCoverBytes != null && folderCoverBytes.size > 512) {
                            saveWebDavThumbnail(folderCoverBytes)
                        }
                    }

                    // 嗅探内嵌歌词与同目录 .lrc 文件
                    var lyrics = updated.embeddedLyrics
                    if (lyrics.isNullOrBlank()) {
                        if (!parsed.lyrics.isNullOrBlank()) {
                            lyrics = parsed.lyrics
                        } else {
                            val remoteLrc = webDavService.fetchRemoteLrc(server, rawCache.href)
                            if (!remoteLrc.isNullOrBlank()) {
                                lyrics = remoteLrc
                            } else {
                                val embedded = WebDavService.extractEmbeddedLyricsFromBytes(headerBytes)
                                if (!embedded.isNullOrBlank()) {
                                    lyrics = embedded
                                }
                            }
                        }

                        if (!lyrics.isNullOrBlank()) {
                            val lrcDir = lyricsDir ?: File("/tmp/lyrics").apply { mkdirs() }
                            val lrcFile = File(lrcDir, "webdav_$hash.lrc")
                            try {
                                lrcFile.writeText(lyrics)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.w("WebDavManager", "Operation failed", e)
                            }
                        }
                    }

                    updated =
                        updated.copy(
                            title = finalTitle,
                            artist = finalArtist,
                            album = finalAlbum,
                            duration = finalDur,
                            coverPath = coverPath,
                            rawCoverPath = rawCoverPath,
                            embeddedLyrics = lyrics ?: updated.embeddedLyrics,
                        )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("WebDavManager", "Operation failed", e)
            } finally {
                try {
                    if (tmpHdrFile.exists()) tmpHdrFile.delete()
                } catch (e: Exception) {
                    Log.w("WebDavManager", "Operation failed", e)
                }
            }

            updated
        }

    /**
     * 根据服务器 ID 与 href 查询已缓存的 WebDAV 歌曲对象
     */
    fun findCachedSong(
        serverId: String,
        href: String,
    ): Song? {
        val server = inMemoryConfig.servers.find { it.id == serverId } ?: getActiveServer() ?: return null
        val cache = server.cachedSongs.find { it.href == href } ?: return null
        return cache.toSong()
    }

    /**
     * 获取 WebDAV 歌曲歌词内容（本地缓存 -> 内嵌歌词 -> 远程拉取）
     */
    suspend fun getSongLyrics(song: Song): String? =
        withContext(Dispatchers.IO) {
            val server = resolveServerForSong(song) ?: return@withContext null
            val relativeHref = song.mediaMid.ifBlank { song.localFilePath ?: "" }
            if (relativeHref.isBlank()) return@withContext null

            val hash = (server.id + relativeHref).hashCode().toString().replace("-", "n")
            val lrcDir = lyricsDir ?: File("/tmp/lyrics").apply { mkdirs() }
            val lrcFile = File(lrcDir, "webdav_$hash.lrc")
            if (lrcFile.exists() && lrcFile.length() > 0) {
                return@withContext try {
                    lrcFile.readText()
                } catch (_: Exception) {
                    null
                }
            }

            val cachedSong = server.cachedSongs.find { it.href.equals(relativeHref, ignoreCase = true) }
            if (!cachedSong?.embeddedLyrics.isNullOrBlank()) {
                return@withContext cachedSong.embeddedLyrics
            }

            // 尝试从 WebDAV 嗅探同名 .lrc
            val remoteLrc = webDavService.fetchRemoteLrc(server, relativeHref)
            if (!remoteLrc.isNullOrBlank()) {
                try {
                    lrcFile.writeText(remoteLrc)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("WebDavManager", "Operation failed", e)
                }
                return@withContext remoteLrc
            }

            null
        }

    /**
     * 递归扫描指定目录并解析加入 WebDAV 音乐库
     */
    suspend fun scanAndEnrichFolder(
        server: WebDavServer,
        folderHref: String,
        onProgress: ((title: String, current: Int, total: Int) -> Unit)? = null,
    ): List<WebDavSongCache> =
        withContext(Dispatchers.IO) {
            // 递归扫描获取所有音频
            val rawSongs =
                webDavService.scanFolderRecursive(server, folderHref) { status ->
                    onProgress?.invoke(status, 0, 0)
                }

            if (rawSongs.isEmpty()) {
                return@withContext emptyList()
            }

            // 合并去重现存缓存
            val existingMap = server.cachedSongs.associateBy { it.href }.toMutableMap()
            val songsToProcess = mutableListOf<WebDavSongCache>()

            for (song in rawSongs) {
                val existing = existingMap[song.href]
                val isCoverValid =
                    existing?.coverPath?.let { cp ->
                        val f = File(cp)
                        cp.isNotBlank() && f.exists() && f.length() > 0L && !CoverCompressor.isLowResolution(f)
                    } ?: false
                val isModified = song.lastModified != null && existing?.lastModified != null && song.lastModified != existing.lastModified
                if (!isModified && existing != null && existing.duration > 0 && isCoverValid) {
                    // 已具有完整元数据且未修改，保留
                    existingMap[song.href] = existing
                } else {
                    val base = if (isModified) song else (existing ?: song)
                    songsToProcess.add(base)
                }
            }

            val total = songsToProcess.size
            var completed = 0

            // 并发批量嗅探文件头并提取封面/歌词
            val enrichedList: List<WebDavSongCache> =
                coroutineScope {
                    val dispatcher = Dispatchers.IO.limitedParallelism(4)
                    songsToProcess
                        .map { raw ->
                            async(dispatcher) {
                                val enriched = enrichSongMetadata(server, raw)
                                synchronized(songsToProcess) {
                                    completed++
                                    onProgress?.invoke(enriched.title, completed, total)
                                }
                                enriched
                            }
                        }.awaitAll()
                }

            for (enriched in enrichedList) {
                existingMap[enriched.href] = enriched
            }

            val finalSongList = existingMap.values.toList()
            updateConfig { cfg ->
                val servers =
                    cfg.servers.map { existing ->
                        if (existing.id == server.id) existing.copy(cachedSongs = finalSongList) else existing
                    }
                cfg.copy(servers = servers)
            }

            finalSongList
        }

    /**
     * 重新扫描补充尚未获取到元数据（封面、歌手、专辑、时长）的歌曲
     */
    suspend fun reEnrichMissingMetadata(
        server: WebDavServer,
        onProgress: ((title: String, current: Int, total: Int) -> Unit)? = null,
    ): List<WebDavSongCache> =
        withContext(Dispatchers.IO) {
            val allSongs = server.cachedSongs
            val missing =
                allSongs.filter { s ->
                    val cp = s.coverPath
                    val isCoverMissing = cp.isNullOrBlank() || !File(cp).exists()
                    s.duration == 0 ||
                        s.artist.isBlank() ||
                        s.artist == "未知歌手" ||
                        s.artist == "WebDAV 音频" ||
                        isCoverMissing
                }

            if (missing.isEmpty()) {
                return@withContext allSongs
            }

            val total = missing.size
            var completed = 0
            val existingMap = allSongs.associateBy { it.href }.toMutableMap()

            val enrichedList: List<WebDavSongCache> =
                coroutineScope {
                    val dispatcher = Dispatchers.IO.limitedParallelism(4)
                    missing
                        .map { raw ->
                            async(dispatcher) {
                                val enriched = enrichSongMetadata(server, raw)
                                synchronized(missing) {
                                    completed++
                                    onProgress?.invoke(enriched.title, completed, total)
                                }
                                enriched
                            }
                        }.awaitAll()
                }

            for (enriched in enrichedList) {
                existingMap[enriched.href] = enriched
            }

            val finalSongList = existingMap.values.toList()
            updateConfig { cfg ->
                val servers =
                    cfg.servers.map { existing ->
                        if (existing.id == server.id) existing.copy(cachedSongs = finalSongList) else existing
                    }
                cfg.copy(servers = servers)
            }

            finalSongList
        }

    fun getAllCachedSongs(serverId: String? = null): List<Song> {
        val targetServer =
            if (serverId != null) {
                inMemoryConfig.servers.find { it.id == serverId }
            } else {
                getActiveServer()
            } ?: return emptyList()

        val cachedEntry = cachedSongsView[targetServer.id]
        if (cachedEntry != null && cachedEntry.first === targetServer.cachedSongs) {
            return cachedEntry.second
        }

        val mapped =
            targetServer.cachedSongs.map { cache ->
                val hash = (cache.serverId + cache.href).hashCode().toString().replace("-", "n")
                val coverUrl =
                    cache.coverPath
                        ?.takeIf { it.isNotBlank() }
                        ?.let { if (it.startsWith("/")) "file://$it" else it }
                        .orEmpty()
                val rawCoverUrl =
                    cache.rawCoverPath
                        ?.takeIf { it.isNotBlank() }
                        ?.let { if (it.startsWith("/")) "file://$it" else it }
                        .orEmpty()
                Song(
                    songId = (cache.serverId + cache.href).hashCode().toLong() and 0x7FFFFFFFL,
                    songMid = "webdav_${cache.serverId}_$hash",
                    name = cache.title.ifBlank { "未知歌曲" },
                    singer = cache.artist.ifBlank { "未知歌手" },
                    album = cache.album.ifBlank { "WebDAV 专辑" },
                    durationSeconds = cache.duration,
                    currentTier = org.melodist.model.AudioQualityTier.SQ,
                    coverUrl = coverUrl,
                    rawCoverUrl = rawCoverUrl,
                    localFilePath = cache.localCachedPath,
                    mediaMid = cache.href,
                    dateAdded = cache.lastModified ?: 0L,
                )
            }
        cachedSongsView[targetServer.id] = targetServer.cachedSongs to mapped
        return mapped
    }

    fun clearCachedSongs(serverId: String? = null) {
        val targetServer =
            if (serverId != null) {
                inMemoryConfig.servers.find { it.id == serverId }
            } else {
                getActiveServer()
            } ?: return

        val songsToClean = targetServer.cachedSongs
        val targetId = targetServer.id
        updateConfig { cfg ->
            cfg.copy(
                servers = cfg.servers.map { if (it.id == targetId) it.copy(cachedSongs = emptyList()) else it },
            )
        }

        scope.launch {
            val serverFolder = getSafeCoversDir()
            if (serverFolder.exists()) {
                val hashes =
                    songsToClean
                        .map { (targetId + it.href).hashCode().toString().replace("-", "n") }
                        .toSet()
                songsToClean.forEach { song ->
                    song.coverPath?.let { p ->
                        val f = File(p)
                        if (f.exists()) f.delete()
                    }
                    song.rawCoverPath?.let { p ->
                        val f = File(p)
                        if (f.exists()) f.delete()
                    }
                }
                serverFolder.listFiles()?.forEach { file ->
                    val name = file.name
                    if (hashes.any { h -> name.startsWith("webdav_$h") || name.startsWith("webdav_raw_$h") }) {
                        file.delete()
                    }
                }
            }
        }
    }

    fun getSortOrder(serverId: String? = null): org.melodist.model.SongSortOrder {
        val targetServer =
            if (serverId != null) {
                inMemoryConfig.servers.find { it.id == serverId }
            } else {
                getActiveServer()
            } ?: return org.melodist.model.SongSortOrder.DEFAULT

        return try {
            org.melodist.model.SongSortOrder
                .valueOf(targetServer.sortOrder)
        } catch (_: IllegalArgumentException) {
            org.melodist.model.SongSortOrder.DEFAULT
        }
    }

    fun setSortOrder(
        order: org.melodist.model.SongSortOrder,
        serverId: String? = null,
    ) {
        val targetServer =
            if (serverId != null) {
                inMemoryConfig.servers.find { it.id == serverId }
            } else {
                getActiveServer()
            } ?: return

        if (targetServer.sortOrder != order.name) {
            val updated = targetServer.copy(sortOrder = order.name)
            saveServer(updated)
        }
    }

    fun removeSongsFromCache(
        songs: List<Song>,
        serverId: String? = null,
    ) {
        if (songs.isEmpty()) return
        val targetServer =
            if (serverId != null) {
                inMemoryConfig.servers.find { it.id == serverId }
            } else {
                getActiveServer()
            } ?: return

        val removedHrefs = songs.mapNotNull { it.mediaMid.ifBlank { it.localFilePath }.takeIf { p -> !p.isNullOrBlank() } }.toSet()
        val removedMids = songs.map { it.songMid }.toSet()

        val filtered =
            targetServer.cachedSongs.filterNot { cache ->
                removedHrefs.contains(cache.href) || removedMids.contains(cache.toSong().songMid)
            }
        val updated = targetServer.copy(cachedSongs = filtered)
        saveServer(updated)
    }

    fun onCacheCleared() {
        updateConfig { cfg ->
            val updatedServers =
                cfg.servers.map { server ->
                    val cleanedSongs =
                        server.cachedSongs.map { song ->
                            val cp = song.coverPath
                            if (!cp.isNullOrBlank() && !File(cp).exists()) {
                                song.copy(coverPath = null)
                            } else {
                                song
                            }
                        }
                    server.copy(cachedSongs = cleanedSongs)
                }
            cfg.copy(servers = updatedServers)
        }
    }

    /**
     * 获取指定 WebDAV 歌曲在本地的压缩缩略图封面协议路径。
     *
     * @param serverId 服务器唯一 ID
     * @param href 音频资源相对路径
     * @param lastModified 可选文件修改时间戳，用于命中带时间戳后缀的缓存封面
     * @return 以 `file://` 起始的本地图片路径；无缓存图片时返回 null
     */
    fun getSongCoverPath(
        serverId: String,
        href: String,
        lastModified: Long? = null,
    ): String? {
        val folder = getSafeCoversDir()
        val hash = (serverId + href).hashCode().toString().replace("-", "n")
        if (lastModified != null && lastModified > 0L) {
            val webpMod = File(folder, "webdav_${hash}_$lastModified.webp")
            if (webpMod.exists() && webpMod.length() > 0L) return "file://${webpMod.absolutePath}"
        }
        val webp = File(folder, "webdav_$hash.webp")
        if (webp.exists() && webp.length() > 0L) return "file://${webp.absolutePath}"
        val png = File(folder, "webdav_$hash.png")
        if (png.exists() && png.length() > 0L) return "file://${png.absolutePath}"
        val jpg = File(folder, "webdav_$hash.jpg")
        if (jpg.exists() && jpg.length() > 0L) return "file://${jpg.absolutePath}"
        return null
    }

    /**
     * 获取指定 WebDAV 歌曲在本地的原画高清封面协议路径。
     *
     * @param serverId 服务器唯一 ID
     * @param href 音频资源相对路径
     * @return 以 `file://` 起始的原画图片路径；无缓存原画时返回 null
     */
    fun getSongRawCoverPath(
        serverId: String,
        href: String,
    ): String? {
        val folder = getSafeCoversDir()
        val hash = (serverId + href).hashCode().toString().replace("-", "n")
        val candidateExtensions = listOf("jpg", "png", "webp", "jpeg")
        for (ext in candidateExtensions) {
            val file = File(folder, "webdav_raw_$hash.$ext")
            if (file.exists() && file.length() > 512L) {
                return "file://${file.absolutePath}"
            }
        }
        return null
    }

    data class WebDavPlaybackMetadata(
        val coverUrl: String? = null,
        val rawCoverUrl: String? = null,
        val inferredTier: org.melodist.model.AudioQualityTier? = null,
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
    )

    /**
     * 在播放时为指定的 WebDAV 歌曲提取内嵌专辑封面（原画与缩略图双轨落盘）、音质档位及补充元数据。
     *
     * @param server 服务器配置实体
     * @param song 待提取的歌曲实体
     * @return 包含解析出的封面链接、音质档位与音频标签的元数据对象
     */
    suspend fun extractPlaybackMetadata(
        server: WebDavServer,
        song: Song,
    ): WebDavPlaybackMetadata =
        withContext(Dispatchers.IO) {
            val relativeHref = song.mediaMid.ifBlank { song.localFilePath ?: "" }
            if (relativeHref.isBlank()) return@withContext WebDavPlaybackMetadata()

            val existingCover = getSongCoverPath(server.id, relativeHref)
            var existingRaw = getSongRawCoverPath(server.id, relativeHref)
            val folder = getSafeCoversDir()
            val hash = (server.id + relativeHref).hashCode().toString().replace("-", "n")
            var finalCoverUrl = existingCover
            var finalRawCoverUrl = existingRaw
            var finalTier: org.melodist.model.AudioQualityTier? = null
            var finalTitle: String? = null
            var finalArtist: String? = null
            var finalAlbum: String? = null

            fun saveCoverPair(bytes: ByteArray) {
                if (bytes.size < 512) return
                if (finalRawCoverUrl.isNullOrBlank()) {
                    val rawFile = RawCoverHelper.saveRawCover(bytes, folder, "webdav_raw_$hash")
                    if (rawFile != null && rawFile.exists() && rawFile.length() > 0L) {
                        finalRawCoverUrl = "file://${rawFile.absolutePath}"
                    }
                }
                if (finalCoverUrl.isNullOrBlank() || !File(finalCoverUrl!!.removePrefix("file://")).exists()) {
                    val path =
                        org.melodist.data.pipeline.AudioMetadataPipeline.saveThumbnailWebp(
                            bytes = bytes,
                            folder = folder,
                            baseHash = hash,
                            prefix = "webdav_",
                        )
                    if (path != null) {
                        finalCoverUrl = "file://$path"
                    } else if (finalRawCoverUrl != null) {
                        finalCoverUrl = finalRawCoverUrl
                    }
                }
            }

            val localFile = getLocalCacheFile(server.id, relativeHref)
            if (localFile.exists() && localFile.length() > 0L) {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(localFile.absolutePath)
                    if (finalCoverUrl.isNullOrBlank() || finalRawCoverUrl.isNullOrBlank()) {
                        val picBytes = retriever.embeddedPicture
                        if (picBytes != null && picBytes.size > 512) {
                            saveCoverPair(picBytes)
                        }
                    }
                    val sRate = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                    val bRate = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
                    val ext = extractSafeExtension(relativeHref, "flac")
                    if (sRate != null && sRate > 0) {
                        finalTier =
                            org.melodist.model.AudioQualityTier
                                .inferFromAudioFormat(sRate, mimeType = "audio/$ext", bitrate = bRate ?: 0)
                    }
                    finalTitle = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.ifBlank { null }
                    finalArtist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.ifBlank { null }
                    finalAlbum = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.ifBlank { null }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("WebDavManager", "Operation failed", e)
                } finally {
                    try {
                        retriever.release()
                    } catch (e: Exception) {
                        Log.w("WebDavManager", "Operation failed", e)
                    }
                }
            }

            // 线上流式播放场景：若缺少封面、音质，或歌手/专辑为占位信息，拉取头部 512KB
            val isMetadataMissing = finalArtist.isNullOrBlank() && (song.singer.isBlank() || song.singer == "WebDAV 音频" || song.singer == "未知歌手")
            if (finalCoverUrl.isNullOrBlank() || finalRawCoverUrl.isNullOrBlank() || finalTier == null || isMetadataMissing) {
                val ext = extractSafeExtension(relativeHref, "flac")
                val tmpHdrFile = File(getSafeCacheDir(), "hdr_play_${hash}_${System.nanoTime()}.$ext")
                try {
                    val headerBytes = webDavService.fetchRangeBytes(server, relativeHref, 0L, 524287L)
                    if (headerBytes != null && headerBytes.isNotEmpty()) {
                        val parsed = AudioMetadataParser.parse(headerBytes)
                        finalTier = parsed.inferTier("audio/$ext")
                        if (finalTitle.isNullOrBlank()) finalTitle = parsed.title?.trim()?.ifBlank { null }
                        if (finalArtist.isNullOrBlank()) finalArtist = parsed.artist?.trim()?.ifBlank { null }
                        if (finalAlbum.isNullOrBlank()) finalAlbum = parsed.album?.trim()?.ifBlank { null }

                        if (finalCoverUrl.isNullOrBlank() || finalRawCoverUrl.isNullOrBlank()) {
                            val parsedPicBytes = parsed.pictureBytes
                            val parsedPicOffset = parsed.pictureOffsetInFile
                            val parsedPicLen = parsed.pictureLength

                            if (parsedPicBytes != null && parsedPicBytes.size > 512) {
                                saveCoverPair(parsedPicBytes)
                            } else if (parsedPicOffset != null &&
                                parsedPicLen != null &&
                                parsedPicLen > 512 &&
                                parsedPicLen <= 8 * 1024 * 1024
                            ) {
                                val picBytes = webDavService.fetchRangeBytes(server, relativeHref, parsedPicOffset, parsedPicOffset + parsedPicLen - 1)
                                if (picBytes != null && picBytes.size > 512) {
                                    saveCoverPair(picBytes)
                                }
                            }
                        }

                        // 兜底使用 MediaMetadataRetriever
                        if (finalCoverUrl.isNullOrBlank() || finalRawCoverUrl.isNullOrBlank() || finalTier == null || finalArtist.isNullOrBlank()) {
                            safeWriteBytes(tmpHdrFile, headerBytes)
                            val retriever = android.media.MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(tmpHdrFile.absolutePath)
                                if (finalCoverUrl.isNullOrBlank() || finalRawCoverUrl.isNullOrBlank()) {
                                    val picBytes = retriever.embeddedPicture
                                    if (picBytes != null && picBytes.size > 512) {
                                        saveCoverPair(picBytes)
                                    }
                                }
                                if (finalTier == null) {
                                    val sRate = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                                    val bRate = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
                                    if (sRate != null && sRate > 0) {
                                        finalTier =
                                            org.melodist.model.AudioQualityTier
                                                .inferFromAudioFormat(sRate, mimeType = "audio/$ext", bitrate = bRate ?: 0)
                                    }
                                }
                                if (finalTitle.isNullOrBlank()) {
                                    finalTitle = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.ifBlank { null }
                                }
                                if (finalArtist.isNullOrBlank()) {
                                    finalArtist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.ifBlank { null }
                                }
                                if (finalAlbum.isNullOrBlank()) {
                                    finalAlbum = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.ifBlank { null }
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.w("WebDavManager", "Operation failed", e)
                            } finally {
                                try {
                                    retriever.release()
                                } catch (e: Exception) {
                                    Log.w("WebDavManager", "Operation failed", e)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("WebDavManager", "Failed to extract metadata for WebDAV song: ${song.name}", e)
                } finally {
                    if (tmpHdrFile.exists()) tmpHdrFile.delete()
                }
            }

            // 嗅探同目录封面图片
            if (finalCoverUrl.isNullOrBlank() || finalRawCoverUrl.isNullOrBlank()) {
                try {
                    val parentFolder = relativeHref.substringBeforeLast('/', "")
                    val folderCoverBytes = webDavService.fetchRemoteCover(server, parentFolder)
                    if (folderCoverBytes != null && folderCoverBytes.size > 512) {
                        saveCoverPair(folderCoverBytes)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("WebDavManager", "Failed to fetch remote cover for folder: $relativeHref", e)
                }
            }

            WebDavPlaybackMetadata(
                coverUrl = finalCoverUrl,
                rawCoverUrl = finalRawCoverUrl,
                inferredTier = finalTier,
                title = finalTitle,
                artist = finalArtist,
                album = finalAlbum,
            )
        }

    /**
     * 实时按需确保 WebDAV 歌曲具备原画高分辨率封面（本地已缓存直接返回，缺失时提取落盘）。
     *
     * @param song 目标歌曲实体
     * @return 原画封面的 `file://` URI 链接；提取失败或服务未连接返回 null
     */
    suspend fun ensureRawCover(song: Song): String? =
        withContext(Dispatchers.IO) {
            val server = resolveServerForSong(song) ?: return@withContext null
            val relativeHref = song.mediaMid.ifBlank { song.localFilePath ?: "" }
            if (relativeHref.isBlank()) return@withContext null

            val existingRaw = getSongRawCoverPath(server.id, relativeHref)
            if (!existingRaw.isNullOrBlank()) return@withContext existingRaw

            val meta = extractPlaybackMetadata(server, song)
            meta.rawCoverUrl ?: meta.coverUrl?.let { RawCoverHelper.findMatchingRawCoverUrl(it) }
        }
}
