package org.melodist.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.getArtistAlbumList
import org.melodist.api.getArtistSongList
import org.melodist.api.getArtistTabMvList
import org.melodist.data.ArtistAlbumCacheManager
import org.melodist.data.FavoriteArtistsManager
import org.melodist.model.Album
import org.melodist.model.ArtistDetail
import org.melodist.model.MvItem
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.components.Button
import org.melodist.tv.ui.components.Card
import org.melodist.tv.ui.components.MediaDetailTvScaffold
import org.melodist.tv.ui.components.MelodistAsyncImage
import org.melodist.tv.ui.components.SongArtistAlbumDialog
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.melodist.core.ui.R as CoreUiR

private enum class ArtistSubMode {
    Songs,
    Albums,
    Mvs,
}

/**
 * 电视端独立歌手详情界面
 * 支持热门/最新切换、关注/已关注切换、选专辑界面切换，以及单曲和专辑无限分页加载
 */
@Composable
fun ArtistTvScreen(
    artistMid: String,
    artistName: String = "",
    surfaceColor: Color,
    onNavigateToPlayer: () -> Unit = {},
    onNavigateToArtist: (artistMid: String, artistName: String) -> Unit = { _, _ -> },
    onNavigateToAlbum: (albumMid: String, albumName: String) -> Unit = { _, _ -> },
    onBack: () -> Unit = {},
) {
    var subMode by remember { mutableStateOf(ArtistSubMode.Songs) }
    var isHotOrder by remember { mutableStateOf(true) }

    var artistDetail by remember { mutableStateOf<ArtistDetail?>(null) }
    var artistSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var totalSongCount by remember { mutableIntStateOf(0) }
    var songPage by remember { mutableIntStateOf(1) }
    var isLoadingSongs by remember { mutableStateOf(true) }
    var isLoadingMoreSongs by remember { mutableStateOf(false) }
    var hasMoreSongs by remember { mutableStateOf(true) }

    // 专辑相关状态
    var albums by remember { mutableStateOf<List<Album>>(emptyList()) }
    var totalAlbumCount by remember { mutableIntStateOf(0) }
    var albumPage by remember { mutableIntStateOf(1) }
    var isLoadingAlbums by remember { mutableStateOf(false) }
    var isLoadingMoreAlbums by remember { mutableStateOf(false) }
    var hasMoreAlbums by remember { mutableStateOf(true) }

    // MV 相关状态
    var artistMvs by remember(artistMid) { mutableStateOf<List<MvItem>>(emptyList()) }
    var mvPage by remember(artistMid) { mutableIntStateOf(1) }
    var isLoadingMvs by remember(artistMid) { mutableStateOf(false) }
    var isLoadingMoreMvs by remember(artistMid) { mutableStateOf(false) }
    var hasMoreMvs by remember(artistMid) { mutableStateOf(true) }
    var mvsLoaded by remember(artistMid) { mutableStateOf(false) }

    val mvNavigator = LocalTvMvNavigator.current
    val apiService = remember { MusicApiService() }

    var selectedSongForDialog by remember { mutableStateOf<Song?>(null) }

    val artistContext = androidx.compose.ui.platform.LocalContext.current
    remember(artistContext) {
        FavoriteArtistsManager.init(artistContext)
        true
    }
    val followedMids by FavoriteArtistsManager.followedArtistMids.collectAsState()
    val isFollowed = followedMids.contains(artistMid)

    val scope = rememberCoroutineScope()
    var loadMoreSongsJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var loadMoreAlbumsJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var loadMoreMvsJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // 加载歌手单曲（根据 isHotOrder 与分页）
    LaunchedEffect(artistMid, isHotOrder) {
        loadMoreSongsJob?.cancel()
        if (artistMid.isNotBlank()) {
            FavoriteArtistsManager.checkStatus(artistMid)
            isLoadingSongs = true
            songPage = 1
            try {
                if (artistDetail == null) {
                    artistDetail = ArtistAlbumCacheManager.getArtistDetail(artistMid)
                }
                val (songs, total) =
                    ArtistAlbumCacheManager.getArtistSongList(
                        singerMid = artistMid,
                        page = 1,
                        pageSize = 50,
                        isHotOrder = isHotOrder,
                    )
                val deduped = songs.distinctBy { it.songMid }
                artistSongs = deduped
                totalSongCount = total
                hasMoreSongs = deduped.isNotEmpty() && deduped.size < total
            } finally {
                isLoadingSongs = false
            }
        } else {
            isLoadingSongs = false
        }
    }

    LaunchedEffect(subMode, artistMid) {
        if (subMode == ArtistSubMode.Albums && albums.isEmpty() && artistMid.isNotBlank()) {
            loadMoreAlbumsJob?.cancel()
            isLoadingAlbums = true
            albumPage = 1
            try {
                val (albList, total) =
                    ArtistAlbumCacheManager.getArtistAlbumList(
                        singerMid = artistMid,
                        page = 1,
                        pageSize = 30,
                    )
                val deduped = albList.distinctBy { it.mid.ifBlank { it.id.toString() } }
                albums = deduped
                totalAlbumCount = total
                hasMoreAlbums = deduped.isNotEmpty() && deduped.size < total
            } finally {
                isLoadingAlbums = false
            }
        } else if (subMode == ArtistSubMode.Mvs && !mvsLoaded && artistMid.isNotBlank()) {
            loadMoreMvsJob?.cancel()
            isLoadingMvs = true
            mvPage = 1
            try {
                val res = apiService.getArtistTabMvList(singerMid = artistMid, page = 1, pageSize = 30)
                val deduped = res.mvs.distinctBy { it.vid }
                artistMvs = deduped
                hasMoreMvs = res.hasMore && deduped.isNotEmpty()
                if (deduped.isNotEmpty()) {
                    mvsLoaded = true
                }
            } finally {
                isLoadingMvs = false
            }
        }
    }

    val avatarUrl =
        remember(artistMid) {
            if (artistMid.isNotBlank()) MusicApiService.getArtistAvatarUrl(artistMid) else ""
        }

    val title = artistDetail?.name ?: artistName.ifBlank { "歌手详情" }
    val subtitle =
        when (subMode) {
            ArtistSubMode.Albums -> "专辑作品"
            ArtistSubMode.Mvs -> "MV 作品"
            ArtistSubMode.Songs -> if (isHotOrder) "热门单曲" else "最新单曲"
        }
    val metaInfo =
        when (subMode) {
            ArtistSubMode.Albums -> {
                if (totalAlbumCount > 0) "全部专辑 · 共 $totalAlbumCount 张" else ""
            }

            ArtistSubMode.Mvs -> {
                if (artistMvs.isNotEmpty()) "已加载 ${artistMvs.size} 部 MV" else ""
            }

            ArtistSubMode.Songs -> {
                if (isHotOrder) {
                    if (artistSongs.isNotEmpty()) "热门单曲 TOP ${artistSongs.size}" else ""
                } else {
                    if (totalSongCount > 0) {
                        "全部歌曲 · 共 $totalSongCount 首"
                    } else if (artistSongs.isNotEmpty()) {
                        "最新单曲 · 共 ${artistSongs.size} 首"
                    } else {
                        ""
                    }
                }
            }
        }

    val description =
        artistDetail?.brief?.ifBlank {
            if (subMode == ArtistSubMode.Albums) "收录专辑共 $totalAlbumCount 张" else "共收录 $totalSongCount 首歌曲"
        } ?: if (subMode == ArtistSubMode.Albums) "收录专辑共 $totalAlbumCount 张" else "共收录 $totalSongCount 首歌曲"

    val firstAlbumFocusRequester = remember { FocusRequester() }
    val firstMvFocusRequester = remember { FocusRequester() }

    MediaDetailTvScaffold(
        surfaceColor = surfaceColor,
        headerImageUrl = avatarUrl,
        artistMid = artistMid,
        isHeaderImageCircle = true,
        title = title,
        subtitle = subtitle,
        metaInfo = metaInfo,
        description = description,
        songs = artistSongs,
        isLoading = if (subMode == ArtistSubMode.Albums) isLoadingAlbums else isLoadingSongs,
        isLoadingMore = isLoadingMoreSongs,
        emptyMessage = if (subMode == ArtistSubMode.Albums) "暂无相关专辑" else "暂未收录相关单曲",
        onBack = {
            if (subMode != ArtistSubMode.Songs) {
                subMode = ArtistSubMode.Songs
            } else {
                onBack()
            }
        },
        onPlayAll = {
            if (artistSongs.isNotEmpty()) {
                PlaybackManager.setPlaylist(artistSongs, startIndex = 0)
            }
        },
        onSongClick = { song ->
            val index = artistSongs.indexOfFirst { it.songMid == song.songMid }
            PlaybackManager.setPlaylist(artistSongs, startIndex = if (index >= 0) index else 0)
        },
        onNavigateToPlayer = onNavigateToPlayer,
        onNavigateToArtist = onNavigateToArtist,
        onNavigateToAlbum = onNavigateToAlbum,
        onSongLongClick = { song ->
            if (song.canShowArtistAlbumDialog) {
                selectedSongForDialog = song
            }
        },
        onLoadMore = {
            if (subMode == ArtistSubMode.Songs && !isLoadingMoreSongs && hasMoreSongs && !isLoadingSongs) {
                val reqHotOrder = isHotOrder
                loadMoreSongsJob?.cancel()
                loadMoreSongsJob =
                    scope.launch {
                        isLoadingMoreSongs = true
                        try {
                            val nextPage = songPage + 1
                            val (moreSongs, total) =
                                ArtistAlbumCacheManager.getArtistSongList(
                                    singerMid = artistMid,
                                    page = nextPage,
                                    pageSize = 50,
                                    isHotOrder = reqHotOrder,
                                )
                            if (reqHotOrder == isHotOrder) {
                                if (moreSongs.isNotEmpty()) {
                                    val existingIds = artistSongs.map { it.songMid }.toSet()
                                    val filtered = moreSongs.filterNot { existingIds.contains(it.songMid) }.distinctBy { it.songMid }
                                    artistSongs = artistSongs + filtered
                                    songPage = nextPage
                                    totalSongCount = total
                                }
                                hasMoreSongs = moreSongs.isNotEmpty() && artistSongs.size < total
                            }
                        } finally {
                            isLoadingMoreSongs = false
                        }
                    }
            }
        },
        customRightFocusRequester =
            when {
                subMode == ArtistSubMode.Albums && albums.isNotEmpty() -> firstAlbumFocusRequester
                subMode == ArtistSubMode.Mvs && artistMvs.isNotEmpty() -> firstMvFocusRequester
                else -> null
            },
        playAllTrailingContent = { rightFocusRequester ->
            val followBorderColor =
                if (isFollowed) {
                    MelodistColors.AccentGreen.copy(alpha = 0.45f)
                } else {
                    Color.White.copy(alpha = 0.15f)
                }
            Button(
                onClick = {
                    FavoriteArtistsManager.toggleFollow(artistMid)
                },
                modifier =
                    Modifier
                        .weight(1f)
                        .height(42.dp)
                        .focusProperties {
                            if (rightFocusRequester != null) {
                                right = rightFocusRequester
                            }
                        },
                shape =
                    ButtonDefaults.shape(
                        shape = RoundedCornerShape(8.dp),
                        focusedShape = RoundedCornerShape(8.dp),
                    ),
                colors =
                    ButtonDefaults.colors(
                        containerColor =
                            if (isFollowed) {
                                MelodistColors.AccentGreen.copy(alpha = 0.22f)
                            } else {
                                Color.White.copy(alpha = 0.08f)
                            },
                        focusedContainerColor = Color.White,
                        contentColor = if (isFollowed) MelodistColors.AccentGreen else Color.White,
                        focusedContentColor = Color.Black,
                    ),
                border =
                    ButtonDefaults.border(
                        border =
                            Border(
                                border = BorderStroke(1.dp, followBorderColor),
                                shape = RoundedCornerShape(8.dp),
                            ),
                        focusedBorder =
                            Border(
                                border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                                shape = RoundedCornerShape(8.dp),
                            ),
                    ),
                scale = ButtonDefaults.scale(focusedScale = 1.0f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (isFollowed) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_check),
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Text(
                            text = if (isFollowed) "已关注" else "关注",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
        bottomContent = { rightFocusRequester ->
            // “播放全部 + 关注”下方并排 3 个视图切换按钮：热门/最新、专辑、MV
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val isSongsSelected = subMode == ArtistSubMode.Songs
                Button(
                    onClick = {
                        if (subMode == ArtistSubMode.Songs) {
                            isHotOrder = !isHotOrder
                        } else {
                            subMode = ArtistSubMode.Songs
                        }
                    },
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(38.dp),
                    shape =
                        ButtonDefaults.shape(
                            shape = MelodistShapes.CardCorner,
                            focusedShape = MelodistShapes.CardCorner,
                        ),
                    colors =
                        ButtonDefaults.colors(
                            containerColor =
                                if (isSongsSelected) {
                                    MelodistColors.AccentGreen.copy(alpha = 0.22f)
                                } else {
                                    Color.White.copy(alpha = 0.08f)
                                },
                            focusedContainerColor = Color.White,
                            contentColor = if (isSongsSelected) MelodistColors.AccentGreen else Color.White,
                            focusedContentColor = Color.Black,
                        ),
                    border =
                        ButtonDefaults.border(
                            border =
                                Border(
                                    border =
                                        BorderStroke(
                                            1.dp,
                                            if (isSongsSelected) {
                                                MelodistColors.AccentGreen.copy(alpha = 0.45f)
                                            } else {
                                                Color.White.copy(alpha = 0.15f)
                                            },
                                        ),
                                    shape = MelodistShapes.CardCorner,
                                ),
                            focusedBorder =
                                Border(
                                    border = BorderStroke(2.dp, MelodistColors.FocusTeal),
                                    shape = MelodistShapes.CardCorner,
                                ),
                        ),
                    scale = ButtonDefaults.scale(focusedScale = 1.0f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (isHotOrder) "热门" else "最新",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }

                val isAlbumsSelected = subMode == ArtistSubMode.Albums
                Button(
                    onClick = { subMode = ArtistSubMode.Albums },
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(38.dp),
                    shape =
                        ButtonDefaults.shape(
                            shape = MelodistShapes.CardCorner,
                            focusedShape = MelodistShapes.CardCorner,
                        ),
                    colors =
                        ButtonDefaults.colors(
                            containerColor =
                                if (isAlbumsSelected) {
                                    MelodistColors.AccentGreen.copy(alpha = 0.22f)
                                } else {
                                    Color.White.copy(alpha = 0.08f)
                                },
                            focusedContainerColor = Color.White,
                            contentColor = if (isAlbumsSelected) MelodistColors.AccentGreen else Color.White,
                            focusedContentColor = Color.Black,
                        ),
                    border =
                        ButtonDefaults.border(
                            border =
                                Border(
                                    border =
                                        BorderStroke(
                                            1.dp,
                                            if (isAlbumsSelected) {
                                                MelodistColors.AccentGreen.copy(alpha = 0.45f)
                                            } else {
                                                Color.White.copy(alpha = 0.15f)
                                            },
                                        ),
                                    shape = MelodistShapes.CardCorner,
                                ),
                            focusedBorder =
                                Border(
                                    border = BorderStroke(2.dp, MelodistColors.FocusTeal),
                                    shape = MelodistShapes.CardCorner,
                                ),
                        ),
                    scale = ButtonDefaults.scale(focusedScale = 1.0f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "专辑",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }

                val isMvsSelected = subMode == ArtistSubMode.Mvs
                Button(
                    onClick = { subMode = ArtistSubMode.Mvs },
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(38.dp)
                            .focusProperties {
                                if (rightFocusRequester != null) {
                                    right = rightFocusRequester
                                }
                            },
                    shape =
                        ButtonDefaults.shape(
                            shape = MelodistShapes.CardCorner,
                            focusedShape = MelodistShapes.CardCorner,
                        ),
                    colors =
                        ButtonDefaults.colors(
                            containerColor =
                                if (isMvsSelected) {
                                    MelodistColors.AccentGreen.copy(alpha = 0.22f)
                                } else {
                                    Color.White.copy(alpha = 0.08f)
                                },
                            focusedContainerColor = Color.White,
                            contentColor = if (isMvsSelected) MelodistColors.AccentGreen else Color.White,
                            focusedContentColor = Color.Black,
                        ),
                    border =
                        ButtonDefaults.border(
                            border =
                                Border(
                                    border =
                                        BorderStroke(
                                            1.dp,
                                            if (isMvsSelected) {
                                                MelodistColors.AccentGreen.copy(alpha = 0.45f)
                                            } else {
                                                Color.White.copy(alpha = 0.15f)
                                            },
                                        ),
                                    shape = MelodistShapes.CardCorner,
                                ),
                            focusedBorder =
                                Border(
                                    border = BorderStroke(2.dp, MelodistColors.FocusTeal),
                                    shape = MelodistShapes.CardCorner,
                                ),
                        ),
                    scale = ButtonDefaults.scale(focusedScale = 1.0f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "MV",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
        rightContent =
            if (subMode == ArtistSubMode.Albums) {
                {
                    // 选专辑界面：右侧以大屏网格展现该歌手的专辑作品
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize(),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "歌手专辑 ($totalAlbumCount 张)",
                                color = Color.White.copy(alpha = 0.90f),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (isLoadingAlbums) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = "正在载入专辑...", color = Color.White, fontSize = 16.sp)
                            }
                        } else if (albums.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = "暂无收录专辑", color = Color.White, fontSize = 16.sp)
                            }
                        } else {
                            val albumGridState = rememberLazyGridState()
                            val rightEntryAlbumIndex by remember(albums.size) {
                                derivedStateOf {
                                    val visibleItems = albumGridState.layoutInfo.visibleItemsInfo
                                    if (visibleItems.isEmpty()) {
                                        0
                                    } else {
                                        val firstFullyVisible = visibleItems.firstOrNull { it.offset.y >= 0 }
                                        (firstFullyVisible ?: visibleItems.first())
                                            .index
                                            .coerceIn(0, (albums.size - 1).coerceAtLeast(0))
                                    }
                                }
                            }

                            // 触底加载更多专辑
                            val shouldLoadMoreAlbums =
                                remember {
                                    derivedStateOf {
                                        val total = albumGridState.layoutInfo.totalItemsCount
                                        val last =
                                            albumGridState.layoutInfo.visibleItemsInfo
                                                .lastOrNull()
                                                ?.index ?: 0
                                        total > 0 && last >= total - 4
                                    }
                                }

                            LaunchedEffect(shouldLoadMoreAlbums.value, albums.size, isLoadingMoreAlbums, isLoadingAlbums) {
                                if (shouldLoadMoreAlbums.value && !isLoadingMoreAlbums && hasMoreAlbums && !isLoadingAlbums) {
                                    loadMoreAlbumsJob?.cancel()
                                    loadMoreAlbumsJob =
                                        scope.launch {
                                            isLoadingMoreAlbums = true
                                            try {
                                                val nextPage = albumPage + 1
                                                val (moreAlb, total) =
                                                    ArtistAlbumCacheManager.getArtistAlbumList(
                                                        singerMid = artistMid,
                                                        page = nextPage,
                                                        pageSize = 30,
                                                    )
                                                if (moreAlb.isNotEmpty()) {
                                                    val existing = albums.map { it.mid }.toSet()
                                                    val appended = moreAlb.filterNot { existing.contains(it.mid) }.distinctBy { it.mid }
                                                    albums = albums + appended
                                                    albumPage = nextPage
                                                    totalAlbumCount = total
                                                }
                                                hasMoreAlbums = moreAlb.isNotEmpty() && albums.size < total
                                            } finally {
                                                isLoadingMoreAlbums = false
                                            }
                                        }
                                }
                            }

                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 150.dp),
                                state = albumGridState,
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 36.dp),
                            ) {
                                itemsIndexed(
                                    items = albums,
                                    key = { index, album -> "${album.mid.ifBlank { album.id.toString() }}_$index" },
                                ) { index, album ->
                                    ArtistAlbumGridItem(
                                        album = album,
                                        modifier =
                                            if (index == rightEntryAlbumIndex) {
                                                Modifier.focusRequester(firstAlbumFocusRequester)
                                            } else {
                                                Modifier
                                            },
                                        onClick = {
                                            onNavigateToAlbum(album.mid, album.title)
                                        },
                                    )
                                }

                                if (isLoadingMoreAlbums) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "正在载入更多专辑...",
                                                color = MelodistColors.TextSecondary,
                                                fontSize = 13.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (subMode == ArtistSubMode.Mvs) {
                {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "歌手 MV",
                                color = Color.White.copy(alpha = 0.90f),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (isLoadingMvs) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = "正在载入 MV...", color = Color.White, fontSize = 16.sp)
                            }
                        } else if (artistMvs.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = "暂无收录 MV", color = Color.White, fontSize = 16.sp)
                            }
                        } else {
                            val mvGridState = rememberLazyGridState()
                            val rightEntryMvIndex by remember(artistMvs.size) {
                                derivedStateOf {
                                    val visibleItems = mvGridState.layoutInfo.visibleItemsInfo
                                    if (visibleItems.isEmpty()) {
                                        0
                                    } else {
                                        val firstFullyVisible = visibleItems.firstOrNull { it.offset.y >= 0 }
                                        (firstFullyVisible ?: visibleItems.first())
                                            .index
                                            .coerceIn(0, (artistMvs.size - 1).coerceAtLeast(0))
                                    }
                                }
                            }

                            val shouldLoadMoreMvs =
                                remember {
                                    derivedStateOf {
                                        val total = mvGridState.layoutInfo.totalItemsCount
                                        val last =
                                            mvGridState.layoutInfo.visibleItemsInfo
                                                .lastOrNull()
                                                ?.index ?: 0
                                        total > 0 && last >= total - 4
                                    }
                                }

                            LaunchedEffect(shouldLoadMoreMvs.value, artistMvs.size, isLoadingMoreMvs, isLoadingMvs) {
                                if (shouldLoadMoreMvs.value && !isLoadingMoreMvs && hasMoreMvs && !isLoadingMvs) {
                                    loadMoreMvsJob?.cancel()
                                    loadMoreMvsJob =
                                        scope.launch {
                                            isLoadingMoreMvs = true
                                            try {
                                                val nextPage = mvPage + 1
                                                val res = apiService.getArtistTabMvList(singerMid = artistMid, page = nextPage, pageSize = 30)
                                                val existing = artistMvs.map { it.vid }.toSet()
                                                val appended = res.mvs.filterNot { it.vid in existing }.distinctBy { it.vid }
                                                if (appended.isNotEmpty()) {
                                                    artistMvs = artistMvs + appended
                                                    mvPage = nextPage
                                                }
                                                hasMoreMvs = res.hasMore && appended.isNotEmpty()
                                            } finally {
                                                isLoadingMoreMvs = false
                                            }
                                        }
                                }
                            }

                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                state = mvGridState,
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 36.dp),
                            ) {
                                itemsIndexed(
                                    items = artistMvs,
                                    key = { index, mv -> "${mv.vid}_$index" },
                                ) { index, mv ->
                                    ArtistMvGridItem(
                                        mv = mv,
                                        modifier =
                                            if (index == rightEntryMvIndex) {
                                                Modifier.focusRequester(firstMvFocusRequester)
                                            } else {
                                                Modifier
                                            },
                                        onClick = {
                                            mvNavigator(
                                                TvMvLaunchArgs(
                                                    vid = mv.vid,
                                                    title = mv.title,
                                                    artist = title,
                                                    coverUrl = mv.coverUrl,
                                                ),
                                            )
                                        },
                                    )
                                }

                                if (isLoadingMoreMvs) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "正在载入更多 MV...",
                                                color = MelodistColors.TextSecondary,
                                                fontSize = 13.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                null
            },
    )

    // 长按曲目关联资产弹窗
    selectedSongForDialog?.let { song ->
        SongArtistAlbumDialog(
            song = song,
            onDismissRequest = { selectedSongForDialog = null },
            onSelectArtist = { mid, name ->
                selectedSongForDialog = null
                if (mid != artistMid) {
                    onNavigateToArtist(mid, name)
                }
            },
            onSelectAlbum = { mid, name ->
                selectedSongForDialog = null
                onNavigateToAlbum(mid, name)
            },
        )
    }
}

/**
 * 专辑卡片项
 */
@Composable
private fun ArtistAlbumGridItem(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isFocused by remember { mutableStateOf(false) }

    Card(
        onClick = onClick,
        modifier =
            modifier
                .fillMaxWidth()
                .onFocusChanged { isFocused = it.isFocused },
        shape =
            CardDefaults.shape(
                shape = MelodistShapes.CardCorner,
                focusedShape = MelodistShapes.CardCorner,
            ),
        colors =
            CardDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.05f),
                focusedContainerColor = Color.White,
            ),
        border =
            CardDefaults.border(
                border =
                    Border(
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                        shape = MelodistShapes.CardCorner,
                    ),
                focusedBorder =
                    Border(
                        border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                        shape = MelodistShapes.CardCorner,
                    ),
            ),
        scale = CardDefaults.scale(focusedScale = 1.05f),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF141822)),
                contentAlignment = Alignment.Center,
            ) {
                if (album.mid.isNotBlank()) {
                    MelodistAsyncImage(
                        coverUrl = album.coverUrl,
                        albumMid = album.mid,
                        contentDescription = album.title,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxSize(),
                        errorContent = {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_album),
                                contentDescription = null,
                                tint = MelodistColors.TextMuted,
                                modifier = Modifier.size(40.dp),
                            )
                        },
                    )
                } else {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_album),
                        contentDescription = null,
                        tint = MelodistColors.TextMuted,
                        modifier = Modifier.size(40.dp),
                    )
                }

                if (album.songCount > 0) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.65f))
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "${album.songCount} 首",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White.copy(alpha = 0.9f),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = album.title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isFocused) Color(0xFF12141A) else MelodistColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (album.artist.isNotBlank()) {
                    Text(
                        text = album.artist,
                        fontSize = 11.sp,
                        color = if (isFocused) Color(0xFF333333) else Color.White.copy(alpha = 0.70f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ArtistMvGridItem(
    mv: MvItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }

    Card(
        onClick = onClick,
        modifier =
            modifier
                .fillMaxWidth()
                .onFocusChanged { isFocused = it.isFocused },
        shape = CardDefaults.shape(MelodistShapes.CardCorner),
        colors =
            CardDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.08f),
                focusedContainerColor = Color.White,
            ),
        border =
            CardDefaults.border(
                border =
                    Border(
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                        shape = MelodistShapes.CardCorner,
                    ),
                focusedBorder =
                    Border(
                        border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                        shape = MelodistShapes.CardCorner,
                    ),
            ),
        scale = CardDefaults.scale(focusedScale = 1.03f),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF141822)),
                contentAlignment = Alignment.Center,
            ) {
                MelodistAsyncImage(
                    coverUrl = mv.coverUrl,
                    contentDescription = mv.title,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxSize(),
                    errorContent = {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow),
                            contentDescription = null,
                            tint = MelodistColors.TextMuted,
                            modifier = Modifier.size(36.dp),
                        )
                    },
                )

                if (mv.durationSeconds > 0) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.70f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = mv.durationFormatted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = mv.title.ifBlank { "未命名 MV" },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isFocused) Color(0xFF12141A) else MelodistColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta =
                    buildList {
                        if (mv.playCount > 0L) {
                            add("${formatTvMvPlayCount(mv.playCount)}次播放")
                        }
                        if (mv.publishTimeSeconds > 0L) {
                            add(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(mv.publishTimeSeconds * 1000L)))
                        }
                    }.joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        fontSize = 11.sp,
                        color = if (isFocused) Color(0xFF333333) else Color.White.copy(alpha = 0.70f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun formatTvMvPlayCount(count: Long): String =
    when {
        count >= 100_000_000L -> String.format(Locale.US, "%.1f亿", count / 100_000_000.0)
        count >= 10_000L -> String.format(Locale.US, "%.1f万", count / 10_000.0)
        else -> count.toString()
    }
