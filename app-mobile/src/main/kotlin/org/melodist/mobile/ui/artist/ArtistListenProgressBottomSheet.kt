package org.melodist.mobile.ui.artist

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.HideDialogStatusBarEffect
import org.melodist.mobile.ui.components.SongActionBottomSheet
import org.melodist.model.ArtistListenDetail
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.core.ui.R as CoreUiR

private const val INITIAL_PREVIEW_COUNT = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtistListenProgressBottomSheet(
    artistName: String,
    detail: ArtistListenDetail?,
    isLoading: Boolean,
    isLoadingMoreUnlistened: Boolean,
    isLoadingMoreListened: Boolean,
    onLoadMoreUnlistened: () -> Unit,
    onLoadMoreListened: () -> Unit,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )

    var expandUnlistened by remember { mutableStateOf(false) }
    var expandListened by remember { mutableStateOf(false) }
    val currentSong by PlaybackManager.currentSong.collectAsState()
    var actionSong by remember { mutableStateOf<Song?>(null) }
    var actionPlaylistContext by remember { mutableStateOf<List<Song>>(emptyList()) }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
    ) {
        HideDialogStatusBarEffect(hideStatusBar = isLandscape)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .heightIn(max = if (isLandscape) 340.dp else 640.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
            ) {
                Text(
                    text = "听歌完成度",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                if (artistName.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = artistName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            when {
                isLoading && detail == null -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                detail == null -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "暂无听歌完成度数据",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    val visibleUnlistened =
                        if (expandUnlistened) {
                            detail.unlistenedSongs
                        } else {
                            detail.unlistenedSongs.take(INITIAL_PREVIEW_COUNT)
                        }
                    val visibleListened =
                        if (expandListened) {
                            detail.listenedSongs
                        } else {
                            detail.listenedSongs.take(INITIAL_PREVIEW_COUNT)
                        }

                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 20.dp),
                    ) {
                        item(key = "progress_arc") {
                            ListenProgressArcHeader(
                                listenedCount = detail.listenedCount,
                                totalCount = detail.totalCount,
                                progressFraction = detail.progressFraction,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp),
                            )
                        }

                        item(key = "stats_cards") {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                ListenProgressMetricCard(
                                    label = "听歌进度",
                                    value = detail.displayPercent,
                                    modifier = Modifier.weight(1f),
                                )
                                ListenProgressMetricCard(
                                    label = "累计时长",
                                    value = detail.totalListenTime.ifBlank { "--" },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Spacer(modifier = Modifier.height(20.dp))
                        }

                        if (detail.unlistenedSongs.isNotEmpty()) {
                            item(key = "unlistened_header") {
                                ListenSongSectionHeader(
                                    title = "未听歌曲",
                                    count = null,
                                    onPlayAll = { onPlaySongs(detail.unlistenedSongs, 0) },
                                )
                            }
                            itemsIndexed(
                                items = visibleUnlistened,
                                key = { idx, song -> "unlistened_${song.songMid.ifBlank { idx.toString() }}_$idx" },
                            ) { index, song ->
                                val isCurrent = song.songMid.isNotBlank() && currentSong?.songMid == song.songMid
                                ListenProgressSongRow(
                                    song = song,
                                    isCurrentPlaying = isCurrent,
                                    onClick = { onPlaySongs(detail.unlistenedSongs, index) },
                                    onMoreClick = {
                                        actionPlaylistContext = detail.unlistenedSongs
                                        actionSong = song
                                    },
                                )
                            }
                            if (detail.unlistenedSongs.size > INITIAL_PREVIEW_COUNT || detail.hasMoreUnlistened) {
                                item(key = "unlistened_expand") {
                                    ListenSongExpandFooter(
                                        expanded = expandUnlistened,
                                        hasMoreRemote = detail.hasMoreUnlistened,
                                        isLoadingMore = isLoadingMoreUnlistened,
                                        expandLabel = "展开更多未听歌曲",
                                        collapseLabel = "收起未听歌曲",
                                        onToggle = {
                                            if (!expandUnlistened) {
                                                expandUnlistened = true
                                            } else if (detail.hasMoreUnlistened) {
                                                onLoadMoreUnlistened()
                                            } else {
                                                expandUnlistened = false
                                            }
                                        },
                                    )
                                }
                            }
                            item(key = "unlistened_spacer") {
                                Spacer(modifier = Modifier.height(12.dp))
                            }
                        }

                        if (detail.listenedSongs.isNotEmpty()) {
                            item(key = "listened_header") {
                                ListenSongSectionHeader(
                                    title = "已听歌曲",
                                    count = detail.listenedCount.takeIf { it > 0 } ?: detail.listenedSongs.size,
                                    onPlayAll = { onPlaySongs(detail.listenedSongs, 0) },
                                )
                            }
                            itemsIndexed(
                                items = visibleListened,
                                key = { idx, song -> "listened_${song.songMid.ifBlank { idx.toString() }}_$idx" },
                            ) { index, song ->
                                val isCurrent = song.songMid.isNotBlank() && currentSong?.songMid == song.songMid
                                ListenProgressSongRow(
                                    song = song,
                                    isCurrentPlaying = isCurrent,
                                    onClick = { onPlaySongs(detail.listenedSongs, index) },
                                    onMoreClick = {
                                        actionPlaylistContext = detail.listenedSongs
                                        actionSong = song
                                    },
                                )
                            }
                            if (detail.listenedSongs.size > INITIAL_PREVIEW_COUNT || detail.hasMoreListened) {
                                item(key = "listened_expand") {
                                    ListenSongExpandFooter(
                                        expanded = expandListened,
                                        hasMoreRemote = detail.hasMoreListened,
                                        isLoadingMore = isLoadingMoreListened,
                                        expandLabel = "展开更多已听歌曲",
                                        collapseLabel = "收起已听歌曲",
                                        onToggle = {
                                            if (!expandListened) {
                                                expandListened = true
                                            } else if (detail.hasMoreListened) {
                                                onLoadMoreListened()
                                            } else {
                                                expandListened = false
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    actionSong?.let { song ->
        SongActionBottomSheet(
            song = song,
            playlistContext = actionPlaylistContext,
            onDismissRequest = { actionSong = null },
        )
    }
}

@Composable
private fun ListenProgressArcHeader(
    listenedCount: Int,
    totalCount: Int,
    progressFraction: Float,
    modifier: Modifier = Modifier,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val progressColor = MaterialTheme.colorScheme.primary
    val primaryTextColor = MaterialTheme.colorScheme.onSurface
    val secondaryTextColor = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier.height(188.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier.size(184.dp),
        ) {
            val strokeWidth = 10.dp.toPx()
            val diameter = minOf(size.width, size.height) - strokeWidth
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)
            val startAngle = 155f
            val sweepAngle = 230f

            drawArc(
                color = trackColor,
                startAngle = startAngle,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
            if (progressFraction > 0f) {
                drawArc(
                    color = progressColor,
                    startAngle = startAngle,
                    sweepAngle = sweepAngle * progressFraction.coerceIn(0f, 1f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = 18.dp),
        ) {
            Text(
                text =
                    buildAnnotatedString {
                        withStyle(
                            SpanStyle(
                                fontSize = MaterialTheme.typography.displaySmall.fontSize,
                                fontWeight = FontWeight.Bold,
                                color = primaryTextColor,
                            ),
                        ) {
                            append(listenedCount.toString())
                        }
                        withStyle(
                            SpanStyle(
                                fontSize = MaterialTheme.typography.titleMedium.fontSize,
                                fontWeight = FontWeight.Medium,
                                color = secondaryTextColor,
                            ),
                        ) {
                            append("/${totalCount}首")
                        }
                    },
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "已听歌曲数",
                style = MaterialTheme.typography.bodySmall,
                color = secondaryTextColor,
            )
        }
    }
}

@Composable
private fun ListenProgressMetricCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 14.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ListenSongSectionHeader(
    title: String,
    count: Int?,
    onPlayAll: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (count != null) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "$count",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Surface(
            onClick = onPlayAll,
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow),
                    contentDescription = "播放全部",
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text(
                    text = "播放",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
private fun ListenProgressSongRow(
    song: Song,
    isCurrentPlaying: Boolean,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
) {
    val rowBg =
        if (isCurrentPlaying) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
        } else {
            androidx.compose.ui.graphics.Color.Transparent
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(rowBg)
                .clickable(onClick = onClick)
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtImage(
            coverUrl = song.coverUrl,
            songMid = song.songMid,
            contentDescription = song.name,
            shape = RoundedCornerShape(8.dp),
            elevation = 0.dp,
            modifier =
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp)),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrentPlaying) FontWeight.SemiBold else FontWeight.Normal,
                color =
                    if (isCurrentPlaying) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle =
                listOf(song.singer, song.album)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
            if (subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onMoreClick) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_more_vert),
                contentDescription = "更多操作",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ListenSongExpandFooter(
    expanded: Boolean,
    hasMoreRemote: Boolean,
    isLoadingMore: Boolean,
    expandLabel: String,
    collapseLabel: String,
    onToggle: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (isLoadingMore) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
            )
        } else {
            val showingExpand = !expanded || hasMoreRemote
            TextButton(onClick = onToggle) {
                Text(text = if (showingExpand) expandLabel else collapseLabel)
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector =
                        if (showingExpand) {
                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_down)
                        } else {
                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_up)
                        },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
