package org.melodist.mobile

import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.melodist.api.ApiLogger
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.refreshCurrentUserProfile
import org.melodist.data.DailyRecommendCacheManager
import org.melodist.data.FavoriteArtistsManager
import org.melodist.data.LocalMusicManager
import org.melodist.data.UserLibraryCacheManager
import org.melodist.data.WebDavManager
import org.melodist.data.download.DownloadManager
import org.melodist.mobile.ui.navigation.MainNavigationScreen
import org.melodist.mobile.ui.theme.MelodistMobileTheme
import org.melodist.mobile.util.LocalNetworkPermissionHelper
import org.melodist.playback.DeviceAudioCapability
import org.melodist.playback.PlaybackManager

class MainActivity : ComponentActivity() {
    private val requestPermissionsLauncher =
        registerForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts
                .RequestMultiplePermissions(),
        ) { _ ->
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        WindowCompat.enableEdgeToEdge(window)
        super.onCreate(savedInstanceState)

        val permissionsToRequest = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= 37) {
            if (!LocalNetworkPermissionHelper.hasPermission(this)) {
                permissionsToRequest.add(LocalNetworkPermissionHelper.PERMISSION_ACCESS_LOCAL_NETWORK)
            }
        }
        if (permissionsToRequest.isNotEmpty()) {
            requestPermissionsLauncher.launch(permissionsToRequest.toTypedArray())
        }

        lifecycleScope.launch(Dispatchers.Default) {
            DeviceAudioCapability.init(applicationContext)
        }
        val appContext = applicationContext
        DailyRecommendCacheManager.init(this) { urls ->
            kotlinx.coroutines
                .CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
                .launch {
                    // 错峰延迟 1.5 秒，避开冷启动首屏布局、JIT 编译与主线程渲染高峰
                    kotlinx.coroutines.delay(1500)
                    val imageLoader = SingletonImageLoader.get(appContext)
                    val semaphore = kotlinx.coroutines.sync.Semaphore(2)
                    for (url in urls) {
                        semaphore.withPermit {
                            try {
                                val request =
                                    ImageRequest
                                        .Builder(appContext)
                                        .data(url)
                                        .memoryCachePolicy(CachePolicy.DISABLED)
                                        .diskCachePolicy(CachePolicy.ENABLED)
                                        .build()
                                imageLoader.execute(request)
                            } catch (e: Throwable) {
                                if (e is CancellationException) throw e
                                Log.w("MainActivity", "Operation failed", e)
                            }
                        }
                    }
                }
        }
        UserLibraryCacheManager.init(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                UserLibraryCacheManager.eventFlow.collect { message ->
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        org.melodist.data.GuessRecommendCacheManager
            .init(this)
        org.melodist.data.GuessRecommendCacheManager.isPlayingPredicate = { PlaybackManager.isRadioMode.value }
        org.melodist.data.RecommendFeedCacheManager
            .init(this)
        org.melodist.data.MillionRecommendCacheManager
            .init(this)
        org.melodist.data.RecentPlaybackManager
            .init(this, maxRecentItems = org.melodist.data.RecentPlaybackManager.MOBILE_MAX_RECENT_ITEMS)
        org.melodist.data.scrobble.ScrobbleManager.init(
            context = this,
            clientInfo =
                org.melodist.model.ScrobbleClientInfo(
                    mediaPlayer = "Melodist",
                    submissionClient = "Melodist Mobile",
                ),
            appVersion = BuildConfig.MELODIST_VERSION_NAME,
        )

        val restoredMid =
            PlaybackManager.currentSong.value
                ?.songMid
                .orEmpty()
        if (restoredMid.startsWith("webdav_")) {
            lifecycleScope.launch(Dispatchers.IO) { WebDavManager.init(appContext) }
        } else if (restoredMid.startsWith("local_")) {
            lifecycleScope.launch(Dispatchers.IO) { LocalMusicManager.init(appContext) }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(350)
            org.melodist.mobile.usb.UsbAttachComponentManager.setEnabled(
                appContext,
                org.melodist.data.AppSettingsManager.settings.value.enableUsbBitPerfect,
            )
            AppShortcuts.registerShortcuts(appContext)
        }

        lifecycleScope.launch {
            kotlinx.coroutines.delay(500)
            withContext(Dispatchers.IO) {
                FavoriteArtistsManager.init(appContext)
                org.melodist.data.SearchKeywordHistoryManager
                    .init(appContext)
                WebDavManager.init(appContext)
                LocalMusicManager.init(appContext)
                DownloadManager.init(appContext)
                org.melodist.data.MessageCenterCacheManager
                    .init(appContext)
            }
            kotlinx.coroutines.delay(300)
            org.melodist.mobile.connect.MobileConnectManager
                .init(appContext)
            org.melodist.mobile.mcp.McpServerManager
                .init(appContext)
        }

        refreshUserSessionProfile(force = true)

        setContent {
            val settings by org.melodist.data.AppSettingsManager.settings
                .collectAsState()
            MelodistMobileTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
                colorTheme = settings.colorTheme,
                customColorHex = settings.customColorHex,
                amoledDark = settings.amoledDark,
            ) {
                MainNavigationScreen()
            }
        }

        handleIncomingIntent(intent)
        checkAndRequestUsbAudioPermission()
    }

    @Volatile
    private var lastProfileRefreshAtMs = 0L

    @Volatile
    private var isProfileRefreshInFlight = false

    override fun onResume() {
        super.onResume()
        refreshUserSessionProfile(force = false)
    }

    private fun refreshUserSessionProfile(force: Boolean) {
        if (!UserSession.isLoggedIn) return
        val now = System.currentTimeMillis()
        if (!force && (isProfileRefreshInFlight || now - lastProfileRefreshAtMs < 30_000L)) {
            return
        }
        isProfileRefreshInFlight = true
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val ok = MusicApiService().refreshCurrentUserProfile()
                if (!ok && MusicApiService().forceRefreshMusicKeySafe()) {
                    MusicApiService().refreshCurrentUserProfile()
                }
                lastProfileRefreshAtMs = System.currentTimeMillis()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MainActivity", "Failed to refresh user profile", e)
            } finally {
                isProfileRefreshInFlight = false
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
        checkAndRequestUsbAudioPermission()
    }

    private var isUsbPermissionRequestInProgress = false
    private var lastDeclinedDeviceId: Int? = null

    internal fun checkAndRequestUsbAudioPermission(forcePrompt: Boolean = false) {
        if (!org.melodist.data.AppSettingsManager.settings.value.enableUsbBitPerfect) return
        val usbAudio =
            org.melodist.playback.usb.UsbAudioDevice
                .getInstance(this)
        val dac =
            usbAudio.findUsbAudioDevice() ?: run {
                lastDeclinedDeviceId = null
                return
            }
        if (!usbAudio.hasPermission(dac)) {
            if (!forcePrompt && (isUsbPermissionRequestInProgress || dac.deviceId == lastDeclinedDeviceId)) {
                return
            }
            isUsbPermissionRequestInProgress = true
            usbAudio.requestPermission(dac) { granted ->
                isUsbPermissionRequestInProgress = false
                if (granted) {
                    lastDeclinedDeviceId = null
                    val opened = usbAudio.openDevice(dac)
                    if (opened != null) {
                        org.melodist.playback.PlaybackManager.updateUsbBitPerfectStatus(
                            isConnected = true,
                            deviceName = dac.productName ?: "USB 音频设备",
                        )
                        org.melodist.playback.PlaybackManager
                            .reloadAudioPipeline()
                    }
                } else {
                    lastDeclinedDeviceId = dac.deviceId
                    usbAudio.closeDevice()
                    org.melodist.playback.PlaybackManager
                        .onUsbDeviceDisconnected()
                    org.melodist.playback.PlaybackManager
                        .reloadAudioPipeline()
                }
            }
        } else {
            lastDeclinedDeviceId = null
            val opened = usbAudio.openDevice(dac)
            if (opened != null) {
                org.melodist.playback.PlaybackManager.updateUsbBitPerfectStatus(
                    isConnected = true,
                    deviceName = dac.productName ?: "USB 音频设备",
                )
                org.melodist.playback.PlaybackManager
                    .reloadAudioPipeline()
            }
        }
    }

    private fun handleIncomingIntent(intent: android.content.Intent?) {
        if (intent == null) return
        if (handleDirectMessageNotificationIntent(intent)) return
        if (AppShortcuts.handleIntent(intent)) return
        org.melodist.playback.usb.UsbAudioPermissionHelper
            .handleIntent(this, intent)
        if (handleExternalAudioIntent(intent)) return
        handleListenTogetherIntent(intent)
    }

    private fun handleDirectMessageNotificationIntent(intent: android.content.Intent): Boolean =
        when (intent.action) {
            org.melodist.mobile.notification.DirectMessageNotifier.ACTION_OPEN_DIRECT_CHAT -> {
                val sessionId =
                    intent
                        .getStringExtra(org.melodist.mobile.notification.DirectMessageNotifier.EXTRA_SESSION_ID)
                        .orEmpty()
                val userId =
                    intent
                        .getStringExtra(org.melodist.mobile.notification.DirectMessageNotifier.EXTRA_USER_ID)
                        .orEmpty()
                org.melodist.mobile.notification.DirectMessageNotifier
                    .requestOpenChat(sessionId = sessionId, userId = userId)
                true
            }

            org.melodist.mobile.notification.DirectMessageNotifier.ACTION_JOIN_LISTEN_TOGETHER -> {
                val notificationId =
                    intent.getIntExtra(
                        org.melodist.mobile.notification.DirectMessageNotifier.EXTRA_NOTIFICATION_ID,
                        0,
                    )
                if (notificationId != 0) {
                    androidx.core.app.NotificationManagerCompat
                        .from(this)
                        .cancel(notificationId)
                }
                val targetUrl =
                    intent
                        .getStringExtra(org.melodist.mobile.notification.DirectMessageNotifier.EXTRA_LISTEN_TOGETHER_URL)
                        .orEmpty()
                if (targetUrl.isNotBlank()) {
                    lifecycleScope.launch(Dispatchers.Main) {
                        val navigator = org.melodist.mobile.ui.navigation.QqMusicLinkNavigator
                        val callbacks =
                            org.melodist.mobile.ui.navigation
                                .QqMusicLinkCallbacks()
                        navigator.openLink(
                            rawInput = targetUrl,
                            context = this@MainActivity,
                            apiService = org.melodist.api.MusicApiService(),
                            callbacks = callbacks,
                        )
                    }
                }
                true
            }

            else -> {
                false
            }
        }

    private fun handleExternalAudioIntent(intent: android.content.Intent): Boolean {
        if (intent.action != android.content.Intent.ACTION_VIEW) return false
        val uri = intent.data ?: return false
        val type = intent.type.orEmpty()
        val scheme = uri.scheme.orEmpty()

        if (uri.host == "i.y.qq.com" && uri.path?.contains("listen_together") == true) {
            return false
        }

        val isAudioMime =
            type.startsWith("audio/") || type == "application/ogg" || type == "application/x-ogg" || type == "application/flac" || type == "application/x-flac"
        val isAudioScheme = scheme == "content" || scheme == "file"
        val pathLower = uri.path.orEmpty().lowercase()
        val isAudioExt =
            pathLower.endsWith(
                ".mp3",
            ) || pathLower.endsWith(".flac") || pathLower.endsWith(".wav") || pathLower.endsWith(".m4a") || pathLower.endsWith(".aac") ||
                pathLower.endsWith(".ogg") ||
                pathLower.endsWith(".opus")

        if (!isAudioMime && !isAudioExt && !isAudioScheme) return false

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                try {
                    if (scheme == android.content.ContentResolver.SCHEME_CONTENT) {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                } catch (_: SecurityException) {
                }

                var displayName: String? = null
                if (scheme == android.content.ContentResolver.SCHEME_CONTENT) {
                    try {
                        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (idx >= 0) displayName = cursor.getString(idx)
                            }
                        }
                    } catch (_: SecurityException) {
                    }
                }
                val finalDisplayName = displayName?.ifBlank { null } ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "外部音频"

                val (inferredTitle, inferredArtist) =
                    org.melodist.data.pipeline.AudioMetadataPipeline
                        .inferTitleArtist(finalDisplayName)
                var title = inferredTitle
                var artist = inferredArtist
                var album = "外部音频"
                var durationSec = 0
                var resolvedCoverUrl = ""
                var sampleRate: Int? = null
                var bitrate: Int? = null

                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this@MainActivity, uri)
                    val meta =
                        org.melodist.data.pipeline.AudioMetadataPipeline.parseFromRetriever(
                            retriever = retriever,
                            fallbackTitle = title,
                            fallbackArtist = artist,
                            fallbackAlbum = album,
                        )
                    title = meta.title
                    artist = meta.artist
                    album = meta.album
                    durationSec = meta.durationSeconds
                    sampleRate = meta.sampleRate
                    bitrate = meta.bitrate

                    val picBytes = meta.pictureBytes
                    if (picBytes != null && picBytes.size >= 512) {
                        val hash =
                            uri
                                .toString()
                                .hashCode()
                                .toString()
                                .replace("-", "n")
                        val coverFolder = java.io.File(cacheDir, "covers")
                        val savedCoverPath =
                            org.melodist.data.pipeline.AudioMetadataPipeline.saveThumbnailWebp(
                                bytes = picBytes,
                                folder = coverFolder,
                                baseHash = hash,
                                prefix = "external_",
                            )
                        if (!savedCoverPath.isNullOrBlank()) {
                            resolvedCoverUrl = "file://$savedCoverPath"
                        }
                    }
                } catch (e: Exception) {
                    Log.w("MainActivity", "Failed to extract metadata for external URI: $uri", e)
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {
                    }
                }

                val ext = finalDisplayName.substringAfterLast('.', "flac")
                val inferredTier =
                    if (sampleRate != null && sampleRate > 0) {
                        org.melodist.model.AudioQualityTier.inferFromAudioFormat(
                            sampleRate = sampleRate,
                            mimeType = "audio/$ext",
                            bitrate = bitrate ?: 0,
                        )
                    } else {
                        org.melodist.model.AudioQualityTier.Standard
                    }

                val uriStr = uri.toString()
                val hash = kotlin.math.abs(uriStr.hashCode())
                val song =
                    org.melodist.model.Song(
                        songId = hash.toLong(),
                        songMid = "local_ext_$hash",
                        name = title,
                        singer = artist,
                        album = album,
                        durationSeconds = durationSec,
                        currentTier = inferredTier,
                        coverUrl = resolvedCoverUrl,
                        rawCoverUrl = resolvedCoverUrl,
                        localFilePath = uriStr,
                        mediaMid = uriStr,
                        dateAdded = System.currentTimeMillis() / 1000L,
                    )

                withContext(Dispatchers.Main) {
                    PlaybackManager.setPlaylist(
                        songs = listOf(song),
                        startIndex = 0,
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("MainActivity", "Failed to handle external audio intent", e)
            }
        }
        return true
    }

    private fun handleListenTogetherIntent(intent: android.content.Intent?) {
        val uri = intent?.data ?: return
        if (uri.host == "i.y.qq.com" && uri.path?.contains("listen_together") == true) {
            val showId = uri.getQueryParameter("showid").orEmpty()
            val encUin = uri.getQueryParameter("share_encrypt_uin").orEmpty()
            val songId = uri.getQueryParameter("songid")?.toLongOrNull() ?: 0L
            if (showId.isNotBlank()) {
                lifecycleScope.launch(Dispatchers.Main) {
                    android.widget.Toast
                        .makeText(this@MainActivity, "正在加入一起听房间...", android.widget.Toast.LENGTH_SHORT)
                        .show()
                    val result =
                        org.melodist.playback.ListenTogetherManager
                            .joinRoom(showId, encUin, songId)
                    result
                        .onSuccess {
                            android.widget.Toast
                                .makeText(this@MainActivity, "成功加入一起听", android.widget.Toast.LENGTH_SHORT)
                                .show()
                        }.onFailure {
                            android.widget.Toast
                                .makeText(this@MainActivity, "加入失败: ${it.message}", android.widget.Toast.LENGTH_SHORT)
                                .show()
                        }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        PlaybackManager.savePlaybackState()
        PlaybackManager.savePlaybackProgress()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            org.melodist.data.AppLifecycleManager
                .onTrimMemoryAction
                ?.invoke(level)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        org.melodist.mobile.ui.components.RotatingCardCoordinator
            .clearLazyListStates()
    }
}
