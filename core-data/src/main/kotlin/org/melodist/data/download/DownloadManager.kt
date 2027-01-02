package org.melodist.data.download

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.melodist.api.MusicApiService
import org.melodist.api.getPlayUrl
import org.melodist.data.AppSettingsManager
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

enum class DownloadStatus {
    Pending,
    Downloading,
    Paused,
    Completed,
    Failed,
}

interface MediaCacheExporter {
    fun isTierFullyCached(
        songMid: String,
        tier: AudioQualityTier,
    ): Boolean

    fun exportCompleteCache(
        songMid: String,
        tier: AudioQualityTier,
        targetDir: File,
        baseFileName: String,
    ): File?
}

@Serializable
data class DownloadTask(
    val id: String,
    val song: Song,
    val tier: AudioQualityTier,
    val status: DownloadStatus = DownloadStatus.Pending,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val filePath: String = "",
    val errorMessage: String? = null,
    val createTimeMs: Long = System.currentTimeMillis(),
)

object DownloadManager {
    private const val TAG = "DownloadManager"
    private const val MAX_CONCURRENT_DOWNLOADS = 5
    private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

    private var appContext: Context? = null
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistenceDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val httpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

    var cacheExporter: MediaCacheExporter? = null

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val cancellingJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val _activeTasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val activeTasks: StateFlow<List<DownloadTask>> = _activeTasks.asStateFlow()

    private val _completedTasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val completedTasks: StateFlow<List<DownloadTask>> = _completedTasks.asStateFlow()

    private val _toastEvent = MutableSharedFlow<String>(extraBufferCapacity = 5)
    val toastEvent: SharedFlow<String> = _toastEvent.asSharedFlow()

    /**
     * 检查当前应用是否具备写入外部公共存储目录的系统权限。
     */
    fun hasStoragePermission(context: Context): Boolean = DownloadStore.hasStoragePermission(context)

    fun requestStoragePermission(context: Context) {
        DownloadStore.requestStoragePermission(context)
    }

    /**
     * 获取音质档位的英文标准化标签。
     */
    fun getCleanTierLabel(tier: AudioQualityTier): String = DownloadStore.getCleanTierLabel(tier)

    /**
     * 根据歌曲元数据与音质档位生成下载文件的标准基础文件名。
     */
    fun getStandardBaseName(
        song: Song,
        tier: AudioQualityTier,
    ): String = DownloadStore.getStandardBaseName(song, tier)

    /**
     * 检查目标下载目录中是否已存在该歌曲指定音质的完整物理音频文件。
     */
    fun findExistingFile(
        song: Song,
        tier: AudioQualityTier,
    ): File? = DownloadStore.findExistingFile(song, tier)

    /**
     * 供测试或内部使用的封面清洗与压缩方法。
     */
    fun sanitizeCoverArt(rawBytes: ByteArray): ByteArray = DownloadMetadataEmbedder.sanitizeCoverArt(rawBytes)

    /**
     * 基于内存记录查询曲目已完成的离线下载音质。
     */
    fun getCompletedDownloadTierInMemory(songMid: String): AudioQualityTier? {
        if (songMid.isBlank()) return null
        return _completedTasks.value.find { it.song.songMid == songMid && it.filePath.isNotBlank() }?.tier
    }

    /**
     * 根据歌曲唯一标识查询本地已完成的有效下载音频文件与对应音质。
     */
    fun getCompletedDownload(songMid: String): Pair<File, AudioQualityTier>? {
        if (songMid.isBlank()) return null
        val task = _completedTasks.value.find { it.song.songMid == songMid } ?: return null
        val path = task.filePath
        if (path.isNotBlank()) {
            val file = File(path)
            if (file.exists() && file.isFile && file.length() > 0L) {
                return Pair(file, task.tier)
            }
        }
        return null
    }

    /**
     * 初始化离线下载管理器，加载持久化任务记录。
     */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (prefs == null) {
            prefs = app.getSharedPreferences(DownloadStore.PREF_NAME, Context.MODE_PRIVATE)
            _completedTasks.value = DownloadStore.loadCompletedTasks(prefs, app)
            _activeTasks.value = DownloadStore.loadActiveTasks(prefs)
            scheduleNextDownloads()
        }
    }

    private fun saveActiveTasks() {
        val targetPrefs = prefs ?: return
        scope.launch(persistenceDispatcher) {
            DownloadStore.saveActiveTasks(targetPrefs, _activeTasks.value)
        }
    }

    private fun saveCompletedTasks() {
        val targetPrefs = prefs ?: return
        scope.launch(persistenceDispatcher) {
            DownloadStore.saveCompletedTasks(targetPrefs, _completedTasks.value)
        }
    }

    /**
     * 提交歌曲离线下载请求，加入等待队列并自动触发并发调度。
     */
    fun downloadSong(
        song: Song,
        preferredTier: AudioQualityTier? = null,
    ) {
        if (song.songMid.isBlank()) {
            _toastEvent.tryEmit("该歌曲信息不完整，无法下载")
            return
        }

        val targetTier = preferredTier ?: AppSettingsManager.settings.value.preferredQualityTier
        val taskId = "${song.songMid}_${targetTier.name}"

        // 防重复下载检测：检查磁盘中是否已有完整同名文件
        val existing = findExistingFile(song, targetTier)
        if (existing != null) {
            _toastEvent.tryEmit("文件已存在：${existing.name}")
            var needSave = false
            _completedTasks.update { current ->
                if (current.none { it.id == taskId }) {
                    needSave = true
                    val completedTask =
                        DownloadTask(
                            id = taskId,
                            song = song,
                            tier = targetTier,
                            status = DownloadStatus.Completed,
                            progress = 1f,
                            downloadedBytes = existing.length(),
                            totalBytes = existing.length(),
                            filePath = existing.absolutePath,
                        )
                    val remaining =
                        DownloadStore.prunePreviousCopies(
                            song.songMid,
                            existing.absolutePath,
                            current,
                            appContext,
                        )
                    listOf(completedTask) + remaining
                } else {
                    current
                }
            }
            if (needSave) {
                saveCompletedTasks()
            }
            return
        }

        if (_activeTasks.value.any { it.id == taskId && (it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Pending) }) {
            _toastEvent.tryEmit("已在下载队列中")
            return
        }

        val initialTask =
            DownloadTask(
                id = taskId,
                song = song,
                tier = targetTier,
                status = DownloadStatus.Pending,
            )

        _activeTasks.update { current -> current.filter { it.id != taskId } + initialTask }
        saveActiveTasks()
        _toastEvent.tryEmit("已添加至下载队列: ${song.name}")

        scheduleNextDownloads()
    }

    @Synchronized
    private fun scheduleNextDownloads() {
        val currentDownloading = _activeTasks.value.count { it.status == DownloadStatus.Downloading }
        val availableSlots = MAX_CONCURRENT_DOWNLOADS - currentDownloading
        if (availableSlots <= 0) return

        val tasksToStart =
            _activeTasks.value
                .filter { it.status == DownloadStatus.Pending }
                .take(availableSlots)

        for (task in tasksToStart) {
            updateActiveTask(task.id, persist = true) { it.copy(status = DownloadStatus.Downloading) }
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    executeDownload(task)
                }
            activeJobs[task.id] = job
            job.start()
        }
    }

    private suspend fun ensureDownloading(
        taskId: String,
        stage: String,
    ) {
        coroutineContext.ensureActive()
        val current = _activeTasks.value.find { it.id == taskId }
        if (current == null || current.status != DownloadStatus.Downloading) {
            throw CancellationException("Download cancelled or paused ($stage, status=${current?.status})")
        }
    }

    private suspend fun executeDownload(task: DownloadTask) {
        cancellingJobs.remove(task.id)?.let { prevJob ->
            if (prevJob !== coroutineContext[Job]) {
                try {
                    prevJob.join()
                } catch (_: CancellationException) {
                }
            }
        }
        val initialTask = _activeTasks.value.find { it.id == task.id }
        if (initialTask == null || initialTask.status != DownloadStatus.Downloading) {
            return
        }

        val apiService = MusicApiService.shared
        val song = task.song
        val preferredTier = task.tier
        var activeTempFile: File? = null

        try {
            val targetDir = AppSettingsManager.getEffectiveDownloadDirectory()
            if (!targetDir.exists()) {
                targetDir.mkdirs()
            }

            // 在线 Standard 优先使用 O600（OGG），下载 Standard 固定拉取 M500（MP3）以保证通用性与标签写入，不复用 Standard 缓存
            val exporter = cacheExporter
            if (preferredTier != AudioQualityTier.Standard && exporter != null && exporter.isTierFullyCached(song.songMid, preferredTier)) {
                val baseName = getStandardBaseName(song, preferredTier)
                val exportedFile = exporter.exportCompleteCache(song.songMid, preferredTier, targetDir, baseName)
                if (exportedFile != null && exportedFile.exists() && exportedFile.length() > 2048L) {
                    Log.i(TAG, "Reusing complete cached audio for download: ${exportedFile.name} (${exportedFile.length()} bytes)")
                    finalizeDownload(
                        task = task,
                        song = song,
                        tier = preferredTier,
                        stagedFile = exportedFile,
                        apiService = apiService,
                    )
                    return
                }
            }

            ensureDownloading(task.id, "before url fetch")

            // 常规网络直链获取（下载 Standard 固定使用 M500 MP3）
            val urlInfo =
                apiService.getPlayUrl(
                    songMid = song.songMid,
                    mediaMid = song.mediaMid,
                    preferredTier = preferredTier,
                    preferMp3ForStandard = true,
                )
            val downloadUrl =
                checkNotNull(urlInfo.url?.takeIf { it.isNotBlank() }) {
                    "获取下载直链失败 (可能需要 VIP 或版权受限)"
                }

            val actualTier = urlInfo.tier
            val finalBaseName = getStandardBaseName(song, actualTier)

            ensureDownloading(task.id, "after url fetch")

            // 降级音质缓存复用二次检测（跳过 Standard，避免复用在线 OGG 缓存）
            if (actualTier != preferredTier &&
                actualTier != AudioQualityTier.Standard &&
                exporter != null &&
                exporter.isTierFullyCached(song.songMid, actualTier)
            ) {
                val exportedFile = exporter.exportCompleteCache(song.songMid, actualTier, targetDir, finalBaseName)
                if (exportedFile != null && exportedFile.exists() && exportedFile.length() > 2048L) {
                    Log.i(TAG, "Reusing complete cached audio for actualTier: ${exportedFile.name} (${exportedFile.length()} bytes)")
                    finalizeDownload(
                        task = task,
                        song = song,
                        tier = actualTier,
                        stagedFile = exportedFile,
                        apiService = apiService,
                    )
                    return
                }
            }

            val ext =
                when {
                    downloadUrl.contains(".flac", ignoreCase = true) || actualTier == AudioQualityTier.SQ || actualTier == AudioQualityTier.HiRes -> "flac"
                    downloadUrl.contains(".mp4", ignoreCase = true) || actualTier == AudioQualityTier.Dolby || actualTier == AudioQualityTier.DtsX -> "mp4"
                    downloadUrl.contains(".m4a", ignoreCase = true) -> "m4a"
                    else -> "mp3"
                }

            val finalFile = File(targetDir, "$finalBaseName.$ext")

            if (finalFile.exists() && finalFile.length() > 2048L) {
                onDownloadSuccess(task.id, song, actualTier, finalFile)
                return
            }

            val tempFile = File(targetDir, "$finalBaseName.downloading.$ext")
            activeTempFile = tempFile
            val existingBytes = if (tempFile.exists()) tempFile.length() else 0L

            val reqBuilder = Request.Builder().url(downloadUrl)
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val firstCall = httpClient.newCall(reqBuilder.build())
            activeCalls[task.id] = firstCall
            var response: okhttp3.Response? = null
            var expectedTotalBytes = -1L
            var finalDownloadedBytes = 0L
            try {
                response = firstCall.execute()

                if (response.code == 416) {
                    response.close()
                    response = null
                    ensureDownloading(task.id, "before 416 retry")
                    if (tempFile.exists()) tempFile.delete()
                    val fullRequest = Request.Builder().url(downloadUrl).build()
                    val retryCall = httpClient.newCall(fullRequest)
                    activeCalls[task.id] = retryCall
                    response = retryCall.execute()
                }

                check(response.isSuccessful) { "HTTP 错误: ${response.code}" }

                val isPartial = response.code == 206
                val rangeInfo = parseContentRange(response.header("Content-Range"))
                if (isPartial && existingBytes > 0L && (rangeInfo == null || rangeInfo.start != existingBytes)) {
                    response.close()
                    response = null
                    ensureDownloading(task.id, "before mismatched range retry")
                    if (tempFile.exists()) tempFile.delete()
                    val fullRequest = Request.Builder().url(downloadUrl).build()
                    val retryCall = httpClient.newCall(fullRequest)
                    activeCalls[task.id] = retryCall
                    response = retryCall.execute()
                    check(response.isSuccessful) { "HTTP 错误: ${response.code}" }
                }

                val effectivePartial = response.code == 206
                val effectiveRangeInfo = if (effectivePartial) parseContentRange(response.header("Content-Range")) else null
                val body = response.body
                val contentLength = body.contentLength()
                val contentRangeTotal = effectiveRangeInfo?.total ?: -1L
                val appendMode = effectivePartial && existingBytes > 0L && effectiveRangeInfo?.start == existingBytes
                val totalBytes =
                    when {
                        contentRangeTotal > 0L -> contentRangeTotal
                        appendMode && contentLength > 0L -> existingBytes + contentLength
                        !effectivePartial && contentLength > 0L -> contentLength
                        else -> -1L
                    }
                expectedTotalBytes = totalBytes

                var downloaded = if (appendMode) existingBytes else 0L

                if (!appendMode && tempFile.exists()) {
                    tempFile.delete()
                }

                updateActiveTask(task.id) {
                    it.copy(
                        totalBytes = if (totalBytes > 0L) totalBytes else it.totalBytes,
                        downloadedBytes = downloaded,
                        progress = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f,
                    )
                }

                var lastUpdateMs = System.currentTimeMillis()
                var bytesSinceLastUpdate = 0L
                var currentSpeed = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile, appendMode).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            ensureDownloading(task.id, "during stream read")

                            output.write(buffer, 0, read)
                            downloaded += read
                            bytesSinceLastUpdate += read

                            val now = System.currentTimeMillis()
                            val diff = now - lastUpdateMs
                            if (diff >= 500) {
                                currentSpeed = (bytesSinceLastUpdate * 1000L) / diff
                                lastUpdateMs = now
                                bytesSinceLastUpdate = 0L

                                val progress = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
                                updateActiveTask(task.id) {
                                    it.copy(
                                        downloadedBytes = downloaded,
                                        totalBytes = if (totalBytes > 0L) totalBytes else it.totalBytes,
                                        speedBytesPerSec = currentSpeed,
                                        progress = progress,
                                    )
                                }
                            }
                        }
                    }
                }
                finalDownloadedBytes = downloaded
            } finally {
                response?.close()
            }

            ensureDownloading(task.id, "before finalize")

            val actualFileSize = if (tempFile.exists()) tempFile.length() else 0L
            check(actualFileSize > 0L) { "下载文件为空" }
            if (expectedTotalBytes > 0L) {
                check(finalDownloadedBytes == expectedTotalBytes && actualFileSize == expectedTotalBytes) {
                    "下载不完整 ($actualFileSize / $expectedTotalBytes 字节)"
                }
            }
            if (!isValidAudioFileHeader(tempFile, ext)) {
                tempFile.delete()
                error("下载内容不是有效的 $ext 音频文件")
            }

            finalizeDownload(
                task = task,
                song = song,
                tier = actualTier,
                stagedFile = tempFile,
                finalFile = finalFile,
                companionBaseName = finalBaseName,
                apiService = apiService,
            )
        } catch (e: Exception) {
            val isCancelled =
                e is CancellationException ||
                    (e is java.io.InterruptedIOException && e !is java.net.SocketTimeoutException) ||
                    (
                        e is java.io.IOException && (
                            e.message?.contains("Canceled", ignoreCase = true) == true ||
                                e.message?.contains("Socket closed", ignoreCase = true) == true
                        )
                    ) ||
                    !coroutineContext.isActive

            val myJob = coroutineContext[Job]
            val ownsTask = activeJobs[task.id] === myJob

            if (isCancelled) {
                if (ownsTask) {
                    val cur = _activeTasks.value.find { it.id == task.id }
                    if (cur != null && cur.status == DownloadStatus.Downloading) {
                        updateActiveTask(task.id, persist = true) {
                            it.copy(status = DownloadStatus.Paused, speedBytesPerSec = 0L)
                        }
                    }
                }
                if (activeTempFile != null && activeTempFile.exists() && _activeTasks.value.none { it.id == task.id }) {
                    activeTempFile.delete()
                }
                return
            }

            Log.e(TAG, "Download failed for ${task.song.name}: ${e.message}", e)
            val errorDesc =
                when {
                    e is java.io.FileNotFoundException &&
                        (
                            e.message?.contains("Operation not permitted") == true ||
                                e.message?.contains("Permission denied") == true ||
                                e.message?.contains("EACCES") == true ||
                                e.message?.contains("EPERM") == true
                        ) -> {
                        "未授予存储权限(EPERM)，请开启“所有文件访问权限”"
                    }

                    e.message.isNullOrBlank() -> {
                        "未知错误"
                    }

                    else -> {
                        e.message ?: "下载失败"
                    }
                }
            updateActiveTask(task.id, persist = true) {
                it.copy(
                    status = DownloadStatus.Failed,
                    errorMessage = errorDesc,
                    speedBytesPerSec = 0L,
                )
            }
            _toastEvent.tryEmit("下载失败: $errorDesc")
        } finally {
            val myJob = coroutineContext[Job]
            val ownsTask = activeJobs[task.id] === myJob
            if (ownsTask) {
                activeCalls.remove(task.id)
                activeJobs.remove(task.id)
                val current = _activeTasks.value.find { it.id == task.id }
                if (current != null && current.status == DownloadStatus.Downloading) {
                    updateActiveTask(task.id, persist = true) {
                        it.copy(status = DownloadStatus.Paused, speedBytesPerSec = 0L)
                    }
                }
            }
            scheduleNextDownloads()
        }
    }

    internal data class ContentRangeInfo(
        val start: Long,
        val end: Long,
        val total: Long,
    )

    internal fun parseContentRange(header: String?): ContentRangeInfo? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val totalRaw = match.groupValues[3]
        val total = if (totalRaw == "*") -1L else totalRaw.toLongOrNull() ?: return null
        if (start < 0L || end < start) return null
        return ContentRangeInfo(start = start, end = end, total = total)
    }

    internal fun isValidAudioFileHeader(
        file: File,
        ext: String,
    ): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 12L) return false
        val header = ByteArray(12)
        val read =
            try {
                file.inputStream().use { it.read(header) }
            } catch (_: Exception) {
                return false
            }
        if (read < 4) return false
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        val isFlac = b0 == 'f'.code && b1 == 'L'.code && b2 == 'a'.code && b3 == 'C'.code
        val isId3 = b0 == 'I'.code && b1 == 'D'.code && b2 == '3'.code
        val isMp3Sync = b0 == 0xFF && (b1 and 0xE0) == 0xE0
        val isMp4Ftyp =
            read >= 8 &&
                header[4] == 'f'.code.toByte() &&
                header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() &&
                header[7] == 'p'.code.toByte()
        val isOgg = b0 == 'O'.code && b1 == 'g'.code && b2 == 'g'.code && b3 == 'S'.code
        val isWav = b0 == 'R'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == 'F'.code
        return when (ext.lowercase()) {
            "flac" -> isFlac || isId3
            "mp4", "m4a" -> isMp4Ftyp
            "mp3" -> isId3 || isMp3Sync
            "ogg" -> isOgg
            "wav" -> isWav
            else -> isFlac || isId3 || isMp3Sync || isMp4Ftyp || isOgg || isWav
        }
    }

    private suspend fun finalizeDownload(
        task: DownloadTask,
        song: Song,
        tier: AudioQualityTier,
        stagedFile: File,
        finalFile: File = stagedFile,
        companionBaseName: String = finalFile.nameWithoutExtension,
        apiService: MusicApiService,
    ) {
        if (!coroutineContext.isActive) return
        val preFinalizeTask = _activeTasks.value.find { it.id == task.id }
        if (preFinalizeTask == null || preFinalizeTask.status != DownloadStatus.Downloading) return

        updateActiveTask(task.id) {
            it.copy(
                downloadedBytes = stagedFile.length(),
                totalBytes = stagedFile.length(),
                progress = 1f,
                speedBytesPerSec = 0L,
            )
        }

        DownloadMetadataEmbedder.embedMetadata(
            taskId = task.id,
            song = song,
            tier = tier,
            file = stagedFile,
            apiService = apiService,
            httpClient = httpClient,
            activeCalls = activeCalls,
            companionBaseName = companionBaseName,
        )

        if (stagedFile.extension.equals("flac", ignoreCase = true)) {
            FlacTailSanitizer.sanitize(stagedFile)
        }

        if (!coroutineContext.isActive) return
        val postMetadataTask = _activeTasks.value.find { it.id == task.id }
        if (postMetadataTask == null || postMetadataTask.status != DownloadStatus.Downloading) return

        if (stagedFile != finalFile && stagedFile.exists()) {
            if (finalFile.exists()) finalFile.delete()
            val expectedLen = stagedFile.length()
            val renamed = stagedFile.renameTo(finalFile)
            if (!renamed) {
                try {
                    stagedFile.copyTo(finalFile, overwrite = true)
                    check(finalFile.length() == expectedLen) {
                        "目标文件写入不完整 (${finalFile.length()} / $expectedLen 字节)"
                    }
                    stagedFile.delete()
                } catch (e: Exception) {
                    if (finalFile.exists()) finalFile.delete()
                    throw e
                }
            }
        }

        DownloadStore.scanFiles(appContext, arrayOf(finalFile.absolutePath))

        onDownloadSuccess(task.id, song, tier, finalFile)
    }

    private fun onDownloadSuccess(
        taskId: String,
        song: Song,
        tier: AudioQualityTier,
        file: File,
    ) {
        val completedTask =
            DownloadTask(
                id = taskId,
                song = song,
                tier = tier,
                status = DownloadStatus.Completed,
                progress = 1f,
                downloadedBytes = file.length(),
                totalBytes = file.length(),
                filePath = file.absolutePath,
            )

        _activeTasks.update { list -> list.filter { it.id != taskId } }
        saveActiveTasks()
        _completedTasks.update { current ->
            val remaining =
                DownloadStore.prunePreviousCopies(
                    song.songMid,
                    file.absolutePath,
                    current,
                    appContext,
                )
            listOf(completedTask) + remaining
        }
        saveCompletedTasks()

        _toastEvent.tryEmit("下载完成: ${file.name}")
    }

    private fun updateActiveTask(
        taskId: String,
        persist: Boolean = false,
        transform: (DownloadTask) -> DownloadTask,
    ) {
        _activeTasks.update { list ->
            list.map {
                if (it.id == taskId) transform(it) else it
            }
        }
        if (persist) {
            saveActiveTasks()
        }
    }

    /**
     * 暂停正在执行或排队中的下载任务。
     */
    fun pauseDownload(taskId: String) {
        activeCalls.remove(taskId)?.cancel()
        activeJobs.remove(taskId)?.let { oldJob ->
            cancellingJobs[taskId] = oldJob
            oldJob.cancel()
        }
        updateActiveTask(taskId, persist = true) {
            it.copy(status = DownloadStatus.Paused, speedBytesPerSec = 0L)
        }
        scheduleNextDownloads()
    }

    /**
     * 恢复暂停或失败的下载任务，重置错误状态并重新排队。
     */
    fun resumeDownload(taskId: String) {
        if (_activeTasks.value.none { it.id == taskId }) return
        updateActiveTask(taskId, persist = true) {
            it.copy(status = DownloadStatus.Pending, errorMessage = null, speedBytesPerSec = 0L)
        }
        scheduleNextDownloads()
    }

    /**
     * 取消下载任务并从活跃任务列表中移除，同步清理临时未完成文件。
     */
    fun cancelDownload(taskId: String) {
        activeCalls.remove(taskId)?.cancel()
        activeJobs.remove(taskId)?.let { oldJob ->
            cancellingJobs[taskId] = oldJob
            oldJob.cancel()
        }
        val task = _activeTasks.value.find { it.id == taskId }
        _activeTasks.update { list -> list.filter { it.id != taskId } }
        saveActiveTasks()
        if (task != null) {
            val targetDir = AppSettingsManager.getEffectiveDownloadDirectory()
            DownloadStore.cleanTaskTempFiles(task.song, targetDir)
        }
        scheduleNextDownloads()
    }

    /**
     * 暂停所有正在下载或排队中的任务。
     */
    fun pauseAll() {
        for ((_, call) in activeCalls) {
            call.cancel()
        }
        activeCalls.clear()
        for ((taskId, job) in activeJobs) {
            cancellingJobs[taskId] = job
            job.cancel()
        }
        activeJobs.clear()
        _activeTasks.update { list ->
            list.map { task ->
                if (task.status == DownloadStatus.Downloading || task.status == DownloadStatus.Pending) {
                    task.copy(status = DownloadStatus.Paused, speedBytesPerSec = 0L)
                } else {
                    task
                }
            }
        }
        saveActiveTasks()
    }

    /**
     * 恢复所有已暂停或失败的下载任务重新进入队列。
     */
    fun resumeAll() {
        _activeTasks.update { list ->
            list.map { task ->
                if (task.status == DownloadStatus.Paused || task.status == DownloadStatus.Failed) {
                    task.copy(status = DownloadStatus.Pending, errorMessage = null, speedBytesPerSec = 0L)
                } else {
                    task
                }
            }
        }
        saveActiveTasks()
        scheduleNextDownloads()
    }

    /**
     * 取消并移除所有正在下载与排队中的任务，清理所有未完成的临时文件。
     */
    fun cancelAll() {
        for ((_, call) in activeCalls) {
            call.cancel()
        }
        activeCalls.clear()
        for ((taskId, job) in activeJobs) {
            cancellingJobs[taskId] = job
            job.cancel()
        }
        activeJobs.clear()

        val tasksToClean = _activeTasks.value
        _activeTasks.update { emptyList() }
        saveActiveTasks()

        val targetDir = AppSettingsManager.getEffectiveDownloadDirectory()
        DownloadStore.cleanAllTempFiles(tasksToClean, targetDir)

        _toastEvent.tryEmit("已清空所有下载任务")
    }

    /**
     * 根据音频文件路径清理已完成下载记录。
     */
    fun deleteDownloadedByPath(
        filePath: String,
        deleteFile: Boolean = true,
    ) {
        val matching = _completedTasks.value.filter { it.filePath == filePath }
        if (matching.isNotEmpty()) {
            if (deleteFile && filePath.isNotBlank()) {
                val f = File(filePath)
                if (f.exists()) f.delete()
                val lrc = File(filePath.substringBeforeLast(".") + ".lrc")
                if (lrc.exists()) lrc.delete()
            }
            _completedTasks.update { list -> list.filter { it.filePath != filePath } }
            saveCompletedTasks()
        }
    }

    /**
     * 根据歌曲唯一标识清理已完成下载记录。
     */
    fun deleteDownloadedBySongMid(
        songMid: String,
        deleteFile: Boolean = true,
    ) {
        val matching = _completedTasks.value.filter { it.song.songMid == songMid }
        if (matching.isNotEmpty()) {
            if (deleteFile) {
                matching.forEach { task ->
                    if (task.filePath.isNotBlank()) {
                        val f = File(task.filePath)
                        if (f.exists()) f.delete()
                        val lrc = File(task.filePath.substringBeforeLast(".") + ".lrc")
                        if (lrc.exists()) lrc.delete()
                    }
                }
            }
            _completedTasks.update { list -> list.filter { it.song.songMid != songMid } }
            saveCompletedTasks()
        }
    }
}
