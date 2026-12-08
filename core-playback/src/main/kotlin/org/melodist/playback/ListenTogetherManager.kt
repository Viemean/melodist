package org.melodist.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.ApiLogger
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.collectListenTogetherSong
import org.melodist.api.createListenTogetherRoom
import org.melodist.api.deleteListenTogetherHistory
import org.melodist.api.fetchUserIsVip
import org.melodist.api.getListenTogetherHistory
import org.melodist.api.getListenTogetherSongList
import org.melodist.api.getListenTogetherSpaceStats
import org.melodist.api.getSongBySongId
import org.melodist.api.getSongsBySongIds
import org.melodist.api.heartbeatListenTogetherRoom
import org.melodist.api.joinListenTogetherRoom
import org.melodist.api.quitListenTogetherRoom
import org.melodist.api.resolveListenTogetherShareTarget
import org.melodist.api.sendListenTogetherSongOper
import org.melodist.data.cache.MemoryCacheRegistry
import org.melodist.model.ListenTogetherHistoryRecord
import org.melodist.model.ListenTogetherRoomInfo
import org.melodist.model.ListenTogetherSpaceStats
import org.melodist.model.Song
import kotlin.math.abs

/**
 * 一起听（LightUGCRoom）房间会话与跨端播放状态同步管理器。
 */
object ListenTogetherManager {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val apiService = MusicApiService()

    private val _currentRoom = MutableStateFlow<ListenTogetherRoomInfo?>(null)
    val currentRoom: StateFlow<ListenTogetherRoomInfo?> = _currentRoom.asStateFlow()

    private val _isBothVip = MutableStateFlow(true)
    val isBothVip: StateFlow<Boolean> = _isBothVip.asStateFlow()

    private val partnerVipCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private var roomSyncJob: Job? = null
    private var spaceStatsJob: Job? = null
    private val pendingPartnerVipFetches =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<String>()

    /**
     * 当前是否处于一起听房间会话中。
     */
    val isInRoom: Boolean
        get() = _currentRoom.value != null

    private val _isJoining = MutableStateFlow(false)
    val isJoining: StateFlow<Boolean> = _isJoining.asStateFlow()

    private val _spaceStats = MutableStateFlow<ListenTogetherSpaceStats?>(null)
    val spaceStats: StateFlow<ListenTogetherSpaceStats?> = _spaceStats.asStateFlow()

    private const val HISTORY_CACHE_TTL_MS = 5 * 60 * 1000L
    private val _historyRecords = MutableStateFlow<List<ListenTogetherHistoryRecord>>(emptyList())
    val historyRecords: StateFlow<List<ListenTogetherHistoryRecord>> = _historyRecords.asStateFlow()

    @Volatile
    private var historyCacheAccountKey: String = ""

    @Volatile
    private var historyCachedAtMs: Long = 0L

    @Volatile
    private var hasLoadedHistoryOnce: Boolean = false

    private var lastFetchedStatsRoomId: String = ""
    private var lastStatsFetchTime: Long = 0L
    private var accumulatedPlayMs: Long = 0L
    private var lastRecordedStatsSongId: Long = 0L

    private val selfCreatedRoomIds = mutableSetOf<String>()

    /**
     * 判断指定房间号或加密 UIN 是否属于当前用户自身创建的房间。
     *
     * @param showId 待检测的房间号
     * @param encUin 待检测的邀请者加密 UIN
     * @return 若为自身创建的房间则返回 true
     */
    fun isSelfCreatedRoom(
        showId: String,
        encUin: String = "",
    ): Boolean {
        val trimmedShowId = showId.trim()
        if (trimmedShowId.isNotBlank()) {
            if (_currentRoom.value?.showId.equals(trimmedShowId, ignoreCase = true)) {
                return true
            }
            if (selfCreatedRoomIds.any { it.equals(trimmedShowId, ignoreCase = true) }) {
                return true
            }
        }
        val trimmedEncUin = encUin.trim()
        val myEncUin =
            UserSession.profileFlow.value.encryptedUin
                .trim()
        if (trimmedEncUin.isNotBlank() && myEncUin.isNotBlank() && trimmedEncUin == myEncUin) {
            return true
        }
        return false
    }

    private var heartbeatJob: Job? = null
    private var lastObservedSongId: Long = 0L

    @Volatile
    private var isSyncingFromRemote: Boolean = false

    val isSyncingRemote: Boolean
        get() = isSyncingFromRemote

    private var lastLocalActionTime: Long = 0L
    private var expectedPlayStatus: Int = -1
    private var expectedSongId: Long = 0L
    private var expectedPlayMode: Int = -1
    private var isWaitingForGuestAutoPlay: Boolean = false
    private var lastSyncedPlaylistSongIds: List<Long> = emptyList()
    private var lastObservedMediaVersion: Long = 0L
    private var lastObservedPlayMode: Int = -1

    init {
        MemoryCacheRegistry.register(
            name = "ListenTogetherHistory",
            onClear = { clearHistoryCache() },
        )

        scope.launch {
            PlaybackManager.loopMode.collect { mode ->
                if (_currentRoom.value == null) return@collect
                if (isSyncingFromRemote) return@collect
                val roomMode = mode.toRoomPlayMode()
                if (roomMode == lastObservedPlayMode) return@collect
                lastObservedPlayMode = roomMode
                expectedPlayMode = roomMode
                handleLocalAction(cmd = 6)
            }
        }

        scope.launch {
            PlaybackManager.songFavoriteToggledEvent.collect { (song, isFav) ->
                val room = _currentRoom.value ?: return@collect
                if (song.songId <= 0L) return@collect
                scope.launch(Dispatchers.IO) {
                    apiService.collectListenTogetherSong(
                        showId = room.showId,
                        songId = song.songId,
                        isCollect = isFav,
                    )
                }
            }
        }

        scope.launch {
            PlaybackManager.playlist.collect { newPlaylist ->
                if (_currentRoom.value == null) return@collect
                if (isSyncingFromRemote) return@collect
                if (newPlaylist.isEmpty()) return@collect

                val newSongIds = newPlaylist.map { it.songId }
                if (newSongIds == lastSyncedPlaylistSongIds) {
                    return@collect
                }
                lastSyncedPlaylistSongIds = newSongIds

                val targetSong = PlaybackManager.currentSong.value ?: newPlaylist.firstOrNull() ?: return@collect
                val targetIdx = newPlaylist.indexOfFirst { it.songId == targetSong.songId }.coerceAtLeast(0)
                ApiLogger.i("ListenTogetherManager", "Detected local playlist change (size=${newPlaylist.size}), syncing via cmd=1")
                handleLocalAction(
                    cmd = 1,
                    songId = targetSong.songId,
                    songTitle = targetSong.name,
                    songIndex = targetIdx,
                    offsetMs = 0L,
                    playlist = newPlaylist,
                )
            }
        }

        PlaybackManager.addPlaybackEventListener(
            object : PlaybackEventListener {
                override fun onPlay() {
                    handleLocalAction(cmd = 2)
                }

                override fun onPause() {
                    handleLocalAction(cmd = 3)
                }

                override fun onSeekTo(positionMs: Long) {
                    handleLocalAction(cmd = 7, offsetMs = positionMs)
                }

                override fun onSongPlay(song: Song) {
                    if (_currentRoom.value == null) return
                    if (song.songId == lastObservedSongId) {
                        return
                    }
                    lastObservedSongId = song.songId

                    val currentPlaylist = PlaybackManager.playlist.value
                    val currentSongIds = currentPlaylist.map { it.songId }
                    if (currentSongIds != lastSyncedPlaylistSongIds) {
                        lastSyncedPlaylistSongIds = currentSongIds
                        val targetIdx = currentPlaylist.indexOfFirst { it.songId == song.songId }.coerceAtLeast(0)
                        handleLocalAction(
                            cmd = 1,
                            songId = song.songId,
                            songTitle = song.name,
                            songIndex = targetIdx,
                            offsetMs = 0L,
                            playlist = currentPlaylist,
                        )
                    } else {
                        val targetIdx = currentPlaylist.indexOfFirst { it.songId == song.songId }
                        if (targetIdx >= 0) {
                            handleLocalAction(
                                cmd = 4,
                                songId = song.songId,
                                songTitle = song.name,
                                songIndex = targetIdx,
                                offsetMs = 0L,
                            )
                        }
                    }
                }
            },
        )
    }

    /**
     * 将本地用户的主动控制操作同步上报至服务端。
     */
    private fun handleLocalAction(
        cmd: Int,
        songId: Long = 0L,
        songTitle: String = "",
        songIndex: Int = -1,
        offsetMs: Long = -1L,
        playlist: List<Song> = emptyList(),
    ) {
        val room = _currentRoom.value ?: return
        if (isSyncingFromRemote) return

        if (cmd == 2) {
            isWaitingForGuestAutoPlay = false
        }

        val targetSong = PlaybackManager.currentSong.value
        val targetSongId = if (songId > 0L) songId else (targetSong?.songId ?: 0L)
        val targetTitle = songTitle.ifBlank { targetSong?.name.orEmpty() }
        val targetOffset = if (offsetMs >= 0L) offsetMs else PlaybackManager.currentPositionMs.value
        val targetIndex =
            if (songIndex >= 0) {
                songIndex
            } else {
                val list = PlaybackManager.playlist.value
                list.indexOfFirst { it.songId == targetSongId }.coerceAtLeast(0)
            }

        lastLocalActionTime = System.currentTimeMillis()
        ApiLogger.i("ListenTogetherManager", "handleLocalAction cmd=$cmd songId=$targetSongId index=$targetIndex offset=$targetOffset")
        when (cmd) {
            2 -> {
                expectedPlayStatus = 1
            }

            3 -> {
                expectedPlayStatus = 0
            }

            4 -> {
                expectedSongId = targetSongId
                expectedPlayStatus = 1
            }
        }

        val currentPlayMode = PlaybackManager.loopMode.value.toRoomPlayMode()
        val currentMediaVersion = lastObservedMediaVersion

        scope.launch(Dispatchers.IO) {
            try {
                if (cmd == 2 && targetOffset > 0L) {
                    apiService.sendListenTogetherSongOper(
                        showId = room.showId,
                        cmd = 7,
                        songId = targetSongId,
                        songTitle = targetTitle,
                        songIndex = targetIndex,
                        offsetMs = targetOffset,
                        playMode = currentPlayMode,
                        mediaVersion = currentMediaVersion,
                    )
                }
                apiService.sendListenTogetherSongOper(
                    showId = room.showId,
                    cmd = cmd,
                    songId = targetSongId,
                    songTitle = targetTitle,
                    songIndex = targetIndex,
                    offsetMs = targetOffset,
                    playlist = playlist,
                    playMode = currentPlayMode,
                    mediaVersion = currentMediaVersion,
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("ListenTogetherManager", "handleLocalAction send oper error cmd=$cmd", e)
            }
        }
    }

    /**
     * 发起创建一起听房间，创建成功后立即启动后台同步心跳。
     *
     * @param song 当前播放曲目
     * @return 创建结果，包含房间元数据与分享链接
     */
    suspend fun startRoom(song: Song): Result<ListenTogetherRoomInfo> =
        try {
            val currentPlaylist = PlaybackManager.playlist.value
            val currentOffsetMs = PlaybackManager.currentPositionMs.value
            val currentSongId = song.songId

            withContext(Dispatchers.Main) {
                PlaybackManager.pause()
            }
            isWaitingForGuestAutoPlay = true
            lastLocalActionTime = System.currentTimeMillis()
            expectedPlayStatus = 0
            expectedSongId = currentSongId

            val initialPlayMode = PlaybackManager.loopMode.value.toRoomPlayMode()
            val room =
                apiService.createListenTogetherRoom(
                    song = song,
                    playlist = currentPlaylist,
                    offsetMs = currentOffsetMs,
                    playStatus = 2,
                    playMode = initialPlayMode,
                )
            if (room != null) {
                selfCreatedRoomIds.add(room.showId)
                _currentRoom.value = room
                lastObservedSongId = currentSongId
                lastObservedPlayMode = initialPlayMode
                lastSyncedPlaylistSongIds = currentPlaylist.map { it.songId }

                val targetIndex = currentPlaylist.indexOfFirst { it.songId == currentSongId }.coerceAtLeast(0)
                scope.launch(Dispatchers.IO) {
                    try {
                        if (currentOffsetMs > 0L) {
                            apiService.sendListenTogetherSongOper(
                                showId = room.showId,
                                cmd = 7,
                                songId = currentSongId,
                                songTitle = song.name,
                                songIndex = targetIndex,
                                offsetMs = currentOffsetMs,
                                playMode = initialPlayMode,
                            )
                        }
                        apiService.sendListenTogetherSongOper(
                            showId = room.showId,
                            cmd = 3,
                            songId = currentSongId,
                            songTitle = song.name,
                            songIndex = targetIndex,
                            offsetMs = currentOffsetMs,
                            playMode = initialPlayMode,
                        )
                    } catch (e: Exception) {
                        ApiLogger.w("ListenTogetherManager", "startRoom send sync oper failed", e)
                    }
                }

                startHeartbeatSync(room.showId)
                Result.success(room)
            } else {
                isWaitingForGuestAutoPlay = false
                expectedPlayStatus = -1
                Result.failure(IllegalStateException("创建一起听房间失败"))
            }
        } catch (e: Exception) {
            isWaitingForGuestAutoPlay = false
            expectedPlayStatus = -1
            if (e is CancellationException) throw e
            ApiLogger.w("ListenTogetherManager", "startRoom failed", e)
            Result.failure(e)
        }

    /**
     * 加入指定的一起听房间，成功后拉取房主播放队列、对齐播放并启动同步心跳。
     *
     * @param showId 房间唯一标识
     * @param encUin 邀请者加密 UIN
     * @param initialSongId 邀请链接携带的初始曲目 ID
     * @return 加入结果
     */
    suspend fun joinRoom(
        showId: String,
        encUin: String = "",
        initialSongId: Long = 0L,
    ): Result<Unit> {
        val trimmedShowId = showId.trim()
        if (trimmedShowId.isBlank()) return Result.failure(IllegalArgumentException("房间 ID 不能为空"))
        if (isSelfCreatedRoom(trimmedShowId, encUin)) {
            return Result.failure(IllegalArgumentException("请不要输入自己创建的房间"))
        }
        _isJoining.value = true
        return try {
            val success = apiService.joinListenTogetherRoom(showId, encUin)
            if (success) {
                val room =
                    ListenTogetherRoomInfo(
                        showId = showId,
                        creatorUin = encUin,
                        shareUrl = "https://i.y.qq.com/n2/m/share/listen_together/index.html?showid=$showId&songid=$initialSongId",
                        currentSongId = initialSongId,
                        usersCount = 2,
                        isValid = true,
                    )
                _currentRoom.value = room
                lastObservedSongId = initialSongId

                if (encUin.isNotBlank()) {
                    fetchSpaceStats(showId, encUin)
                }

                // 进房后立即拉取房主的完整播放队列 (cmd=0)
                roomSyncJob?.cancel()
                roomSyncJob =
                    scope.launch(Dispatchers.IO) {
                        try {
                            val state = apiService.heartbeatListenTogetherRoom(showId)
                            if (_currentRoom.value?.showId != showId) return@launch
                            val initialOffsetMs = state?.songOffsetMs ?: 0L
                            val isHostPlaying = state?.playStatus == 1

                            val songIds = apiService.getListenTogetherSongList(showId)
                            if (_currentRoom.value?.showId != showId) return@launch
                            if (songIds.isNotEmpty()) {
                                val fullSongs = apiService.getSongsBySongIds(songIds)
                                if (fullSongs.isNotEmpty()) {
                                    withContext(Dispatchers.Main) {
                                        if (_currentRoom.value?.showId != showId) return@withContext
                                        isSyncingFromRemote = true
                                        try {
                                            lastSyncedPlaylistSongIds = fullSongs.map { it.songId }
                                            lastObservedMediaVersion = state?.mediaVersion ?: 0L
                                            val targetIdx = fullSongs.indexOfFirst { it.songId == initialSongId }.coerceAtLeast(0)
                                            PlaybackManager.setPlaylist(
                                                songs = fullSongs,
                                                startIndex = targetIdx,
                                                initialSeekToMs = initialOffsetMs,
                                            )
                                            if (!isHostPlaying) {
                                                PlaybackManager.pause()
                                            }
                                        } finally {
                                            isSyncingFromRemote = false
                                        }
                                    }
                                    return@launch
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            ApiLogger.w("ListenTogetherManager", "Fetch room songList error", e)
                        }

                        // 回退方案：若无法获取全量队列，仅起播当前单曲
                        if (_currentRoom.value?.showId == showId &&
                            initialSongId > 0L &&
                            initialSongId != PlaybackManager.currentSong.value?.songId
                        ) {
                            val song = apiService.getSongBySongId(initialSongId)
                            if (song != null) {
                                withContext(Dispatchers.Main) {
                                    if (_currentRoom.value?.showId != showId) return@withContext
                                    isSyncingFromRemote = true
                                    try {
                                        PlaybackManager.playSong(song)
                                    } finally {
                                        isSyncingFromRemote = false
                                    }
                                }
                            }
                        }
                    }

                startHeartbeatSync(showId)
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("加入房间失败，可能房间已关闭"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("ListenTogetherManager", "joinRoom failed", e)
            Result.failure(e)
        } finally {
            _isJoining.value = false
        }
    }

    private fun resetRoomRuntimeState() {
        roomSyncJob?.cancel()
        roomSyncJob = null
        spaceStatsJob?.cancel()
        spaceStatsJob = null
        isWaitingForGuestAutoPlay = false
        _currentRoom.value = null
        resetSpaceStats()
        lastObservedSongId = 0L
        lastLocalActionTime = 0L
        expectedPlayStatus = -1
        expectedSongId = 0L
        expectedPlayMode = -1
        lastSyncedPlaylistSongIds = emptyList()
        lastObservedMediaVersion = 0L
        lastObservedPlayMode = -1
        invalidateHistoryFreshness()
        PlaybackManager.resetListenTogetherTrialState()
    }

    /**
     * 主动退出当前一起听房间并停止心跳。
     */
    fun leaveRoom() {
        val room = _currentRoom.value ?: return
        stopHeartbeatSync()
        resetRoomRuntimeState()

        scope.launch(Dispatchers.IO) {
            try {
                apiService.quitListenTogetherRoom(room.showId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("ListenTogetherManager", "leaveRoom error", e)
            }
        }
    }

    /**
     * 开启心跳轮询与状态自动对齐任务。
     */
    private fun startHeartbeatSync(showId: String) {
        stopHeartbeatSync()
        heartbeatJob =
            scope.launch(Dispatchers.IO) {
                var consecutiveFailures = 0
                while (isActive) {
                    try {
                        val state = apiService.heartbeatListenTogetherRoom(showId)
                        if (state == null) {
                            consecutiveFailures++
                            if (consecutiveFailures >= 5) {
                                ApiLogger.w("ListenTogetherManager", "Heartbeat failed $consecutiveFailures consecutive times, closing room $showId")
                                resetRoomRuntimeState()
                                break
                            }
                            delay(1500)
                            continue
                        }
                        consecutiveFailures = 0

                        ApiLogger.i(
                            "ListenTogetherManager",
                            "HB tick: valid=${state.isRoomValid} users=${state.usersCount} songId=${state.currentSongId} status=${state.playStatus} offset=${state.songOffsetMs} waiting=$isWaitingForGuestAutoPlay",
                        )

                        // 房间已解散或关闭
                        if (!state.isRoomValid) {
                            ApiLogger.i("ListenTogetherManager", "Room $showId has been closed by host/server")
                            resetRoomRuntimeState()
                            break
                        }

                        // 更新房间成员、时长文案与播放模式元数据，成员按本人优先与 encryptUin 排序
                        val myEncForOrder = UserSession.profileFlow.value.encryptedUin
                        val orderedMembers =
                            state.members.sortedWith(
                                compareByDescending<org.melodist.model.ListenTogetherMember> {
                                    myEncForOrder.isNotBlank() && it.encryptUin == myEncForOrder
                                }.thenBy { it.encryptUin },
                            )
                        _currentRoom.value?.let { current ->
                            val oldUsersCount = current.usersCount
                            if (current.usersCount != state.usersCount ||
                                current.members != orderedMembers ||
                                current.durationText != state.durationText ||
                                current.playMode != state.playMode
                            ) {
                                _currentRoom.value =
                                    current.copy(
                                        usersCount = state.usersCount,
                                        members = orderedMembers,
                                        durationText = state.durationText,
                                        playMode = state.playMode,
                                    )
                            }
                            if (isWaitingForGuestAutoPlay && oldUsersCount < 2 && state.usersCount >= 2) {
                                isWaitingForGuestAutoPlay = false
                                val serverSwitchedSong =
                                    state.currentSongId > 0L && state.currentSongId != lastObservedSongId
                                if (serverSwitchedSong) {
                                    ApiLogger.i(
                                        "ListenTogetherManager",
                                        "Guest joined and server switched song ($lastObservedSongId -> ${state.currentSongId}), syncing host",
                                    )
                                    expectedSongId = 0L
                                    expectedPlayStatus = -1
                                    lastLocalActionTime = 0L
                                } else {
                                    ApiLogger.i("ListenTogetherManager", "Guest joined, auto-resuming playback (users=${state.usersCount})")
                                    lastLocalActionTime = System.currentTimeMillis()
                                    expectedPlayStatus = 1
                                    withContext(Dispatchers.Main) {
                                        PlaybackManager.play()
                                    }
                                }
                            }
                        }

                        // 好友空间统计拉取与2分钟周期对齐
                        val selfIsVip = UserSession.profileFlow.value.isVip
                        if (state.usersCount >= 2) {
                            val myEnc = UserSession.profileFlow.value.encryptedUin
                            val partnerEnc =
                                state.userEncUins.firstOrNull { it != myEnc }
                                    ?: _currentRoom.value?.creatorUin.takeIf { it != myEnc }
                                    ?: state.userEncUins.firstOrNull()
                                    ?: ""
                            if (partnerEnc.isNotBlank()) {
                                val now = System.currentTimeMillis()
                                if (_spaceStats.value == null) {
                                    fetchSpaceStats(state.showId, partnerEnc, force = true)
                                    lastRecordedStatsSongId = state.currentSongId
                                } else if (now - lastStatsFetchTime >= 120_000L) {
                                    fetchSpaceStats(state.showId, partnerEnc, force = true)
                                }

                                val cachedPartnerVip = state.userVipMap[partnerEnc] ?: partnerVipCache[partnerEnc]
                                if (cachedPartnerVip != null) {
                                    partnerVipCache[partnerEnc] = cachedPartnerVip
                                    _isBothVip.value = selfIsVip && cachedPartnerVip
                                } else if (pendingPartnerVipFetches.add(partnerEnc)) {
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            val vipStatus = apiService.fetchUserIsVip(partnerEnc)
                                            partnerVipCache[partnerEnc] = vipStatus
                                            _isBothVip.value = UserSession.profileFlow.value.isVip && vipStatus
                                        } finally {
                                            pendingPartnerVipFetches.remove(partnerEnc)
                                        }
                                    }
                                }
                            } else {
                                _isBothVip.value = selfIsVip
                            }
                        } else {
                            _isBothVip.value = selfIsVip
                        }

                        // 本地乐观更新：两人都在线且正在播放时累加听歌时长（每满60秒自增1分钟）
                        if (state.usersCount >= 2 && state.playStatus == 1 && _spaceStats.value != null) {
                            accumulatedPlayMs += 1500L
                            if (accumulatedPlayMs >= 60_000L) {
                                accumulatedPlayMs -= 60_000L
                                _spaceStats.value?.let { currentStats ->
                                    _spaceStats.value = currentStats.copy(listenMinutes = currentStats.listenMinutes + 1)
                                }
                            }
                        }

                        val now = System.currentTimeMillis()
                        val isWithinActionWindow = (now - lastLocalActionTime) < 3000L

                        // 对齐循环播放模式
                        if (isWithinActionWindow && expectedPlayMode != -1) {
                            if (state.playMode == expectedPlayMode) {
                                expectedPlayMode = -1
                            }
                        } else if (state.playMode != lastObservedPlayMode) {
                            lastObservedPlayMode = state.playMode
                            val targetLoopMode = state.playMode.toPlaybackLoopMode()
                            if (targetLoopMode != null && PlaybackManager.loopMode.value != targetLoopMode) {
                                withContext(Dispatchers.Main) {
                                    isSyncingFromRemote = true
                                    try {
                                        PlaybackManager.setLoopMode(targetLoopMode)
                                    } finally {
                                        isSyncingFromRemote = false
                                    }
                                }
                            }
                        }

                        // 对齐切歌与全量歌单
                        if (state.currentSongId > 0L) {
                            val isMediaVersionChanged =
                                state.mediaVersion > 0L && lastObservedMediaVersion > 0L && state.mediaVersion != lastObservedMediaVersion
                            val isSongChanged = state.currentSongId != lastObservedSongId

                            if (isWithinActionWindow && expectedSongId > 0L && state.currentSongId != expectedSongId) {
                                // 本地处于切歌保护窗，服务端尚未生效，忽略旧歌曲
                            } else {
                                if (state.currentSongId == expectedSongId) {
                                    expectedSongId = 0L
                                }
                                if (isSongChanged || isMediaVersionChanged) {
                                    if (isSongChanged &&
                                        state.usersCount >= 2 &&
                                        _spaceStats.value != null &&
                                        lastRecordedStatsSongId > 0L &&
                                        state.currentSongId != lastRecordedStatsSongId
                                    ) {
                                        _spaceStats.value?.let { currentStats ->
                                            _spaceStats.value = currentStats.copy(listenSongsCount = currentStats.listenSongsCount + 1)
                                        }
                                    }
                                    lastRecordedStatsSongId = state.currentSongId
                                    lastObservedSongId = state.currentSongId
                                    if (state.mediaVersion > 0L) {
                                        lastObservedMediaVersion = state.mediaVersion
                                    }

                                    val currentList = PlaybackManager.playlist.value
                                    val existingSong = currentList.firstOrNull { it.songId == state.currentSongId }

                                    if (existingSong != null && !isMediaVersionChanged) {
                                        if (state.currentSongId != PlaybackManager.currentSong.value?.songId) {
                                            withContext(Dispatchers.Main) {
                                                isSyncingFromRemote = true
                                                try {
                                                    PlaybackManager.playSong(existingSong, seekToMs = state.songOffsetMs)
                                                } finally {
                                                    isSyncingFromRemote = false
                                                }
                                            }
                                        }
                                    } else {
                                        // 歌曲不在本地当前播放队列中，或者服务端歌单版本号已变更：拉取服务端最新全量播放队列 (cmd=0)
                                        ApiLogger.i(
                                            "ListenTogetherManager",
                                            "Remote playlist changed or song missing, syncing full playlist from server (songId=${state.currentSongId})",
                                        )
                                        roomSyncJob?.cancel()
                                        roomSyncJob =
                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    val songIds = apiService.getListenTogetherSongList(showId)
                                                    if (_currentRoom.value?.showId != showId) return@launch
                                                    if (songIds.isNotEmpty()) {
                                                        val fullSongs = apiService.getSongsBySongIds(songIds)
                                                        if (fullSongs.isNotEmpty()) {
                                                            withContext(Dispatchers.Main) {
                                                                if (_currentRoom.value?.showId != showId) return@withContext
                                                                isSyncingFromRemote = true
                                                                try {
                                                                    lastSyncedPlaylistSongIds = fullSongs.map { it.songId }
                                                                    val targetIdx = fullSongs.indexOfFirst { it.songId == state.currentSongId }.coerceAtLeast(0)
                                                                    PlaybackManager.setPlaylist(
                                                                        songs = fullSongs,
                                                                        startIndex = targetIdx,
                                                                        initialSeekToMs = state.songOffsetMs,
                                                                    )
                                                                    if (state.playStatus != 1) {
                                                                        PlaybackManager.pause()
                                                                    }
                                                                } finally {
                                                                    isSyncingFromRemote = false
                                                                }
                                                            }
                                                            return@launch
                                                        }
                                                    }
                                                } catch (e: Exception) {
                                                    if (e is CancellationException) throw e
                                                    ApiLogger.w("ListenTogetherManager", "Fetch remote playlist error", e)
                                                }

                                                // 回退：如果拉取全量歌单失败，仅起播当前单曲
                                                if (_currentRoom.value?.showId == showId) {
                                                    val targetSong = apiService.getSongBySongId(state.currentSongId)
                                                    if (targetSong != null) {
                                                        withContext(Dispatchers.Main) {
                                                            if (_currentRoom.value?.showId != showId) return@withContext
                                                            isSyncingFromRemote = true
                                                            try {
                                                                PlaybackManager.playSong(targetSong, seekToMs = state.songOffsetMs)
                                                            } finally {
                                                                isSyncingFromRemote = false
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                    }
                                }
                            }
                        }

                        // 对齐播放/暂停状态
                        if (isWaitingForGuestAutoPlay) {
                            if (PlaybackManager.isPlaying.value) {
                                withContext(Dispatchers.Main) {
                                    isSyncingFromRemote = true
                                    try {
                                        PlaybackManager.pause()
                                    } finally {
                                        isSyncingFromRemote = false
                                    }
                                }
                            }
                        } else if (isWithinActionWindow && expectedPlayStatus != -1) {
                            val matchesExpected =
                                (expectedPlayStatus == 1 && state.playStatus == 1) ||
                                    ((expectedPlayStatus == 0 || expectedPlayStatus == 2) && (state.playStatus == 0 || state.playStatus == 2))
                            if (matchesExpected) {
                                expectedPlayStatus = -1
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                isSyncingFromRemote = true
                                try {
                                    if (state.playStatus == 1 && !PlaybackManager.isPlaying.value) {
                                        PlaybackManager.play()
                                    } else if ((state.playStatus == 2 || state.playStatus == 0) && PlaybackManager.isPlaying.value) {
                                        PlaybackManager.pause()
                                    }
                                } finally {
                                    isSyncingFromRemote = false
                                }
                            }
                        }

                        // 进度校准：仅当房间内有 2 人及以上、不在等待好友加入状态、不在本地主动控制窗口内，且本地当前播放的正是服务端当前歌曲时，才进行对齐校准
                        if (state.usersCount >= 2 && !isWaitingForGuestAutoPlay && !isWithinActionWindow) {
                            val currentLocalSong = PlaybackManager.currentSong.value
                            if (currentLocalSong != null && currentLocalSong.songId == state.currentSongId) {
                                if (state.playStatus == 1 && state.songOffsetMs > 0L) {
                                    val currentPos = PlaybackManager.currentPositionMs.value
                                    if (abs(currentPos - state.songOffsetMs) > 3000L) {
                                        withContext(Dispatchers.Main) {
                                            isSyncingFromRemote = true
                                            try {
                                                PlaybackManager.seekTo(state.songOffsetMs)
                                            } finally {
                                                isSyncingFromRemote = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        ApiLogger.w("ListenTogetherManager", "Heartbeat tick error", e)
                    }
                    delay(1500)
                }
            }
    }

    /**
     * 停止心跳同步轮询。
     */
    private fun stopHeartbeatSync() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    /**
     * 解析并还原一起听分享目标（支持识别落地页 URL、原始房间号以及短链接重定向）。
     *
     * @param rawText 用户输入的文本
     * @return Triple(showId, encUin, songId)
     */
    suspend fun resolveRoomTarget(rawText: String): Triple<String, String, Long> = apiService.resolveListenTogetherShareTarget(rawText)

    /**
     * 当前账号是否已有内存中的一起听历史缓存。
     */
    fun hasHistoryCache(): Boolean {
        ensureHistoryCacheAccount()
        return hasLoadedHistoryOnce
    }

    /**
     * 拉取或刷新当前账号的历史一起听房间记录（支持内存 SWR 缓存）。
     */
    suspend fun getHistory(
        reqNum: Int = 50,
        forceRefresh: Boolean = false,
    ): List<ListenTogetherHistoryRecord> {
        val accountKey = ensureHistoryCacheAccount()
        val now = System.currentTimeMillis()
        if (!forceRefresh && hasLoadedHistoryOnce && historyCachedAtMs > 0L && (now - historyCachedAtMs) < HISTORY_CACHE_TTL_MS) {
            return _historyRecords.value
        }
        val fetched = apiService.getListenTogetherHistory(reqNum)
        if (currentHistoryAccountKey() == accountKey) {
            _historyRecords.value = fetched
            historyCachedAtMs = System.currentTimeMillis()
            hasLoadedHistoryOnce = true
        }
        return _historyRecords.value
    }

    /**
     * 批量删除指定的一起听历史记录条目，乐观更新内存缓存并在失败时回滚未删除条目。
     *
     * @return 成功删除的条目数量
     */
    suspend fun deleteHistoryItems(dataIds: List<String>): Int {
        val targetIds = dataIds.filter { it.isNotBlank() }.distinct()
        if (targetIds.isEmpty()) return 0
        ensureHistoryCacheAccount()
        val snapshot = _historyRecords.value
        val targetSet = targetIds.toSet()
        _historyRecords.value = snapshot.filterNot { it.dataId in targetSet }

        val deletedIds = mutableSetOf<String>()
        for (id in targetIds) {
            if (apiService.deleteListenTogetherHistory(id)) {
                deletedIds.add(id)
            }
        }
        if (deletedIds.size < targetIds.size) {
            val failedSet = targetSet - deletedIds
            _historyRecords.value = snapshot.filterNot { it.dataId in deletedIds }
            ApiLogger.w("ListenTogetherManager", "deleteHistoryItems partial/failed: failedCount=${failedSet.size}")
        }
        return deletedIds.size
    }

    private fun currentHistoryAccountKey(): String {
        val profile = UserSession.profileFlow.value
        return profile.uin.ifBlank { profile.encryptedUin }
    }

    private fun ensureHistoryCacheAccount(): String {
        val key = currentHistoryAccountKey()
        if (key != historyCacheAccountKey) {
            historyCacheAccountKey = key
            _historyRecords.value = emptyList()
            historyCachedAtMs = 0L
            hasLoadedHistoryOnce = false
        }
        return key
    }

    private fun invalidateHistoryFreshness() {
        historyCachedAtMs = 0L
    }

    private fun clearHistoryCache() {
        historyCacheAccountKey = ""
        _historyRecords.value = emptyList()
        historyCachedAtMs = 0L
        hasLoadedHistoryOnce = false
    }

    private fun PlaybackLoopMode.toRoomPlayMode(): Int =
        when (this) {
            PlaybackLoopMode.ListRepeat -> 0
            PlaybackLoopMode.Shuffle -> 1
            PlaybackLoopMode.SingleRepeat -> 2
        }

    private fun Int.toPlaybackLoopMode(): PlaybackLoopMode? =
        when (this) {
            0 -> PlaybackLoopMode.ListRepeat
            1 -> PlaybackLoopMode.Shuffle
            2 -> PlaybackLoopMode.SingleRepeat
            else -> null
        }

    /**
     * 异步拉取并更新好友空间统计数据。
     *
     * @param showId 房间唯一标识
     * @param partnerEncUin 对方加密 UIN
     * @param force 是否强制拉取（用于首次同步或周期性对齐）
     */
    private fun fetchSpaceStats(
        showId: String,
        partnerEncUin: String,
        force: Boolean = false,
    ) {
        if (showId.isBlank() || partnerEncUin.isBlank()) return
        val now = System.currentTimeMillis()
        if (!force && lastFetchedStatsRoomId == showId && _spaceStats.value != null && (now - lastStatsFetchTime) < 120_000L) {
            return
        }
        if (spaceStatsJob?.isActive == true) return
        spaceStatsJob =
            scope.launch(Dispatchers.IO) {
                try {
                    val selfEnc = UserSession.profileFlow.value.encryptedUin
                    val stats = apiService.getListenTogetherSpaceStats(showId, partnerEncUin, selfEnc)
                    if (stats != null && _currentRoom.value?.showId == showId) {
                        lastFetchedStatsRoomId = showId
                        lastStatsFetchTime = System.currentTimeMillis()
                        _spaceStats.value = stats
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ApiLogger.w("ListenTogetherManager", "fetchSpaceStats failed", e)
                }
            }
    }

    /**
     * 重置好友空间统计数据与本地乐观累计状态。
     */
    private fun resetSpaceStats() {
        _spaceStats.value = null
        lastFetchedStatsRoomId = ""
        lastStatsFetchTime = 0L
        accumulatedPlayMs = 0L
        lastRecordedStatsSongId = 0L
        _isBothVip.value = true
        partnerVipCache.clear()
        pendingPartnerVipFetches.clear()
    }
}
