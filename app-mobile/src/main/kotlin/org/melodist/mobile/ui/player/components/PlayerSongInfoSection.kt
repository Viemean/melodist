package org.melodist.mobile.ui.player.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.melodist.model.Artist
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.core.ui.R as CoreUiR

@Composable
internal fun PlayerArtistAlbumMenuBox(
    song: Song?,
    menuContainerColor: Color,
    contentPrimary: Color,
    contentSecondary: Color,
    isDark: Boolean,
    onNavigateToArtist: (artistMid: String, artistName: String) -> Unit,
    onNavigateToAlbum: (albumMid: String, albumName: String) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isWebDavOrLocal =
        song == null ||
            song.isWebDav ||
            song.isLocal ||
            (!song.localFilePath.isNullOrBlank() && song.albumMid.isBlank() && song.singerList.none { it.mid.isNotBlank() })

    val artists =
        remember(song) {
            if (song == null) {
                emptyList()
            } else if (song.singerList.isNotEmpty()) {
                song.singerList.filter { it.name.isNotBlank() }
            } else {
                song.singer
                    .split("/", "、", "&", ",")
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .map { name -> Artist(id = 0L, mid = "", name = name) }
            }
        }

    val hasAlbum = song != null && (song.albumMid.isNotBlank() || song.album.isNotBlank())
    val canOpenMenu = !isWebDavOrLocal && (artists.isNotEmpty() || hasAlbum)
    var expanded by remember(song?.songMid) { mutableStateOf(false) }

    Box(
        modifier =
            modifier
                .wrapContentWidth()
                .clip(RoundedCornerShape(8.dp))
                .then(if (canOpenMenu) Modifier.clickable { expanded = true } else Modifier),
    ) {
        content()

        if (canOpenMenu) {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                offset = DpOffset(0.dp, 6.dp),
                shape = RoundedCornerShape(8.dp),
                containerColor = menuContainerColor,
                tonalElevation = 0.dp,
                shadowElevation = 6.dp,
                border = BorderStroke(0.75.dp, contentPrimary.copy(alpha = if (isDark) 0.12f else 0.08f)),
            ) {
                artists.forEach { artist ->
                    DropdownMenuItem(
                        modifier = Modifier.heightIn(min = 42.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        leadingIcon = {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = contentSecondary,
                            )
                        },
                        text = {
                            Text(
                                text = artist.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = contentPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = {
                            expanded = false
                            if (artist.mid.isNotBlank()) {
                                onNavigateToArtist(artist.mid, artist.name)
                            } else {
                                Toast.makeText(context, "暂无歌手详情数据", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }

                if (hasAlbum) {
                    DropdownMenuItem(
                        modifier = Modifier.heightIn(min = 42.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        leadingIcon = {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_album),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = contentSecondary,
                            )
                        },
                        text = {
                            Text(
                                text = song.album.ifBlank { "查看专辑" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = contentPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = {
                            expanded = false
                            if (song.albumMid.isNotBlank()) {
                                onNavigateToAlbum(song.albumMid, song.album)
                            } else {
                                Toast.makeText(context, "暂无专辑详情数据", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun PlayerSongInfoSection(
    song: Song?,
    isFavorite: Boolean,
    isFavSupported: Boolean,
    currentTier: AudioQualityTier,
    animatedAccentColor: Color,
    controlContainerColor: Color,
    contentPrimary: Color,
    contentSecondary: Color,
    contentTertiary: Color,
    onSongInfoClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenQualitySheet: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToArtist: (String, String) -> Unit = { _, _ -> },
    onNavigateToAlbum: (String, String) -> Unit = { _, _ -> },
    menuContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    isDark: Boolean = false,
    isFromCache: Boolean = false,
    isLandscape: Boolean = false,
    isLargeLandscape: Boolean = false,
    showAlbum: Boolean = true,
) {
    val isLocalOrWebDav =
        song?.songMid?.startsWith("webdav_") == true ||
            song?.songMid?.startsWith("local_") == true ||
            !song?.localFilePath.isNullOrBlank()

    val isListenTogetherTrial by PlaybackManager.isListenTogetherTrialActive.collectAsState()

    val badgeText =
        if (isListenTogetherTrial) {
            "试听"
        } else if (!isLocalOrWebDav && isFromCache) {
            "${AudioQualityTier.getBadge(currentTier)} · 缓存"
        } else {
            AudioQualityTier.getBadge(currentTier)
        }

    if (isLandscape) {
        // 横屏布局
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onSongInfoClick,
                    ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // 歌曲信息
            Column(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                Text(
                    text = song?.name ?: "未在播放",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = contentPrimary,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(),
                )

                Spacer(modifier = Modifier.height(2.dp))

                PlayerArtistAlbumMenuBox(
                    song = song,
                    menuContainerColor = menuContainerColor,
                    contentPrimary = contentPrimary,
                    contentSecondary = contentSecondary,
                    isDark = isDark,
                    onNavigateToArtist = onNavigateToArtist,
                    onNavigateToAlbum = onNavigateToAlbum,
                ) {
                    Text(
                        text = song?.singer?.ifBlank { "未知歌手" } ?: "未知歌手",
                        style = MaterialTheme.typography.bodySmall,
                        color = contentSecondary,
                        maxLines = 1,
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (isFavSupported) {
                    FilledTonalIconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier.size(28.dp),
                        colors =
                            IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = controlContainerColor,
                                contentColor = if (isFavorite) MaterialTheme.colorScheme.error else contentPrimary,
                            ),
                    ) {
                        Icon(
                            imageVector =
                                if (isFavorite) {
                                    ImageVector.vectorResource(
                                        CoreUiR.drawable.ic_rounded_favorite,
                                    )
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_favorite_border)
                                },
                            contentDescription = "收藏",
                            tint = if (isFavorite) MaterialTheme.colorScheme.error else contentPrimary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(3.dp))

                Surface(
                    onClick = {
                        if (isListenTogetherTrial) {
                            PlaybackManager.notifyUser("试听音乐不支持切换音质哦")
                        } else if (!isLocalOrWebDav) {
                            onOpenQualitySheet()
                        }
                    },
                    shape = RoundedCornerShape(4.dp),
                    color = animatedAccentColor.copy(alpha = 0.12f),
                    border = BorderStroke(0.75.dp, animatedAccentColor.copy(alpha = 0.35f)),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = animatedAccentColor,
                        modifier = Modifier.padding(horizontal = 4.5.dp, vertical = 1.dp),
                    )
                }
            }
        }
    } else {
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onSongInfoClick,
                    ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.Start,
            ) {
                Text(
                    text = song?.name ?: "未在播放",
                    style =
                        if (isLargeLandscape) {
                            MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp)
                        } else {
                            MaterialTheme.typography.headlineSmall
                        },
                    fontWeight = FontWeight.Bold,
                    color = contentPrimary,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(),
                )
                Spacer(modifier = Modifier.height(if (isLargeLandscape) 2.dp else 4.dp))
                PlayerArtistAlbumMenuBox(
                    song = song,
                    menuContainerColor = menuContainerColor,
                    contentPrimary = contentPrimary,
                    contentSecondary = contentSecondary,
                    isDark = isDark,
                    onNavigateToArtist = onNavigateToArtist,
                    onNavigateToAlbum = onNavigateToAlbum,
                ) {
                    Column(horizontalAlignment = Alignment.Start) {
                        Text(
                            text = song?.singer?.ifBlank { "未知歌手" } ?: "未知歌手",
                            style =
                                if (isLargeLandscape) {
                                    MaterialTheme.typography.bodyMedium
                                } else {
                                    MaterialTheme.typography.titleMedium
                                },
                            color = contentSecondary,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        if (showAlbum && !song?.album.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = song.album,
                                style = MaterialTheme.typography.bodyMedium,
                                color = contentTertiary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(start = 12.dp),
            ) {
                if (isFavSupported) {
                    FilledTonalIconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier.size(if (isLargeLandscape) 34.dp else 38.dp),
                        colors =
                            IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = controlContainerColor,
                                contentColor = if (isFavorite) MaterialTheme.colorScheme.error else contentPrimary,
                            ),
                    ) {
                        Icon(
                            imageVector =
                                if (isFavorite) {
                                    ImageVector.vectorResource(
                                        CoreUiR.drawable.ic_rounded_favorite,
                                    )
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_favorite_border)
                                },
                            contentDescription = "收藏",
                            tint = if (isFavorite) MaterialTheme.colorScheme.error else contentPrimary,
                            modifier = Modifier.size(if (isLargeLandscape) 19.dp else 22.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(if (isLargeLandscape) 4.dp else 6.dp))

                if (isLocalOrWebDav) {
                    // 静态音质标签
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = animatedAccentColor.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, animatedAccentColor.copy(alpha = 0.35f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = animatedAccentColor,
                            )
                        }
                    }
                } else {
                    // 在线音质标签
                    Surface(
                        onClick = {
                            if (isListenTogetherTrial) {
                                PlaybackManager.notifyUser("试听音乐不支持切换音质哦")
                            } else {
                                onOpenQualitySheet()
                            }
                        },
                        shape = RoundedCornerShape(6.dp),
                        color = animatedAccentColor.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, animatedAccentColor.copy(alpha = 0.35f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = animatedAccentColor,
                            )
                        }
                    }
                }
            }
        }
    }
}
