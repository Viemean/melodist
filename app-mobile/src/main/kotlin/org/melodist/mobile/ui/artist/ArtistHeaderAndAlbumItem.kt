package org.melodist.mobile.ui.artist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import org.melodist.api.MusicApiService
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.model.Album
import org.melodist.model.ArtistAlbumFilter
import org.melodist.model.ArtistListenProgress
import org.melodist.model.ArtistSongTab
import org.melodist.model.MvItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ArtistProfileSection(
    avatarCandidates: List<String>,
    displayName: String,
    totalSongs: Int,
    songCount: Int,
    brief: String,
    isBriefExpanded: Boolean,
    onToggleBrief: () -> Unit,
    totalAlbums: Int,
    onAvatarClick: () -> Unit = {},
    listenProgress: ArtistListenProgress? = null,
    onOpenListenProgress: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            var candidateIndex by remember(avatarCandidates) { mutableIntStateOf(0) }
            val currentAvatarUrl = avatarCandidates.getOrNull(candidateIndex)
            Box(
                modifier =
                    Modifier
                        .size(80.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .let { base ->
                            if (currentAvatarUrl != null) base.clickable(onClick = onAvatarClick) else base
                        },
                contentAlignment = Alignment.Center,
            ) {
                if (currentAvatarUrl != null) {
                    AsyncImage(
                        model = currentAvatarUrl,
                        contentDescription = displayName,
                        contentScale = ContentScale.Crop,
                        onError = { candidateIndex++ },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp),
                )
                val songCountDisplay = if (totalSongs > 0) totalSongs else songCount
                if (songCountDisplay > 0 || totalAlbums > 0) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (songCountDisplay > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MusicNote,
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "${songCountDisplay}首单曲",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (totalAlbums > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Album,
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "${totalAlbums}张专辑",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                val hasListenProgress = listenProgress != null && listenProgress.totalCount > 0
                AnimatedVisibility(
                    visible = hasListenProgress,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    if (listenProgress != null) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = onOpenListenProgress)
                                    .padding(horizontal = 2.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LinearProgressIndicator(
                                progress = { listenProgress.progressFraction },
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .height(7.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                strokeCap = StrokeCap.Round,
                                gapSize = 3.dp,
                            )
                            Text(
                                text = "已听 ${listenProgress.displayPercent}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (brief.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = brief,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = if (isBriefExpanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClick = onToggleBrief),
            )
        }
    }
}

@Composable
internal fun ArtistControlsBar(
    contentTab: ArtistContentTab,
    onTabChange: (ArtistContentTab) -> Unit,
    isHotOrder: Boolean,
    onOrderChange: (Boolean) -> Unit,
    isFollowed: Boolean,
    onOpenMedal: () -> Unit,
    onToggleFollow: () -> Unit,
    songTabs: List<ArtistSongTab> = emptyList(),
    selectedSongTabId: String = "song_sing",
    onSelectSongTab: (String) -> Unit = {},
    canFilterVersions: Boolean = false,
    excludedVersionCount: Int = 0,
    onOpenVersionFilter: () -> Unit = {},
    albumFilterTypes: List<ArtistAlbumFilter> = emptyList(),
    selectedAlbumFilterId: Int = 0,
    onSelectAlbumFilter: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = contentTab == ArtistContentTab.Songs,
                    onClick = {
                        if (contentTab == ArtistContentTab.Songs) {
                            onOrderChange(!isHotOrder)
                        } else {
                            onTabChange(ArtistContentTab.Songs)
                        }
                    },
                    label = { Text(if (isHotOrder) "热门" else "最新") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.SwapVert,
                            contentDescription = "切换排序",
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                FilterChip(
                    selected = contentTab == ArtistContentTab.Albums,
                    onClick = {
                        onTabChange(ArtistContentTab.Albums)
                    },
                    label = {
                        Text("专辑")
                    },
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = onOpenMedal,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WorkspacePremium,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("徽章", style = MaterialTheme.typography.labelMedium)
                }

                if (isFollowed) {
                    FilledTonalButton(
                        onClick = onToggleFollow,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("已关注", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    OutlinedButton(
                        onClick = onToggleFollow,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FavoriteBorder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("关注", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        if (contentTab == ArtistContentTab.Songs && (canFilterVersions || songTabs.size > 1)) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canFilterVersions) {
                    FilterChip(
                        selected = excludedVersionCount > 0,
                        onClick = onOpenVersionFilter,
                        label = {
                            Text(
                                if (excludedVersionCount > 0) "已屏蔽 $excludedVersionCount" else "屏蔽",
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector =
                                    if (excludedVersionCount > 0) Icons.Rounded.VisibilityOff else Icons.Rounded.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                }
                if (songTabs.size > 1) {
                    songTabs.forEach { tab ->
                        val isSelected = tab.tabId == selectedSongTabId
                        val labelText =
                            if (tab.count > 0) {
                                "${tab.name} ${tab.count}"
                            } else {
                                tab.name
                            }
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectSongTab(tab.tabId) },
                            label = { Text(labelText) },
                        )
                    }
                }
            }
        } else if (contentTab == ArtistContentTab.Albums && albumFilterTypes.size > 1) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                albumFilterTypes.forEach { filter ->
                    FilterChip(
                        selected = filter.id == selectedAlbumFilterId,
                        onClick = { onSelectAlbumFilter(filter.id) },
                        label = { Text(filter.title) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun AlbumListItem(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverUrl =
        remember(album.mid) {
            album.coverUrl.ifBlank {
                if (album.mid.isNotBlank()) MusicApiService.getAlbumCoverUrl(album.mid) else ""
            }
        }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtImage(
            coverUrl = coverUrl,
            contentDescription = album.name,
            modifier = Modifier.size(56.dp),
            shape = RoundedCornerShape(8.dp),
            elevation = 2.dp,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = album.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(4.dp))
            val subtitle =
                buildString {
                    if (album.artist.isNotBlank()) {
                        append(album.artist)
                    }
                    if (album.songCount > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("${album.songCount}首")
                    }
                }
            if (subtitle.isNotBlank()) {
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
internal fun MvListItem(
    mv: MvItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(112.dp)
                    .height(63.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            if (mv.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = mv.coverUrl,
                    contentDescription = mv.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (mv.durationSeconds > 0) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(4.dp),
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp),
                ) {
                    Text(
                        text = mv.durationFormatted,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = mv.title.ifBlank { "未命名 MV" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(4.dp))
            val meta =
                buildList {
                    if (mv.playCount > 0L) {
                        add("${formatMvPlayCount(mv.playCount)}次播放")
                    }
                    if (mv.publishTimeSeconds > 0L) {
                        add(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(mv.publishTimeSeconds * 1000L)))
                    }
                }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun formatMvPlayCount(count: Long): String =
    when {
        count >= 100_000_000L -> String.format(Locale.US, "%.1f亿", count / 100_000_000.0)
        count >= 10_000L -> String.format(Locale.US, "%.1f万", count / 10_000.0)
        else -> count.toString()
    }
