package org.melodist.playback

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import org.melodist.api.MusicApiService
import org.melodist.api.PlaybackCredentialsManager
import org.melodist.api.PlaybackVipTier
import org.melodist.api.QualityResult
import org.melodist.api.UserSession
import org.melodist.api.getPlayUrl
import org.melodist.api.getSongVisualMid
import org.melodist.data.LyricCacheManager
import org.melodist.data.download.DownloadManager
import org.melodist.data.scrobble.ScrobbleManager
import org.melodist.model.AudioQualityTier
import org.melodist.model.LyricLine
import org.melodist.model.PlaybackSourceContext
import org.melodist.model.QualityOption
import org.melodist.model.Song
import org.melodist.playback.policy.ListenTogetherTrialPolicy
import org.melodist.playback.policy.PlaybackPolicyCoordinator
import org.melodist.playback.usb.UsbAudioRouter

enum class PlaybackLoopMode(
    val label: String,
) {
    ListRepeat("列表循环"),
    SingleRepeat("单曲循环"),
    Shuffle("随机播放"),
}

interface PlaybackInterceptor {
    fun onInterceptPlaySong(
        song: Song,
        forceTier: AudioQualityTier?,
        seekToMs: Long,
    ): Boolean = false

    fun onInterceptSwitchTier(tier: AudioQualityTier): Boolean = false

    fun onInterceptTogglePlayPause(): Boolean = false

    fun onInterceptPause(): Boolean = false

    fun onInterceptResume(): Boolean = false

    fun onInterceptSeekTo(positionMs: Long): Boolean = false

    fun onInterceptPlayNext(): Boolean = false

    fun onInterceptPlayPrevious(): Boolean = false

    fun onInterceptCycleLoopMode(): Boolean = false
}

/**
 * 播放器核心事件监听器接口。
 */
interface PlaybackEventListener {
    fun onPlay() {}

    fun onPause() {}

    fun onSeekTo(positionMs: Long) {}

    fun onSongPlay(song: Song) {}
}

object PlaybackManager {
    private const val QUALITY_SWITCH_UI_SYNC_TIMEOUT_MS = 3_000L

    var playbackInterceptor: PlaybackInterceptor? = null
    var onCustomStreamEndedInterceptor: (() -> Boolean)? = null
    var onPlayerInstanceChanged: ((ExoPlayer) -> Unit)? = null
    private val playbackEventListeners = java.util.concurrent.CopyOnWriteArrayList<PlaybackEventListener>()

    fun addPlaybackEventListener(listener: PlaybackEventListener) {
        playbackEventListeners.add(listener)
    }

    fun removePlaybackEventListener(listener: PlaybackEventListener) {
        playbackEventListeners.remove(listener)
    }

    val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val statePersistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val apiService = MusicApiService()
    private var appContext: Context? = null

    private val exoPlayer: ExoPlayer? get() = playerPipeline.player
    private var playJob: Job? = null
    private var retryJob: Job? = null

    private val remoteStateHolder = PlaybackRemoteStateHolder()
    val isRemoteActive: StateFlow<Boolean> = remoteStateHolder.isRemoteActive
    val remoteDeviceName: StateFlow<String?> = remoteStateHolder.remoteDeviceName
    val remotePrevSong: StateFlow<Song?> = remoteStateHolder.remotePrevSong
    val remoteNextSong: StateFlow<Song?> = remoteStateHolder.remoteNextSong

    /**
     * 设置远端投屏/接管播放状态激活开关。
     *
     * @param active 是否处于远端接管状态
     * @param deviceName 远端设备展示名称（可选）
     */
    fun setRemoteActive(
        active: Boolean,
        deviceName: String? = null,
    ) {
        remoteStateHolder.setRemoteActive(active, deviceName)
    }

    /**
     * 退出远端接管并清空远端同步的播放状态、进度与当前曲目。
     */
    fun clearRemotePlayback() {
        stopSilentKeepAlive()
        resetPlaybackSpeed()
        if (!remoteStateHolder.isRemoteActive.value) return
        remoteStateHolder.clearRemotePlayback()
        _isPlaying.value = false
        _currentSong.value = null
        _currentPositionMs.value = 0L
        _bufferedPositionMs.value = 0L
        _fileCacheFraction.value = 0f
        _durationMs.value = 0L
    }

    private val favoriteController =
        PlaybackFavoriteController(
            scope = scope,
            apiService = apiService,
            onStateChanged = { savePlaybackState() },
        )
    val favoriteSongMids: StateFlow<Set<String>> = favoriteController.favoriteSongMids
    val songFavoriteToggledEvent: SharedFlow<Pair<Song, Boolean>> = favoriteController.songFavoriteToggledEvent

    private val queueManager =
        PlaybackQueueManager(
            scope = scope,
            apiService = apiService,
            onStateChanged = { savePlaybackState() },
            onPlaySongRequest = { song, forceTier, seekToMs ->
                playSong(song, forceTier = forceTier, seekToMs = seekToMs, isQueueAdvance = true)
            },
            onStopPlaybackRequest = {
                playJob?.cancel()
                retryJob?.cancel()
                switchQualityJob?.cancel()
                _isSwitchingQuality.value = false
                _isLoading.value = false
                _isTransitioning.value = false
                progressTracker.flushActivePlaybackSession()
                flushPendingTrackEviction()
                MediaCacheManager.activePlaybackCacheKey = null
                exoPlayer?.stop()
                exoPlayer?.clearMediaItems()
                _currentSong.value = null
                _lyrics.value = emptyList()
                _isPlaying.value = false
            },
            isVipFilterEnabledProvider = { isVipPlaybackRestricted() },
        )

    private var pendingTrialSongMid: String? = null
    private var pendingTrialTime: Long = 0L
    private var lastNotifiedTrialSongMid: String? = null

    private fun isVipPlaybackRestricted(): Boolean {
        val selfIsVip = PlaybackCredentialsManager.getEffectiveVipTier() != PlaybackVipTier.NONE
        return if (ListenTogetherManager.isInRoom) {
            !selfIsVip || !ListenTogetherManager.isBothVip.value
        } else {
            !selfIsVip
        }
    }

    init {
        scope.launch {
            ListenTogetherManager.isBothVip.collect { bothVip ->
                if (!bothVip) {
                    checkAndNotifyListenTogetherTrial(_currentSong.value)
                }
            }
        }
    }

    fun resetListenTogetherTrialState() {
        pendingTrialSongMid = null
        pendingTrialTime = 0L
        lastNotifiedTrialSongMid = null
    }

    private fun checkListenTogetherTrialClick(song: Song): Boolean {
        val now = System.currentTimeMillis()
        return if (pendingTrialSongMid == song.songMid && (now - pendingTrialTime) < 3000L) {
            pendingTrialSongMid = null
            pendingTrialTime = 0L
            true
        } else {
            pendingTrialSongMid = song.songMid
            pendingTrialTime = now
            val hint =
                if (ListenTogetherManager.isInRoom) {
                    "VIP 歌曲需双方开通会员，再次点击可试听"
                } else {
                    "VIP 歌曲需开通会员，再次点击可试听"
                }
            notifyUser(hint)
            false
        }
    }

    fun checkAndNotifyListenTogetherTrial(song: Song?) {
        val target = song ?: _currentSong.value ?: return
        if (policyCoordinator.isTrialActive(target)) {
            if (lastNotifiedTrialSongMid != target.songMid) {
                lastNotifiedTrialSongMid = target.songMid
                val hint =
                    if (ListenTogetherManager.isInRoom) {
                        val isSelfVip = PlaybackCredentialsManager.getEffectiveVipTier() != PlaybackVipTier.NONE
                        if (isSelfVip) {
                            "对方不是 VIP，正在播放试听片段"
                        } else {
                            "您不是 VIP，正在播放试听片段"
                        }
                    } else {
                        "正在播放试听片段"
                    }
                notifyUser(hint)
            }
        }
    }

    val playlist: StateFlow<List<Song>> = queueManager.playlist
    val currentIndex: StateFlow<Int> = queueManager.currentIndex
    val loopMode: StateFlow<PlaybackLoopMode> = queueManager.loopMode
    val isRadioMode: StateFlow<Boolean> = queueManager.isRadioMode
    val queueTag: StateFlow<String?> = queueManager.queueTag
    val sourceContext: StateFlow<PlaybackSourceContext?> = queueManager.sourceContext
    val paginationSource: StateFlow<QueuePaginationSource?> = queueManager.paginationSource
    val isLoadingMoreForQueue: StateFlow<Boolean> = queueManager.isLoadingMoreForQueue

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    private val _bufferedPositionMs = MutableStateFlow(0L)
    val bufferedPositionMs: StateFlow<Long> = _bufferedPositionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _preferredTier = MutableStateFlow(AudioQualityTier.HiRes)
    val preferredTier: StateFlow<AudioQualityTier> = _preferredTier.asStateFlow()

    private val _currentTier = MutableStateFlow(AudioQualityTier.Standard)
    val currentTier: StateFlow<AudioQualityTier> = _currentTier.asStateFlow()

    private val _currentTrackSpec = MutableStateFlow<AudioTrackSpec?>(null)
    val currentTrackSpec: StateFlow<AudioTrackSpec?> = _currentTrackSpec.asStateFlow()

    val policyCoordinator by lazy {
        PlaybackPolicyCoordinator(
            scope = scope,
            currentRoomFlow = ListenTogetherManager.currentRoom,
            isBothVipFlow = ListenTogetherManager.isBothVip,
            effectiveVipTierFlow = PlaybackCredentialsManager.effectiveVipTierFlow,
            currentSongFlow = _currentSong,
            policies =
                listOf(
                    ListenTogetherTrialPolicy(
                        isVipRestrictedProvider = { isVipPlaybackRestricted() },
                    ),
                ),
        )
    }

    val isListenTogetherTrialActive: StateFlow<Boolean>
        get() = policyCoordinator.isListenTogetherTrialActive

    fun resolveTierBadgeText(
        song: Song? = null,
        tier: AudioQualityTier = _currentTier.value,
    ): String {
        val s = song ?: _currentSong.value ?: return AudioQualityTier.getBadge(tier)
        return policyCoordinator.resolveTierBadgeText(s, tier)
    }

    val qualityCoordinator by lazy { AudioQualityCoordinator(scope, apiService) }
    val lyricsCoordinator by lazy {
        PlaybackLyricsCoordinator(
            scope = scope,
            apiService = apiService,
            currentSongProvider = { _currentSong.value },
            onLyricsUpdated = { lyrics ->
                scope.launch(Dispatchers.Main) {
                    _lyrics.value = lyrics
                    _currentSong.value?.let { current ->
                        updateCurrentMediaMetadata(current)
                    }
                }
            },
            onOffsetCalibrated = { _currentLyricOffsetMs.value = it },
            onLyricsLoadedBroadcast = { _lyricsLoadedFlow.tryEmit(it) },
            onSongMetadataUpdated = { updatedSong ->
                scope.launch(Dispatchers.Main) {
                    if (_currentSong.value?.songMid == updatedSong.songMid) {
                        _currentSong.value = updatedSong
                        updateCurrentMediaMetadata(updatedSong)
                    }
                }
            },
        )
    }

    val availableTiers: StateFlow<Set<AudioQualityTier>> get() = qualityCoordinator.availableTiers
    val probedQualityOptions: StateFlow<List<QualityOption>> get() = qualityCoordinator.probedQualityOptions
    val isProbingQuality: StateFlow<Boolean> get() = qualityCoordinator.isProbingQuality

    private val _isSwitchingQuality = MutableStateFlow(false)
    val isSwitchingQuality: StateFlow<Boolean> = _isSwitchingQuality.asStateFlow()

    private var switchQualityJob: Job? = null

    private val _lyrics = MutableStateFlow<List<LyricLine>>(emptyList())
    val lyrics: StateFlow<List<LyricLine>> = _lyrics.asStateFlow()

    private val _currentLyricOffsetMs = MutableStateFlow(0L)
    val currentLyricOffsetMs: StateFlow<Long> = _currentLyricOffsetMs.asStateFlow()

    private val _isCurrentTrackFromCache = MutableStateFlow(false)
    val isCurrentTrackFromCache: StateFlow<Boolean> = _isCurrentTrackFromCache.asStateFlow()

    private val _fileCacheFraction = MutableStateFlow(0f)
    val fileCacheFraction: StateFlow<Float> = _fileCacheFraction.asStateFlow()

    private val _lyricsLoadedFlow = MutableSharedFlow<Pair<Song, List<LyricLine>>>(extraBufferCapacity = 8)
    val lyricsLoadedFlow: SharedFlow<Pair<Song, List<LyricLine>>> = _lyricsLoadedFlow.asSharedFlow()

    private val _isTransitioning = MutableStateFlow(false)
    val isTransitioning: StateFlow<Boolean> = _isTransitioning.asStateFlow()

    private var lastCustomStreamArgs: Triple<Song, String, Map<String, String>>? = null

    private fun handlePlaybackFailure(
        errorMsg: String,
        allowCurrentSongRetry: Boolean = true,
    ) = playerEventBridge.handlePlaybackFailure(errorMsg, allowCurrentSongRetry)

    val isLocalPlaybackActive: Boolean
        get() = exoPlayer?.playWhenReady == true && exoPlayer?.playbackState != androidx.media3.common.Player.STATE_IDLE

    fun shouldHoldForeground(): Boolean {
        if (remoteStateHolder.isRemoteActive.value && _currentSong.value != null) {
            return _isPlaying.value || isSilentKeepAlive.value
        }
        val player = exoPlayer ?: return false
        return player.playWhenReady || _isPlaying.value || _isLoading.value || _isTransitioning.value
    }

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    /**
     * 设置播放器静音状态。
     *
     * @param muted true 为静音，false 为解除静音
     */
    fun setMuted(muted: Boolean) {
        _isMuted.value = muted
        exoPlayer?.volume = if (muted) 0f else 1f
    }

    private val silentKeepAlive = PlaybackSilentKeepAlive()
    val isSilentKeepAlive: StateFlow<Boolean> = silentKeepAlive.isSilentKeepAlive

    fun startSilentKeepAlive() = silentKeepAlive.start(exoPlayer)

    fun pauseSilentKeepAlive() = silentKeepAlive.pause(exoPlayer)

    fun stopSilentKeepAlive() = silentKeepAlive.stop(exoPlayer) { resetPlaybackSpeed() }

    val activeMediaId: String?
        get() = exoPlayer?.currentMediaItem?.mediaId

    val actualAudioPositionMs: Long
        get() = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: _currentPositionMs.value

    val actualAudioIsPlaying: Boolean
        get() = exoPlayer?.isPlaying == true || (exoPlayer?.playWhenReady == true && exoPlayer?.playbackState != androidx.media3.common.Player.STATE_ENDED)

    /**
     * 设置播放器回放倍速。
     *
     * @param speed 目标倍速（如 1.0f、1.25f、1.5f）
     */
    fun setPlaybackSpeed(speed: Float) {
        val player = exoPlayer ?: return
        if (Math.abs(player.playbackParameters.speed - speed) > 0.005f) {
            player.setPlaybackSpeed(speed)
            val song = _currentSong.value
            if (song != null && _isPlaying.value) {
                analyticsReporter.reportQqListeningStatus(
                    song = song,
                    pauseFlag = false,
                    positionMs = _currentPositionMs.value,
                    durationMs = _durationMs.value,
                )
            }
        }
    }

    /**
     * 重置播放器回放倍速至标准 1.0x。
     */
    fun resetPlaybackSpeed() {
        setPlaybackSpeed(1.0f)
    }

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun notifyUser(message: String) {
        _errorMessage.value = message
        appContext?.let { ctx ->
            try {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast
                        .makeText(ctx, message, android.widget.Toast.LENGTH_SHORT)
                        .show()
                }
            } catch (e: Exception) {
                Log.w("MelodistPlayback", "Failed to dispatch user toast notification", e)
            }
        }
    }

    private val usbRouter =
        UsbAudioRouter(
            onDeviceStateChanged = { isAdded ->
                val isUsbBitPerfect = org.melodist.data.AppSettingsManager.settings.value.enableUsbBitPerfect
                if (isAdded) {
                    updateUsbExclusiveRouting()
                    if (isUsbBitPerfect) {
                        reloadAudioPipeline()
                    }
                } else {
                    if (!remoteStateHolder.isRemoteActive.value) {
                        pause()
                    }
                    onUsbDeviceDisconnected()
                    updateUsbExclusiveRouting()
                    reloadAudioPipeline(forcePause = true)
                }
            },
        )
    val activeUsbDeviceName: StateFlow<String?> = usbRouter.activeUsbDeviceName

    private val _usbBitPerfectStatus =
        MutableStateFlow(
            org.melodist.playback.usb
                .UsbBitPerfectStatus(),
        )
    val usbBitPerfectStatus: StateFlow<org.melodist.playback.usb.UsbBitPerfectStatus> = _usbBitPerfectStatus.asStateFlow()

    fun updateUsbBitPerfectStatus(
        isConnected: Boolean,
        deviceName: String? = null,
        sampleRate: Int = 0,
        bitDepth: Int = 0,
        isStreaming: Boolean = false,
    ) {
        val current = _usbBitPerfectStatus.value
        _usbBitPerfectStatus.value =
            org.melodist.playback.usb.UsbBitPerfectStatus(
                isConnected = isConnected,
                deviceName = deviceName ?: current.deviceName,
                sampleRate = if (sampleRate > 0) sampleRate else current.sampleRate,
                bitDepth = if (bitDepth > 0) bitDepth else current.bitDepth,
                isStreaming = isStreaming,
            )
    }

    fun onUsbDeviceDisconnected() {
        _usbBitPerfectStatus.value =
            org.melodist.playback.usb.UsbBitPerfectStatus(
                isConnected = false,
                deviceName = null,
                sampleRate = 0,
                bitDepth = 0,
                isStreaming = false,
            )
    }

    private val audioTrackResolver by lazy {
        PlaybackAudioTrackResolver()
    }

    private val probeHealer by lazy {
        PlaybackProbeHealer(
            scope = scope,
            apiService = apiService,
            qualityCoordinator = qualityCoordinator,
            queueManager = queueManager,
            lyricsCoordinator = lyricsCoordinator,
            getContext = { appContext },
            getCurrentSong = { _currentSong.value },
            setCurrentSong = { _currentSong.value = it },
            getCurrentTier = { _currentTier.value },
            setCurrentTier = { _currentTier.value = it },
            getPreferredTier = { _preferredTier.value },
            getCurrentTrackSpec = { _currentTrackSpec.value },
            setCurrentTrackSpec = { _currentTrackSpec.value = it },
            onSwitchTierRequest = { switchTier(it) },
            onUpdateMediaMetadataRequest = { updateCurrentMediaMetadata(it) },
            onPrefetchAdjacentCoversRequest = { preloadCoordinator.prefetchAdjacentCoversAndMetadata() },
        )
    }

    private val dlnaMetadataHealer by lazy {
        DlnaStreamMetadataHealer(
            scope = scope,
            apiService = apiService,
            getAppContext = { appContext },
            getCurrentSong = { _currentSong.value },
            setCurrentSong = { _currentSong.value = it },
            getCurrentLyrics = { _lyrics.value },
            onLyricsUpdated = { _lyrics.value = it },
            onOffsetCalibrated = { _currentLyricOffsetMs.value = it },
            onUpdateMediaMetadata = { updateCurrentMediaMetadata(it) },
            onLoadLyricsForSong = { loadLyricsForSong(it) },
        )
    }

    fun healDlnaStreamMetadata(
        song: Song,
        streamUrl: String,
        hasExplicitMetadata: Boolean,
    ) {
        dlnaMetadataHealer.triggerHeal(song, streamUrl, hasExplicitMetadata)
    }

    private val preloadCoordinator by lazy {
        PlaybackPreloadCoordinator(
            scope = scope,
            apiService = apiService,
            queueManager = queueManager,
            lyricsCoordinator = lyricsCoordinator,
            getContext = { appContext },
            getCurrentSong = { _currentSong.value },
            getPreferredTier = { _preferredTier.value },
            clampCellularTier = { tier, song -> clampCellularTier(tier, song) },
            getPreviousSong = { getPreviousSong() },
            getNextSong = { getNextSong() },
        )
    }

    private val playerEventBridge by lazy {
        PlaybackPlayerEventBridge(
            scope = scope,
            queueManager = queueManager,
            qualityCoordinator = qualityCoordinator,
            lyricsCoordinator = lyricsCoordinator,
            remoteStateHolder = remoteStateHolder,
            audioTrackResolver = audioTrackResolver,
            getPlayer = { exoPlayer },
            getCurrentSong = { _currentSong.value },
            setCurrentSong = { _currentSong.value = it },
            getCurrentTier = { _currentTier.value },
            setCurrentTier = { _currentTier.value = it },
            getCurrentPositionMs = { _currentPositionMs.value },
            getDurationMs = { _durationMs.value },
            setDurationMs = { dur -> _durationMs.value = resolveEffectiveDurationMs(dur) },
            setIsPlaying = { _isPlaying.value = it },
            setIsLoading = { _isLoading.value = it },
            setIsTransitioning = { _isTransitioning.value = it },
            isSwitchingQuality = { _isSwitchingQuality.value },
            setSwitchingQuality = { _isSwitchingQuality.value = it },
            setErrorMessage = { _errorMessage.value = it },
            setCurrentTrackSpec = { _currentTrackSpec.value = it },
            getLyrics = { _lyrics.value },
            getProbedQualityOptions = { probedQualityOptions.value },
            isSilentKeepAlive = { isSilentKeepAlive.value },
            getLastCustomStreamArgs = { lastCustomStreamArgs },
            onFlushActivePlaybackSession = { progressTracker.flushActivePlaybackSession() },
            onSavePlaybackProgress = { pos -> savePlaybackProgress(pos) },
            onSavePlaybackState = { savePlaybackState() },
            onUpdateMediaMetadata = { song -> updateCurrentMediaMetadata(song) },
            onLegacyMetadataSync = { song, lyrics -> legacyMetadataSyncCallback?.invoke(song, lyrics) },
            onResetPlayerPipeline = { resetPlayerPipeline(restoreMediaItem = false) },
            onPlayCustomStream = { song, url, headers, seekMs -> playCustomStream(song, url, headers, seekToMs = seekMs) },
            onPlaySong = { song, tier, seekMs -> playSong(song, forceTier = tier, seekToMs = seekMs) },
            onSwitchTier = { tier, isAutoFallback -> switchTier(tier, isAutoFallback = isAutoFallback) },
            onPlayNext = { playNext() },
            onSongEnded = { handleSongEnded() },
            getRetryJob = { retryJob },
            setRetryJob = { retryJob = it },
        )
    }

    private val playerPipeline: PlaybackExoPlayerPipeline =
        PlaybackExoPlayerPipeline(
            getContext = { appContext },
            usbRouter = usbRouter,
            playerListener = playerEventBridge.listener,
            onPlayerCreated = { newPlayer ->
                progressTracker.start()
                onPlayerInstanceChanged?.invoke(newPlayer)
            },
            onRestoreCurrentPlayback = { seekPos, shouldPlay ->
                restoreCustomOrWebDavPlaybackAfterPipelineReset(seekPos, shouldPlay)
            },
        )

    private val networkMonitor: PlaybackNetworkMonitor =
        PlaybackNetworkMonitor(
            scope = scope,
            onNetworkRecovered = {
                playerEventBridge.onNetworkAvailable()
            },
        )

    private val analyticsReporter =
        PlaybackAnalyticsReporter(
            scope = scope,
            apiService = apiService,
            getContext = { appContext },
            getSourceContext = { queueManager.sourceContext.value },
            getCurrentSong = { _currentSong.value },
            getLoopMode = { queueManager.loopMode.value },
            getPlaySpeed = { exoPlayer?.playbackParameters?.speed ?: 1.0f },
            isListenTogetherActive = { ListenTogetherManager.isInRoom },
            getCurrentQualityTier = { _currentTier.value },
            isTrialActive = { song -> policyCoordinator.isTrialActive(song) },
        )

    private val progressTracker: PlaybackProgressTracker =
        PlaybackProgressTracker(
            scope = scope,
            getPlayer = { exoPlayer },
            isRemoteActive = { remoteStateHolder.isRemoteActive.value },
            getEstimatedRemotePositionMs = { dur -> remoteStateHolder.getEstimatedPositionMs(dur) },
            getCurrentSong = { _currentSong.value },
            getCurrentTier = { _currentTier.value },
            isCurrentTrackFromCache = { _isCurrentTrackFromCache.value },
            isTransitioning = { _isTransitioning.value },
            getDurationMs = { _durationMs.value },
            isSongFavorite = { mid -> isSongFavorite(mid) },
            onPositionUpdated = { pos -> _currentPositionMs.value = pos },
            onDurationUpdated = { dur -> _durationMs.value = resolveEffectiveDurationMs(dur) },
            onBufferedPositionUpdated = { buf -> _bufferedPositionMs.value = maxOf(_bufferedPositionMs.value, buf) },
            onFileCacheFractionUpdated = { frac -> _fileCacheFraction.value = frac },
            onTrackFromCacheConfirmed = { _isCurrentTrackFromCache.value = true },
            onSavePlaybackProgressRequest = { pos -> savePlaybackProgress(pos) },
            onTriggerPrefetchNextSongRequest = { preloadCoordinator.triggerPrefetchNextSong() },
            onSongActivePlaybackQualified = { song -> analyticsReporter.onSongActivePlaybackQualified(song) },
            onContextActivePlaybackQualified = { analyticsReporter.onContextActivePlaybackQualified() },
            onSongPlaybackSessionFinishedWithMeta = { song, playedMs, tier, isPauseFlush ->
                analyticsReporter.onSongPlaybackSessionFinished(song, playedMs, tier, isPauseFlush)
            },
        )

    private fun buildExoPlayer(context: Context): ExoPlayer = playerPipeline.buildExoPlayer(context)

    fun getOrCreatePlayer(context: Context): ExoPlayer {
        init(context)
        return playerPipeline.getOrCreatePlayer(context)
    }

    fun buildMediaMetadata(
        song: Song,
        remoteDeviceName: String? = null,
        lyrics: List<LyricLine> = _lyrics.value,
    ): MediaMetadata = PlaybackMediaItemFactory.buildMediaMetadata(song, remoteDeviceName, lyrics)

    private fun buildMediaItem(
        uri: android.net.Uri,
        song: Song,
        tier: AudioQualityTier? = null,
        lyrics: List<LyricLine> = _lyrics.value,
    ): MediaItem = PlaybackMediaItemFactory.buildMediaItem(uri, song, tier, lyrics)

    fun buildMediaItemForSong(
        song: Song,
        remoteDeviceName: String? = null,
        lyrics: List<LyricLine> = _lyrics.value,
    ): MediaItem = PlaybackMediaItemFactory.buildMediaItemForSong(song, remoteDeviceName, lyrics)

    var legacyMetadataSyncCallback: ((song: Song, lyrics: List<LyricLine>) -> Unit)? = null
    var legacySessionEventCallback: ((event: String, extras: android.os.Bundle) -> Unit)? = null

    fun sendLegacySessionEvent(
        event: String,
        extras: android.os.Bundle,
    ) {
        legacySessionEventCallback?.invoke(event, extras)
    }

    fun updateCurrentMediaMetadata(song: Song) {
        val player = exoPlayer ?: return
        val currentItem = player.currentMediaItem
        if (currentItem != null && currentItem.mediaId == song.songMid && player.currentMediaItemIndex >= 0) {
            val updatedItem = currentItem.buildUpon().setMediaMetadata(buildMediaMetadata(song, lyrics = _lyrics.value)).build()
            player.replaceMediaItem(player.currentMediaItemIndex, updatedItem)
        }
        legacyMetadataSyncCallback?.invoke(song, _lyrics.value)
    }

    @Volatile
    internal var isPlaybackServiceRunning: Boolean = false

    /**
     * 启动后台播放服务。
     *
     * @param context 上下文对象
     * @param foreground 是否以显式前台服务形式启动
     */
    fun startPlaybackService(
        context: Context,
        foreground: Boolean = false,
    ) {
        if (!foreground && isPlaybackServiceRunning) return
        try {
            val intent = Intent(context.applicationContext, PlaybackService::class.java)
            if (foreground) {
                intent.putExtra(PlaybackService.EXTRA_START_FOREGROUND, true)
                androidx.core.content.ContextCompat
                    .startForegroundService(context.applicationContext, intent)
            } else {
                try {
                    context.applicationContext.startService(intent)
                } catch (_: IllegalStateException) {
                    intent.putExtra(PlaybackService.EXTRA_START_FOREGROUND, true)
                    androidx.core.content.ContextCompat
                        .startForegroundService(context.applicationContext, intent)
                }
            }
        } catch (e: Exception) {
            Log.w("MelodistPlayback", "Failed to start PlaybackService: $e")
        }
    }

    private var cachedProfile: PlaybackProfile? = null
    private var deferredEngineInitJob: Job? = null

    /**
     * 初始化播放管理器单例运行环境，绑定缓存配额提供者并恢复历史持久化状态。
     *
     * @param context 应用程序上下文
     * @param deferEngineInit 为 true 时将音频缓存、ExoPlayer 与 PlaybackService 初始化延后至首帧后
     */
    fun init(
        context: Context,
        deferEngineInit: Boolean = false,
    ) {
        val appCtx = context.applicationContext
        if (appContext == null) {
            appContext = appCtx
            val profile = PlaybackProfile.detect(appCtx)
            cachedProfile = profile
            org.melodist.data.AppSettingsManager.mediaCacheSizeProvider = { MediaCacheManager.getCacheSizeBytes() }
            org.melodist.data.AppSettingsManager.mediaQuotaProvider = { MediaCacheManager.activeCacheQuotaBytes }
            org.melodist.data.AppSettingsManager.cachedTrackCountProvider = { MediaCacheManager.getCachedKeyCount() }
            org.melodist.data.AppSettingsManager.mediaCacheClearAction = { MediaCacheManager.clearAllCache() }
            registerDiagnosticSnapshot()
            DownloadManager.cacheExporter = MediaCacheManager
            LyricCacheManager.init(appCtx)
            LocalLyricAutoMatcher.init(appCtx)
            restorePlaybackState()
            startQqListeningStatusObserver()
            if (UserSession.isLoggedIn) {
                syncFavoriteSongsAsync()
            }
            if (!deferEngineInit) {
                MediaCacheManager.init(appCtx, profile)
            } else {
                scheduleDeferredEngineInit(appCtx, profile)
            }
        }
        if (deferEngineInit) {
            return
        }
        ensureEngineReady(appCtx)
    }

    private fun registerDiagnosticSnapshot() {
        org.melodist.data.diag.DiagnosticLogHub.registerSnapshotProvider("PlaybackSnapshot") {
            val song = _currentSong.value
            val trackRef =
                org.melodist.data.diag.DiagnosticSanitizer.summarizeTrackRef(
                    songMid = song?.songMid,
                    isLocal = song?.isLocal == true,
                    isWebDav = song?.isWebDav == true,
                    localFilePath = song?.localFilePath,
                )
            val analytics = playerPipeline.diagnosticAnalyticsListener
            val queueSize = queueManager.playlist.value.size
            val currentIdx = queueManager.currentIndex.value
            val loopModeName = queueManager.loopMode.value.name
            val radioMode = queueManager.isRadioMode.value
            val remoteActive = remoteStateHolder.isRemoteActive.value
            linkedMapOf(
                "track" to trackRef,
                "preferredTier" to _preferredTier.value.name,
                "currentTier" to _currentTier.value.name,
                "isPlaying" to _isPlaying.value.toString(),
                "isLoading" to _isLoading.value.toString(),
                "isTransitioning" to _isTransitioning.value.toString(),
                "isSwitchingQuality" to _isSwitchingQuality.value.toString(),
                "isFromCache" to _isCurrentTrackFromCache.value.toString(),
                "positionMs" to _currentPositionMs.value.toString(),
                "bufferedPositionMs" to _bufferedPositionMs.value.toString(),
                "durationMs" to _durationMs.value.toString(),
                "queueSize" to queueSize.toString(),
                "currentIndex" to currentIdx.toString(),
                "loopMode" to loopModeName,
                "isRadioMode" to radioMode.toString(),
                "isRemoteActive" to remoteActive.toString(),
                "usbStreaming" to _usbBitPerfectStatus.value.isStreaming.toString(),
                "lastDecoder" to analytics.lastAudioDecoderName.ifBlank { "none" },
                "lastAudioFormat" to analytics.lastAudioFormatSummary.ifBlank { "none" },
                "dolbySupported" to DeviceAudioCapability.isDolbySupported().toString(),
                "dtsSupported" to DeviceAudioCapability.isDtsSupported().toString(),
                "flacSupported" to DeviceAudioCapability.isTierSupported(AudioQualityTier.SQ).toString(),
            )
        }
    }

    private fun scheduleDeferredEngineInit(
        appCtx: Context,
        profile: PlaybackProfile,
    ) {
        if (deferredEngineInitJob?.isActive == true) return
        deferredEngineInitJob =
            scope.launch {
                delay(450L)
                withContext(Dispatchers.IO) {
                    MediaCacheManager.init(appCtx, profile)
                }
                withContext(Dispatchers.Main.immediate) {
                    ensureEngineReady(appCtx)
                }
                delay(1200L)
                org.melodist.data.AppSettingsManager
                    .refreshCacheUsage(appCtx)
            }
    }

    private fun ensureEngineReady(context: Context? = appContext) {
        val appCtx = context?.applicationContext ?: appContext ?: return
        val profile = cachedProfile ?: PlaybackProfile.detect(appCtx).also { cachedProfile = it }
        MediaCacheManager.init(appCtx, profile)
        usbRouter.register(appCtx)
        networkMonitor.register(appCtx)
        org.melodist.data.AppSettingsManager.onUsbBitPerfectChangedListener = { enabled ->
            val prevJob = usbPipelineToggleJob
            usbPipelineToggleJob =
                scope.launch {
                    prevJob?.join()
                    if (org.melodist.data.AppSettingsManager.settings.value.enableUsbBitPerfect != enabled) {
                        return@launch
                    }
                    val usbAudio =
                        org.melodist.playback.usb.UsbAudioDevice
                            .getInstance(appCtx)
                    if (!enabled) {
                        if (usbAudio.isOpened) {
                            resetPlayerPipelineWithDeviceCleanup(usbAudio)
                            updateUsbBitPerfectStatus(isConnected = false, isStreaming = false)
                        } else if (playerPipeline.hasUsbAudioSink) {
                            resetPlayerPipeline()
                        }
                    } else if (usbAudio.findUsbAudioDevice() != null && !playerPipeline.hasUsbAudioSink) {
                        resetPlayerPipeline()
                    }
                }
        }
        if (exoPlayer == null && !playerPipeline.isResetting) {
            playerPipeline.getOrCreatePlayer(appCtx)
            _isPlaying.value = false
            progressTracker.start()
        } else if (exoPlayer != null) {
            updateUsbExclusiveRouting()
        }
        startLoudnessObserver()
        startAudioFocusObserver()
        startPlaybackService(appCtx)
    }

    private var usbPipelineToggleJob: Job? = null
    private var loudnessObserverJob: Job? = null
    private var audioFocusObserverJob: Job? = null

    private fun startAudioFocusObserver() {
        if (audioFocusObserverJob?.isActive == true) return
        audioFocusObserverJob =
            scope.launch {
                combine(
                    org.melodist.data.AppSettingsManager.settings,
                    _usbBitPerfectStatus,
                ) { settings, usbStatus ->
                    val isUsbTakenOver =
                        usbStatus.isConnected ||
                            usbStatus.isStreaming ||
                            appContext?.let {
                                org.melodist.playback.usb.UsbAudioDevice
                                    .getInstance(it)
                                    .isOpened
                            } == true
                    !settings.allowSimultaneousPlayback || isUsbTakenOver
                }.distinctUntilChanged()
                    .collect { handleAudioFocus ->
                        exoPlayer?.setAudioAttributes(
                            PlaybackEngineFactory.defaultAudioAttributes,
                            handleAudioFocus,
                        )
                    }
            }
    }

    private fun startLoudnessObserver() {
        if (loudnessObserverJob?.isActive == true) return
        loudnessObserverJob =
            scope.launch {
                combine(
                    _currentSong,
                    _currentTier,
                    org.melodist.data.AppSettingsManager.settings,
                    _usbBitPerfectStatus,
                ) { song, tier, settings, usbStatus ->
                    val enabled =
                        isLoudnessNormalizationActive(
                            enabledInSettings = settings.enableLoudnessNormalization,
                            isUsbStreaming = usbStatus.isStreaming,
                            tier = tier,
                        )
                    song?.loudness to enabled
                }.distinctUntilChanged()
                    .collect { (loudness, enabled) ->
                        PlaybackEngineFactory.loudnessProcessor.updateGain(loudness, enabled)
                    }
            }
    }

    private fun updateLoudnessGain(song: Song?) {
        val enabled = isLoudnessNormalizationActive()
        PlaybackEngineFactory.loudnessProcessor.updateGain(song?.loudness, enabled)
    }

    private fun isLoudnessNormalizationActive(
        enabledInSettings: Boolean = org.melodist.data.AppSettingsManager.settings.value.enableLoudnessNormalization,
        isUsbStreaming: Boolean = _usbBitPerfectStatus.value.isStreaming,
        tier: AudioQualityTier = _currentTier.value,
    ): Boolean = enabledInSettings && !isUsbStreaming && !tier.isSpatialEncoded

    fun resetPlayerPipeline(restoreMediaItem: Boolean = true) = playerPipeline.resetPlayerPipeline(restoreMediaItem)

    suspend fun resetPlayerPipelineWithDeviceCleanup(usbAudioDevice: org.melodist.playback.usb.UsbAudioDevice) =
        playerPipeline.resetPlayerPipelineWithDeviceCleanup(usbAudioDevice)

    fun reloadAudioPipeline(forcePause: Boolean = false) = playerPipeline.reloadAudioPipeline(forcePause)

    internal fun onUsbBitPerfectStreamEstablished(deviceId: Int) = playerPipeline.markUsbSinkActive(deviceId)

    fun updateUsbExclusiveRouting() = playerPipeline.updateUsbExclusiveRouting()

    /**
     * 将当前播放队列、曲目索引与循环模式持久化保存至本地存储。
     */
    fun savePlaybackState() {
        val ctx = appContext ?: return
        val currentSong = _currentSong.value
        val playlist = queueManager.playlist.value
        val favoriteSongMids = favoriteController.favoriteSongMids.value
        val currentIndex = queueManager.currentIndex.value
        val currentPositionMs = _currentPositionMs.value
        val durationMs = _durationMs.value
        val preferredTier = _preferredTier.value
        val loopMode = queueManager.loopMode.value
        val shuffledIndices = queueManager.shuffleQueue.serialize()
        val shuffledPointer = queueManager.shuffleQueue.pointer
        val isRadioMode = queueManager.isRadioMode.value
        statePersistenceScope.launch {
            PlaybackStateStore.savePlaybackState(
                context = ctx,
                currentSong = currentSong,
                playlist = playlist,
                favoriteSongMids = favoriteSongMids,
                currentIndex = currentIndex,
                currentPositionMs = currentPositionMs,
                durationMs = durationMs,
                preferredTier = preferredTier,
                loopMode = loopMode,
                shuffledIndices = shuffledIndices,
                shuffledPointer = shuffledPointer,
                isRadioMode = isRadioMode,
            )
        }
    }

    fun savePlaybackProgress(posMs: Long = _currentPositionMs.value) {
        PlaybackStateStore.savePlaybackProgress(appContext, posMs)
    }

    private fun restorePlaybackState() {
        val restored = PlaybackStateStore.restorePlaybackState(appContext)
        restored.preferredTier?.let { _preferredTier.value = it }
        favoriteController.restoreFavorites(restored.favoriteSongMids)
        queueManager.restoreState(
            playlist = restored.playlist,
            currentIndex = restored.currentIndex,
            loopMode = restored.loopMode,
            isRadioMode = restored.isRadioMode,
            shuffledIndices = restored.shuffledIndices,
            shuffledPointer = restored.shuffledPointer,
        )
        if (restored.currentSong != null) {
            _currentSong.value = restored.currentSong
            _currentTier.value = restored.currentSong.currentTier
            val cached = LyricCacheManager.getMemoryCachedLyrics(restored.currentSong.songMid).orEmpty()
            _lyrics.value = cached
            loadLyricsForSong(restored.currentSong)
        }
        _currentPositionMs.value = restored.currentPositionMs
        _durationMs.value = restored.durationMs
    }

    fun setFavoriteSongMids(mids: Set<String>) = favoriteController.setFavoriteSongMids(mids)

    fun addFavoriteSongMids(mids: Collection<String>) = favoriteController.addFavoriteSongMids(mids)

    fun syncFavoriteSongsAsync(forceRefresh: Boolean = false) = favoriteController.syncFavoriteSongsAsync(forceRefresh)

    fun isSongFavoriteSupported(song: Song?): Boolean = favoriteController.isSongFavoriteSupported(song)

    fun isSongFavorite(songMid: String?): Boolean = favoriteController.isSongFavorite(songMid)

    fun setSongFavoriteState(
        songMid: String,
        isFav: Boolean,
    ) = favoriteController.setSongFavoriteState(songMid, isFav, _currentSong.value)

    /**
     * 切换指定歌曲的收藏（红心）状态。
     *
     * @param song 目标歌曲实体
     */
    fun toggleSongFavorite(song: Song) = favoriteController.toggleSongFavorite(song, appContext)

    /**
     * 切换当前正在播放歌曲的收藏（红心）状态。
     */
    fun toggleCurrentSongFavorite() {
        val song = _currentSong.value ?: return
        toggleSongFavorite(song)
    }

    /**
     * 设置并替换当前播放队列，从指定索引开始起播（受“一起听”房间权限校验约束）。
     *
     * @param songs 队列歌曲列表
     * @param startIndex 起始播放索引，默认 `0`
     * @param isRadio 是否为电台/无限推荐模式
     * @param initialSeekToMs 首曲起播位置（毫秒），默认 `0L`
     * @param startMuted 是否静音起播
     * @param forceTier 强制使用的音质级别（可选）
     * @param paginationSource 分页加载数据源（可选）
     * @param queueTag 队列业务标识标签（可选）
     * @param sourceContext 音源上下文（可选）
     */
    fun setPlaylist(
        songs: List<Song>,
        startIndex: Int = 0,
        isRadio: Boolean = false,
        initialSeekToMs: Long = 0L,
        startMuted: Boolean = false,
        forceTier: AudioQualityTier? = null,
        paginationSource: QueuePaginationSource? = null,
        queueTag: String? = null,
        sourceContext: PlaybackSourceContext? = null,
    ) {
        val targetSong = songs.getOrNull(startIndex) ?: songs.firstOrNull()
        if (targetSong != null) {
            val isLocalOrWebDav = isLocalOrWebDavSong(targetSong)
            if (ListenTogetherManager.isInRoom && isLocalOrWebDav) {
                notifyUser("请退出一起听后再播放哦")
                return
            }
            if (!isLocalOrWebDav && targetSong.isVip && isVipPlaybackRestricted() && !ListenTogetherManager.isSyncingRemote) {
                if (!checkListenTogetherTrialClick(targetSong)) {
                    return
                }
            }
        }
        analyticsReporter.resetContextReportedState()
        setMuted(startMuted)
        queueManager.setPlaylist(
            songs = songs,
            startIndex = startIndex,
            isRadio = isRadio,
            initialSeekToMs = initialSeekToMs,
            forceTier = forceTier,
            paginationSource = paginationSource,
            queueTag = queueTag,
            sourceContext = sourceContext,
        )
    }

    fun setPaginationSource(source: QueuePaginationSource?) = queueManager.setPaginationSource(source)

    suspend fun loadMoreForQueue(): Boolean = queueManager.loadMoreForQueue()

    /**
     * 向当前播放队列末尾追加歌曲列表。
     *
     * @param newSongs 待追加的歌曲列表
     * @param targetTag 仅当当前队列标签匹配时才追加（可选）
     */
    fun appendPlaylist(
        newSongs: List<Song>,
        targetTag: String? = null,
    ) {
        if (ListenTogetherManager.isInRoom) {
            val filtered = newSongs.filterNot { isLocalOrWebDavSong(it) }
            if (filtered.isEmpty() && newSongs.isNotEmpty()) {
                notifyUser("请退出一起听后再播放哦")
                return
            }
            queueManager.appendPlaylist(filtered, targetTag)
            return
        }
        queueManager.appendPlaylist(newSongs, targetTag)
    }

    /**
     * 将指定歌曲插入到当前播放队列的“下一首”位置。
     *
     * @param song 目标歌曲实体
     */
    fun insertNextPlay(song: Song) {
        if (ListenTogetherManager.isInRoom && isLocalOrWebDavSong(song)) {
            notifyUser("请退出一起听后再播放哦")
            return
        }
        queueManager.insertNextPlay(song)
    }

    /**
     * 将指定歌曲插入队列并立即开始播放。
     *
     * @param song 目标歌曲实体
     * @param seekToMs 起播位置（毫秒），默认 `0L`
     */
    fun insertAndPlay(
        song: Song,
        seekToMs: Long = 0L,
    ) {
        val isLocalOrWebDav = isLocalOrWebDavSong(song)
        if (ListenTogetherManager.isInRoom && isLocalOrWebDav) {
            notifyUser("请退出一起听后再播放哦")
            return
        }
        if (!isLocalOrWebDav && song.isVip && isVipPlaybackRestricted() && !ListenTogetherManager.isSyncingRemote) {
            if (!checkListenTogetherTrialClick(song)) {
                return
            }
        }
        queueManager.insertAndPlay(song, seekToMs)
    }

    /**
     * 从当前播放队列中移除指定索引的歌曲。
     *
     * @param index 目标队列索引
     */
    fun removeFromPlaylist(index: Int) = queueManager.removeFromPlaylist(index)

    /**
     * 从当前播放队列中批量移除指定歌曲列表。
     *
     * @param songs 待移除的歌曲列表
     */
    fun removeFromPlaylist(songs: List<Song>) = queueManager.removeFromPlaylist(songs, _currentSong.value?.songMid)

    val isSimilarRecommendActive: StateFlow<Boolean> = queueManager.isSimilarRecommendActive
    private val _showQueueSheetFlow = MutableStateFlow(false)
    val showQueueSheetFlow: StateFlow<Boolean> = _showQueueSheetFlow.asStateFlow()

    fun requestOpenQueueSheet() {
        _showQueueSheetFlow.value = true
    }

    fun consumeOpenQueueSheet() {
        _showQueueSheetFlow.value = false
    }

    /**
     * 以指定歌曲为种子激活相似歌曲推荐队列并开始播放。
     *
     * @param anchorSong 作为相似推荐基准的种子歌曲实体
     * @param openQueue 激活后是否触发打开播放队列抽屉面板
     * @return 推荐列表拉取成功并完成激活返回 true，推荐结果为空返回 false
     */
    suspend fun activateSimilarRecommend(
        anchorSong: Song,
        openQueue: Boolean = true,
    ): Boolean {
        val currentPlaying = _currentSong.value
        val result = queueManager.activateSimilarRecommend(anchorSong)
        if (result.isNotEmpty()) {
            if (currentPlaying?.songMid != anchorSong.songMid) {
                playSong(anchorSong)
            }
            if (openQueue) {
                requestOpenQueueSheet()
            }
            return true
        }
        return false
    }

    fun restorePlaylistFromSimilar(): Boolean = queueManager.restorePlaylistFromSimilar()

    /**
     * 清空当前播放队列并重置统计上下文状态。
     */
    fun clearPlaylist() {
        analyticsReporter.resetContextReportedState()
        queueManager.clearPlaylist()
    }

    private data class PendingTrackEviction(
        val songMid: String,
        val playedMs: Long,
        val durationMs: Long,
        val tier: AudioQualityTier?,
    )

    private var pendingTrackEviction: PendingTrackEviction? = null
    private var userPausedDuringTransition: Boolean = false
    private var userPausedDuringQualitySwitch: Boolean = false
    private var suppressWebDavPostHealSongMid: String? = null

    private fun restoreCustomOrWebDavPlaybackAfterPipelineReset(
        seekToMs: Long,
        playWhenReady: Boolean,
    ): Boolean {
        val current = _currentSong.value ?: return false
        val custom = lastCustomStreamArgs
        if (custom != null && custom.first.songMid == current.songMid) {
            playCustomStream(custom.first, custom.second, custom.third, seekToMs = seekToMs, playWhenReady = playWhenReady)
            return true
        }
        if (current.isWebDav || current.songMid.startsWith("webdav_")) {
            suppressWebDavPostHealSongMid = current.songMid
            playSong(current, forceTier = _currentTier.value, seekToMs = seekToMs)
            if (!playWhenReady) {
                userPausedDuringTransition = true
                _isPlaying.value = false
            }
            return true
        }
        return false
    }

    private fun flushPendingTrackEviction() {
        val pending = pendingTrackEviction ?: return
        pendingTrackEviction = null
        MediaCacheManager.handleTrackSwitchEviction(
            pending.songMid,
            pending.playedMs,
            pending.durationMs,
            pending.tier,
        )
    }

    private fun resolveValidatedCoverUrl(song: Song): String {
        val coverFile =
            if (song.coverUrl.startsWith("file://")) {
                java.io.File(song.coverUrl.removePrefix("file://").substringBefore('?'))
            } else {
                null
            }
        val isCoverInvalid = coverFile != null && (!coverFile.exists() || coverFile.length() == 0L)
        if (song.coverUrl.isBlank() || isCoverInvalid) {
            if (song.songMid.startsWith("webdav_")) {
                val server =
                    org.melodist.data.WebDavManager
                        .getActiveServer()
                val relativeHref = song.mediaMid.ifBlank { song.localFilePath ?: "" }
                return if (server != null && relativeHref.isNotBlank()) {
                    org.melodist.data.WebDavManager
                        .getSongCoverPath(server.id, relativeHref)
                        .orEmpty()
                } else {
                    ""
                }
            }
            if (isCoverInvalid) {
                return ""
            }
        }
        return song.coverUrl
    }

    /**
     * 起播指定歌曲，支持从指定断点续播、本地/WebDAV/在线多源加载以及音质级联降级。
     *
     * @param song 目标曲目实体
     * @param forceTier 强制指定的音质级别；为 null 时采用用户全局首选音质偏好
     * @param seekToMs 起播起始跳转时间戳（毫秒），默认 0L
     * @param isQueueAdvance 是否由队列自动切歌触发
     */
    fun playSong(
        song: Song,
        forceTier: AudioQualityTier? = null,
        seekToMs: Long = 0L,
        isQueueAdvance: Boolean = false,
    ) {
        ensureEngineReady()
        val isLocalOrWebDav = isLocalOrWebDavSong(song)
        if (ListenTogetherManager.isInRoom && isLocalOrWebDav) {
            notifyUser("请退出一起听后再播放哦")
            return
        }
        val isSyncing = ListenTogetherManager.isSyncingRemote

        if (!isLocalOrWebDav && song.isVip && isVipPlaybackRestricted()) {
            if (!isSyncing && !isQueueAdvance) {
                if (!checkListenTogetherTrialClick(song)) {
                    return
                }
            }
            checkAndNotifyListenTogetherTrial(song)
        } else {
            lastNotifiedTrialSongMid = null
        }

        stopSilentKeepAlive()
        exoPlayer?.repeatMode = Player.REPEAT_MODE_OFF
        lastCustomStreamArgs = null
        val suppressWebDavHeal = suppressWebDavPostHealSongMid == song.songMid
        suppressWebDavPostHealSongMid = null
        val prevSong = _currentSong.value
        val prevPos = _currentPositionMs.value
        val prevDur = _durationMs.value
        val prevTier = _currentTier.value
        val isSongSwitching = (prevSong == null || prevSong.songMid != song.songMid)
        if (isSongSwitching) {
            flushPendingTrackEviction()
            if (prevSong != null && prevSong.songMid.isNotBlank()) {
                pendingTrackEviction = PendingTrackEviction(prevSong.songMid, prevPos, prevDur, prevTier)
            }
            _lyrics.value = emptyList()
            _isLoading.value = true
            _currentPositionMs.value = seekToMs
            _bufferedPositionMs.value = seekToMs
        }
        MediaCacheManager.onNewSongStarted()
        if (isSongSwitching) {
            playerEventBridge.resetCurrentSongRetries()
            preloadCoordinator.onSongChanged(song.songMid)
        }
        playJob?.cancel()
        retryJob?.cancel()
        switchQualityJob?.cancel()
        _isSwitchingQuality.value = false
        userPausedDuringTransition = false
        userPausedDuringQualitySwitch = false
        exoPlayer?.let { player ->
            try {
                player.volume = 0f
                player.pause()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }

        val effectiveSong = song

        org.melodist.data.diag.DiagnosticLogHub.record(
            category = "PLAYBACK",
            event = "PLAY_SONG",
            detail =
                "track=${
                    org.melodist.data.diag.DiagnosticSanitizer.summarizeTrackRef(
                        songMid = effectiveSong.songMid,
                        isLocal = effectiveSong.isLocal,
                        isWebDav = effectiveSong.isWebDav,
                        localFilePath = effectiveSong.localFilePath,
                    )
                } tier=${(forceTier ?: _preferredTier.value).name} seekMs=$seekToMs queueSize=${queueManager.playlist.value.size}",
        )

        _currentSong.value = effectiveSong
        _currentPositionMs.value = seekToMs
        _bufferedPositionMs.value = seekToMs
        val resolvedDurationMs =
            if (policyCoordinator.isTrialActive(effectiveSong)) {
                policyCoordinator.resolvePolicyDurationMs(effectiveSong) ?: 0L
            } else {
                policyCoordinator.resolveDurationMs(effectiveSong)
            }
        _durationMs.value =
            if (!isSongSwitching && resolvedDurationMs <= 0L && prevDur > 0L) {
                prevDur
            } else {
                resolvedDurationMs
            }

        loadLyricsForSong(effectiveSong)
        prefetchAdjacentCoversAndMetadata()

        if (playbackInterceptor?.onInterceptPlaySong(effectiveSong, forceTier, seekToMs) == true) {
            exoPlayer?.stop()
            exoPlayer?.clearMediaItems()
            flushPendingTrackEviction()
            _currentTier.value = forceTier ?: _preferredTier.value
            _isPlaying.value = true
            _isLoading.value = false
            _isTransitioning.value = false
            savePlaybackState()
            loadLyricsForSong(effectiveSong)
            appContext?.let { startPlaybackService(it) }
            return
        }

        playbackEventListeners.forEach { it.onSongPlay(effectiveSong) }
        _isTransitioning.value = true
        appContext?.let { startPlaybackService(it) }

        val rawTargetTier = forceTier ?: _preferredTier.value
        val cellularTier = clampCellularTier(rawTargetTier, effectiveSong)
        val targetTierInit = PlaybackSourceResolver.clampCodecSupportedTier(cellularTier, effectiveSong)
        val completedDownloadTier =
            org.melodist.data.download.DownloadManager
                .getCompletedDownloadTierInMemory(effectiveSong.songMid)
        val shouldBypassCache = policyCoordinator.shouldBypassCache(effectiveSong)
        val initialCachedTier =
            if (shouldBypassCache) {
                null
            } else {
                completedDownloadTier
                    ?: MediaCacheManager.findMemoryCachedHigherOrEqualStereoTier(effectiveSong.songMid, targetTierInit)
                    ?: if (MediaCacheManager.getCachedSongTier(effectiveSong.songMid) == targetTierInit) targetTierInit else null
            }
        val isDirectCachedInit =
            !shouldBypassCache &&
                (
                    initialCachedTier != null ||
                        effectiveSong.isLocal ||
                        effectiveSong.songMid.startsWith("local_") ||
                        !effectiveSong.localFilePath.isNullOrBlank()
                )
        _isCurrentTrackFromCache.value = isDirectCachedInit
        _fileCacheFraction.value = if (isDirectCachedInit) 1f else 0f
        val policyTier = policyCoordinator.resolveInitialTier(effectiveSong, targetTierInit)
        if (!remoteStateHolder.isRemoteActive.value) {
            (policyTier ?: initialCachedTier)?.let { _currentTier.value = it }
        }

        statePersistenceScope.launch {
            org.melodist.data.RecentPlaybackManager
                .recordSong(effectiveSong)
        }
        _currentTrackSpec.value = null

        val list = queueManager.playlist.value
        val foundIndex = list.indexOfFirst { it.songMid == song.songMid }
        if (foundIndex != -1) {
            val isManualSelect =
                !isQueueAdvance &&
                    !ListenTogetherManager.isSyncingRemote &&
                    !(prevSong?.songMid == song.songMid && seekToMs > 0L)
            queueManager.setCurrentIndex(foundIndex, reshuffle = isManualSelect)
        }
        queueManager.checkPrefetchRadioSongs()

        _isLoading.value = true
        _errorMessage.value = null
        _currentPositionMs.value = seekToMs

        appContext?.let { ctx ->
            CoverMemoryManager.trimMemoryWindow(
                context = ctx,
                prevSong = getPreviousSong(),
                currSong = song,
                nextSong = getNextSong(),
            )
        }

        qualityCoordinator.resetForSong(song)
        if (!PlaybackSourceResolver.isPureLocalOrWebDav(song)) {
            if (policyCoordinator.isQualityProbeAllowed(song) && !remoteStateHolder.isRemoteActive.value) {
                probeHealer.launchProbeJob(song, delayMs = 3000L)
            }
            probeHealer.launchCoverHealJob(song)
        }

        playJob =
            scope.launch {
                val player = exoPlayer ?: return@launch
                val ctx = appContext ?: return@launch
                val rawTargetTier = forceTier ?: _preferredTier.value
                val cellularTier = clampCellularTier(rawTargetTier, song)
                val clampedTier = PlaybackSourceResolver.clampCodecSupportedTier(cellularTier, song)
                val policyTier = policyCoordinator.resolveInitialTier(song, clampedTier)
                val resolvedTargetTier = PlaybackSourceResolver.clampCodecSupportedTier(policyTier ?: clampedTier, song)
                val isForceTrial = policyCoordinator.isForceTrial(song)
                val bypassPrefetch = policyCoordinator.shouldBypassPrefetch(song)

                val resolveTargetDeferred =
                    async(Dispatchers.IO) {
                        val sanitizedCoverUrl = resolveValidatedCoverUrl(song)
                        val resolvedSong =
                            if (sanitizedCoverUrl != song.coverUrl) {
                                song.copy(coverUrl = sanitizedCoverUrl)
                            } else {
                                song
                            }
                        resolvedSong to
                            PlaybackMediaLoader.resolveTarget(
                                context = ctx,
                                song = resolvedSong,
                                targetTier = resolvedTargetTier,
                                apiService = apiService,
                                isSongFavorite = { isSongFavorite(it) },
                                metadataBuilder = { buildMediaMetadata(it) },
                                prefetchedUrlInfo = if (forceTier == null && !bypassPrefetch) preloadCoordinator.prefetchedUrlInfo else null,
                                forceTrial = isForceTrial,
                            )
                    }

                val (resolvedSong, target) = resolveTargetDeferred.await()
                if (resolvedSong.coverUrl != song.coverUrl && _currentSong.value?.songMid == song.songMid) {
                    _currentSong.value = _currentSong.value?.copy(coverUrl = resolvedSong.coverUrl)
                }
                updateLoudnessGain(resolvedSong)

                PlaybackPlayerBinder.bindAndPlay(
                    player = player,
                    target = target,
                    seekToMs = seekToMs,
                    isMuted = _isMuted.value,
                    targetVolume = targetVolume,
                    playWhenReady = !userPausedDuringTransition,
                    onPlaybackStarted = { actualTier, isCache, fraction ->
                        val shouldPauseAfterBind = userPausedDuringTransition
                        userPausedDuringTransition = false
                        MediaCacheManager.activePlaybackCacheKey =
                            if (PlaybackSourceResolver.isPureLocalOrWebDav(song)) {
                                null
                            } else {
                                MediaCacheManager.getCacheKey(song.songMid, actualTier)
                            }
                        flushPendingTrackEviction()
                        if (!remoteStateHolder.isRemoteActive.value) {
                            _currentTier.value = actualTier
                            if (shouldPauseAfterBind) {
                                _isPlaying.value = false
                            }
                        }
                        _isCurrentTrackFromCache.value = isCache
                        _fileCacheFraction.value = fraction
                        _isTransitioning.value = false
                        savePlaybackState()
                        loadLyricsForSong(song)
                        if (preloadCoordinator.prefetchedUrlInfo?.first == song.songMid) {
                            preloadCoordinator.clearPrefetchedUrlInfo()
                        }
                    },
                    onWebDavPostAction = {
                        if (!suppressWebDavHeal) {
                            probeHealer.triggerWebDavMetadataAndCoverHeal(song)
                        }
                    },
                    onLocalFilePostAction = {
                        launch(Dispatchers.IO) {
                            try {
                                val rawCover =
                                    org.melodist.data.LocalMusicManager
                                        .ensureRawCover(song)
                                if (!rawCover.isNullOrBlank() && _currentSong.value?.songId == song.songId) {
                                    withContext(Dispatchers.Main) {
                                        val current = _currentSong.value
                                        if (current != null && current.songId == song.songId && current.rawCoverUrl != rawCover) {
                                            val updated =
                                                current.copy(
                                                    rawCoverUrl = rawCover,
                                                    coverUrl = if (current.coverUrl.isBlank()) rawCover else current.coverUrl,
                                                )
                                            _currentSong.value = updated
                                            queueManager.updateSongInPlaylist(updated)
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w("MelodistPlayback", "Failed to update song details with raw cover", e)
                            }
                        }
                    },
                    onFailure = { msg, retry, isNetworkError ->
                        try {
                            player.stop()
                            player.clearMediaItems()
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                        }
                        flushPendingTrackEviction()
                        if (isNetworkError) {
                            playerEventBridge.handleNetworkPlaybackFailure(msg)
                        } else {
                            handlePlaybackFailure(msg, retry)
                        }
                    },
                )
            }
    }

    /**
     * 反转当前回放状态（正在播放则暂停，已暂停则恢复播放）。
     */
    fun togglePlayPause() {
        if (playbackInterceptor?.onInterceptTogglePlayPause() == true) return
        ensureEngineReady()
        val player = exoPlayer ?: return
        val currSong = _currentSong.value

        if (_isTransitioning.value && playJob?.isActive == true) {
            if (userPausedDuringTransition) {
                play()
            } else {
                pause()
            }
            return
        }

        if (player.currentMediaItem == null && currSong != null) {
            playSong(currSong, seekToMs = _currentPositionMs.value)
            return
        }

        if (player.isPlaying) {
            pause()
        } else {
            play()
        }
    }

    /**
     * 暂停当前音频回放并同步状态。
     */
    fun pause() {
        if (playbackInterceptor?.onInterceptPause() == true) return
        if (_isTransitioning.value) {
            userPausedDuringTransition = true
            _isPlaying.value = false
        }
        if (_isSwitchingQuality.value) {
            userPausedDuringQualitySwitch = true
        }
        playerEventBridge.clearNetworkRecoveryState(preserveBufferingStall = true)
        val player = exoPlayer ?: return
        org.melodist.data.diag.DiagnosticLogHub.record(
            category = "PLAYBACK",
            event = "PAUSE",
            detail = "pos=${player.currentPosition} state=${player.playbackState}",
        )
        player.pause()
        progressTracker.flushActivePlaybackSession(isPauseFlush = true)
        savePlaybackProgress(player.currentPosition.coerceAtLeast(0L))
        playbackEventListeners.forEach { it.onPause() }
    }

    /**
     * 结算并触发当前正在追踪的曲目播放有效时长上报。
     */
    fun flushActivePlaybackSession() {
        progressTracker.flushActivePlaybackSession()
    }

    /**
     * 恢复或启动当前音频回放。
     */
    fun play() {
        retryJob?.cancel()
        userPausedDuringTransition = false
        userPausedDuringQualitySwitch = false
        if (playbackInterceptor?.onInterceptResume() == true) return
        ensureEngineReady()
        val currSong = _currentSong.value
        if (currSong != null && ListenTogetherManager.isInRoom && isLocalOrWebDavSong(currSong)) {
            notifyUser("请退出一起听后再播放哦")
            return
        }
        val player = exoPlayer ?: return
        org.melodist.data.diag.DiagnosticLogHub.record(
            category = "PLAYBACK",
            event = "PLAY",
            detail = "isPlaying=${player.isPlaying} state=${player.playbackState} pos=${player.currentPosition}",
        )
        if (!player.isPlaying) {
            if (playJob?.isActive == true) {
                if (!_isTransitioning.value) {
                    player.playWhenReady = true
                }
                appContext?.let { startPlaybackService(it) }
            } else if (player.playbackState == androidx.media3.common.Player.STATE_IDLE && currSong != null) {
                playSong(currSong, seekToMs = _currentPositionMs.value)
            } else if (player.currentMediaItem == null && currSong != null) {
                playSong(currSong, seekToMs = _currentPositionMs.value)
            } else if (playerEventBridge.shouldReconnectOnManualPlay() && currSong != null) {
                playerEventBridge.clearNetworkRecoveryState()
                val resumePos = maxOf(_currentPositionMs.value, player.currentPosition.coerceAtLeast(0L))
                val custom = lastCustomStreamArgs
                if (custom != null && custom.first.songMid == currSong.songMid) {
                    playCustomStream(custom.first, custom.second, custom.third, seekToMs = resumePos)
                } else {
                    playSong(currSong, forceTier = _currentTier.value, seekToMs = resumePos)
                }
            } else {
                player.volume = if (_isMuted.value) 0f else targetVolume
                player.play()
                appContext?.let { startPlaybackService(it) }
            }
        }
        playbackEventListeners.forEach { it.onPlay() }
    }

    private var targetVolume = 1f

    /**
     * 设置播放器音量大小。
     *
     * @param volume 音量比例（0.0f ~ 1.0f）
     */
    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        targetVolume = clamped
        exoPlayer?.volume = if (_isMuted.value) 0f else clamped
    }

    /**
     * 播放自定义直链音频流。
     *
     * @param song 曲目元数据对象
     * @param streamUrl 音频媒体资源 URL
     * @param headers 自定义 HTTP 请求头映射
     * @param seekToMs 起播跳转位置（毫秒）
     */
    fun playCustomStream(
        song: Song,
        streamUrl: String,
        headers: Map<String, String> = emptyMap(),
        seekToMs: Long = 0L,
        playWhenReady: Boolean = true,
    ) {
        if (ListenTogetherManager.isInRoom && isLocalOrWebDavSong(song)) {
            notifyUser("请退出一起听后再播放哦")
            return
        }
        ensureEngineReady()
        lastCustomStreamArgs = Triple(song, streamUrl, headers)
        flushPendingTrackEviction()
        MediaCacheManager.activePlaybackCacheKey = null
        userPausedDuringTransition = false
        userPausedDuringQualitySwitch = false
        stopSilentKeepAlive()
        exoPlayer?.repeatMode = Player.REPEAT_MODE_OFF
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        MediaCacheManager.onNewSongStarted()
        if (_currentSong.value?.songMid != song.songMid) {
            playerEventBridge.resetCurrentSongRetries()
        }
        playerEventBridge.resetConsecutiveErrors()
        playJob?.cancel()
        retryJob?.cancel()
        switchQualityJob?.cancel()
        _isSwitchingQuality.value = false

        _currentSong.value = song
        _isTransitioning.value = true
        appContext?.let { startPlaybackService(it) }
        updateCurrentMediaMetadata(song)
        org.melodist.data.RecentPlaybackManager
            .recordSong(song)
        _currentTrackSpec.value = null

        val list = queueManager.playlist.value
        val foundIndex = list.indexOfFirst { it.songMid == song.songMid }
        if (foundIndex != -1) {
            queueManager.setCurrentIndex(foundIndex)
        }

        _isLoading.value = true
        _errorMessage.value = null
        _lyrics.value = emptyList()
        _currentPositionMs.value = seekToMs
        if (song.isWebDav || song.songMid.startsWith("webdav_")) {
            prefetchAdjacentWebDavCovers()
        }

        val player = exoPlayer ?: return
        val baseHttpFactory =
            DefaultHttpDataSource
                .Factory()
                .setUserAgent("MelodistTV/1.0 ConnectStream")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(PlaybackEngineFactory.STREAM_CONNECT_TIMEOUT_MS)
                .setReadTimeoutMs(PlaybackEngineFactory.STREAM_READ_TIMEOUT_MS)
        if (headers.isNotEmpty()) {
            baseHttpFactory.setDefaultRequestProperties(headers)
        }
        val ctx = appContext ?: return
        val dataSourceFactory = DefaultDataSource.Factory(ctx, baseHttpFactory)
        val mediaSource =
            ProgressiveMediaSource
                .Factory(dataSourceFactory, PlaybackEngineFactory.createExtractorsFactory())
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(PlaybackEngineFactory.STREAM_MIN_LOADABLE_RETRY_COUNT))
                .createMediaSource(buildMediaItem(android.net.Uri.parse(streamUrl), song))

        if (seekToMs > 0L) {
            player.setMediaSource(mediaSource, seekToMs)
        } else {
            player.setMediaSource(mediaSource)
        }
        player.volume = if (_isMuted.value) 0f else targetVolume
        player.prepare()
        if (playWhenReady) {
            player.play()
        } else {
            player.pause()
        }
        _isTransitioning.value = false
        _isLoading.value = false
        savePlaybackState()
        loadLyricsForSong(song)
    }

    /**
     * 跳转至当前曲目的指定播放时间位置。
     *
     * @param positionMs 目标绝对时间戳（毫秒）
     */
    fun seekTo(positionMs: Long) {
        if (playbackInterceptor?.onInterceptSeekTo(positionMs) == true) return
        ensureEngineReady()
        org.melodist.data.diag.DiagnosticLogHub.record(
            category = "PLAYBACK",
            event = "SEEK_TO",
            detail = "targetMs=$positionMs fromMs=${_currentPositionMs.value}",
        )
        exoPlayer?.seekTo(positionMs)
        _currentPositionMs.value = positionMs
        savePlaybackProgress(positionMs)
        val song = _currentSong.value
        if (song != null && _isPlaying.value) {
            analyticsReporter.reportQqListeningStatus(
                song = song,
                pauseFlag = false,
                positionMs = positionMs,
                durationMs = _durationMs.value,
            )
        }
        playbackEventListeners.forEach { it.onSeekTo(positionMs) }
    }

    private var qqListeningStatusObserverJob: Job? = null

    private fun startQqListeningStatusObserver() {
        if (qqListeningStatusObserverJob?.isActive == true) return
        qqListeningStatusObserverJob =
            scope.launch {
                var prevEnabled = ScrobbleManager.state.value.qqListeningStatusEnabled
                var lastReportedMid: String? = null
                var lastReportedPlaying: Boolean? = null
                combine(
                    _currentSong,
                    _isPlaying,
                    ScrobbleManager.state.map { it.qqListeningStatusEnabled }.distinctUntilChanged(),
                ) { song, isPlaying, enabled ->
                    Triple(song, isPlaying, enabled)
                }.collect { (song, isPlaying, enabled) ->
                    if (!enabled) {
                        if (prevEnabled && song != null && lastReportedPlaying == true) {
                            analyticsReporter.reportQqListeningStatus(
                                song = song,
                                pauseFlag = true,
                                positionMs = _currentPositionMs.value,
                                durationMs = _durationMs.value,
                                forceWhenDisabled = true,
                            )
                        }
                        prevEnabled = false
                        lastReportedMid = null
                        lastReportedPlaying = null
                        return@collect
                    }
                    prevEnabled = true
                    if (song == null) {
                        lastReportedMid = null
                        lastReportedPlaying = null
                        return@collect
                    }
                    if (song.songMid != lastReportedMid || isPlaying != lastReportedPlaying) {
                        val wasPlaying = lastReportedPlaying == true
                        lastReportedMid = song.songMid
                        lastReportedPlaying = isPlaying
                        if (isPlaying || wasPlaying) {
                            analyticsReporter.reportQqListeningStatus(
                                song = song,
                                pauseFlag = !isPlaying,
                                positionMs = _currentPositionMs.value,
                                durationMs = _durationMs.value,
                            )
                        }
                    }
                }
            }
    }

    /**
     * 同步远端设备推送的实时播放状态（曲目、播放状态、进度、时长与队列拓扑）。
     *
     * @param song 远端当前播放曲目
     * @param isPlaying 远端播放状态
     * @param positionMs 远端播放进度（毫秒）
     * @param durationMs 远端音频总时长（毫秒）
     * @param currentIndex 远端当前索引
     * @param loopModeName 循环模式名称
     * @param prevSong 远端上一首曲目
     * @param nextSong 远端下一首曲目
     * @param currentTier 当前音质级别
     * @param availableTiers 可选音质级别集合
     * @param isRadioMode 是否处于电台模式
     */
    fun syncRemotePlaybackState(
        song: Song?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        currentIndex: Int = -1,
        loopModeName: String? = null,
        prevSong: Song? = null,
        nextSong: Song? = null,
        currentTier: AudioQualityTier? = null,
        availableTiers: Set<AudioQualityTier> = emptySet(),
        isRadioMode: Boolean = false,
        lyricOffsetMs: Long = 0L,
    ) = remoteStateHolder.syncPlaybackState(
        song = song,
        isPlaying = isPlaying,
        positionMs = positionMs,
        durationMs = durationMs,
        currentIndex = currentIndex,
        loopModeName = loopModeName,
        prevSong = prevSong,
        nextSong = nextSong,
        currentTier = currentTier,
        availableTiers = availableTiers,
        isRadioMode = isRadioMode,
        lyricOffsetMs = lyricOffsetMs,
        queueManager = queueManager,
        qualityCoordinator = qualityCoordinator,
        getCurrentSong = { _currentSong.value },
        setCurrentSong = { _currentSong.value = it },
        setLyricOffsetMs = { _currentLyricOffsetMs.value = it },
        setCurrentTier = { _currentTier.value = it },
        setIsPlaying = { _isPlaying.value = it },
        setCurrentPositionMs = { _currentPositionMs.value = it },
        setDurationMs = { _durationMs.value = it },
        onLoadLyrics = { loadLyricsForSong(it) },
    )

    /**
     * 接管模式下触发切歌时的本地乐观曲目推进
     */
    fun optimisticSwitchRemoteTrack(
        targetSong: Song,
        isNext: Boolean,
    ) = remoteStateHolder.optimisticSwitchTrack(
        targetSong = targetSong,
        isNext = isNext,
        queueManager = queueManager,
        getCurrentSong = { _currentSong.value },
        setCurrentSong = { _currentSong.value = it },
        setCurrentPositionMs = { _currentPositionMs.value = it },
        setDurationMs = { _durationMs.value = it },
        onLoadLyrics = { loadLyricsForSong(it) },
    )

    /**
     * 同步远端设备推送的播放队列与当前曲目索引。
     *
     * @param queue 远端播放队列
     * @param currentIndex 远端当前索引
     */
    fun syncRemoteQueue(
        queue: List<Song>,
        currentIndex: Int,
    ) {
        if (queue.isNotEmpty()) {
            queueManager.syncRemoteQueue(queue, currentIndex)
        }
    }

    /**
     * 异步为指定歌曲拉取并解析在线或本地匹配歌词。
     *
     * @param song 目标曲目
     */
    fun loadLyricsForSong(song: Song) {
        lyricsCoordinator.loadLyricsForSong(song)
    }

    fun setExternalLyrics(
        songMid: String,
        lyrics: List<LyricLine>,
    ) {
        lyricsCoordinator.setExternalLyrics(
            songMid = songMid,
            lyrics = lyrics,
            currentLyrics = _lyrics.value,
            isCurrentSong = _currentSong.value?.songMid == songMid,
        )
    }

    fun isCellularNetwork(): Boolean = PlaybackSourceResolver.isCellularNetwork(appContext)

    fun isLocalOrWebDavSong(song: Song?): Boolean {
        if (song == null) return false
        if (lastCustomStreamArgs != null && _currentSong.value?.songMid == song.songMid) {
            return true
        }
        return PlaybackSourceResolver.isLocalOrWebDavSong(song)
    }

    fun isPureLocalOrWebDavSong(song: Song?): Boolean {
        if (song == null) return false
        if (lastCustomStreamArgs != null && _currentSong.value?.songMid == song.songMid) {
            return true
        }
        return PlaybackSourceResolver.isPureLocalOrWebDav(song)
    }

    fun getAudioQualityRank(tier: AudioQualityTier): Int = PlaybackSourceResolver.getAudioQualityRank(tier)

    fun clampCellularTier(
        requestedTier: AudioQualityTier,
        song: Song?,
    ): AudioQualityTier =
        PlaybackSourceResolver.clampCellularTier(
            requestedTier = requestedTier,
            song = song,
            context = appContext,
            cellularLimit = org.melodist.data.AppSettingsManager.settings.value.cellularQualityTier,
        )

    fun setPreferredQualityTier(tier: AudioQualityTier) {
        val clamped = PlaybackSourceResolver.clampCodecSupportedTier(tier, _currentSong.value)
        _preferredTier.value = clamped
        org.melodist.data.AppSettingsManager
            .updatePreferredQualityTier(clamped)
        savePlaybackState()
        val current = _currentSong.value
        if (current != null) {
            val effectiveTier = PlaybackSourceResolver.clampCodecSupportedTier(clampCellularTier(clamped, current), current)
            if (_currentTier.value != effectiveTier) {
                switchTier(effectiveTier)
            }
        }
    }

    fun getFallbackTier(current: AudioQualityTier): AudioQualityTier? = PlaybackSourceResolver.getFallbackTier(current)

    /**
     * 切换当前播放歌曲的音质级别并续播。
     *
     * @param tier 目标音质级别
     * @param isAutoFallback 是否因播放故障引发的自动降级（为 true 时不覆盖用户全局首选音质偏好）
     */
    fun switchTier(
        tier: AudioQualityTier,
        isAutoFallback: Boolean = false,
    ) {
        val current = _currentSong.value ?: return
        val interceptionReason = policyCoordinator.evaluateSwitchTierInterception(current, tier)
        if (interceptionReason != null) {
            if (!isAutoFallback) {
                notifyUser(interceptionReason)
            }
            return
        }
        if (playbackInterceptor?.onInterceptSwitchTier(tier) == true) {
            _currentTier.value = tier
            _isSwitchingQuality.value = false
            return
        }
        val codecClampedTier = PlaybackSourceResolver.clampCodecSupportedTier(tier, current)
        if (codecClampedTier != tier) {
            _errorMessage.value = "当前设备缺少该音频格式解码器，已回退为：${AudioQualityTier.getBadge(codecClampedTier)}"
        }
        val effectiveTier = clampCellularTier(codecClampedTier, current)
        if (effectiveTier != codecClampedTier) {
            _errorMessage.value = "当前为移动网络，已限制为上限音质：${AudioQualityTier.getBadge(effectiveTier)}"
        }
        val previousTier = _currentTier.value
        if (!isAutoFallback) {
            _preferredTier.value = effectiveTier
            org.melodist.data.AppSettingsManager
                .updatePreferredQualityTier(effectiveTier)
            savePlaybackState()
        }

        if (previousTier == effectiveTier && exoPlayer?.currentMediaItem != null) {
            _isSwitchingQuality.value = false
            return
        }

        val isPlayerPlaying = exoPlayer?.isPlaying == true
        val isPlayerValid = exoPlayer?.currentMediaItem != null

        // 保持当前音频流，后台预加载新音质
        playJob?.cancel()
        switchQualityJob?.cancel()
        userPausedDuringQualitySwitch = false
        _isSwitchingQuality.value = true

        switchQualityJob =
            scope.launch {
                val thisJob = kotlinx.coroutines.currentCoroutineContext()[Job]
                var handedOffToPlayer = false
                try {
                    val isTargetFullyCached = MediaCacheManager.isSongTierFullyCached(current.songMid, effectiveTier)
                    val playUrlInfo =
                        if (isTargetFullyCached) {
                            Log.i("MelodistPlayback", "Reusing local complete cache for tier switch: ${current.name} ($effectiveTier)")
                            val dummyUri = "https://cache.melodist.internal/${current.songMid}?tier=${effectiveTier.name}"
                            org.melodist.api.QualityResult(
                                url = dummyUri,
                                tier = effectiveTier,
                                badge = AudioQualityTier.getBadge(effectiveTier),
                            )
                        } else {
                            withContext(Dispatchers.IO) {
                                try {
                                    apiService.getPlayUrl(current.songMid, mediaMid = current.mediaMid, preferredTier = effectiveTier)
                                } catch (e: Exception) {
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    Log.w("MelodistPlayback", "Failed to fetch play url for quality $effectiveTier: ${e.message}", e)
                                    QualityResult(
                                        url = null,
                                        tier = effectiveTier,
                                        badge = AudioQualityTier.getBadge(effectiveTier),
                                        isNetworkError = e is java.io.IOException,
                                    )
                                }
                            }
                        }

                    // 防竞态检查：若返回时已切歌或已取消，则丢弃本次结果
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive || _currentSong.value?.songMid != current.songMid) {
                        return@launch
                    }

                    val rawUrl = playUrlInfo.url
                    if (!rawUrl.isNullOrBlank()) {
                        _currentTier.value = playUrlInfo.tier
                        _currentSong.value = _currentSong.value?.copy(currentTier = playUrlInfo.tier)
                        val isTargetFullyCached = MediaCacheManager.isSongTierFullyCached(current.songMid, playUrlInfo.tier)
                        _isCurrentTrackFromCache.value = isTargetFullyCached
                        _fileCacheFraction.value = if (isTargetFullyCached) 1f else 0f
                        val player = exoPlayer ?: return@launch

                        // 在新媒体注入播放器前抓取实时播放进度，保持播放位置连续
                        val livePositionMs =
                            if (isPlayerValid) {
                                player.currentPosition.takeIf { it > 0L } ?: _currentPositionMs.value
                            } else {
                                _currentPositionMs.value
                            }

                        player.volume = if (_isMuted.value) 0f else targetVolume
                        val mediaItem = buildMediaItem(android.net.Uri.parse(rawUrl), current, playUrlInfo.tier)
                        MediaCacheManager.activePlaybackCacheKey = MediaCacheManager.getCacheKey(current.songMid, playUrlInfo.tier)
                        if (livePositionMs > 0L) {
                            player.setMediaItem(mediaItem, livePositionMs)
                        } else {
                            player.setMediaItem(mediaItem)
                        }
                        _bufferedPositionMs.value = livePositionMs
                        handedOffToPlayer = true
                        player.prepare()
                        val shouldResume = !userPausedDuringQualitySwitch && (isPlayerPlaying || player.playWhenReady)
                        if (shouldResume) {
                            player.play()
                        } else {
                            player.pause()
                            _isPlaying.value = false
                        }
                        savePlaybackState()
                        Log.i("MelodistPlayback", "Seamlessly switched to tier ${playUrlInfo.tier} at position ${livePositionMs}ms")
                        delay(QUALITY_SWITCH_UI_SYNC_TIMEOUT_MS)
                        if (_isSwitchingQuality.value &&
                            _currentSong.value?.songMid == current.songMid &&
                            player.playbackState == Player.STATE_BUFFERING
                        ) {
                            _isSwitchingQuality.value = false
                            _isPlaying.value = player.isPlaying
                            _isLoading.value = true
                        }
                    } else if (playUrlInfo.isNetworkError) {
                        _isSwitchingQuality.value = false
                        _errorMessage.value = "网络连接不稳定，请稍后重试"
                    } else {
                        _isSwitchingQuality.value = false
                        val fallback = getFallbackTier(effectiveTier)
                        if (fallback != null && fallback != previousTier) {
                            _errorMessage.value = "该音质不可用，已自动降级为 ${AudioQualityTier.getBadge(fallback)}"
                            switchTier(fallback, isAutoFallback = true)
                        } else {
                            _errorMessage.value = "该音质不可用，已恢复为 ${AudioQualityTier.getBadge(previousTier)}"
                            _preferredTier.value = previousTier
                            if (_currentTier.value != previousTier && !isPlayerValid) {
                                switchTier(previousTier, isAutoFallback = true)
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.e("MelodistPlayback", "Unexpected error during seamless quality switch to $effectiveTier", e)
                } finally {
                    if (!handedOffToPlayer && switchQualityJob === thisJob) {
                        _isSwitchingQuality.value = false
                    }
                }
            }
    }

    fun ensureQualityProbed() {
        val current = _currentSong.value ?: return
        if (!policyCoordinator.isQualityProbeAllowed(current)) return
        qualityCoordinator.ensureQualityProbed(
            song = _currentSong.value,
            currentSongMidProvider = { _currentSong.value?.songMid },
            currentTierProvider = { _currentTier.value },
            preferredTierProvider = { _preferredTier.value },
            context = appContext,
            onAutoUpgrade = {
                if (!remoteStateHolder.isRemoteActive.value) {
                    switchTier(it)
                }
            },
        )
    }

    /**
     * 播放队列中的下一首曲目。
     */
    fun playNext() {
        if (playbackInterceptor?.onInterceptPlayNext() == true) {
            return
        }
        ensureEngineReady()
        queueManager.playNext()
    }

    /**
     * 播放队列中的上一首曲目。
     */
    fun playPrevious() {
        if (playbackInterceptor?.onInterceptPlayPrevious() == true) {
            return
        }
        ensureEngineReady()
        queueManager.playPrevious()
    }

    /**
     * 获取上一首即将播放的歌曲，不推进播放状态。
     */
    fun getPreviousSong(): Song? = queueManager.getPreviousSong(remoteStateHolder.isRemoteActive.value, remoteStateHolder.remotePrevSong.value)

    /**
     * 获取下一首即将播放的歌曲，不推进播放状态。
     */
    fun getNextSong(): Song? = queueManager.getNextSong(remoteStateHolder.isRemoteActive.value, remoteStateHolder.remoteNextSong.value)

    /**
     * 忽略远端接管状态，直接基于本地队列计算上一首曲目。
     */
    fun getLocalPreviousSong(): Song? = queueManager.getPreviousSong(isRemoteActive = false, remotePrevSong = null)

    /**
     * 忽略远端接管状态，直接基于本地队列计算下一首曲目。
     */
    fun getLocalNextSong(): Song? = queueManager.getNextSong(isRemoteActive = false, remoteNextSong = null)

    /**
     * 获取电台模式下的动态展示队列（已播历史 + 当前曲 + 下一首预告）
     */
    fun getRadioDisplayPlaylist(): List<Song> =
        queueManager.getRadioDisplayPlaylist(
            isRemoteActive = remoteStateHolder.isRemoteActive.value,
            remoteNextSong = remoteStateHolder.remoteNextSong.value,
        )

    /**
     * 顺次循环切换播放模式（顺序循环 -> 单曲循环 -> 随机播放）。
     */
    fun cycleLoopMode() {
        if (playbackInterceptor?.onInterceptCycleLoopMode() == true) {
            return
        }
        queueManager.cycleLoopMode()
        prefetchAdjacentWebDavCovers()
    }

    /**
     * 设置播放队列的循环模式。
     *
     * @param mode 目标循环模式
     */
    fun setLoopMode(mode: PlaybackLoopMode) {
        if (queueManager.loopMode.value != mode && playbackInterceptor?.onInterceptCycleLoopMode() == true) {
            return
        }
        queueManager.setLoopMode(mode)
        prefetchAdjacentWebDavCovers()
    }

    /**
     * 后台预加载相邻曲目的原始封面图与歌曲信息。
     */
    fun prefetchAdjacentCoversAndMetadata() = preloadCoordinator.prefetchAdjacentCoversAndMetadata()

    fun prefetchAdjacentWebDavCovers() = preloadCoordinator.prefetchAdjacentCoversAndMetadata()

    private fun handleSongEnded() {
        if (remoteStateHolder.isRemoteActive.value) {
            Log.d("MelodistPlayback", "Remote playback is active, skip local song ended auto-advance.")
            return
        }
        if (onCustomStreamEndedInterceptor?.invoke() == true) {
            return
        }
        if (SleepTimerManager.onSongEnded()) {
            _isTransitioning.value = false
            exoPlayer?.seekTo(0L)
            _currentPositionMs.value = 0L
            pause()
            return
        }
        _isTransitioning.value = true
        when {
            !queueManager.isRadioMode.value && !queueManager.hasPendingNextPlay && queueManager.loopMode.value == PlaybackLoopMode.SingleRepeat -> {
                progressTracker.flushActivePlaybackSession()
                _currentPositionMs.value = 0L
                _bufferedPositionMs.value = 0L
                exoPlayer?.seekTo(0L)
                exoPlayer?.play()
                _isTransitioning.value = false
            }

            else -> {
                playNext()
            }
        }
    }

    private fun resolveEffectiveDurationMs(playerDurationMs: Long): Long {
        val current = _currentSong.value ?: return playerDurationMs.coerceAtLeast(0L)
        if (policyCoordinator.isTrialActive(current)) {
            val policyDuration = policyCoordinator.resolvePolicyDurationMs(current)
            if (policyDuration != null) {
                return if (playerDurationMs > 0L) minOf(playerDurationMs, policyDuration) else policyDuration
            }
        }
        return playerDurationMs.coerceAtLeast(0L)
    }

    /**
     * 释放底层 ExoPlayer 播放器管线、注销硬件音频监听并取消活跃协程任务。
     */
    fun release() {
        networkMonitor.unregister()
        playerEventBridge.clearNetworkRecoveryState()
        org.melodist.data.AppSettingsManager.onUsbBitPerfectChangedListener = null
        flushPendingTrackEviction()
        MediaCacheManager.activePlaybackCacheKey = null
        appContext?.let { usbRouter.unregister(it) }
        savePlaybackState()
        progressTracker.stop()
        playJob?.cancel()
        retryJob?.cancel()
        switchQualityJob?.cancel()
        deferredEngineInitJob?.cancel()
        usbPipelineToggleJob?.cancel()
        loudnessObserverJob?.cancel()
        audioFocusObserverJob?.cancel()
        qualityCoordinator.cancel()
        lyricsCoordinator.cancel()
        preloadCoordinator.release()
        playerPipeline.release()
        _isPlaying.value = false
        _isLoading.value = false
        _isSwitchingQuality.value = false
    }
}

data class AudioTrackSpec(
    val format: String = "",
    val bitDepth: Int = 16,
    val sampleRateHz: Int = 44100,
    val bitrateKbps: Int = 0,
)
