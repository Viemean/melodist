package org.melodist.tv

import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.refreshCurrentUserProfile
import org.melodist.data.UserSessionManager
import org.melodist.playback.DeviceAudioCapability
import org.melodist.playback.PlaybackManager
import org.melodist.tv.connect.TvConnectManager
import org.melodist.tv.screensaver.ScreenSaverManager
import org.melodist.tv.tcl.TclVoiceRouter
import org.melodist.tv.ui.AcrTvScreen
import org.melodist.tv.ui.AlbumTvScreen
import org.melodist.tv.ui.ArtistTvScreen
import org.melodist.tv.ui.HomeTvScreen
import org.melodist.tv.ui.LocalMusicTvScreen
import org.melodist.tv.ui.MediaCollectionTvScreen
import org.melodist.tv.ui.PlayerTvScreen
import org.melodist.tv.ui.PlaylistScreenCache
import org.melodist.tv.ui.PlaylistTvScreen
import org.melodist.tv.ui.SearchTvScreen
import org.melodist.tv.ui.SettingsTvScreen
import org.melodist.tv.ui.WebDavTvScreen
import org.melodist.tv.ui.connect.ConnectTvScreen
import org.melodist.tv.ui.settings.ScreenSaverOverlay
import org.melodist.tv.ui.theme.MelodistTvTheme
import org.melodist.tv.ui.theme.rememberMonetSurfaceColorState

private const val MAX_BACK_DEPTH = 3

sealed interface TvScreenDestination {
    val key: String

    data object Home : TvScreenDestination {
        override val key: String = "home"
    }

    data object Player : TvScreenDestination {
        override val key: String = "player"
    }

    data object Settings : TvScreenDestination {
        override val key: String = "settings"
    }

    data class Playlist(
        val categoryId: String = "favorites",
        val title: String = "我喜欢的音乐",
        val subtitle: String = "已收藏单曲列表",
        val coverUrl: String = "",
        val dirId: Long = 0L,
        val tid: Long = 0L,
        val isFav: Boolean = false,
        val albumMid: String = "",
    ) : TvScreenDestination {
        override val key: String = "playlist_${categoryId}_${dirId}_${tid}_$albumMid"
    }

    data class MediaCollection(
        val type: String = "playlists",
    ) : TvScreenDestination {
        override val key: String = "media_collection_$type"
    }

    data class Artist(
        val mid: String,
        val name: String,
    ) : TvScreenDestination {
        override val key: String = "artist_$mid"
    }

    data class Album(
        val mid: String,
        val name: String,
        val coverUrl: String = "",
    ) : TvScreenDestination {
        override val key: String = "album_$mid"
    }

    data object Search : TvScreenDestination {
        override val key: String = "search"
    }

    data object Acr : TvScreenDestination {
        override val key: String = "acr"
    }

    data object WebDav : TvScreenDestination {
        override val key: String = "webdav"
    }

    data object LocalMusic : TvScreenDestination {
        override val key: String = "local_music"
    }

    data object Connect : TvScreenDestination {
        override val key: String = "connect"
    }
}

class MainActivity : ComponentActivity() {
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var isInitialSessionChecked = false
    private var lastSessionCheckTime = 0L

    @Volatile
    private var isSessionCheckInFlight = false

    private val screenPowerReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        // 电视休眠息屏：暂停播放并保存当前进度
                        PlaybackManager.pause()
                        PlaybackManager.savePlaybackState()
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        // 电视唤醒点亮：执行会话凭证健康检测
                        checkAndRefreshUserSession("screen_on")
                    }
                }
            }
        }

    private fun checkAndRefreshUserSession(
        source: String,
        force: Boolean = false,
    ) {
        if (!UserSession.isLoggedIn) return
        val now = System.currentTimeMillis()
        if (!force && isInitialSessionChecked && (now - lastSessionCheckTime < 6 * 3600 * 1000L)) {
            return
        }
        if (!force && isSessionCheckInFlight) return
        isSessionCheckInFlight = true
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val ok = MusicApiService().refreshCurrentUserProfile()
                if (ok) {
                    isInitialSessionChecked = true
                    lastSessionCheckTime = System.currentTimeMillis()
                } else {
                    if (MusicApiService().forceRefreshMusicKeySafe()) {
                        if (MusicApiService().refreshCurrentUserProfile()) {
                            isInitialSessionChecked = true
                            lastSessionCheckTime = System.currentTimeMillis()
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                android.util.Log.w("MelodistTV", "Failed to refresh user profile from $source", e)
            } finally {
                isSessionCheckInFlight = false
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreenImmersiveMode()
        }
    }

    private fun applyFullscreenImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        TclVoiceRouter.handleIntent(intent, lifecycleScope, applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyFullscreenImmersiveMode()
        requestPostNotificationsIfNonTv()
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
        registerReceiver(screenPowerReceiver, filter)
        UserSessionManager.init(this)
        PlaybackManager.init(this, deferEngineInit = true)
        org.melodist.data.DailyRecommendCacheManager
            .init(this)
        org.melodist.data.MillionRecommendCacheManager
            .init(this)
        org.melodist.data.UserLibraryCacheManager
            .init(this)
        org.melodist.data.RecommendFeedCacheManager
            .init(this)
        org.melodist.data.GuessRecommendCacheManager
            .init(this)
        org.melodist.data.RecentPlaybackManager
            .init(this)
        org.melodist.data.scrobble.ScrobbleManager.init(
            context = this,
            clientInfo =
                org.melodist.model.ScrobbleClientInfo(
                    mediaPlayer = "Melodist",
                    submissionClient = "Melodist TV",
                ),
            appVersion = BuildConfig.VERSION_NAME,
        )
        ScreenSaverManager.init()
        val appCtx = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            DeviceAudioCapability.init(appCtx)
            val restoredSong = PlaybackManager.currentSong.value
            if (restoredSong != null) {
                if (restoredSong.songMid.startsWith("webdav_")) {
                    org.melodist.data.WebDavManager
                        .init(appCtx)
                } else if (restoredSong.songMid.startsWith("local_")) {
                    org.melodist.data.LocalMusicManager
                        .init(appCtx)
                }
            }
        }
        lifecycleScope.launch {
            kotlinx.coroutines.delay(800L)
            TvConnectManager.init(appCtx)
            org.melodist.tv.connect.TvDlnaRendererManager
                .init(appCtx)
        }
        checkAndRequestStoragePermissions()

        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivityManager != null) {
            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        checkAndRefreshUserSession("network_available")
                    }
                }
            networkCallback = callback
            try {
                connectivityManager.registerDefaultNetworkCallback(callback)
            } catch (e: Exception) {
                android.util.Log.w("MelodistTV", "Failed to register network callback", e)
            }
        }
        checkAndRefreshUserSession("onCreate")
        if (savedInstanceState == null) {
            TclVoiceRouter.handleIntent(intent, lifecycleScope, applicationContext)
        }
        setContent {
            MelodistTvTheme {
                var activeMvArgs by remember { mutableStateOf<org.melodist.tv.ui.TvMvLaunchArgs?>(null) }
                SideEffect {
                    val mvActive = activeMvArgs != null
                    isMvOverlayActive = mvActive
                    TclVoiceRouter.isMvPlayerActive = mvActive
                    ScreenSaverManager.setMvActive(mvActive)
                }
                val currentPlayingSong by PlaybackManager.currentSong.collectAsState()
                val activeMonetCoverUrl =
                    remember(currentPlayingSong) {
                        currentPlayingSong?.playerCoverCandidates?.firstOrNull { it.isNotBlank() }
                            ?: currentPlayingSong?.rawCoverUrl?.ifBlank { null }
                            ?: currentPlayingSong?.coverUrl?.ifBlank { null }
                            ?: currentPlayingSong?.albumMid?.takeIf { it.isNotBlank() }?.let {
                                MusicApiService.getAlbumCoverUrl(it)
                            }
                    }
                val (globalMonetBg, globalMonetBgState) = rememberMonetSurfaceColorState(activeMonetCoverUrl)

                CompositionLocalProvider(
                    org.melodist.tv.ui.theme.LocalMonetSurface provides globalMonetBg,
                    org.melodist.tv.ui.theme.LocalMonetSurfaceState provides globalMonetBgState,
                    org.melodist.tv.ui.LocalTvMvNavigator provides { launchArgs ->
                        if (launchArgs.vid.isNotBlank()) {
                            activeMvArgs = launchArgs
                        }
                    },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    drawRect(globalMonetBgState.value)
                                },
                    ) {
                        val saveableStateHolder = rememberSaveableStateHolder()
                        var currentDestination by remember { mutableStateOf<TvScreenDestination>(TvScreenDestination.Home) }
                        val routeStack = remember { mutableStateListOf<TvScreenDestination>() }
                        var isReturningFromPlayer by remember { mutableStateOf(false) }
                        var isReturningFromSubScreen by remember { mutableStateOf(false) }

                        fun navigateTo(
                            destination: TvScreenDestination,
                            clearStack: Boolean = false,
                        ) {
                            if (clearStack || destination is TvScreenDestination.Home) {
                                routeStack.forEach { saveableStateHolder.removeState(it.key) }
                                routeStack.clear()
                                currentDestination = destination
                                isReturningFromPlayer = false
                                isReturningFromSubScreen = false
                                return
                            }
                            if (currentDestination != destination) {
                                isReturningFromPlayer = false
                                isReturningFromSubScreen = false
                                while (routeStack.size >= MAX_BACK_DEPTH) {
                                    val removed = routeStack.removeAt(0)
                                    saveableStateHolder.removeState(removed.key)
                                }
                                routeStack.add(currentDestination)
                                currentDestination = destination
                            }
                        }

                        fun navigateBack() {
                            val previous = currentDestination
                            saveableStateHolder.removeState(previous.key)
                            if (routeStack.isNotEmpty()) {
                                currentDestination = routeStack.removeAt(routeStack.lastIndex)
                            } else {
                                currentDestination = TvScreenDestination.Home
                            }
                            isReturningFromPlayer = (previous is TvScreenDestination.Player)
                            isReturningFromSubScreen = true
                        }

                        var lastBackTime by remember { mutableLongStateOf(0L) }
                        var newVersionDialogResult by remember { mutableStateOf<org.melodist.data.update.UpdateResult.NewVersion?>(null) }

                        LaunchedEffect(Unit) {
                            // 延迟 3 秒启动后台预加载任务
                            kotlinx.coroutines.delay(3000)
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val result =
                                    org.melodist.tv.update.TvUpdateChecker.checkUpdateDaily(
                                        context = this@MainActivity,
                                        force = false,
                                    )
                                if (result is org.melodist.data.update.UpdateResult.NewVersion) {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                        newVersionDialogResult = result
                                    }
                                }
                            }
                        }

                        LaunchedEffect(Unit) {
                            PlaybackManager.songFavoriteToggledEvent.collect { (song, isFav) ->
                                PlaylistScreenCache.onSongFavoriteChanged(song, isFav)
                                org.melodist.tv.ui.components.HomeCardsCache
                                    .onSongFavoriteChanged(song, isFav)
                                org.melodist.data.UserLibraryCacheManager
                                    .onFavoriteToggled(song, isFav)
                            }
                        }

                        LaunchedEffect(Unit) {
                            TvConnectManager.navigateToPlayerEvent.collect {
                                navigateTo(TvScreenDestination.Player)
                            }
                        }

                        LaunchedEffect(Unit) {
                            org.melodist.tv.connect.TvDlnaRendererManager.navigateToPlayerEvent.collect {
                                navigateTo(TvScreenDestination.Player)
                            }
                        }

                        LaunchedEffect(Unit) {
                            TclVoiceRouter.navigationEvents.collect { dest ->
                                activeMvArgs = null
                                ScreenSaverManager.dismissScreenSaver()
                                navigateTo(dest)
                            }
                        }

                        LaunchedEffect(Unit) {
                            TclVoiceRouter.mvEvents.collect { launchArgs ->
                                if (launchArgs.vid.isNotBlank()) {
                                    ScreenSaverManager.dismissScreenSaver()
                                    activeMvArgs = launchArgs
                                }
                            }
                        }

                        // 主页返回键双击退出应用
                        BackHandler(enabled = currentDestination is TvScreenDestination.Home) {
                            val currentTime = System.currentTimeMillis()
                            if (currentTime - lastBackTime < 2000L) {
                                finish()
                            } else {
                                lastBackTime = currentTime
                                android.widget.Toast
                                    .makeText(this@MainActivity, "再按一次返回键退出应用", android.widget.Toast.LENGTH_SHORT)
                                    .show()
                            }
                        }
                        saveableStateHolder.SaveableStateProvider(key = currentDestination.key) {
                            when (val dest = currentDestination) {
                                is TvScreenDestination.Home -> {
                                    HomeTvScreen(
                                        surfaceColor = globalMonetBg,
                                        onNavigateToPlayer = {
                                            navigateTo(TvScreenDestination.Player)
                                        },
                                        onNavigateToSettings = {
                                            navigateTo(TvScreenDestination.Settings)
                                        },
                                        onNavigateToAcr = {
                                            navigateTo(TvScreenDestination.Acr)
                                        },
                                        onNavigateToSearch = {
                                            navigateTo(TvScreenDestination.Search)
                                        },
                                        onNavigateToWebDav = {
                                            navigateTo(TvScreenDestination.WebDav)
                                        },
                                        onNavigateToLocalMusic = {
                                            navigateTo(TvScreenDestination.LocalMusic)
                                        },
                                        onNavigateToConnect = {
                                            TvConnectManager.init(applicationContext)
                                            navigateTo(TvScreenDestination.Connect)
                                        },
                                        onNavigateToDetail = { categoryId ->
                                            when (categoryId) {
                                                "favorites" -> {
                                                    navigateTo(
                                                        TvScreenDestination.Playlist(
                                                            categoryId = "favorites",
                                                            title = "我喜欢的音乐",
                                                            subtitle = "已收藏单曲列表",
                                                            isFav = true,
                                                            coverUrl = org.melodist.tv.ui.components.HomeCardsCache.favCover,
                                                        ),
                                                    )
                                                }

                                                "daily" -> {
                                                    navigateTo(
                                                        TvScreenDestination.Playlist(
                                                            categoryId = "daily",
                                                            title = "每日推荐",
                                                            subtitle = "依据收听记录每日推荐",
                                                            isFav = false,
                                                            coverUrl = org.melodist.tv.ui.components.HomeCardsCache.dailyCover,
                                                        ),
                                                    )
                                                }

                                                "radar" -> {
                                                    navigateTo(
                                                        TvScreenDestination.Playlist(
                                                            categoryId = "radar",
                                                            title = "猜你喜欢",
                                                            subtitle = "雷达推演",
                                                            isFav = false,
                                                            coverUrl = org.melodist.tv.ui.components.HomeCardsCache.radarCover,
                                                            albumMid = org.melodist.tv.ui.components.HomeCardsCache.radarAlbumMid,
                                                        ),
                                                    )
                                                }

                                                "million" -> {
                                                    navigateTo(
                                                        TvScreenDestination.Playlist(
                                                            categoryId = "million",
                                                            title = "百万推荐",
                                                            subtitle = "官方高赞好歌专栏",
                                                            isFav = false,
                                                            coverUrl = org.melodist.tv.ui.components.HomeCardsCache.millionCover,
                                                        ),
                                                    )
                                                }

                                                "recent" -> {
                                                    navigateTo(
                                                        TvScreenDestination.Playlist(
                                                            categoryId = "recent",
                                                            title = "最近播放",
                                                            subtitle = "历史收听单曲列表",
                                                            isFav = false,
                                                            coverUrl = org.melodist.tv.ui.components.HomeCardsCache.recentCover,
                                                        ),
                                                    )
                                                }

                                                "playlists" -> {
                                                    navigateTo(TvScreenDestination.MediaCollection("playlists"))
                                                }

                                                "collections" -> {
                                                    navigateTo(TvScreenDestination.MediaCollection("collections"))
                                                }

                                                else -> {
                                                    navigateTo(
                                                        TvScreenDestination.Playlist(
                                                            categoryId = categoryId,
                                                            title = "歌单详情",
                                                            subtitle = "曲目列表",
                                                            isFav = false,
                                                            coverUrl = "",
                                                        ),
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }

                                is TvScreenDestination.Player -> {
                                    PlayerTvScreen(
                                        surfaceColor = globalMonetBg,
                                        onNavigateToArtist = { mid, name ->
                                            navigateTo(TvScreenDestination.Artist(mid, name))
                                        },
                                        onNavigateToAlbum = { mid, name ->
                                            navigateTo(TvScreenDestination.Album(mid, name))
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.Settings -> {
                                    SettingsTvScreen(
                                        surfaceColor = globalMonetBg,
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.MediaCollection -> {
                                    MediaCollectionTvScreen(
                                        type = dest.type,
                                        onSelectPlaylist = { playlist ->
                                            navigateTo(
                                                TvScreenDestination.Playlist(
                                                    categoryId = "playlist_detail",
                                                    title = playlist.name,
                                                    subtitle = "共 ${playlist.songCount} 首单曲",
                                                    dirId = playlist.dirId,
                                                    tid = playlist.tid,
                                                    isFav = playlist.isFav,
                                                    albumMid = "",
                                                    coverUrl = playlist.picUrl,
                                                ),
                                            )
                                        },
                                        onSelectAlbum = { album ->
                                            navigateTo(TvScreenDestination.Album(album.mid, album.title, album.coverUrl))
                                        },
                                        onNavigateToSettings = {
                                            navigateTo(TvScreenDestination.Settings)
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.Playlist -> {
                                    PlaylistTvScreen(
                                        surfaceColor = globalMonetBg,
                                        categoryId = dest.categoryId,
                                        title = dest.title,
                                        subtitle = dest.subtitle,
                                        coverUrl = dest.coverUrl,
                                        dirId = dest.dirId,
                                        tid = dest.tid,
                                        isFav = dest.isFav,
                                        albumMid = dest.albumMid,
                                        isFavoritePlaylist = (dest.categoryId == "favorites"),
                                        isReturningFromPlayer = isReturningFromPlayer,
                                        isReturningFromSubScreen = isReturningFromSubScreen,
                                        onPlayAll = {},
                                        onSongClick = {},
                                        onNavigateToPlayer = {
                                            navigateTo(TvScreenDestination.Player)
                                        },
                                        onNavigateToArtist = { mid, name ->
                                            navigateTo(TvScreenDestination.Artist(mid, name))
                                        },
                                        onNavigateToAlbum = { mid, name ->
                                            navigateTo(TvScreenDestination.Album(mid, name))
                                        },
                                        onNavigateToSettings = {
                                            navigateTo(TvScreenDestination.Settings)
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.Artist -> {
                                    ArtistTvScreen(
                                        artistMid = dest.mid,
                                        artistName = dest.name,
                                        surfaceColor = globalMonetBg,
                                        onNavigateToPlayer = {
                                            navigateTo(TvScreenDestination.Player)
                                        },
                                        onNavigateToArtist = { mid, name ->
                                            navigateTo(TvScreenDestination.Artist(mid, name))
                                        },
                                        onNavigateToAlbum = { mid, name ->
                                            navigateTo(TvScreenDestination.Album(mid, name))
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.Album -> {
                                    AlbumTvScreen(
                                        albumMid = dest.mid,
                                        albumName = dest.name,
                                        surfaceColor = globalMonetBg,
                                        isReturningFromPlayer = isReturningFromPlayer,
                                        onNavigateToPlayer = {
                                            navigateTo(TvScreenDestination.Player)
                                        },
                                        onNavigateToArtist = { mid, name ->
                                            navigateTo(TvScreenDestination.Artist(mid, name))
                                        },
                                        onNavigateToAlbum = { mid, name ->
                                            navigateTo(TvScreenDestination.Album(mid, name))
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.Acr -> {
                                    AcrTvScreen(
                                        surfaceColor = globalMonetBg,
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.Search -> {
                                    SearchTvScreen(
                                        surfaceColor = globalMonetBg,
                                        onNavigateToPlayer = {
                                            navigateTo(TvScreenDestination.Player)
                                        },
                                        onNavigateToArtist = { mid, name ->
                                            navigateTo(TvScreenDestination.Artist(mid, name))
                                        },
                                        onNavigateToAlbum = { mid, name ->
                                            navigateTo(TvScreenDestination.Album(mid, name))
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.WebDav -> {
                                    WebDavTvScreen(
                                        surfaceColor = globalMonetBg,
                                        onNavigateToPlayer = {
                                            navigateTo(TvScreenDestination.Player)
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.LocalMusic -> {
                                    LocalMusicTvScreen(
                                        surfaceColor = globalMonetBg,
                                        onNavigateToPlayer = {
                                            navigateTo(TvScreenDestination.Player)
                                        },
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }

                                is TvScreenDestination.Connect -> {
                                    ConnectTvScreen(
                                        onBack = {
                                            navigateBack()
                                        },
                                    )
                                }
                            }
                        }

                        val isScreenSaverActive by ScreenSaverManager.isScreenSaverActive.collectAsState()
                        val appSettings by org.melodist.data.AppSettingsManager.settings
                            .collectAsState()

                        if (isScreenSaverActive) {
                            ScreenSaverOverlay(
                                enablePixelShift = appSettings.enablePixelShift,
                                onDismiss = {
                                    ScreenSaverManager.dismissScreenSaver()
                                },
                            )
                        }

                        newVersionDialogResult?.let { newVersion ->
                            org.melodist.tv.ui.components.NewVersionTvDialog(
                                newVersion = newVersion,
                                onDismissRequest = { newVersionDialogResult = null },
                            )
                        }

                        activeMvArgs?.let { mvArgs ->
                            var mvDialogBackHandler by remember { mutableStateOf<(() -> Unit)?>(null) }
                            androidx.compose.ui.window.Dialog(
                                onDismissRequest = { mvDialogBackHandler?.invoke() ?: run { activeMvArgs = null } },
                                properties =
                                    androidx.compose.ui.window.DialogProperties(
                                        usePlatformDefaultWidth = false,
                                        decorFitsSystemWindows = false,
                                    ),
                            ) {
                                key(mvArgs.vid) {
                                    org.melodist.tv.ui.MvPlayerTvScreen(
                                        args = mvArgs,
                                        onBack = { activeMvArgs = null },
                                        onRegisterBackHandler = { handler -> mvDialogBackHandler = handler },
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        ScreenSaverManager.onUserInteraction()
        return super.dispatchTouchEvent(ev)
    }

    private var isMvOverlayActive: Boolean = false

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        ScreenSaverManager.onUserInteraction()
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_SPACE -> {
                    if (!isMvOverlayActive) {
                        PlaybackManager.togglePlayPause()
                        return true
                    }
                }

                android.view.KeyEvent.KEYCODE_ESCAPE -> {
                    onBackPressedDispatcher.onBackPressed()
                    return true
                }

                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (!isMvOverlayActive) {
                        PlaybackManager.togglePlayPause()
                        return true
                    }
                }

                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    PlaybackManager.playNext()
                    return true
                }

                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    PlaybackManager.playPrevious()
                    return true
                }
            }
        }
        if (event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
            event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
        ) {
            val dpadEvent =
                android.view.KeyEvent(
                    event.downTime,
                    event.eventTime,
                    event.action,
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    event.repeatCount,
                    event.metaState,
                    event.deviceId,
                    event.scanCode,
                    event.flags,
                    event.source,
                )
            try {
                return super.dispatchKeyEvent(dpadEvent)
            } catch (e: IllegalStateException) {
                android.util.Log.w("MelodistTV", "Suppressed focus exception during key dispatch", e)
                return true
            }
        }
        try {
            return super.dispatchKeyEvent(event)
        } catch (e: IllegalStateException) {
            android.util.Log.w("MelodistTV", "Suppressed focus exception during key dispatch", e)
            return true
        }
    }

    override fun onResume() {
        super.onResume()
        checkAndRefreshUserSession("onResume")
    }

    override fun onStop() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isInteractive = powerManager?.isInteractive ?: true
        if (!isInteractive) {
            // 电视屏幕已熄灭（处于休眠待机状态），强制暂停播放
            PlaybackManager.pause()
        }
        PlaybackManager.savePlaybackState()
        super.onStop()
    }

    override fun onDestroy() {
        networkCallback?.let { callback ->
            val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
        try {
            unregisterReceiver(screenPowerReceiver)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("Home", "Operation failed", e)
        }
        super.onDestroy()
    }

    private fun checkAndRequestStoragePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    val intent =
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    startActivity(intent)
                } catch (_: Exception) {
                    try {
                        val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        startActivity(intent)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w("Home", "Operation failed", e)
                    }
                }
            }
        }
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(android.Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            permissions.add(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val needed =
            permissions.filter {
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
            }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 1001)
        }
    }

    private fun requestPostNotificationsIfNonTv() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1002)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            org.melodist.data.AppLifecycleManager
                .onTrimMemoryAction
                ?.invoke(level)
        }
    }
}
