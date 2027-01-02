package org.melodist.mobile.ui.components

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.melodist.connect.model.ConnectDevice
import org.melodist.connect.model.DeviceType
import org.melodist.connect.model.RemoteControlMode
import org.melodist.data.download.DownloadManager
import org.melodist.mobile.connect.ActiveControlTarget
import org.melodist.mobile.connect.MobileConnectManager
import org.melodist.mobile.connect.dlna.DlnaCastManager
import org.melodist.mobile.connect.dlna.DlnaDevice
import org.melodist.mobile.ui.navigation.ScreenDestination
import org.melodist.model.Artist
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import java.io.File
import org.melodist.core.ui.R as CoreUiR

internal fun resolveSongLocalFilePath(song: Song): String? {
    val directPath = song.localFilePath?.takeIf { it.isNotBlank() }
    if (directPath != null && File(directPath).exists()) {
        return directPath
    }
    return DownloadManager.completedTasks.value
        .find { it.song.songMid == song.songMid }
        ?.filePath
        ?.takeIf { File(it).exists() }
}

internal fun resolveSongActionArtists(song: Song): List<Artist> =
    if (song.singerList.isNotEmpty()) {
        song.singerList
    } else {
        song.singer
            .split("/", "、", "&", ",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { name -> Artist(id = 0L, mid = "", name = name) }
    }

/**
 * 处于歌手详情页时，仅当歌曲为单歌手且就是当前页歌手时隐藏“查看歌手”；合唱歌曲保留全部歌手入口。
 */
internal fun isSingleArtistCurrentDestination(
    song: Song,
    currentDest: ScreenDestination?,
    artists: List<Artist>,
): Boolean {
    if (currentDest !is ScreenDestination.ArtistDetail) return false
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
    if (totalArtistCount > 1) return false
    val singleArtist = artists.firstOrNull()
    val isSameMid = singleArtist?.mid?.isNotBlank() == true && singleArtist.mid == currentDest.artistMid
    val isSameName =
        (singleArtist?.name?.isNotBlank() == true && singleArtist.name == currentDest.artistName) ||
            (song.singer.isNotBlank() && song.singer == currentDest.artistName)
    return isSameMid || isSameName
}

@Composable
internal fun SongActionCastDropdownMenu(
    expanded: Boolean,
    onDismissMenu: () -> Unit,
    song: Song,
    isFromPlayer: Boolean,
    playlistContext: List<Song>?,
    isTvConnected: Boolean,
    pairedDevice: ConnectDevice?,
    connectedConnectDevices: List<ConnectDevice>,
    activeControlTarget: ActiveControlTarget,
    dlnaDevices: List<DlnaDevice>,
    dlnaCastingDevice: DlnaDevice?,
    isDlnaScanning: Boolean,
    coroutineScope: CoroutineScope,
    onDismissSheet: () -> Unit,
) {
    val context = LocalContext.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissMenu,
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
                        activeControlTarget is ActiveControlTarget.Connect &&
                            activeControlTarget.deviceId == dev.id
                    val devIcon =
                        if (dev.type == DeviceType.MOBILE) {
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
                    onDismissMenu()
                    MobileConnectManager.switchActiveConnectDevice(pairedDevice.id)
                    MobileConnectManager.playOnTv(song, queue = playlistContext)
                    Toast.makeText(context, "已发送至 $tvModelName 播放", Toast.LENGTH_SHORT).show()
                    onDismissSheet()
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
                    onDismissMenu()
                    MobileConnectManager.switchActiveConnectDevice(pairedDevice.id)
                    MobileConnectManager.enqueueNextOnTv(song)
                    Toast.makeText(context, "已插播至 $tvModelName 队列", Toast.LENGTH_SHORT).show()
                    onDismissSheet()
                },
            )
            val currentPlaying = PlaybackManager.currentSong.collectAsState().value
            if (isFromPlayer || song.songMid == currentPlaying?.songMid) {
                val isTakeover =
                    MobileConnectManager.remoteControlMode.collectAsState().value == RemoteControlMode.TAKEOVER
                DropdownMenuItem(
                    text = { Text(if (isTakeover) "接管模式" else "进度接力") },
                    leadingIcon = {
                        Icon(
                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cast_connected),
                            contentDescription = null,
                        )
                    },
                    onClick = {
                        onDismissMenu()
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
                        onDismissSheet()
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
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cast_connected)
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
                                        DlnaCastManager.disconnect()
                                        Toast.makeText(context, "已断开投屏", Toast.LENGTH_SHORT).show()
                                    }
                                    onDismissMenu()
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
                            onDismissMenu()
                            Toast.makeText(context, "正在投至 ${dev.name}...", Toast.LENGTH_SHORT).show()
                            val ok = DlnaCastManager.cast(song, dev)
                            if (ok) {
                                Toast.makeText(context, "已投至 ${dev.name} 播放", Toast.LENGTH_SHORT).show()
                                onDismissSheet()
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
                    DlnaCastManager.startScan()
                },
            )
        }
    }
}

@Composable
internal fun ActionSheetItem(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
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
internal fun QuickActionButton(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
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
