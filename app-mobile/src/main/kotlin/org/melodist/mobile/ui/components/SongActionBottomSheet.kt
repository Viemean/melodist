package org.melodist.mobile.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.probeSongQualities
import org.melodist.api.resolveSongMvVid
import org.melodist.connect.client.MobileConnectionState
import org.melodist.data.AppSettingsManager
import org.melodist.data.download.DownloadManager
import org.melodist.mobile.connect.MobileConnectManager
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.mobile.ui.navigation.ScreenDestination
import org.melodist.model.Artist
import org.melodist.model.QualityOption
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.playback.SleepTimerManager
import java.io.File
import java.util.Locale
import org.melodist.core.ui.R as CoreUiR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongActionBottomSheet(
    song: Song,
    onDismissRequest: () -> Unit,
    showNextPlay: Boolean = true,
    showFavorite: Boolean = true,
    isFromPlayer: Boolean = false,
    showArtistAndAlbum: Boolean = true,
    showTvCast: Boolean = true,
    onViewCover: (() -> Unit)? = null,
    showTogether: Boolean = isFromPlayer && onViewCover != null,
    showSleepTimer: Boolean = isFromPlayer && onViewCover != null,
    onRemoveFromQueue: (() -> Unit)? = null,
    onDeleteLocalFile: ((Song) -> Unit)? = null,
    onNavigate: ((() -> Unit) -> Unit)? = null,
    playlistContext: List<Song>? = null,
) {
    fun performNavigation(navigateAction: () -> Unit) {
        if (onNavigate != null) {
            onNavigate(navigateAction)
        } else {
            navigateAction()
        }
    }
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val navController = LocalAppNavigation.current
    val favoriteMids by PlaybackManager.favoriteSongMids.collectAsState()
    val isFavorite = favoriteMids.contains(song.songMid)

    var showArtistSelectDialog by remember { mutableStateOf(false) }
    var showDownloadQualityDialog by remember { mutableStateOf(false) }
    var showPermissionDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var showSongInfoSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var showCommentsSheet by remember { mutableStateOf(false) }
    var showDiarySheet by remember { mutableStateOf(false) }
    var showListenTogetherSheet by remember { mutableStateOf(false) }
    var showSleepTimerSelectDialog by remember { mutableStateOf(false) }
    var showSleepTimerActiveConfirmDialog by remember { mutableStateOf(false) }
    val isSleepTimerActive by SleepTimerManager.isTimerActive.collectAsState()
    val sleepTimerRemainingSeconds by SleepTimerManager.remainingSeconds.collectAsState()
    val isSleepTimerWaitingForSongEnd by SleepTimerManager.isWaitingForSongEnd.collectAsState()

    val connectState by MobileConnectManager.connectionState.collectAsState()
    val connectSessionsState by MobileConnectManager.sessionsState.collectAsState()
    val activeControlTarget by MobileConnectManager.activeControlTarget.collectAsState()
    val connectedConnectDevices =
        remember(connectSessionsState) {
            connectSessionsState.values.mapNotNull { (it as? MobileConnectionState.Paired)?.targetDevice }
        }
    val isTvConnected = connectedConnectDevices.isNotEmpty()
    val pairedDevice =
        (connectState as? MobileConnectionState.Paired)?.targetDevice
            ?: connectedConnectDevices.firstOrNull()
    var showTvMenu by remember { mutableStateOf(false) }

    val dlnaCastingDevice by org.melodist.mobile.connect.dlna.DlnaCastManager.castingDevice
        .collectAsState()
    val dlnaDevices by org.melodist.mobile.connect.dlna.DlnaCastManager.discoveredDevices
        .collectAsState()
    val isDlnaScanning by org.melodist.mobile.connect.dlna.DlnaCastManager.isScanning
        .collectAsState()
    val isCastActive = (isTvConnected && pairedDevice != null) || dlnaCastingDevice != null

    LaunchedEffect(showTvMenu) {
        if (showTvMenu) {
            org.melodist.mobile.connect.dlna.DlnaCastManager
                .startScan()
        }
    }

    val localFilePath =
        remember(song) {
            val directPath = song.localFilePath?.takeIf { it.isNotBlank() }
            if (directPath != null && File(directPath).exists()) {
                directPath
            } else {
                DownloadManager.completedTasks.value.find { it.song.songMid == song.songMid }?.filePath?.takeIf {
                    File(it).exists()
                }
            }
        }

    var probedQualityOptions by remember(song.songMid) { mutableStateOf<List<QualityOption>>(emptyList()) }
    var isProbing by remember(song.songMid) { mutableStateOf(false) }

    var resolvedMvVid by remember(song.songMid, song.mvVid) { mutableStateOf(song.mvVid) }

    LaunchedEffect(song.songMid, song.mvVid) {
        if (!song.isLocal && !song.isWebDav && resolvedMvVid.isBlank() && song.songMid.isNotBlank()) {
            val fetched = withContext(Dispatchers.IO) { MusicApiService().resolveSongMvVid(song.songMid) }
            if (fetched.isNotBlank()) {
                resolvedMvVid = fetched
            }
        }
    }

    LaunchedEffect(showDownloadQualityDialog, song.songMid) {
        if (showDownloadQualityDialog) {
            val isPureLocal =
                org.melodist.playback.PlaybackSourceResolver
                    .isPureLocalOrWebDav(song)
            if (isPureLocal) {
                return@LaunchedEffect
            }

            val playingSong = PlaybackManager.currentSong.value
            val globalProbed = PlaybackManager.probedQualityOptions.value
            if (playingSong?.songMid == song.songMid && globalProbed.size > 1) {
                probedQualityOptions = globalProbed
                return@LaunchedEffect
            }

            if (probedQualityOptions.size > 1) {
                return@LaunchedEffect
            }

            isProbing = true
            try {
                val probed =
                    withContext(Dispatchers.IO) {
                        val api = MusicApiService()
                        api.probeSongQualities(song.songMid, song.effectiveMediaMid)
                    }
                if (probed.isNotEmpty()) {
                    probedQualityOptions = probed
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("SongActionBottomSheet", "Operation failed", e)
            } finally {
                isProbing = false
            }
        }
    }

    val artists =
        remember(song) {
            if (song.singerList.isNotEmpty()) {
                song.singerList
            } else {
                song.singer.split("/", "、", "&", ",").map { it.trim() }.filter { it.isNotBlank() }.map { name ->
                    Artist(id = 0L, mid = "", name = name)
                }
            }
        }

    val currentDest = navController.currentDestination

    // 处于专辑界面时隐藏“查看专辑”选项
    val isCurrentAlbumPage = currentDest is ScreenDestination.AlbumDetail

    // 处于歌手界面时：仅当歌曲是单个歌手且为当前歌手时才隐藏“查看歌手”；多位歌手合唱时完整保留所有歌手
    val isSingleArtistCurrentPage =
        remember(song, currentDest, artists) {
            if (currentDest is ScreenDestination.ArtistDetail) {
                val totalArtistCount =
                    if (artists.isNotEmpty()) {
                        artists.size
                    } else {
                        song.singer
                            .split("/", "、", "&", ",")
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .size
                    }
                if (totalArtistCount <= 1) {
                    val singleArtist = artists.firstOrNull()
                    val isSameMid = singleArtist?.mid?.isNotBlank() == true && singleArtist.mid == currentDest.artistMid
                    val isSameName =
                        (singleArtist?.name?.isNotBlank() == true && singleArtist.name == currentDest.artistName) ||
                            (song.singer.isNotBlank() && song.singer == currentDest.artistName)
                    isSameMid || isSameName
                } else {
                    false
                }
            } else {
                false
            }
        }

    val isWebDavOrLocal =
        song.isWebDav || song.isLocal || (!song.localFilePath.isNullOrBlank() && song.albumMid.isBlank() && song.singerList.none { it.mid.isNotBlank() })

    val canShowArtistAction =
        remember(showArtistAndAlbum, isSingleArtistCurrentPage, artists, song, isWebDavOrLocal) {
            if (!showArtistAndAlbum || isWebDavOrLocal || isSingleArtistCurrentPage) {
                false
            } else {
                artists.isNotEmpty() || song.singer.isNotBlank()
            }
        }

    val candidateArtists = artists

    val scrollState = rememberScrollState()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val maxSheetHeight = configuration.screenHeightDp.dp * (if (isLandscape) 0.9f else 0.82f)

    val flingConnection =
        remember {
            object : NestedScrollConnection {
                override suspend fun onPostFling(
                    consumed: Velocity,
                    available: Velocity,
                ): Velocity =
                    if (available.y < 0f) {
                        Velocity(x = 0f, y = available.y)
                    } else {
                        super.onPostFling(consumed, available)
                    }
            }
        }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        dragHandle = {
            HideDialogStatusBarEffect(hideStatusBar = isFromPlayer && isLandscape)
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier =
                        Modifier
                            .size(width = 32.dp, height = 4.dp)
                            .align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    shape = CircleShape,
                ) {}
            }
        },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .nestedScroll(flingConnection)
                    .verticalScroll(scrollState)
                    .navigationBarsPadding()
                    .padding(bottom = 32.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlbumArtImage(
                    coverUrl = song.thumbnailCoverUrl,
                    candidates = song.thumbnailCandidates,
                    songMid = song.songMid,
                    contentDescription = song.name,
                    shape = RoundedCornerShape(10.dp),
                    elevation = 4.dp,
                    placeholderIconSize = 28.dp,
                    modifier = Modifier.size(56.dp),
                )

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    val subtitleText =
                        if (song.album.isNotBlank()) {
                            "${song.singer.ifBlank { "未知歌手" }} · ${song.album}"
                        } else {
                            song.singer.ifBlank { "未知歌手" }
                        }
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val hasQuickActions =
                onViewCover != null ||
                    (showFavorite && !isWebDavOrLocal) ||
                    showTvCast ||
                    (!song.isLocal && !song.isWebDav)

            if (hasQuickActions) {
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showFavorite && !isWebDavOrLocal) {
                        QuickActionButton(
                            icon =
                                if (isFavorite) {
                                    ImageVector.vectorResource(
                                        CoreUiR.drawable.ic_rounded_favorite,
                                    )
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_favorite_border)
                                },
                            title = if (isFavorite) "取消收藏" else "收藏",
                            tint = if (isFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            containerColor =
                                if (isFavorite) {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                            modifier = Modifier.weight(1f),
                            onClick = {
                                PlaybackManager.toggleSongFavorite(song)
                                Toast.makeText(context, if (isFavorite) "已取消收藏" else "已添加到收藏", Toast.LENGTH_SHORT).show()
                                onDismissRequest()
                            },
                        )
                    }

                    if (showTvCast) {
                        Box(modifier = Modifier.weight(1f)) {
                            QuickActionButton(
                                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv),
                                title = "投屏",
                                tint = if (isCastActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                containerColor =
                                    if (isCastActive) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    showTvMenu = true
                                },
                            )

                            DropdownMenu(
                                expanded = showTvMenu,
                                onDismissRequest = { showTvMenu = false },
                            ) {
                                val hasTvConnect = isTvConnected && pairedDevice != null
                                if (hasTvConnect) {
                                    if (connectedConnectDevices.size > 1) {
                                        Text(
                                            text = "设备列表",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        )
                                        connectedConnectDevices.forEach { dev ->
                                            val isSelectedDev =
                                                activeControlTarget is org.melodist.mobile.connect.ActiveControlTarget.Connect &&
                                                    (activeControlTarget as org.melodist.mobile.connect.ActiveControlTarget.Connect).deviceId == dev.id
                                            val devIcon =
                                                if (dev.type == org.melodist.connect.model.DeviceType.MOBILE) {
                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_smartphone)
                                                } else {
                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv)
                                                }
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = dev.name,
                                                        color =
                                                            if (isSelectedDev) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                MaterialTheme.colorScheme.onSurface
                                                            },
                                                        fontWeight = if (isSelectedDev) FontWeight.SemiBold else FontWeight.Normal,
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = devIcon,
                                                        contentDescription = null,
                                                        tint =
                                                            if (isSelectedDev) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                MaterialTheme.colorScheme.onSurfaceVariant
                                                            },
                                                    )
                                                },
                                                onClick = {
                                                    MobileConnectManager.switchActiveConnectDevice(dev.id)
                                                    Toast.makeText(context, "已切换至 ${dev.name}", Toast.LENGTH_SHORT).show()
                                                },
                                            )
                                        }
                                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                    }

                                    val tvModelName =
                                        if (pairedDevice.name.contains("(") && pairedDevice.name.contains(")")) {
                                            pairedDevice.name.substringAfter("(").substringBeforeLast(")")
                                        } else {
                                            pairedDevice.name
                                                .removePrefix("Melodist TV")
                                                .trim()
                                                .ifBlank { pairedDevice.name }
                                        }
                                    Text(
                                        text = tvModelName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    )
                                    DropdownMenuItem(
                                        text = { Text("立即在该设备播放") },
                                        leadingIcon = { Icon(ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow), contentDescription = null) },
                                        onClick = {
                                            showTvMenu = false
                                            MobileConnectManager.switchActiveConnectDevice(pairedDevice.id)
                                            MobileConnectManager.playOnTv(song, queue = playlistContext)
                                            Toast.makeText(context, "已发送至 $tvModelName 播放", Toast.LENGTH_SHORT).show()
                                            onDismissRequest()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("稍后在该设备播放") },
                                        leadingIcon = {
                                            Icon(
                                                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_playlist_play),
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            showTvMenu = false
                                            MobileConnectManager.switchActiveConnectDevice(pairedDevice.id)
                                            MobileConnectManager.enqueueNextOnTv(song)
                                            Toast.makeText(context, "已插播至 $tvModelName 队列", Toast.LENGTH_SHORT).show()
                                            onDismissRequest()
                                        },
                                    )
                                    val currentPlaying = PlaybackManager.currentSong.collectAsState().value
                                    if (isFromPlayer || song.songMid == currentPlaying?.songMid) {
                                        val isTakeover =
                                            MobileConnectManager.remoteControlMode.collectAsState().value ==
                                                org.melodist.connect.model.RemoteControlMode.TAKEOVER
                                        DropdownMenuItem(
                                            text = { Text(if (isTakeover) "接管模式" else "进度接力") },
                                            leadingIcon = {
                                                Icon(
                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cast_connected),
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                showTvMenu = false
                                                MobileConnectManager.switchActiveConnectDevice(pairedDevice.id)
                                                if (isTakeover) {
                                                    Toast
                                                        .makeText(
                                                            context,
                                                            "当前处于全面接管模式，播放直通 $tvModelName",
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                } else {
                                                    MobileConnectManager.relayCurrentPlaybackToTv()
                                                    Toast
                                                        .makeText(
                                                            context,
                                                            "已接力至 $tvModelName 播放",
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                }
                                                onDismissRequest()
                                            },
                                        )
                                    }
                                }

                                if (dlnaDevices.isNotEmpty()) {
                                    Text(
                                        text = "DLNA 设备",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    )
                                    dlnaDevices.forEach { dev ->
                                        val isThisDevCasting = dlnaCastingDevice?.controlUrl == dev.controlUrl
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    val nameColor =
                                                        if (isThisDevCasting) {
                                                            MaterialTheme.colorScheme.primary
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurface
                                                        }
                                                    Text(
                                                        text = dev.name,
                                                        color = nameColor,
                                                        fontWeight = if (isThisDevCasting) FontWeight.SemiBold else FontWeight.Normal,
                                                    )
                                                    if (isThisDevCasting) {
                                                        Text(
                                                            text = "投屏中",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
                                                        )
                                                    }
                                                }
                                            },
                                            leadingIcon = {
                                                val iconTint =
                                                    if (isThisDevCasting) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    }
                                                Icon(
                                                    imageVector =
                                                        if (isThisDevCasting) {
                                                            ImageVector.vectorResource(
                                                                CoreUiR.drawable.ic_rounded_cast_connected,
                                                            )
                                                        } else {
                                                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv)
                                                        },
                                                    contentDescription = null,
                                                    tint = iconTint,
                                                )
                                            },
                                            trailingIcon = {
                                                if (isThisDevCasting) {
                                                    Surface(
                                                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                                                        shape = RoundedCornerShape(6.dp),
                                                        onClick = {
                                                            coroutineScope.launch {
                                                                org.melodist.mobile.connect.dlna.DlnaCastManager
                                                                    .disconnect()
                                                                Toast.makeText(context, "已断开投屏", Toast.LENGTH_SHORT).show()
                                                            }
                                                            showTvMenu = false
                                                        },
                                                    ) {
                                                        Text(
                                                            text = "断开",
                                                            color = MaterialTheme.colorScheme.error,
                                                            fontWeight = FontWeight.SemiBold,
                                                            style = MaterialTheme.typography.labelMedium,
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                        )
                                                    }
                                                }
                                            },
                                            onClick = {
                                                coroutineScope.launch {
                                                    showTvMenu = false
                                                    Toast.makeText(context, "正在投至 ${dev.name}...", Toast.LENGTH_SHORT).show()
                                                    val ok =
                                                        org.melodist.mobile.connect.dlna.DlnaCastManager
                                                            .cast(song, dev)
                                                    if (ok) {
                                                        Toast.makeText(context, "已投至 ${dev.name} 播放", Toast.LENGTH_SHORT).show()
                                                        onDismissRequest()
                                                    } else {
                                                        Toast.makeText(context, "投屏失败，请检查电视投屏设置", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                        )
                                    }
                                } else if (!hasTvConnect) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (isDlnaScanning) "正在搜索投屏设备..." else "未发现可用电视设备",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            org.melodist.mobile.connect.dlna.DlnaCastManager
                                                .startScan()
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (onViewCover != null) {
                        QuickActionButton(
                            icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_image),
                            title = "查看大图",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onDismissRequest()
                                onViewCover()
                            },
                        )
                    }

                    if (!song.isLocal && !song.isWebDav) {
                        val isDownloaded = localFilePath != null
                        QuickActionButton(
                            icon =
                                if (isDownloaded) {
                                    ImageVector.vectorResource(
                                        CoreUiR.drawable.ic_rounded_file_download_done,
                                    )
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_download)
                                },
                            title = if (isDownloaded) "重新下载" else "下载歌曲",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showDownloadQualityDialog = true
                            },
                        )
                    }

                    if (!song.isLocal && !song.isWebDav) {
                        QuickActionButton(
                            icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_queue_music),
                            title = "添加歌单",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (!UserSession.isLoggedIn) {
                                    Toast.makeText(context, "请先登录账号", Toast.LENGTH_SHORT).show()
                                    return@QuickActionButton
                                }
                                showAddToPlaylistDialog = true
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            } else {
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (showNextPlay) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_playlist_play),
                    title = "稍后播放",
                    onClick = {
                        PlaybackManager.insertNextPlay(song)
                        Toast.makeText(context, "已加入稍后播放", Toast.LENGTH_SHORT).show()
                        onDismissRequest()
                    },
                )
            }

            if (!isWebDavOrLocal) {
                val hasMv = resolvedMvVid.isNotBlank()
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_music_video),
                    title = "播放 MV",
                    enabled = hasMv,
                    tint =
                        if (hasMv) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                    onClick = {
                        onDismissRequest()
                        navController.navigateToMv(
                            vid = resolvedMvVid,
                            title = song.name,
                            artist = song.singer,
                            coverUrl = song.coverUrl,
                        )
                    },
                )
            }

            if (showSleepTimer) {
                val formattedRemaining =
                    if (sleepTimerRemainingSeconds > 0) {
                        val hours = sleepTimerRemainingSeconds / 3600
                        val minutes = (sleepTimerRemainingSeconds % 3600) / 60
                        val seconds = sleepTimerRemainingSeconds % 60
                        if (hours > 0) {
                            String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
                        } else {
                            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
                        }
                    } else {
                        null
                    }
                val sleepTimerSubtitle =
                    when {
                        !isSleepTimerActive -> null
                        isSleepTimerWaitingForSongEnd -> "播完当前歌曲后停止"
                        formattedRemaining != null -> "剩余 $formattedRemaining"
                        else -> "已开启"
                    }
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_timer),
                    title = "倒计时",
                    subtitle = sleepTimerSubtitle,
                    onClick = {
                        if (SleepTimerManager.isTimerActive.value) {
                            showSleepTimerActiveConfirmDialog = true
                        } else {
                            showSleepTimerSelectDialog = true
                        }
                    },
                )
            }

            if (canShowArtistAction) {
                val displaySubtitle =
                    if (currentDest is ScreenDestination.ArtistDetail) {
                        candidateArtists.joinToString(" / ") { it.name }
                    } else {
                        song.singer.ifBlank { null }
                    }

                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                    title = "查看歌手",
                    subtitle = displaySubtitle,
                    onClick = {
                        if (candidateArtists.size > 1) {
                            showArtistSelectDialog = true
                        } else {
                            val targetArtist = candidateArtists.firstOrNull()
                            val targetMid = targetArtist?.mid.orEmpty()
                            val targetName = targetArtist?.name?.ifBlank { song.singer } ?: song.singer
                            if (targetMid.isNotBlank()) {
                                onDismissRequest()
                                performNavigation {
                                    navController.navigateToArtist(targetMid, targetName)
                                }
                            } else {
                                Toast.makeText(context, "暂无歌手详情数据", Toast.LENGTH_SHORT).show()
                                onDismissRequest()
                            }
                        }
                    },
                )
            }

            if (showArtistAndAlbum && !isWebDavOrLocal && !isCurrentAlbumPage && (song.albumMid.isNotBlank() || song.album.isNotBlank())) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_album),
                    title = "查看专辑",
                    subtitle = song.album.ifBlank { null },
                    onClick = {
                        if (song.albumMid.isNotBlank()) {
                            onDismissRequest()
                            performNavigation {
                                navController.navigateToAlbum(song.albumMid, song.album)
                            }
                        } else {
                            Toast.makeText(context, "暂无专辑详情数据", Toast.LENGTH_SHORT).show()
                            onDismissRequest()
                        }
                    },
                )
            }

            if (!song.isLocal && !song.isWebDav) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_comment),
                    title = "查看评论",
                    onClick = {
                        showCommentsSheet = true
                    },
                )
            }

            if (showTogether && !song.isLocal && !song.isWebDav && song.songMid.isNotBlank() && UserSession.isLoggedIn) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_headphones),
                    title = "一起听",
                    onClick = {
                        showListenTogetherSheet = true
                    },
                )
            }

            if (!song.isLocal && !song.isWebDav && song.songMid.isNotBlank() && UserSession.isLoggedIn) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_history),
                    title = "歌曲回忆",
                    onClick = {
                        showDiarySheet = true
                    },
                )
            }

            if (isFromPlayer || song.isLocal || localFilePath != null) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_info),
                    title = "查看信息",
                    onClick = {
                        showSongInfoSheet = true
                    },
                )
            }

            ActionSheetItem(
                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_share),
                title = "分享链接",
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val content =
                        buildString {
                            append("${song.name} - ${song.singer}")
                            if (!song.isLocal && !song.isWebDav && song.songMid.isNotBlank()) {
                                append("\nhttps://y.qq.com/n/ryqq/songDetail/${song.songMid}")
                            }
                        }
                    val clip = ClipData.newPlainText("song", content)
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(context, "已复制分享链接", Toast.LENGTH_SHORT).show()
                    onDismissRequest()
                },
            )

            if (localFilePath != null) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_delete_forever),
                    title = "删除本地文件",
                    tint = MaterialTheme.colorScheme.error,
                    onClick = {
                        showDeleteConfirmDialog = true
                    },
                )
            }

            if (onRemoveFromQueue != null) {
                ActionSheetItem(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_delete_outline),
                    title = "从当前队列移除",
                    tint = MaterialTheme.colorScheme.error,
                    onClick = {
                        onRemoveFromQueue()
                        onDismissRequest()
                    },
                )
            }
        }
    }

    SongActionSecondaryDialogs(
        song = song,
        localFilePath = localFilePath,
        showDeleteConfirmDialog = showDeleteConfirmDialog,
        onDismissDeleteConfirmDialog = { showDeleteConfirmDialog = false },
        onDeleteConfirmed = {
            onDeleteLocalFile?.invoke(song)
            onDismissRequest()
        },
        showArtistSelectDialog = showArtistSelectDialog,
        candidateArtists = candidateArtists,
        onDismissArtistSelectDialog = { showArtistSelectDialog = false },
        onArtistSelected = { artist ->
            showArtistSelectDialog = false
            onDismissRequest()
            if (artist.mid.isNotBlank()) {
                performNavigation {
                    navController.navigateToArtist(artist.mid, artist.name)
                }
            } else {
                Toast.makeText(context, "暂无歌手详情数据", Toast.LENGTH_SHORT).show()
            }
        },
        showPermissionDialog = showPermissionDialog,
        onDismissPermissionDialog = {
            showPermissionDialog = false
            onDismissRequest()
        },
        onRequestStoragePermission = {
            DownloadManager.requestStoragePermission(context)
        },
        showAddToPlaylistDialog = showAddToPlaylistDialog,
        onDismissAddToPlaylistDialog = { showAddToPlaylistDialog = false },
        onAddToPlaylistSuccess = { onDismissRequest() },
        showCommentsSheet = showCommentsSheet,
        onDismissCommentsSheet = { showCommentsSheet = false },
        showSongInfoSheet = showSongInfoSheet,
        onDismissSongInfoSheet = { showSongInfoSheet = false },
        showDiarySheet = showDiarySheet,
        onDismissDiarySheet = { showDiarySheet = false },
        showListenTogetherSheet = showListenTogetherSheet,
        onDismissListenTogetherSheet = { showListenTogetherSheet = false },
    )

    if (showDownloadQualityDialog) {
        val currentPreferredTier =
            AppSettingsManager.settings
                .collectAsState()
                .value.preferredQualityTier
        val currentPlayingSong by PlaybackManager.currentSong.collectAsState()
        val currentPlayingTier by PlaybackManager.currentTier.collectAsState()

        val initialTier =
            if (!currentPlayingSong?.songMid.isNullOrBlank() && currentPlayingSong?.songMid == song.songMid) {
                currentPlayingTier
            } else {
                currentPreferredTier
            }

        AudioQualityBottomSheet(
            title = "选择下载音质",
            currentTier = initialTier,
            availableTiers = song.availableTiers.toSet(),
            probedQualityOptions = probedQualityOptions,
            songDurationSec = song.durationSeconds,
            isProbing = isProbing,
            targetSong = song,
            onSelectTier = { selectedTier ->
                showDownloadQualityDialog = false
                if (!DownloadManager.hasStoragePermission(context)) {
                    showPermissionDialog = true
                } else {
                    DownloadManager.downloadSong(song, preferredTier = selectedTier)
                    onDismissRequest()
                }
            },
            onDismissRequest = { showDownloadQualityDialog = false },
        )
    }

    SleepTimerSelectDialog(
        visible = showSleepTimerSelectDialog,
        onDismissRequest = { showSleepTimerSelectDialog = false },
    )

    SleepTimerActiveConfirmDialog(
        visible = showSleepTimerActiveConfirmDialog,
        onDismissRequest = { showSleepTimerActiveConfirmDialog = false },
        onResetTimer = { showSleepTimerSelectDialog = true },
    )
}

@Composable
private fun ActionSheetItem(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = tint,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuickActionButton(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        modifier = modifier.height(64.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 2.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
