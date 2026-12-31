package org.melodist.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.data.AppSettingsManager
import java.util.concurrent.atomic.AtomicReference

class PlaybackService : MediaSessionService() {
    internal data class LegacyMetadataSyncRequest(
        val fwkSession: android.media.session.MediaSession,
        val song: org.melodist.model.Song,
        val lyrics: List<org.melodist.model.LyricLine>,
        val durationMs: Long,
        val force: Boolean,
    )

    private var mediaSession: MediaSession? = null
    private var forwardingPlayer: MelodistForwardingPlayer? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val legacyMetadataDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val pendingLegacyMetadataRequest = AtomicReference<LegacyMetadataSyncRequest?>(null)
    private val legacyMetadataSignal = Channel<Unit>(Channel.CONFLATED)
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wakeLockRenewJob: kotlinx.coroutines.Job? = null
    private var guardedFwkSession: android.media.session.MediaSession? = null
    private var fwkMetadataCallback: android.media.session.MediaController.Callback? = null
    private var cachedSessionCompatOwner: MediaSession? = null
    private var cachedSessionCompat: androidx.media3.session.legacy.MediaSessionCompat? = null
    private var lastGuardRestoreKey: String? = null
    private var lastGuardRestoreElapsedMs: Long = 0L

    @Volatile
    private var lastLegacyMetadataKey: String? = null
    private var guardRestoreJob: kotlinx.coroutines.Job? = null

    private val usbReceiver =
        object : android.content.BroadcastReceiver() {
            override fun onReceive(
                context: android.content.Context,
                intent: android.content.Intent,
            ) {
                when (intent.action) {
                    android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        val device =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                intent.getParcelableExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
                            } else {
                                @Suppress("DEPRECATION")
                                intent.getParcelableExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE)
                            }
                        if (device != null) {
                            val usbAudio =
                                org.melodist.playback.usb.UsbAudioDevice
                                    .getInstance(context)
                            val activeDev = usbAudio.activeDevice
                            val isActiveUsbAudio =
                                activeDev != null &&
                                    (activeDev.deviceId == device.deviceId || activeDev.deviceName == device.deviceName)
                            if (isActiveUsbAudio) {
                                if (!PlaybackManager.isRemoteActive.value) {
                                    PlaybackManager.pause()
                                }
                                serviceScope.launch(Dispatchers.IO) {
                                    usbAudio.onDeviceDetached(device)
                                    withContext(Dispatchers.Main) {
                                        PlaybackManager.onUsbDeviceDisconnected()
                                        PlaybackManager.reloadAudioPipeline(forcePause = true)
                                    }
                                }
                            }
                        }
                    }

                    android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        if (!org.melodist.data.AppSettingsManager.settings.value.enableUsbBitPerfect) return
                        val appCtx = context.applicationContext
                        serviceScope.launch(Dispatchers.IO) {
                            val usbAudio =
                                org.melodist.playback.usb.UsbAudioDevice
                                    .getInstance(appCtx)
                            val dac = usbAudio.findUsbAudioDevice()
                            if (dac != null && usbAudio.hasPermission(dac)) {
                                val opened = usbAudio.openDevice(dac)
                                if (opened != null) {
                                    withContext(Dispatchers.Main) {
                                        if (usbAudio.isOpened && usbAudio.activeDevice?.deviceId == dac.deviceId) {
                                            PlaybackManager.updateUsbBitPerfectStatus(
                                                isConnected = true,
                                                deviceName = dac.productName ?: "USB 音频设备",
                                            )
                                            PlaybackManager.reloadAudioPipeline()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                        if (!PlaybackManager.isRemoteActive.value) {
                            PlaybackManager.pause()
                        }
                    }

                    android.content.Intent.ACTION_HEADSET_PLUG -> {
                        val state = intent.getIntExtra("state", -1)
                        if (state == 0 && !PlaybackManager.isRemoteActive.value) {
                            PlaybackManager.pause()
                        }
                    }
                }
            }
        }

    companion object {
        const val ACTION_TOGGLE_FAVORITE = "org.melodist.playback.ACTION_TOGGLE_FAVORITE"
        const val EXTRA_START_FOREGROUND = "org.melodist.playback.EXTRA_START_FOREGROUND"
        const val CHANNEL_ID = "melodist_playback_channel_v3"
        const val NOTIFICATION_ID = 1001
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 8 * 60 * 1000L

        internal fun enqueueLegacyMetadataRequest(
            slot: AtomicReference<LegacyMetadataSyncRequest?>,
            incoming: LegacyMetadataSyncRequest,
        ) {
            slot.updateAndGet { prev ->
                val preserveForce = prev != null && prev.force && prev.song.songMid == incoming.song.songMid
                if (preserveForce && !incoming.force) incoming.copy(force = true) else incoming
            }
        }
    }

    private val sessionCallback =
        object : MediaSession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): MediaSession.ConnectionResult {
                val sessionCommands =
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY))
                        .build()
                val isFav = isCurrentSongFavorite()

                val result =
                    MediaSession.ConnectionResult
                        .AcceptedResultBuilder(session, controller)
                        .setAvailableSessionCommands(sessionCommands)
                        .setMediaButtonPreferences(listOf(createFavoriteButton(isFav)))
                        .build()
                return result
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle,
            ): ListenableFuture<SessionResult> {
                if (customCommand.customAction == ACTION_TOGGLE_FAVORITE) {
                    PlaybackManager.toggleCurrentSongFavorite()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                if (customCommand.customAction == "getPosition") {
                    val posSec = (PlaybackManager.actualAudioPositionMs / 1000L).toInt().coerceAtLeast(0)
                    PlaybackManager.sendLegacySessionEvent(
                        "onPosition",
                        Bundle().apply { putInt("onPosition", posSec) },
                    )
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                return super.onCustomCommand(session, controller, customCommand, args)
            }
        }

    override fun onCreate() {
        super.onCreate()
        PlaybackManager.isPlaybackServiceRunning = true
        setupNotificationChannel()

        val powerManager = getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        wakeLock = powerManager?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Melodist:PlaybackWakeLock")

        val notificationProvider = MelodistNotificationProvider(this)
        setMediaNotificationProvider(notificationProvider)

        val player = PlaybackManager.getOrCreatePlayer(this)
        val forwarding = MelodistForwardingPlayer(player)
        forwardingPlayer = forwarding

        val launchIntent =
            packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent(Intent.ACTION_MAIN).apply {
                    setPackage(packageName)
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
        launchIntent.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        val sessionActivity =
            PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val session =
            MediaSession
                .Builder(this, forwarding)
                .setId("MelodistPlaybackSession")
                .setSessionActivity(sessionActivity)
                .setCallback(sessionCallback)
                .build()
        mediaSession = session
        addSession(session)

        PlaybackManager.onPlayerInstanceChanged = { newPlayer ->
            val updatedForwarding = MelodistForwardingPlayer(newPlayer)
            forwardingPlayer = updatedForwarding
            mediaSession?.setPlayer(updatedForwarding)
        }

        serviceScope.launch {
            combine(PlaybackManager.currentSong, PlaybackManager.favoriteSongMids) { song, favs ->
                song != null && favs.contains(song.songMid)
            }.distinctUntilChanged().collect { isFavState ->
                mediaSession?.setMediaButtonPreferences(listOf(createFavoriteButton(isFavState)))
            }
        }

        serviceScope.launch {
            var wasRemote = false
            var lastShouldHoldForeground: Boolean? = null
            combine(
                PlaybackManager.currentSong,
                PlaybackManager.isPlaying,
                PlaybackManager.isTransitioning,
                PlaybackManager.isRemoteActive,
                PlaybackManager.remoteDeviceName,
            ) { song, isPlaying, isTransitioning, isRemote, deviceName ->
                Triple(song?.songMid to (isPlaying to isTransitioning), isRemote, deviceName)
            }.distinctUntilChanged().collect { (_, isRemote, _) ->
                val shouldHold = PlaybackManager.shouldHoldForeground()
                if (isRemote || wasRemote) {
                    forwardingPlayer?.notifyRemoteStateChanged()
                }
                if (isRemote || wasRemote || shouldHold != lastShouldHoldForeground) {
                    mediaSession?.let { sessionToUpdate ->
                        onUpdateNotification(sessionToUpdate, shouldHold)
                    }
                }
                wasRemote = isRemote
                lastShouldHoldForeground = shouldHold
            }
        }

        serviceScope.launch {
            combine(PlaybackManager.isPlaying, PlaybackManager.isLoading) { playing, loading ->
                playing || loading
            }.distinctUntilChanged().collect { shouldHoldWake ->
                updateWakeLock(shouldHoldWake)
            }
        }

        serviceScope.launch {
            PlaybackManager.loopMode.collect {
                forwardingPlayer?.notifyLoopModeChanged()
            }
        }

        PlaybackManager.legacyMetadataSyncCallback = { song, lyrics ->
            syncLegacyMediaMetadata(song, lyrics)
        }
        PlaybackManager.legacySessionEventCallback = { event, extras ->
            mediaSession
                ?.let { getSessionCompat(it)?.mediaSession as? android.media.session.MediaSession }
                ?.sendSessionEvent(event, extras)
        }

        serviceScope.launch(legacyMetadataDispatcher) {
            for (signal in legacyMetadataSignal) {
                if (!isActive) break
                val request = pendingLegacyMetadataRequest.getAndSet(null) ?: continue
                performLegacyMediaMetadataSync(request)
            }
        }

        serviceScope.launch {
            combine(
                PlaybackManager.currentSong,
                PlaybackManager.lyrics,
                PlaybackManager.isPlaying,
                AppSettingsManager.settings
                    .map { it.showBilingualLyrics to it.islandLyricTransOnly }
                    .distinctUntilChanged(),
            ) { song, lyrics, _, lyricFlags ->
                Triple(song, lyrics, lyricFlags)
            }.distinctUntilChanged().collect { (song, lyrics, _) ->
                if (song != null) {
                    syncLegacyMediaMetadata(song, lyrics)
                }
            }
        }

        val usbFilter =
            android.content.IntentFilter().apply {
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                addAction(android.content.Intent.ACTION_HEADSET_PLUG)
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, usbFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, usbFilter)
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val result = super.onStartCommand(intent, flags, startId)
        val isExplicitForeground = intent?.getBooleanExtra(EXTRA_START_FOREGROUND, false) == true
        if (isExplicitForeground) {
            ensureForegroundStarted()
        }
        mediaSession?.let { session ->
            if (PlaybackManager.shouldHoldForeground()) {
                onUpdateNotification(session, true)
            }
        }
        return result
    }

    private fun ensureForegroundStarted() {
        try {
            val notification = createForegroundPlaceholderNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w("PlaybackService", "Failed to startForeground: $e")
        }
    }

    private fun createForegroundPlaceholderNotification(): Notification {
        setupNotificationChannel()
        val currentSong = PlaybackManager.currentSong.value
        val title = currentSong?.name?.ifBlank { null } ?: "音乐播放服务"
        val artist = currentSong?.singer?.ifBlank { null } ?: "正在准备播放..."

        val launchIntent =
            packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent(Intent.ACTION_MAIN).apply {
                    setPackage(packageName)
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
        launchIntent.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        val sessionActivity =
            PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(org.melodist.core.playback.R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(sessionActivity)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        val shouldHold = PlaybackManager.shouldHoldForeground()
        super.onUpdateNotification(session, startInForegroundRequired || shouldHold)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        PlaybackManager.flushActivePlaybackSession()
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        PlaybackManager.isPlaybackServiceRunning = false
        lastLegacyMetadataKey = null
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: Exception) {
        }
        PlaybackManager.onPlayerInstanceChanged = null
        PlaybackManager.legacyMetadataSyncCallback = null
        PlaybackManager.legacySessionEventCallback = null
        unregisterLegacyMetadataGuard()
        PlaybackManager.flushActivePlaybackSession()
        guardRestoreJob?.cancel()
        guardRestoreJob = null
        wakeLockRenewJob?.cancel()
        wakeLockRenewJob = null
        updateWakeLock(false)
        pendingLegacyMetadataRequest.set(null)
        legacyMetadataSignal.close()
        serviceScope.cancel()
        forwardingPlayer = null
        cachedSessionCompatOwner = null
        cachedSessionCompat = null
        mediaSession?.run {
            removeSession(this)
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private fun syncLegacyMediaMetadata(
        song: org.melodist.model.Song,
        lyrics: List<org.melodist.model.LyricLine>,
        force: Boolean = false,
    ) {
        val session = mediaSession ?: return
        val sessionCompat = getSessionCompat(session) ?: return
        val fwkSession = sessionCompat.mediaSession as? android.media.session.MediaSession ?: return
        ensureLegacyMetadataGuard(fwkSession)
        val duration =
            PlaybackManager.durationMs.value.takeIf { it > 0 }
                ?: (if (song.durationSeconds > 0) song.durationSeconds * 1000L else 0L)
        val incoming =
            LegacyMetadataSyncRequest(
                fwkSession = fwkSession,
                song = song,
                lyrics = lyrics,
                durationMs = duration,
                force = force,
            )
        enqueueLegacyMetadataRequest(pendingLegacyMetadataRequest, incoming)
        val _ = legacyMetadataSignal.trySend(Unit)
    }

    private fun performLegacyMediaMetadataSync(request: LegacyMetadataSyncRequest) {
        val song = request.song
        if (PlaybackManager.currentSong.value?.songMid != song.songMid) return
        val lyrics = request.lyrics
        val duration = request.durationMs
        val fwkSession = request.fwkSession
        try {
            val extras = PlaybackMediaItemFactory.extraMetadataProvider?.invoke(song, lyrics)
            val hasLyricInfo = extras?.containsKey("lyricInfo") == true
            val lyricInfoHash = extras?.getString("lyricInfo")?.hashCode() ?: 0
            val metadataKey =
                "${song.songMid}|${song.name}|${song.singer}|${song.album}|$duration|${lyrics.size}|$hasLyricInfo|$lyricInfoHash"
            if (!request.force && metadataKey == lastLegacyMetadataKey) {
                return
            }

            val builder = android.media.MediaMetadata.Builder()
            builder.putString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID, song.songMid)
            builder.putString(android.media.MediaMetadata.METADATA_KEY_TITLE, song.name)
            builder.putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, song.singer)
            builder.putString(android.media.MediaMetadata.METADATA_KEY_ALBUM, song.album)
            if (duration > 0) {
                builder.putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, duration)
            }
            val currentFwk = fwkSession.controller.metadata
            if (currentFwk != null && currentFwk.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID) == song.songMid) {
                val existingArt =
                    currentFwk.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART)
                        ?: currentFwk.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART)
                if (existingArt != null) {
                    builder.putBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART, existingArt)
                    builder.putBitmap(android.media.MediaMetadata.METADATA_KEY_ART, existingArt)
                }
            }
            if (extras != null && !extras.isEmpty) {
                for (key in extras.keySet()) {
                    @Suppress("DEPRECATION")
                    val value = extras.get(key)
                    if (value is CharSequence) {
                        builder.putString(key, value.toString())
                    } else if (value is Number) {
                        builder.putLong(key, value.toLong())
                    } else if (value is android.graphics.Bitmap) {
                        builder.putBitmap(key, value)
                    }
                }
            }
            if (!hasLyricInfo && currentFwk != null && currentFwk.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID) == song.songMid) {
                val existingLyricInfo = currentFwk.getString("lyricInfo")
                val existingConfig = currentFwk.getString("oplus.media.config")
                if (!existingLyricInfo.isNullOrBlank()) {
                    builder.putString("lyricInfo", existingLyricInfo)
                }
                if (!existingConfig.isNullOrBlank()) {
                    builder.putString("oplus.media.config", existingConfig)
                }
            }
            if (PlaybackManager.currentSong.value?.songMid != song.songMid) return
            val startMs = android.os.SystemClock.elapsedRealtime()
            fwkSession.setMetadata(builder.build())
            val costMs = android.os.SystemClock.elapsedRealtime() - startMs
            if (costMs >= 16L) {
                org.melodist.data.diag.DiagnosticLogHub.record(
                    category = "BRIDGE",
                    event = "LEGACY_METADATA_SLOW",
                    detail = "costMs=$costMs lyricsSize=${lyrics.size} hasLyricInfo=$hasLyricInfo",
                )
            }
            lastLegacyMetadataKey = metadataKey
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("PlaybackService", "Failed to sync legacy MediaMetadata: $e")
        }
    }

    private fun ensureLegacyMetadataGuard(fwkSession: android.media.session.MediaSession) {
        if (guardedFwkSession === fwkSession && fwkMetadataCallback != null) return
        unregisterLegacyMetadataGuard()
        val callback =
            object : android.media.session.MediaController.Callback() {
                override fun onMetadataChanged(metadata: android.media.MediaMetadata?) {
                    val currentSong = PlaybackManager.currentSong.value ?: return
                    val currentLyrics = PlaybackManager.lyrics.value
                    if (currentLyrics.isEmpty()) return
                    if (metadata?.containsKey("lyricInfo") == true) return
                    val mediaId = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID)
                    val title = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
                    val matchesCurrentSong = mediaId == currentSong.songMid || title == currentSong.name
                    if (!matchesCurrentSong) return
                    if (PlaybackMediaItemFactory.extraMetadataProvider == null) return

                    val now = android.os.SystemClock.elapsedRealtime()
                    val guardKey = "${currentSong.songMid}|${currentLyrics.size}"
                    if (guardKey == lastGuardRestoreKey && now - lastGuardRestoreElapsedMs < 300L) return
                    lastGuardRestoreKey = guardKey
                    lastGuardRestoreElapsedMs = now

                    guardRestoreJob?.cancel()
                    guardRestoreJob =
                        serviceScope.launch {
                            delay(150L)
                            val latestSong = PlaybackManager.currentSong.value ?: return@launch
                            if (latestSong.songMid == currentSong.songMid) {
                                syncLegacyMediaMetadata(latestSong, PlaybackManager.lyrics.value, force = true)
                            }
                        }
                }
            }
        fwkSession.controller.registerCallback(callback)
        guardedFwkSession = fwkSession
        fwkMetadataCallback = callback
    }

    private fun unregisterLegacyMetadataGuard() {
        val callback = fwkMetadataCallback
        val session = guardedFwkSession
        if (callback != null && session != null) {
            try {
                session.controller.unregisterCallback(callback)
            } catch (_: Exception) {
            }
        }
        fwkMetadataCallback = null
        guardedFwkSession = null
    }

    private fun getSessionCompat(session: MediaSession): androidx.media3.session.legacy.MediaSessionCompat? {
        if (cachedSessionCompatOwner === session && cachedSessionCompat != null) {
            return cachedSessionCompat
        }
        val resolved =
            runCatching {
                val impl =
                    runCatching {
                        session.javaClass
                            .getDeclaredMethod("getImpl")
                            .apply { isAccessible = true }
                            .invoke(session)
                    }.recoverCatching {
                        session.javaClass
                            .getDeclaredField("impl")
                            .apply { isAccessible = true }
                            .get(session)
                    }.getOrNull() ?: return@runCatching null
                val legacyStub =
                    runCatching {
                        impl.javaClass
                            .getDeclaredField("sessionLegacyStub")
                            .apply { isAccessible = true }
                            .get(impl)
                    }.getOrNull()
                if (legacyStub != null) {
                    legacyStub.javaClass
                        .getDeclaredMethod("getSessionCompat")
                        .apply { isAccessible = true }
                        .invoke(legacyStub)
                        as? androidx.media3.session.legacy.MediaSessionCompat
                } else {
                    impl.javaClass
                        .getDeclaredMethod("getSessionCompat")
                        .apply { isAccessible = true }
                        .invoke(impl)
                        as? androidx.media3.session.legacy.MediaSessionCompat
                }
            }.getOrNull()
        if (resolved != null) {
            cachedSessionCompatOwner = session
            cachedSessionCompat = resolved
        }
        return resolved
    }

    private fun updateWakeLock(acquire: Boolean) {
        try {
            if (acquire) {
                if (wakeLock?.isHeld == false) {
                    wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
                }
                if (wakeLockRenewJob?.isActive != true) {
                    wakeLockRenewJob =
                        serviceScope.launch {
                            while (isActive) {
                                delay(WAKE_LOCK_RENEW_INTERVAL_MS)
                                try {
                                    wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
                                } catch (e: Exception) {
                                    Log.w("PlaybackService", "Error renewing wake lock", e)
                                }
                            }
                        }
                }
            } else {
                wakeLockRenewJob?.cancel()
                wakeLockRenewJob = null
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("PlaybackService", "Error toggling wake lock", e)
        }
    }

    private fun isCurrentSongFavorite(): Boolean {
        val song = PlaybackManager.currentSong.value ?: return false
        return PlaybackManager.favoriteSongMids.value.contains(song.songMid)
    }

    private fun createFavoriteButton(isFavorite: Boolean): CommandButton {
        val icon = if (isFavorite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED
        val iconResId =
            if (isFavorite) {
                org.melodist.core.playback.R.drawable.ic_media_favorite_filled
            } else {
                org.melodist.core.playback.R.drawable.ic_media_favorite_unfilled
            }
        val displayName = if (isFavorite) "取消收藏" else "收藏"
        return CommandButton
            .Builder(icon)
            .setCustomIconResId(iconResId)
            .setSessionCommand(SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY))
            .setDisplayName(displayName)
            .setEnabled(true)
            .build()
    }

    private fun setupNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            try {
                manager?.deleteNotificationChannel("melodist_playback_channel")
                manager?.deleteNotificationChannel("melodist_playback_channel_v2")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("PlaybackService", "Operation failed", e)
            }
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    "媒体播放控制",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "显示正在播放的音乐信息与控制控件"
                    setShowBadge(true)
                    setSound(null, null)
                    enableVibration(false)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
            manager?.createNotificationChannel(channel)
        }
    }
}
