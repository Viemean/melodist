package org.melodist.mobile.ui.player.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager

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

                Text(
                    text = song?.singer?.ifBlank { "未知歌手" } ?: "未知歌手",
                    style = MaterialTheme.typography.bodySmall,
                    color = contentSecondary,
                    maxLines = 1,
                )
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
                            imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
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
                            imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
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
