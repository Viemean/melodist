package org.melodist.playback

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.getSimilarSongs
import org.melodist.data.GuessRecommendCacheManager
import org.melodist.model.AudioQualityTier
import org.melodist.model.PlaybackSourceContext
import org.melodist.model.Song

class PlaybackQueueManager(
    private val scope: CoroutineScope,
    private val apiService: MusicApiService,
    private val onStateChanged: () -> Unit,
    private val onPlaySongRequest: (song: Song, forceTier: AudioQualityTier?, seekToMs: Long) -> Unit,
    private val onStopPlaybackRequest: () -> Unit,
    private val isVipFilterEnabledProvider: (() -> Boolean)? = null,
) {
    private val _playlist = MutableStateFlow<List<Song>>(emptyList())
    val playlist: StateFlow<List<Song>> = _playlist.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _loopMode = MutableStateFlow(PlaybackLoopMode.ListRepeat)
    val loopMode: StateFlow<PlaybackLoopMode> = _loopMode.asStateFlow()

    private val _isRadioMode = MutableStateFlow(false)
    val isRadioMode: StateFlow<Boolean> = _isRadioMode.asStateFlow()

    private val _isSimilarRecommendActive = MutableStateFlow(false)
    val isSimilarRecommendActive: StateFlow<Boolean> = _isSimilarRecommendActive.asStateFlow()

    private var backupPlaylistBeforeSimilar: List<Song>? = null
    private var backupIndexBeforeSimilar: Int = 0
    private var backupSourceContext: PlaybackSourceContext? = null
    private var backupPaginationSource: QueuePaginationSource? = null

    private val _paginationSource = MutableStateFlow<QueuePaginationSource?>(null)
    val paginationSource: StateFlow<QueuePaginationSource?> = _paginationSource.asStateFlow()

    private val _isLoadingMoreForQueue = MutableStateFlow(false)
    val isLoadingMoreForQueue: StateFlow<Boolean> = _isLoadingMoreForQueue.asStateFlow()

    private val _queueTag = MutableStateFlow<String?>(null)
    val queueTag: StateFlow<String?> = _queueTag.asStateFlow()

    private val _sourceContext = MutableStateFlow<PlaybackSourceContext?>(null)
    val sourceContext: StateFlow<PlaybackSourceContext?> = _sourceContext.asStateFlow()

    val shuffleQueue = ShuffleQueueManager()

    private var pendingNextSongMid: String? = null
    val hasPendingNextPlay: Boolean get() = pendingNextSongMid != null

    @Volatile
    private var isFetchingMoreRadio = false

    /**
     * 从持久化存储恢复播放队列与回放状态。
     *
     * @param playlist 待恢复的播放列表
     * @param currentIndex 恢复的当前索引
     * @param loopMode 循环模式
     * @param isRadioMode 是否处于电台模式
     * @param shuffledIndices 随机洗牌索引序列持久化字符串
     * @param shuffledPointer 随机洗牌指针位置
     */
    fun restoreState(
        playlist: List<Song>,
        currentIndex: Int,
        loopMode: PlaybackLoopMode,
        isRadioMode: Boolean,
        shuffledIndices: String?,
        shuffledPointer: Int,
    ) {
        _playlist.value = playlist
        _currentIndex.value = currentIndex
        _loopMode.value = loopMode
        _isRadioMode.value = isRadioMode
        shuffleQueue.restore(shuffledIndices, shuffledPointer, playlist.size)
    }

    /**
     * 设置播放队列的循环模式。
     *
     * @param mode 目标循环模式
     */
    fun setLoopMode(mode: PlaybackLoopMode) {
        val oldMode = _loopMode.value
        _loopMode.value = mode
        if (mode == PlaybackLoopMode.Shuffle && (oldMode != PlaybackLoopMode.Shuffle || shuffleQueue.shuffledIndices.isEmpty())) {
            val list = _playlist.value
            if (list.isNotEmpty()) {
                shuffleQueue.reset(list.size, _currentIndex.value.coerceAtLeast(0), list)
            }
        }
        onStateChanged()
    }

    /**
     * 设置是否处于电台连续推荐模式。
     *
     * @param isRadio 是否为电台模式
     */
    fun setRadioMode(isRadio: Boolean) {
        _isRadioMode.value = isRadio
    }

    /**
     * 直接更新当前曲目索引位置。
     *
     * @param index 目标有效索引
     * @param reshuffle 为 true 时（用户手动点播），在随机模式下以该曲目为起点重新洗牌；为 false 时仅同步洗牌指针
     */
    fun setCurrentIndex(
        index: Int,
        reshuffle: Boolean = false,
    ) {
        pendingNextSongMid = null
        _currentIndex.value = index
        if (_loopMode.value == PlaybackLoopMode.Shuffle) {
            val list = _playlist.value
            if (list.isNotEmpty() && index in list.indices) {
                if (reshuffle) {
                    shuffleQueue.reset(list.size, index, list)
                } else {
                    shuffleQueue.syncTo(index, list.size, list)
                }
            }
        }
        checkPrefetchQueueNextPage()
    }

    /**
     * 全量重置并配置播放列表。
     *
     * @param songs 目标歌曲列表
     * @param startIndex 初始起播索引
     * @param isRadio 是否为电台模式
     * @param initialSeekToMs 初始跳转进度毫秒数
     * @param forceTier 强制指定播放音质档位
     * @param paginationSource 关联的分页加载源
     * @param queueTag 队列所属标识标签
     * @param sourceContext 播放源上下文元数据
     */
    fun setPlaylist(
        songs: List<Song>,
        startIndex: Int = 0,
        isRadio: Boolean = false,
        initialSeekToMs: Long = 0L,
        forceTier: AudioQualityTier? = null,
        paginationSource: QueuePaginationSource? = null,
        queueTag: String? = null,
        sourceContext: PlaybackSourceContext? = null,
    ) {
        _isRadioMode.value = isRadio
        _isSimilarRecommendActive.value = false
        backupPlaylistBeforeSimilar = null
        backupSourceContext = null
        backupPaginationSource = null
        _paginationSource.value = paginationSource
        _queueTag.value = queueTag
        _sourceContext.value = sourceContext
        _playlist.value = songs
        pendingNextSongMid = null
        if (songs.isNotEmpty() && startIndex in songs.indices) {
            _currentIndex.value = startIndex
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                shuffleQueue.reset(songs.size, startIndex, songs)
            }
            onPlaySongRequest(songs[startIndex], forceTier, initialSeekToMs)
        }
        checkPrefetchQueueNextPage()
        onStateChanged()
    }

    /**
     * 激活基于指定曲目的相似推荐模式，替换当前队列为推荐列表并保留原队列快照。
     *
     * @param anchorSong 相似推荐锚点歌曲
     * @return 激活成功后的相似推荐曲目列表，若获取失败返回空列表
     */
    suspend fun activateSimilarRecommend(anchorSong: Song): List<Song> {
        if (!_isSimilarRecommendActive.value) {
            backupPlaylistBeforeSimilar = _playlist.value
            backupIndexBeforeSimilar = _currentIndex.value
            backupSourceContext = _sourceContext.value
            backupPaginationSource = _paginationSource.value
        }
        val similar = apiService.getSimilarSongs(anchorSong.songId, anchorSong.songMid)
        if (similar.isEmpty()) return emptyList()

        val filteredSimilar = similar.filter { it.songMid != anchorSong.songMid }
        val newPlaylist = listOf(anchorSong) + filteredSimilar
        _playlist.value = newPlaylist
        _currentIndex.value = 0
        _paginationSource.value = null
        _sourceContext.value = null
        _isSimilarRecommendActive.value = true
        if (_loopMode.value == PlaybackLoopMode.Shuffle) {
            shuffleQueue.reset(newPlaylist.size, 0, newPlaylist)
        }
        onStateChanged()
        return newPlaylist
    }

    /**
     * 取消相似推荐模式并恢复之前的播放队列。
     *
     * @return 恢复成功返回 true，无备份返回 false
     */
    fun restorePlaylistFromSimilar(): Boolean {
        val backup = backupPlaylistBeforeSimilar ?: return false
        val currentSongMid =
            _currentIndex.value.let { idx ->
                if (idx in _playlist.value.indices) _playlist.value[idx].songMid else null
            }
        val restoredIndex =
            if (backup.isEmpty()) {
                -1
            } else if (currentSongMid != null) {
                backup.indexOfFirst { it.songMid == currentSongMid }.takeIf { it >= 0 }
                    ?: backupIndexBeforeSimilar.coerceIn(backup.indices)
            } else {
                backupIndexBeforeSimilar.coerceIn(backup.indices)
            }
        _playlist.value = backup
        _currentIndex.value = restoredIndex
        _sourceContext.value = backupSourceContext
        _paginationSource.value = backupPaginationSource
        _isSimilarRecommendActive.value = false
        backupPlaylistBeforeSimilar = null
        backupSourceContext = null
        backupPaginationSource = null
        if (_loopMode.value == PlaybackLoopMode.Shuffle && backup.isNotEmpty()) {
            shuffleQueue.reset(backup.size, restoredIndex.coerceAtLeast(0), backup)
        }
        onStateChanged()
        return true
    }

    /**
     * 配置队列分页数据加载源。
     *
     * @param source 分页加载提供者
     */
    fun setPaginationSource(source: QueuePaginationSource?) {
        _paginationSource.value = source
        checkPrefetchQueueNextPage()
    }

    /**
     * 检查当前播放位置并在接近队列末尾时触发预加载下一页。
     */
    fun checkPrefetchQueueNextPage() {
        if (_isRadioMode.value) return
        val source = _paginationSource.value ?: return
        if (!source.hasMore || source.isLoadingMore || _isLoadingMoreForQueue.value) return
        val currentList = _playlist.value
        val isNearEnd =
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                shuffleQueue.isNearEnd
            } else {
                _currentIndex.value >= currentList.size - 3
            }
        if (currentList.isNotEmpty() && isNearEnd) {
            scope.launch {
                loadMoreForQueue()
            }
        }
    }

    /**
     * 主动拉取并向当前播放队列追加下一页歌曲。
     *
     * @return 成功加载新曲目返回 true，无更多数据或失败返回 false
     */
    suspend fun loadMoreForQueue(): Boolean {
        val source = _paginationSource.value ?: return false
        if (!source.hasMore || source.isLoadingMore || !_isLoadingMoreForQueue.compareAndSet(false, true)) return false
        return try {
            val newSongs = withContext(Dispatchers.IO) { source.loadMore() }
            if (_paginationSource.value !== source) {
                return false
            }
            if (newSongs.isNotEmpty()) {
                appendPlaylist(newSongs)
                true
            } else {
                false
            }
        } finally {
            _isLoadingMoreForQueue.value = false
        }
    }

    /**
     * 向当前播放队列末尾追加去重后的新歌曲。
     *
     * @param newSongs 待追加的新歌曲列表
     * @param targetTag 目标队列标签校验（与当前队列标签不匹配时忽略追加）
     */
    fun appendPlaylist(
        newSongs: List<Song>,
        targetTag: String? = null,
    ) {
        if (newSongs.isEmpty()) return
        if (targetTag != null && _queueTag.value != targetTag) return
        val current = _playlist.value
        val existingMids = current.map { it.songMid }.toSet()
        val toAdd = newSongs.filter { it.songMid.isNotBlank() && !existingMids.contains(it.songMid) }
        if (toAdd.isNotEmpty()) {
            val oldSize = current.size
            val updated = current + toAdd
            _playlist.value = updated
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                shuffleQueue.appendItems(oldSize, updated.size, updated)
            }
            onStateChanged()
        }
    }

    /**
     * 将指定歌曲插入至当前播放曲目的下一位置。
     *
     * @param song 待插入的曲目
     */
    fun insertNextPlay(song: Song) {
        if (song.songMid.isBlank()) return
        val current = _playlist.value.toMutableList()
        if (current.isEmpty()) {
            setPlaylist(listOf(song), startIndex = 0)
            return
        }
        val curIdx = _currentIndex.value
        val existingIndex = current.indexOfFirst { it.songMid == song.songMid }
        if (existingIndex == curIdx && curIdx != -1) {
            pendingNextSongMid = null
            return
        }
        val targetInsertPos = (curIdx + 1).coerceIn(0, current.size)
        if (existingIndex != -1) {
            current.removeAt(existingIndex)
            val adjustedPos = if (existingIndex < targetInsertPos) (targetInsertPos - 1).coerceAtLeast(0) else targetInsertPos
            current.add(adjustedPos, song)
            if (existingIndex < curIdx) {
                _currentIndex.value = curIdx - 1
            }
        } else {
            current.add(targetInsertPos, song)
        }
        _playlist.value = current
        pendingNextSongMid = song.songMid

        if (!_isRadioMode.value && _loopMode.value == PlaybackLoopMode.Shuffle) {
            val currentPlayingIdx = _currentIndex.value
            shuffleQueue.syncTo(currentPlayingIdx, current.size, current)
            val targetIdx = current.indexOfFirst { it.songMid == song.songMid }
            if (targetIdx != -1) {
                shuffleQueue.promoteToNext(targetIdx)
            }
        }
        onStateChanged()
    }

    /**
     * 将指定歌曲插入当前位置并立即切换播放。
     *
     * @param song 目标曲目
     * @param seekToMs 初始起播进度毫秒数，默认 0L
     */
    fun insertAndPlay(
        song: Song,
        seekToMs: Long = 0L,
    ) {
        pendingNextSongMid = null
        if (song.songMid.isBlank()) return
        val current = _playlist.value.toMutableList()
        if (current.isEmpty()) {
            setPlaylist(listOf(song), startIndex = 0, initialSeekToMs = seekToMs)
            return
        }
        val existingIndex = current.indexOfFirst { it.songMid == song.songMid }
        if (existingIndex != -1) {
            _currentIndex.value = existingIndex
            onPlaySongRequest(current[existingIndex], null, seekToMs)
        } else {
            val curIdx = _currentIndex.value
            val insertPos = (curIdx + 1).coerceIn(0, current.size)
            current.add(insertPos, song)
            _playlist.value = current
            _currentIndex.value = insertPos
            onPlaySongRequest(song, null, seekToMs)
        }
    }

    /**
     * 按索引从播放列表中移除单首曲目。
     *
     * @param index 待移除的曲目索引
     */
    fun removeFromPlaylist(index: Int) {
        val list = _playlist.value.toMutableList()
        if (index !in list.indices) return
        if (list[index].songMid == pendingNextSongMid) {
            pendingNextSongMid = null
        }
        val isCurrent = index == _currentIndex.value
        list.removeAt(index)
        _playlist.value = list
        if (list.isEmpty()) {
            _currentIndex.value = -1
            onStopPlaybackRequest()
        } else if (isCurrent) {
            val nextIndex = index.coerceAtMost(list.lastIndex)
            _currentIndex.value = nextIndex
            onPlaySongRequest(list[nextIndex], null, 0L)
        } else if (index < _currentIndex.value) {
            _currentIndex.value = _currentIndex.value - 1
        }
        if (!_isRadioMode.value && _loopMode.value == PlaybackLoopMode.Shuffle) {
            shuffleQueue.syncTo(_currentIndex.value, list.size, list)
        }
        onStateChanged()
    }

    /**
     * 按曲目列表批量从播放列表中移除歌曲。
     *
     * @param songs 待移除的歌曲列表
     * @param currentPlayingMid 当前播放歌曲 MID（用于重定向播放指针）
     */
    fun removeFromPlaylist(
        songs: List<Song>,
        currentPlayingMid: String?,
    ) {
        if (songs.isEmpty()) return
        val current = _playlist.value.toMutableList()
        val removeMids = songs.map { it.songMid }.toSet()
        if (pendingNextSongMid != null && removeMids.contains(pendingNextSongMid)) {
            pendingNextSongMid = null
        }
        val isCurrentRemoved = currentPlayingMid != null && removeMids.contains(currentPlayingMid)

        val remaining = current.filterNot { removeMids.contains(it.songMid) }
        _playlist.value = remaining
        if (remaining.isEmpty()) {
            _currentIndex.value = -1
            onStopPlaybackRequest()
        } else if (isCurrentRemoved) {
            val newIndex = 0
            _currentIndex.value = newIndex
            onPlaySongRequest(remaining[newIndex], null, 0L)
        } else {
            val newIdx = remaining.indexOfFirst { it.songMid == currentPlayingMid }
            _currentIndex.value = if (newIdx != -1) newIdx else 0
        }
        if (!_isRadioMode.value && _loopMode.value == PlaybackLoopMode.Shuffle) {
            shuffleQueue.syncTo(_currentIndex.value, remaining.size, remaining)
        }
        onStateChanged()
    }

    /**
     * 清空当前播放队列与关联分页状态。
     */
    fun clearPlaylist() {
        pendingNextSongMid = null
        _paginationSource.value = null
        _queueTag.value = null
        _sourceContext.value = null
        _playlist.value = emptyList()
        _currentIndex.value = -1
        onStopPlaybackRequest()
        onStateChanged()
    }

    /**
     * 按顺序轮转切换循环模式（列表循环 -> 单曲循环 -> 随机播放）。
     */
    fun cycleLoopMode() {
        val newMode =
            when (_loopMode.value) {
                PlaybackLoopMode.ListRepeat -> PlaybackLoopMode.SingleRepeat
                PlaybackLoopMode.SingleRepeat -> PlaybackLoopMode.Shuffle
                PlaybackLoopMode.Shuffle -> PlaybackLoopMode.ListRepeat
            }
        _loopMode.value = newMode
        if (newMode == PlaybackLoopMode.Shuffle) {
            val list = _playlist.value
            shuffleQueue.reset(list.size, _currentIndex.value, list)
        }
        onStateChanged()
    }

    private suspend fun fetchRadioRefillSongs(): List<Song> {
        val currentQueueIds =
            _playlist.value
                .mapNotNull { it.songId.takeIf { id -> id > 0L } }
                .toSet()
        return GuessRecommendCacheManager.fetchRecommendBatch(
            apiService = apiService,
            count = 15,
            maxSeeds = 3,
            favQuota = 2,
            extraExcludeSongIds = currentQueueIds,
        )
    }

    /**
     * 检查电台模式余量并在剩余曲目不足时预拉取推荐歌曲。
     */
    fun checkPrefetchRadioSongs() {
        if (!_isRadioMode.value || isFetchingMoreRadio) return
        val currentList = _playlist.value
        val isNearEnd =
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                shuffleQueue.isNearEnd
            } else {
                _currentIndex.value >= currentList.size - 3
            }
        if (isNearEnd) {
            isFetchingMoreRadio = true
            scope.launch(Dispatchers.IO) {
                try {
                    val moreSongs = fetchRadioRefillSongs()
                    if (moreSongs.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            if (_isRadioMode.value) {
                                appendPlaylist(moreSongs)
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("PlaybackQueueManager", "Operation failed", e)
                } finally {
                    isFetchingMoreRadio = false
                }
            }
        }
    }

    /**
     * 计算并返回上一首曲目。
     *
     * @param isRemoteActive 是否处于跨端远端投送活动状态
     * @param remotePrevSong 远端设备指定的上一首曲目实体
     * @return 计算得到的上一首曲目，无可用曲目返回 null
     */
    fun getPreviousSong(
        isRemoteActive: Boolean,
        remotePrevSong: Song?,
    ): Song? {
        if (isRemoteActive) {
            return remotePrevSong
        }
        val list = _playlist.value
        if (list.isEmpty()) return null
        if (_isRadioMode.value) {
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                val peeked = shuffleQueue.peekPrevious()
                if (shouldFilterVipSongs() && list.any { !it.isVip }) {
                    val indices = shuffleQueue.shuffledIndices
                    if (indices.isNotEmpty()) {
                        val curPointer = shuffleQueue.pointer
                        for (step in 1..curPointer) {
                            val originalIdx = indices[curPointer - step]
                            if (originalIdx in list.indices && !list[originalIdx].isVip) {
                                return list[originalIdx]
                            }
                        }
                    }
                }
                return if (peeked != null && peeked in list.indices) list[peeked] else null
            }
            val prevIndex = findPreviousNonVipIndexInBounds(_currentIndex.value - 1, list)
            return if (prevIndex in list.indices) list[prevIndex] else null
        }
        val prevIndex =
            when (_loopMode.value) {
                PlaybackLoopMode.Shuffle -> {
                    val peeked = shuffleQueue.peekPrevious()
                    val hasNonVip = list.any { !it.isVip }
                    if (shouldFilterVipSongs() && hasNonVip) {
                        var targetIdx: Int? = null
                        val indices = shuffleQueue.shuffledIndices
                        if (indices.isNotEmpty()) {
                            val curPointer = shuffleQueue.pointer
                            for (step in 1 until indices.size) {
                                val p = (curPointer - step + indices.size) % indices.size
                                val originalIdx = indices[p]
                                if (originalIdx in list.indices && !list[originalIdx].isVip) {
                                    targetIdx = originalIdx
                                    break
                                }
                            }
                        }
                        targetIdx ?: run {
                            val fallback = if (_currentIndex.value - 1 < 0) list.size - 1 else _currentIndex.value - 1
                            findPreviousNonVipIndex(fallback, list)
                        }
                    } else if (peeked != null && peeked in list.indices) {
                        peeked
                    } else {
                        val fallback = if (_currentIndex.value - 1 < 0) list.size - 1 else _currentIndex.value - 1
                        findPreviousNonVipIndex(fallback, list)
                    }
                }

                PlaybackLoopMode.SingleRepeat,
                PlaybackLoopMode.ListRepeat,
                -> {
                    val fallback = if (_currentIndex.value - 1 < 0) list.size - 1 else _currentIndex.value - 1
                    findPreviousNonVipIndex(fallback, list)
                }
            }
        return if (prevIndex in list.indices) list[prevIndex] else null
    }

    /**
     * 计算并返回下一首曲目。
     *
     * @param isRemoteActive 是否处于跨端远端投送活动状态
     * @param remoteNextSong 远端设备指定的下一首曲目实体
     * @return 计算得到的下一首曲目，队列穷尽返回 null
     */
    fun getNextSong(
        isRemoteActive: Boolean,
        remoteNextSong: Song?,
    ): Song? {
        if (isRemoteActive) {
            return remoteNextSong
        }
        val list = _playlist.value
        if (list.isEmpty()) return null

        val pendingMid = pendingNextSongMid
        if (pendingMid != null) {
            val pendingSong = list.firstOrNull { it.songMid == pendingMid }
            if (pendingSong != null) return pendingSong
        }

        if (_isRadioMode.value) {
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                val peeked = shuffleQueue.peekNext()
                if (shouldFilterVipSongs() && list.any { !it.isVip }) {
                    val indices = shuffleQueue.shuffledIndices
                    if (indices.isNotEmpty()) {
                        val curPointer = shuffleQueue.pointer
                        for (p in (curPointer + 1) until indices.size) {
                            val originalIdx = indices[p]
                            if (originalIdx in list.indices && !list[originalIdx].isVip) {
                                return list[originalIdx]
                            }
                        }
                    }
                }
                return if (peeked != null && peeked in list.indices) list[peeked] else null
            }
            val nextIndex = findNextNonVipIndexInBounds(_currentIndex.value + 1, list)
            return if (nextIndex in list.indices) list[nextIndex] else null
        }
        val nextIndex =
            when (_loopMode.value) {
                PlaybackLoopMode.Shuffle -> {
                    val peeked = shuffleQueue.peekNext()
                    val hasNonVip = list.any { !it.isVip }
                    if (shouldFilterVipSongs() && hasNonVip) {
                        var targetIdx: Int? = null
                        val indices = shuffleQueue.shuffledIndices
                        if (indices.isNotEmpty()) {
                            val curPointer = shuffleQueue.pointer
                            for (step in 1 until indices.size) {
                                val p = (curPointer + step) % indices.size
                                val originalIdx = indices[p]
                                if (originalIdx in list.indices && !list[originalIdx].isVip) {
                                    targetIdx = originalIdx
                                    break
                                }
                            }
                        }
                        targetIdx ?: findNextNonVipIndex((_currentIndex.value + 1) % list.size, list)
                    } else if (peeked != null && peeked in list.indices) {
                        peeked
                    } else {
                        findNextNonVipIndex((_currentIndex.value + 1) % list.size, list)
                    }
                }

                PlaybackLoopMode.SingleRepeat,
                PlaybackLoopMode.ListRepeat,
                -> {
                    findNextNonVipIndex((_currentIndex.value + 1) % list.size, list)
                }
            }
        return if (nextIndex in list.indices) list[nextIndex] else null
    }

    /**
     * 获取电台模式下的动态展示队列（截取已播历史 + 当前曲 + 下一首预告）
     *
     * @param isRemoteActive 是否处于跨端遥控活动状态
     * @param remoteNextSong 远端同步的下一首曲目实体
     */
    fun getRadioDisplayPlaylist(
        isRemoteActive: Boolean = false,
        remoteNextSong: Song? = null,
    ): List<Song> {
        val list = _playlist.value
        if (list.isEmpty()) return emptyList()
        if (!_isRadioMode.value) return list

        if (isRemoteActive) {
            val cur = _currentIndex.value
            val historyAndCurrent = if (cur in list.indices) list.take(cur + 1) else list.take(1)
            return if (remoteNextSong != null && historyAndCurrent.none { it.songMid == remoteNextSong.songMid }) {
                historyAndCurrent + remoteNextSong
            } else {
                historyAndCurrent
            }
        }

        if (_loopMode.value == PlaybackLoopMode.Shuffle) {
            val indices = shuffleQueue.getVisibleIndices()
            if (indices.isNotEmpty()) {
                return indices.mapNotNull { list.getOrNull(it) }
            }
        }
        val safeIndex = _currentIndex.value.coerceAtLeast(0)
        return list.take(safeIndex + 2)
    }

    /**
     * 计算并返回当前播放位置前后相邻的候选曲目集合（默认后 2 首，前 1 首）。
     *
     * @param countAhead 向后前瞻曲目数量
     * @param countBehind 向前回溯曲目数量
     * @return 去重后的相邻曲目列表
     */
    fun getAdjacentSongs(
        countAhead: Int = 2,
        countBehind: Int = 1,
    ): List<Song> {
        val list = _playlist.value
        if (list.isEmpty()) return emptyList()
        val currentIdx = _currentIndex.value
        if (currentIdx !in list.indices) return emptyList()

        val results = mutableListOf<Song>()
        val pendingMid = pendingNextSongMid
        if (pendingMid != null) {
            list.firstOrNull { it.songMid == pendingMid }?.let { results.add(it) }
        }

        if (_isRadioMode.value) {
            for (i in 1..countAhead) {
                val idx = currentIdx + i
                if (idx in list.indices) results.add(list[idx])
            }
            for (i in 1..countBehind) {
                val idx = currentIdx - i
                if (idx in list.indices) results.add(list[idx])
            }
        } else {
            for (i in 1..countAhead) {
                val nextIdx = (currentIdx + i) % list.size
                if (nextIdx in list.indices && nextIdx != currentIdx) {
                    results.add(list[nextIdx])
                }
            }
            for (i in 1..countBehind) {
                val prevIdx = (currentIdx - i + list.size) % list.size
                if (prevIdx in list.indices && prevIdx != currentIdx) {
                    results.add(list[prevIdx])
                }
            }
        }
        return results.distinctBy { it.songMid }
    }

    /**
     * 更新播放列表中指定歌曲的元数据信息。
     *
     * @param song 包含最新元数据的歌曲对象
     */
    fun updateSongInPlaylist(song: Song) {
        val current = _playlist.value
        val idx = current.indexOfFirst { it.songMid == song.songMid }
        if (idx != -1 && current[idx] != song) {
            val mutable = current.toMutableList()
            mutable[idx] = song
            _playlist.value = mutable
        }
    }

    /**
     * 移动队列指针至下一首曲目。
     */
    fun playNext() {
        val list = _playlist.value
        if (list.isEmpty()) return

        val pendingMid = pendingNextSongMid
        if (pendingMid != null) {
            pendingNextSongMid = null
            val pendingIndex = list.indexOfFirst { it.songMid == pendingMid }
            if (pendingIndex != -1) {
                _currentIndex.value = pendingIndex
                if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                    shuffleQueue.syncTo(pendingIndex, list.size, list)
                }
                onPlaySongRequest(list[pendingIndex], null, 0L)
                checkPrefetchQueueNextPage()
                return
            }
        }

        if (_isRadioMode.value) {
            checkPrefetchRadioSongs()
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                val filterVip = shouldFilterVipSongs()
                while (!shuffleQueue.isAtEnd) {
                    val nextIndex = shuffleQueue.next(list)
                    if (nextIndex in list.indices && (!filterVip || !list[nextIndex].isVip)) {
                        _currentIndex.value = nextIndex
                        onPlaySongRequest(list[nextIndex], null, 0L)
                        return
                    }
                }
                scope.launch(Dispatchers.IO) {
                    try {
                        val moreSongs = fetchRadioRefillSongs()
                        withContext(Dispatchers.Main) {
                            if (!_isRadioMode.value) return@withContext
                            if (moreSongs.isNotEmpty()) {
                                appendPlaylist(moreSongs)
                            }
                            val updated = _playlist.value
                            val filterVipNow = shouldFilterVipSongs()
                            var nextIndex = shuffleQueue.next(updated)
                            var attempts = 0
                            while (filterVipNow && nextIndex in updated.indices && updated[nextIndex].isVip && !shuffleQueue.isAtEnd &&
                                attempts < updated.size
                            ) {
                                nextIndex = shuffleQueue.next(updated)
                                attempts++
                            }
                            if (nextIndex in updated.indices) {
                                _currentIndex.value = nextIndex
                                onPlaySongRequest(updated[nextIndex], null, 0L)
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w("PlaybackQueueManager", "Operation failed", e)
                    }
                }
                return
            }

            val nextIndex = findNextNonVipIndexInBounds(_currentIndex.value + 1, list)
            if (nextIndex in list.indices) {
                _currentIndex.value = nextIndex
                onPlaySongRequest(list[nextIndex], null, 0L)
            } else {
                val searchStart = list.size
                scope.launch(Dispatchers.IO) {
                    try {
                        val moreSongs = fetchRadioRefillSongs()
                        withContext(Dispatchers.Main) {
                            if (!_isRadioMode.value) return@withContext
                            if (moreSongs.isNotEmpty()) {
                                appendPlaylist(moreSongs)
                                val updated = _playlist.value
                                val resolvedIndex =
                                    findNextNonVipIndexInBounds(searchStart, updated)
                                        .takeIf { it in updated.indices }
                                        ?: searchStart.takeIf { it in updated.indices }
                                if (resolvedIndex != null) {
                                    _currentIndex.value = resolvedIndex
                                    onPlaySongRequest(updated[resolvedIndex], null, 0L)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w("PlaybackQueueManager", "Operation failed", e)
                    }
                }
            }
            return
        }

        val nextIndex =
            when (_loopMode.value) {
                PlaybackLoopMode.Shuffle -> {
                    var idx = shuffleQueue.next(list)
                    val hasNonVip = list.any { !it.isVip }
                    if (shouldFilterVipSongs() && hasNonVip) {
                        var attempts = 0
                        while (idx in list.indices && list[idx].isVip && attempts < list.size) {
                            idx = shuffleQueue.next(list)
                            attempts++
                        }
                    }
                    if (idx in list.indices && (!shouldFilterVipSongs() || !list[idx].isVip || !hasNonVip)) {
                        idx
                    } else {
                        findNextNonVipIndex((_currentIndex.value + 1) % list.size, list)
                    }
                }

                PlaybackLoopMode.SingleRepeat,
                PlaybackLoopMode.ListRepeat,
                -> {
                    findNextNonVipIndex((_currentIndex.value + 1) % list.size, list)
                }
            }
        if (nextIndex in list.indices) {
            _currentIndex.value = nextIndex
            onPlaySongRequest(list[nextIndex], null, 0L)
            checkPrefetchQueueNextPage()
        }
    }

    /**
     * 移动队列指针至上一首曲目。
     */
    fun playPrevious() {
        val list = _playlist.value
        if (list.isEmpty()) return

        if (_isRadioMode.value) {
            if (_loopMode.value == PlaybackLoopMode.Shuffle) {
                var prevIndex = shuffleQueue.previous()
                val filterVip = shouldFilterVipSongs()
                var attempts = 0
                while (filterVip && prevIndex in list.indices && list[prevIndex].isVip && attempts < list.size) {
                    val nextPrev = shuffleQueue.previous()
                    if (nextPrev == prevIndex) break
                    prevIndex = nextPrev
                    attempts++
                }
                if (prevIndex in list.indices) {
                    _currentIndex.value = prevIndex
                    onPlaySongRequest(list[prevIndex], null, 0L)
                }
                return
            }
            val prevIndex =
                findPreviousNonVipIndexInBounds(_currentIndex.value - 1, list)
                    .takeIf { it in list.indices }
                    ?: (_currentIndex.value - 1).coerceAtLeast(0)
            if (prevIndex in list.indices) {
                _currentIndex.value = prevIndex
                onPlaySongRequest(list[prevIndex], null, 0L)
            }
            return
        }

        val prevIndex =
            when (_loopMode.value) {
                PlaybackLoopMode.Shuffle -> {
                    var idx = shuffleQueue.previous()
                    val hasNonVip = list.any { !it.isVip }
                    if (shouldFilterVipSongs() && hasNonVip) {
                        var attempts = 0
                        while (idx in list.indices && list[idx].isVip && attempts < list.size) {
                            idx = shuffleQueue.previous()
                            attempts++
                        }
                    }
                    if (idx in list.indices && (!shouldFilterVipSongs() || !list[idx].isVip || !hasNonVip)) {
                        idx
                    } else {
                        val fallback = if (_currentIndex.value - 1 < 0) list.size - 1 else _currentIndex.value - 1
                        findPreviousNonVipIndex(fallback, list)
                    }
                }

                PlaybackLoopMode.SingleRepeat,
                PlaybackLoopMode.ListRepeat,
                -> {
                    val fallback = if (_currentIndex.value - 1 < 0) list.size - 1 else _currentIndex.value - 1
                    findPreviousNonVipIndex(fallback, list)
                }
            }
        if (prevIndex in list.indices) {
            _currentIndex.value = prevIndex
            onPlaySongRequest(list[prevIndex], null, 0L)
        }
    }

    private fun shouldFilterVipSongs(): Boolean =
        isVipFilterEnabledProvider?.invoke()
            ?: (ListenTogetherManager.isInRoom && !ListenTogetherManager.isBothVip.value)

    private fun findNextNonVipIndex(
        startIndex: Int,
        list: List<Song>,
    ): Int {
        if (!shouldFilterVipSongs() || list.none { !it.isVip }) return startIndex
        for (offset in 0 until list.size) {
            val idx = (startIndex + offset) % list.size
            if (!list[idx].isVip) return idx
        }
        return startIndex
    }

    private fun findPreviousNonVipIndex(
        startIndex: Int,
        list: List<Song>,
    ): Int {
        if (!shouldFilterVipSongs() || list.none { !it.isVip }) return startIndex
        for (offset in 0 until list.size) {
            val idx = (startIndex - offset + list.size) % list.size
            if (!list[idx].isVip) return idx
        }
        return startIndex
    }

    private fun findNextNonVipIndexInBounds(
        startIndex: Int,
        list: List<Song>,
    ): Int {
        if (startIndex !in list.indices) return -1
        if (!shouldFilterVipSongs()) return startIndex
        for (idx in startIndex until list.size) {
            if (!list[idx].isVip) return idx
        }
        return -1
    }

    private fun findPreviousNonVipIndexInBounds(
        startIndex: Int,
        list: List<Song>,
    ): Int {
        if (startIndex !in list.indices) return -1
        if (!shouldFilterVipSongs()) return startIndex
        for (idx in startIndex downTo 0) {
            if (!list[idx].isVip) return idx
        }
        return -1
    }

    /**
     * 全量同步对端传入的远程播放队列与状态。
     *
     * @param queue 远端传入的完整歌曲列表
     * @param currentIndex 远端当前的曲目索引
     */
    fun syncRemoteQueue(
        queue: List<Song>,
        currentIndex: Int,
    ) {
        val curMid = _playlist.value.getOrNull(_currentIndex.value)?.songMid
        val keepRadio = _isRadioMode.value && (queue.isEmpty() || queue.any { it.songMid == curMid })
        _playlist.value = queue
        _currentIndex.value = currentIndex
        if (!keepRadio) {
            _isRadioMode.value = false
        }
        if (_loopMode.value == PlaybackLoopMode.Shuffle && queue.isNotEmpty()) {
            shuffleQueue.syncTo(currentIndex.coerceAtLeast(0), queue.size, queue)
        }
    }
}
