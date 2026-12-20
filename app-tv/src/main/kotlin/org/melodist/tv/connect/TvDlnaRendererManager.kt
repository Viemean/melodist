package org.melodist.tv.connect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.connect.dlna.DlnaDidlParser
import org.melodist.connect.dlna.DlnaDmrHandler
import org.melodist.connect.dlna.DlnaDmrHttpServer
import org.melodist.connect.dlna.DlnaGenaRegistry
import org.melodist.connect.dlna.DlnaMediaMetadata
import org.melodist.connect.dlna.DlnaPositionSnapshot
import org.melodist.connect.dlna.DlnaSoapFaultException
import org.melodist.connect.dlna.DlnaSsdpServer
import org.melodist.connect.dlna.DlnaTimeUtils
import org.melodist.connect.dlna.DlnaTransportState
import org.melodist.data.AppSettingsManager
import org.melodist.model.Song
import org.melodist.playback.AudioCodecDetector
import org.melodist.playback.PlaybackManager
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt

/**
 * TV 端 DLNA DMR（数字媒体渲染器）宿主管理器：
 * 维护 SSDP/HTTP/GENA 服务、MulticastLock 生命周期，并将 UPnP 控制指令桥接至 `PlaybackManager`。
 */
object TvDlnaRendererManager : DlnaDmrHandler {
    private const val TAG = "TvDlnaRenderer"
    private const val PREFS_NAME = "melodist_tv_dlna"
    private const val KEY_UDN = "dlna_udn"
    private const val PREFERRED_PORT = 49152

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var appContext: Context? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val genaRegistry = DlnaGenaRegistry()
    private val serviceLock = Any()
    private var serviceGeneration: Long = 0L
    private var httpServer: DlnaDmrHttpServer? = null
    private var ssdpServer: DlnaSsdpServer? = null
    private var udn: String = ""

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isDlnaActive = MutableStateFlow(false)
    val isDlnaActive: StateFlow<Boolean> = _isDlnaActive.asStateFlow()

    private val _dlnaPort = MutableStateFlow(PREFERRED_PORT)
    val dlnaPort: StateFlow<Int> = _dlnaPort.asStateFlow()

    private val _deviceName = MutableStateFlow("Melodist TV")
    val deviceName: StateFlow<String> = _deviceName.asStateFlow()

    private val _navigateToPlayerEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val navigateToPlayerEvent: SharedFlow<Unit> = _navigateToPlayerEvent.asSharedFlow()

    @Volatile
    private var currentUri: String = ""

    @Volatile
    private var currentRawMetaData: String = ""

    @Volatile
    private var currentMetadata: DlnaMediaMetadata? = null

    @Volatile
    private var currentSongMid: String? = null

    @Volatile
    private var nextUri: String = ""

    @Volatile
    private var nextRawMetaData: String = ""

    @Volatile
    private var nextMetadata: DlnaMediaMetadata? = null

    @Volatile
    private var pendingSeekMs: Long? = null

    @Volatile
    private var isStreamBound: Boolean = false

    @Volatile
    private var lastReportedState: DlnaTransportState = DlnaTransportState.NO_MEDIA_PRESENT

    @Volatile
    private var cachedVolumePercent: Int? = null

    @Volatile
    private var lastObservedSystemVolume: Int = -1

    @Volatile
    private var cachedIconPngBytes: ByteArray? = null

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        udn = loadOrCreateUdn(ctx)
        _deviceName.value = resolveFriendlyName()
        scope.launch(Dispatchers.IO) {
            cachedIconPngBytes = loadLauncherIconPngBytes(ctx)
        }

        registerTrackEndedInterceptor()
        observeSettings()
        observePlaybackEvents()
        registerNetworkCallback(ctx)
    }

    private fun registerTrackEndedInterceptor() {
        PlaybackManager.onCustomStreamEndedInterceptor = {
            val activeMid = currentSongMid
            val isHandlingDlna =
                _isDlnaActive.value &&
                    isStreamBound &&
                    activeMid != null &&
                    PlaybackManager.currentSong.value?.songMid == activeMid
            if (isHandlingDlna) {
                scope.launch {
                    if (nextUri.isNotBlank()) {
                        onNext()
                    } else {
                        onStop()
                    }
                }
                true
            } else {
                false
            }
        }
    }

    private fun observeSettings() {
        scope.launch {
            AppSettingsManager.settings
                .collect { settings ->
                    if (settings.enableTvDlnaRenderer) {
                        startService()
                    } else {
                        stopService()
                    }
                }
        }
    }

    private fun observePlaybackEvents() {
        scope.launch {
            combine(
                PlaybackManager.isPlaying,
                PlaybackManager.isLoading,
                PlaybackManager.currentSong,
                PlaybackManager.isMuted,
            ) { isPlaying, isLoading, song, _ ->
                Triple(isPlaying, isLoading, song)
            }.distinctUntilChanged()
                .collect { (isPlaying, isLoading, song) ->
                    val activeMid = currentSongMid
                    if (activeMid != null && song?.songMid != activeMid) {
                        // 曲目变更时退出 DLNA 接管状态
                        _isDlnaActive.value = false
                        isStreamBound = false
                        currentSongMid = null
                        notifyTransportChanged()
                        return@collect
                    }

                    if (_isDlnaActive.value && !isLoading && isPlaying) {
                        val pendingSeek = pendingSeekMs
                        if (pendingSeek != null) {
                            pendingSeekMs = null
                            PlaybackManager.seekTo(pendingSeek)
                        }
                    }

                    val nextState = getTransportState()
                    if (nextState != lastReportedState) {
                        lastReportedState = nextState
                        notifyTransportChanged()
                    }
                }
        }
    }

    private fun startService() {
        val ctx = appContext ?: return
        val generation: Long
        val server: DlnaDmrHttpServer
        synchronized(serviceLock) {
            if (_isServiceRunning.value || httpServer != null) return
            generation = ++serviceGeneration
            acquireMulticastLock(ctx)
            server =
                DlnaDmrHttpServer(
                    udn = udn,
                    friendlyNameProvider = { _deviceName.value },
                    handler = this,
                    genaRegistry = genaRegistry,
                    preferredPort = PREFERRED_PORT,
                    sinkProtocolInfoProvider = { AudioCodecDetector.supportedDlnaProtocolInfo() },
                    iconBytesProvider = { cachedIconPngBytes },
                )
            httpServer = server
        }

        scope.launch(Dispatchers.IO) {
            try {
                server.start()
                val ssdp = DlnaSsdpServer(udn = udn, httpPortProvider = { server.actualPort })
                val attached =
                    synchronized(serviceLock) {
                        if (serviceGeneration != generation) {
                            false
                        } else {
                            ssdpServer = ssdp
                            _dlnaPort.value = server.actualPort
                            _isServiceRunning.value = true
                            true
                        }
                    }
                if (attached) {
                    ssdp.start()
                    Log.i(TAG, "DLNA DMR started on port ${server.actualPort} as '${_deviceName.value}'")
                } else {
                    ssdp.stop()
                    server.stop()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start DLNA DMR", e)
                val shouldRelease =
                    synchronized(serviceLock) {
                        if (serviceGeneration == generation) {
                            httpServer = null
                            ssdpServer = null
                            _isServiceRunning.value = false
                            true
                        } else {
                            false
                        }
                    }
                if (shouldRelease) {
                    server.stop()
                    releaseMulticastLock()
                }
            }
        }
    }

    private fun stopService() {
        val oldSsdp: DlnaSsdpServer?
        val oldHttp: DlnaDmrHttpServer?
        synchronized(serviceLock) {
            if (!_isServiceRunning.value && httpServer == null && ssdpServer == null) return
            serviceGeneration++
            _isServiceRunning.value = false
            oldSsdp = ssdpServer
            oldHttp = httpServer
            ssdpServer = null
            httpServer = null
        }
        oldSsdp?.stop()
        oldHttp?.stop()
        releaseMulticastLock()
        Log.i(TAG, "DLNA DMR stopped")
    }

    override suspend fun onSetAVTransportUri(
        uri: String,
        rawMetaData: String,
        metadata: DlnaMediaMetadata,
    ) {
        validateSupportedMedia(uri, metadata)
        currentUri = uri
        currentRawMetaData = rawMetaData
        currentMetadata = metadata
        pendingSeekMs = null
        isStreamBound = false
        _isDlnaActive.value = true
        notifyTransportChanged()
    }

    override suspend fun onSetNextAVTransportUri(
        uri: String,
        rawMetaData: String,
        metadata: DlnaMediaMetadata,
    ) {
        if (uri.isNotBlank()) {
            validateSupportedMedia(uri, metadata)
        }
        nextUri = uri
        nextRawMetaData = rawMetaData
        nextMetadata = metadata
    }

    private fun validateSupportedMedia(
        uri: String,
        metadata: DlnaMediaMetadata,
    ) {
        val upnpClass = metadata.upnpClass.orEmpty()
        if (upnpClass.contains("videoItem", ignoreCase = true) ||
            upnpClass.contains("imageItem", ignoreCase = true)
        ) {
            throw DlnaSoapFaultException(714, "Illegal MIME-type: unsupported upnp class $upnpClass")
        }
        val effectiveMime = metadata.mimeType ?: DlnaDidlParser.inferMimeFromUrl(uri, metadata.upnpClass)
        if (!AudioCodecDetector.isDlnaMimeSupported(effectiveMime)) {
            throw DlnaSoapFaultException(714, "Illegal MIME-type: ${effectiveMime.orEmpty()}")
        }
    }

    override suspend fun onPlay(speed: String) {
        val uri = currentUri
        if (uri.isBlank()) {
            throw DlnaSoapFaultException(701, "Transition not available: no URI set")
        }
        val meta =
            currentMetadata ?: org.melodist.connect.dlna.DlnaDidlParser
                .parse(currentRawMetaData, uri)
        val targetMid = "dlna_${uri.hashCode()}"
        val alreadyBoundSameTrack =
            isStreamBound &&
                PlaybackManager.currentSong.value?.songMid == targetMid

        withContext(Dispatchers.Main) {
            if (alreadyBoundSameTrack) {
                if (!PlaybackManager.isPlaying.value) {
                    PlaybackManager.play()
                }
            } else {
                val song = buildSongFromDlna(targetMid, meta)
                currentSongMid = targetMid
                isStreamBound = true
                _isDlnaActive.value = true
                val initialSeek = pendingSeekMs ?: 0L
                pendingSeekMs = null
                PlaybackManager.playCustomStream(
                    song = song,
                    streamUrl = uri,
                    seekToMs = initialSeek,
                )
                PlaybackManager.healDlnaStreamMetadata(
                    song = song,
                    streamUrl = uri,
                    hasExplicitMetadata = meta.hasExplicitMetadata,
                )
                _navigateToPlayerEvent.tryEmit(Unit)
            }
        }
        notifyTransportChanged()
    }

    override suspend fun onPause() {
        if (!_isDlnaActive.value) return
        withContext(Dispatchers.Main) {
            PlaybackManager.pause()
        }
        notifyTransportChanged()
    }

    override suspend fun onStop() {
        pendingSeekMs = null
        isStreamBound = false
        _isDlnaActive.value = false
        withContext(Dispatchers.Main) {
            if (PlaybackManager.currentSong.value?.songMid == currentSongMid) {
                PlaybackManager.pause()
                PlaybackManager.seekTo(0L)
            }
        }
        currentSongMid = null
        notifyTransportChanged()
    }

    override suspend fun onSeek(positionMs: Long) {
        if (currentUri.isBlank()) {
            throw DlnaSoapFaultException(701, "Transition not available")
        }
        val clamped = positionMs.coerceAtLeast(0L)
        withContext(Dispatchers.Main) {
            if (isStreamBound && !PlaybackManager.isLoading.value) {
                PlaybackManager.seekTo(clamped)
            } else {
                pendingSeekMs = clamped
            }
        }
    }

    override suspend fun onNext() {
        val upcomingUri = nextUri
        if (upcomingUri.isBlank()) {
            throw DlnaSoapFaultException(711, "Illegal seek target: no next URI")
        }
        val upcomingMeta =
            nextMetadata ?: org.melodist.connect.dlna.DlnaDidlParser
                .parse(nextRawMetaData, upcomingUri)
        val upcomingRaw = nextRawMetaData
        nextUri = ""
        nextRawMetaData = ""
        nextMetadata = null
        onSetAVTransportUri(upcomingUri, upcomingRaw, upcomingMeta)
        onPlay("1")
    }

    override suspend fun onPrevious() {
        onSeek(0L)
    }

    override fun getTransportState(): DlnaTransportState {
        if (currentUri.isBlank()) return DlnaTransportState.NO_MEDIA_PRESENT
        if (!_isDlnaActive.value || !isStreamBound) return DlnaTransportState.STOPPED
        if (PlaybackManager.isLoading.value) return DlnaTransportState.TRANSITIONING
        return if (PlaybackManager.isPlaying.value) {
            DlnaTransportState.PLAYING
        } else {
            DlnaTransportState.PAUSED_PLAYBACK
        }
    }

    override fun getPositionSnapshot(): DlnaPositionSnapshot {
        val active = _isDlnaActive.value && isStreamBound
        val durationMs =
            if (active && PlaybackManager.durationMs.value > 0L) {
                PlaybackManager.durationMs.value
            } else {
                currentMetadata?.durationMs ?: 0L
            }
        val positionMs = if (active) PlaybackManager.currentPositionMs.value else (pendingSeekMs ?: 0L)
        return DlnaPositionSnapshot(
            trackDurationMs = durationMs,
            positionMs = positionMs,
            currentUri = currentUri,
            currentMetaData = currentRawMetaData,
            nextUri = nextUri,
            nextMetaData = nextRawMetaData,
        )
    }

    override fun getVolume(): Int {
        val ctx = appContext ?: return 50
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (current != lastObservedSystemVolume) {
            lastObservedSystemVolume = current
            cachedVolumePercent = ((current * 100f) / max).roundToInt().coerceIn(0, 100)
        }
        return cachedVolumePercent ?: ((current * 100f) / max).roundToInt().coerceIn(0, 100)
    }

    override suspend fun setVolume(volume: Int) {
        val ctx = appContext ?: return
        val maxPercent =
            AppSettingsManager.settings.value.tvRemoteMaxVolumePercent
                .coerceIn(10, 100)
        val clamped = volume.coerceIn(0, maxPercent)
        cachedVolumePercent = clamped
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val targetStep = ((clamped * max) / 100f).roundToInt().coerceIn(0, max)
        lastObservedSystemVolume = targetStep
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
        notifyVolumeChanged(clamped, getMute())
    }

    override fun getMute(): Boolean {
        val ctx = appContext ?: return false
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
    }

    override suspend fun setMute(mute: Boolean) {
        val ctx = appContext ?: return
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val direction = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        notifyVolumeChanged(getVolume(), mute)
    }

    private fun notifyTransportChanged() {
        val state = getTransportState()
        val snap = getPositionSnapshot()
        val xml =
            org.melodist.connect.dlna.DlnaXmlTemplates.buildAvTransportLastChange(
                transportState = state.wireValue,
                currentTrackUri = snap.currentUri,
                currentTrackDuration = DlnaTimeUtils.formatDuration(snap.trackDurationMs),
                currentActions = DlnaDmrHttpServer.transportActionsForState(state),
            )
        genaRegistry.notifyService("/dlna/event/AVTransport", xml)
    }

    private fun notifyVolumeChanged(
        volume: Int,
        mute: Boolean,
    ) {
        val xml =
            org.melodist.connect.dlna.DlnaXmlTemplates.buildRenderingControlLastChange(
                volume = volume,
                mute = mute,
            )
        genaRegistry.notifyService("/dlna/event/RenderingControl", xml)
    }

    private fun buildSongFromDlna(
        songMid: String,
        meta: DlnaMediaMetadata,
    ): Song {
        val cover = meta.coverUrl.orEmpty()
        return Song(
            songMid = songMid,
            name = meta.title,
            singer = meta.artist.ifBlank { "DLNA 投屏" },
            album = meta.album,
            durationSeconds = (meta.durationMs / 1000L).toInt().coerceAtLeast(0),
            coverUrl = cover,
            rawCoverUrl = cover,
        )
    }

    private fun loadOrCreateUdn(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_UDN, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_UDN, created).apply()
        return created
    }

    private fun resolveFriendlyName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty()) "Melodist ($model)" else "Melodist TV"
    }

    private fun loadLauncherIconPngBytes(ctx: Context): ByteArray? =
        try {
            val drawable = ctx.packageManager.getApplicationIcon(ctx.packageName)
            val size = 120
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bitmap.recycle()
            baos.toByteArray()
        } catch (e: Exception) {
            Log.d(TAG, "Failed to render DLNA device icon", e)
            null
        }

    private fun acquireMulticastLock(ctx: Context) {
        if (multicastLock?.isHeld == true) return
        try {
            val wifiManager = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lock = wifiManager.createMulticastLock("MelodistDlnaMulticastLock")
            lock.setReferenceCounted(false)
            lock.acquire()
            multicastLock = lock
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire MulticastLock", e)
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release MulticastLock", e)
        }
        multicastLock = null
    }

    private fun registerNetworkCallback(ctx: Context) {
        if (networkCallback != null) return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!AppSettingsManager.settings.value.enableTvDlnaRenderer) return
                    val oldSsdp: DlnaSsdpServer?
                    val nextSsdp: DlnaSsdpServer
                    val activeGeneration: Long
                    synchronized(serviceLock) {
                        val srv = httpServer
                        if (!_isServiceRunning.value || srv == null || !srv.isRunning()) return
                        activeGeneration = serviceGeneration
                        oldSsdp = ssdpServer
                        nextSsdp = DlnaSsdpServer(udn = udn, httpPortProvider = { srv.actualPort })
                        ssdpServer = nextSsdp
                    }
                    oldSsdp?.stop()
                    val shouldStart =
                        synchronized(serviceLock) {
                            serviceGeneration == activeGeneration && ssdpServer === nextSsdp
                        }
                    if (shouldStart) {
                        nextSsdp.start()
                    } else {
                        nextSsdp.stop()
                    }
                }
            }
        networkCallback = cb
        try {
            cm.registerDefaultNetworkCallback(cb)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register network callback", e)
        }
    }
}
