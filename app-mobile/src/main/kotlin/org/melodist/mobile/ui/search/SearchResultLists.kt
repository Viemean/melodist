package org.melodist.mobile.ui.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.model.Album
import org.melodist.model.Artist
import org.melodist.model.Playlist
import org.melodist.model.Song
import org.melodist.model.SongSearchItem
import org.melodist.model.UserSummary

@Composable
private fun SearchEmptyResultBox(message: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun LazyListScope.searchCountHeaderItem(
    key: String,
    text: String,
) {
    item(key = key) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun LazyListScope.searchLoadMoreFooterItem(
    key: String,
    isLoadingMore: Boolean,
) {
    if (!isLoadingMore) return
    item(key = key) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp,
            )
        }
    }
}

@Composable
internal fun SearchCorrectionBanner(
    correctedQuery: String,
    onSearchOriginal: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "已为你展示「$correctedQuery」的结果",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onSearchOriginal,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "仍搜原词",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
internal fun SearchSongVersionsBlock(
    otherVersions: List<Song>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onPlayVersion: (Song) -> Unit,
    onMoreVersion: (Song) -> Unit,
) {
    if (otherVersions.isEmpty()) return
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .padding(start = 68.dp, end = 16.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (expanded) "收起其他版本" else "展开 ${otherVersions.size} 个其他版本",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.width(2.dp))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
        }

        if (expanded) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(10.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 12.dp, top = 2.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    otherVersions.forEach { versionSong ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onPlayVersion(versionSong) }
                                    .padding(start = 10.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AlbumArtImage(
                                coverUrl = versionSong.thumbnailCoverUrl,
                                candidates = versionSong.thumbnailCandidates,
                                songMid = versionSong.songMid,
                                contentDescription = versionSong.name,
                                shape = RoundedCornerShape(6.dp),
                                placeholderIconSize = 16.dp,
                                modifier = Modifier.size(36.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = versionSong.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub =
                                    listOf(versionSong.singer, versionSong.album)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · ")
                                if (sub.isNotBlank()) {
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onMoreVersion(versionSong) },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "更多操作",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SearchLyricResults(
    items: List<SongSearchItem>,
    listState: LazyListState,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    bottomPadding: Dp,
    onSongClick: (songs: List<Song>, index: Int) -> Unit,
) {
    if (items.isEmpty()) {
        SearchEmptyResultBox("未找到匹配歌词的歌曲")
        return
    }
    val allSongs = items.map { it.song }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding =
            PaddingValues(
                top = 4.dp,
                bottom = bottomPadding + 16.dp,
            ),
    ) {
        val hintSuffix = if (hasMore) " · 下滑加载更多" else ""
        searchCountHeaderItem(
            key = "search_lyrics_header",
            text = "共找到 ${items.size} 条歌词匹配$hintSuffix",
        )
        itemsIndexed(
            items = items,
            key = { index, item -> "${item.song.songMid.ifBlank { item.song.songId.toString() }}_$index" },
        ) { index, item ->
            val song = item.song
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onSongClick(allSongs, index) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AlbumArtImage(
                        coverUrl = song.thumbnailCoverUrl,
                        candidates = song.thumbnailCandidates,
                        songMid = song.songMid,
                        contentDescription = song.name,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.size(44.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub =
                            listOf(song.singer, song.album)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                        if (sub.isNotBlank()) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (item.matchedLyric.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = item.matchedLyric,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        searchLoadMoreFooterItem("lyric_load_more_indicator", isLoadingMore)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchPlaylistResults(
    playlists: List<Playlist>,
    listState: LazyListState,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    bottomPadding: Dp,
    onPlaylistClick: (Playlist) -> Unit,
    onPlaylistAction: (Playlist) -> Unit,
) {
    if (playlists.isEmpty()) {
        SearchEmptyResultBox("未找到相关歌单")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding =
            PaddingValues(
                top = 4.dp,
                bottom = bottomPadding + 16.dp,
            ),
    ) {
        val hintSuffix = if (hasMore) " · 下滑加载更多" else ""
        searchCountHeaderItem(
            key = "search_playlists_header",
            text = "共找到 ${playlists.size} 个歌单$hintSuffix",
        )
        itemsIndexed(playlists, key = { index, pl -> "${pl.dirId}_$index" }) { _, playlist ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { onPlaylistClick(playlist) },
                            onLongClick = { onPlaylistAction(playlist) },
                        ).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlbumArtImage(
                    coverUrl = playlist.thumbnailPicUrl,
                    contentDescription = playlist.name,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.size(52.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = playlist.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${playlist.songCount} 首歌曲",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = { onPlaylistAction(playlist) }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        searchLoadMoreFooterItem("playlist_load_more_indicator", isLoadingMore)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchAlbumResults(
    albums: List<Album>,
    listState: LazyListState,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    bottomPadding: Dp,
    onAlbumClick: (Album) -> Unit,
    onAlbumAction: (Album) -> Unit,
) {
    if (albums.isEmpty()) {
        SearchEmptyResultBox("未找到相关专辑")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding =
            PaddingValues(
                top = 4.dp,
                bottom = bottomPadding + 16.dp,
            ),
    ) {
        val hintSuffix = if (hasMore) " · 下滑加载更多" else ""
        searchCountHeaderItem(
            key = "search_albums_header",
            text = "共找到 ${albums.size} 张专辑$hintSuffix",
        )
        itemsIndexed(albums, key = { index, album -> "${album.mid.ifBlank { album.id.toString() }}_$index" }) { _, album ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { onAlbumClick(album) },
                            onLongClick = { onAlbumAction(album) },
                        ).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlbumArtImage(
                    coverUrl = album.coverUrl,
                    contentDescription = album.name,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.size(52.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = album.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val subText =
                        buildString {
                            if (album.artist.isNotBlank()) append(album.artist)
                            if (album.songCount > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${album.songCount} 首")
                            }
                        }
                    Text(
                        text = subText.ifBlank { "专辑" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = { onAlbumAction(album) }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        searchLoadMoreFooterItem("album_load_more_indicator", isLoadingMore)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchArtistResults(
    artists: List<Artist>,
    listState: LazyListState,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    bottomPadding: Dp,
    onArtistClick: (Artist) -> Unit,
    onArtistAction: (Artist) -> Unit,
) {
    if (artists.isEmpty()) {
        SearchEmptyResultBox("未找到相关歌手")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding =
            PaddingValues(
                top = 4.dp,
                bottom = bottomPadding + 16.dp,
            ),
    ) {
        val hintSuffix = if (hasMore) " · 下滑加载更多" else ""
        searchCountHeaderItem(
            key = "search_artists_header",
            text = "共找到 ${artists.size} 位歌手$hintSuffix",
        )
        itemsIndexed(
            artists,
            key = { index, artist -> "${artist.mid.ifBlank { artist.id.toString() }}_$index" },
        ) { _, artist ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { onArtistClick(artist) },
                            onLongClick = { onArtistAction(artist) },
                        ).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlbumArtImage(
                    coverUrl = artist.avatarUrl,
                    contentDescription = artist.name,
                    shape = CircleShape,
                    modifier = Modifier.size(52.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = artist.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val subText =
                        buildString {
                            if (artist.songCount > 0) append("${artist.songCount} 首歌")
                            if (artist.albumCount > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${artist.albumCount} 张专辑")
                            }
                        }
                    Text(
                        text = subText.ifBlank { "歌手" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        searchLoadMoreFooterItem("artist_load_more_indicator", isLoadingMore)
    }
}

@Composable
internal fun SearchUserResults(
    users: List<UserSummary>,
    listState: LazyListState,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    bottomPadding: Dp,
    onUserClick: (UserSummary) -> Unit,
) {
    if (users.isEmpty()) {
        SearchEmptyResultBox("未找到相关用户，可输入 QQ 号或粘贴歌单链接")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding =
            PaddingValues(
                top = 4.dp,
                bottom = bottomPadding + 16.dp,
            ),
    ) {
        val hintSuffix = if (hasMore) " · 下滑加载更多" else ""
        searchCountHeaderItem(
            key = "search_users_header",
            text = "共找到 ${users.size} 位用户$hintSuffix",
        )
        itemsIndexed(
            users,
            key = { idx, user ->
                "${idx}_${user.encryptUin.ifBlank { user.uin.ifBlank { user.name } }}"
            },
        ) { _, user ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onUserClick(user) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlbumArtImage(
                    coverUrl = user.avatarUrl,
                    contentDescription = user.name,
                    shape = CircleShape,
                    modifier = Modifier.size(52.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = user.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val subText =
                        buildString {
                            if (user.playlistCount > 0) append("${user.playlistCount} 个歌单")
                            if (user.fansNum > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${user.fansNum} 粉丝")
                            }
                            if (user.identify.isNotBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append(user.identify)
                            }
                        }
                    Text(
                        text = subText.ifBlank { "点击查看公开歌单" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        searchLoadMoreFooterItem("user_load_more_indicator", isLoadingMore)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UserPlaylistsBottomSheet(
    title: String,
    isLoading: Boolean,
    playlists: List<Playlist>,
    onSelectPlaylist: (Playlist) -> Unit,
    onDismissRequest: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState =
            rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(12.dp))
            when {
                isLoading -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                playlists.isEmpty() -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(140.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "该用户暂无公开歌单",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 560.dp),
                    ) {
                        itemsIndexed(
                            playlists,
                            key = { idx, pl -> "${idx}_${pl.dirId}_${pl.tid}" },
                        ) { _, pl ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onSelectPlaylist(pl) }
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AlbumArtImage(
                                    coverUrl = pl.thumbnailPicUrl,
                                    contentDescription = pl.name,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.size(48.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = pl.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (pl.songCount > 0) {
                                        Text(
                                            text = "${pl.songCount} 首",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
