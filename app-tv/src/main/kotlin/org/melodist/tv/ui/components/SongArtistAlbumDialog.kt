package org.melodist.tv.ui.components

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.resolveSongMvVid
import org.melodist.api.search
import org.melodist.model.Artist
import org.melodist.model.Song
import org.melodist.tv.ui.LocalTvMvNavigator
import org.melodist.tv.ui.TvMvLaunchArgs
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import org.melodist.tv.ui.theme.rememberMonetSurfaceColor
import org.melodist.tv.ui.theme.toMonetContainer
import org.melodist.core.ui.R as CoreUiR

/**
 * 通用曲目关联歌手与专辑操作面板（长按或播放页呼出）
 * 支持多歌手卡片横向滑动与单专辑卡片跳转
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SongArtistAlbumDialog(
    song: Song,
    onDismissRequest: () -> Unit,
    onSelectArtist: (artistMid: String, artistName: String) -> Unit,
    onSelectAlbum: (albumMid: String, albumName: String) -> Unit,
) {
    val currentOnDismissRequest by androidx.compose.runtime.rememberUpdatedState(onDismissRequest)
    if (!song.canShowArtistAlbumDialog) {
        LaunchedEffect(Unit) {
            currentOnDismissRequest()
        }
        return
    }

    val firstFocusRequester = remember { FocusRequester() }
    val mvNavigator = LocalTvMvNavigator.current
    var resolvedMvVid by remember(song.songMid, song.mvVid) { mutableStateOf(song.mvVid) }

    LaunchedEffect(song.songMid, song.mvVid) {
        if (!song.isLocal && !song.isWebDav && resolvedMvVid.isBlank() && song.songMid.isNotBlank()) {
            val fetched = withContext(Dispatchers.IO) { MusicApiService.shared.resolveSongMvVid(song.songMid) }
            if (fetched.isNotBlank()) {
                resolvedMvVid = fetched
            }
        }
    }

    // 提取歌手列表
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
    val hasPrimaryTarget = artists.isNotEmpty() || song.album.isNotBlank() || song.albumMid.isNotBlank()
    var allowMvFocus by remember { mutableStateOf(!hasPrimaryTarget) }

    val dialogOpenTime = remember { System.currentTimeMillis() }

    fun canTriggerAction(): Boolean {
        val elapsed = System.currentTimeMillis() - dialogOpenTime
        return elapsed >= 500L
    }

    val monetSurfaceColor = rememberMonetSurfaceColor(song.coverUrl)
    val dialogBackgroundColor =
        remember(monetSurfaceColor) {
            monetSurfaceColor.toMonetContainer(elevation = 0.08f).copy(alpha = 0.95f)
        }

    Dialog(onDismissRequest = onDismissRequest) {
        val dialogWindow = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.setDimAmount(0.28f)
        }

        Box(
            modifier =
                Modifier
                    .width(680.dp)
                    .wrapContentHeight()
                    .clip(MelodistShapes.DialogCorner)
                    .background(dialogBackgroundColor)
                    .border(1.dp, Color.White.copy(alpha = 0.18f), MelodistShapes.DialogCorner)
                    .onPreviewKeyEvent { event ->
                        val elapsed = System.currentTimeMillis() - dialogOpenTime
                        if (elapsed < 500L) {
                            val isConfirmKey =
                                event.key == Key.DirectionCenter ||
                                    event.key == Key.Enter ||
                                    event.key == Key.NumPadEnter
                            if (isConfirmKey) {
                                // 拦截打开弹窗后 0.5 秒内的确认按键
                                return@onPreviewKeyEvent true
                            }
                        }
                        false
                    }.padding(horizontal = 28.dp, vertical = 24.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 头部曲目标题
                Text(
                    text = song.name.ifBlank { "曲目详情" },
                    fontSize = 22.sp,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    // MV 卡片置于歌手/专辑左侧，进入弹窗后再左移选择以减少误触
                    if (resolvedMvVid.isNotBlank()) {
                        item(key = "mv_${song.songMid}") {
                            MvActionCard(
                                songTitle = song.name.ifBlank { "MV" },
                                albumMid = song.albumMid,
                                coverUrl = song.coverUrl,
                                modifier =
                                    Modifier
                                        .focusProperties { canFocus = allowMvFocus }
                                        .then(
                                            if (!hasPrimaryTarget) {
                                                Modifier.focusRequester(firstFocusRequester)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                onClick = {
                                    if (!canTriggerAction()) return@MvActionCard
                                    onDismissRequest()
                                    mvNavigator(
                                        TvMvLaunchArgs(
                                            vid = resolvedMvVid,
                                            title = song.name,
                                            artist = song.singer,
                                            coverUrl = song.coverUrl,
                                        ),
                                    )
                                },
                            )
                        }
                    }

                    // 歌手卡片组（可左右滚动）
                    itemsIndexed(
                        items = artists,
                        key = { index, artist -> "${artist.mid}_${artist.name}_$index" },
                    ) { index, artist ->
                        ArtistActionCard(
                            artist = artist,
                            modifier = if (index == 0) Modifier.focusRequester(firstFocusRequester) else Modifier,
                            onClick = { resolvedMid ->
                                if (!canTriggerAction()) return@ArtistActionCard
                                onDismissRequest()
                                onSelectArtist(resolvedMid.ifBlank { artist.mid }, artist.name)
                            },
                        )
                    }

                    // 专辑卡片（单个）
                    if (song.album.isNotBlank() || song.albumMid.isNotBlank()) {
                        item(key = "album_${song.albumMid}_${song.album}") {
                            AlbumActionCard(
                                albumTitle = song.album.ifBlank { "专辑" },
                                albumMid = song.albumMid,
                                coverUrl = song.coverUrl,
                                modifier = if (artists.isEmpty()) Modifier.focusRequester(firstFocusRequester) else Modifier,
                                onClick = {
                                    if (!canTriggerAction()) return@AlbumActionCard
                                    onDismissRequest()
                                    onSelectAlbum(song.albumMid, song.album)
                                },
                            )
                        }
                    }
                }
            }

            LaunchedEffect(hasPrimaryTarget, resolvedMvVid.isNotBlank()) {
                try {
                    firstFocusRequester.requestFocus()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("SongArtistAlbumDialog", "Operation failed", e)
                }
                if (!allowMvFocus) {
                    kotlinx.coroutines.delay(50)
                    allowMvFocus = true
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ArtistActionCard(
    artist: Artist,
    modifier: Modifier = Modifier,
    onClick: (String) -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    var resolvedMid by remember(artist) { mutableStateOf(artist.mid) }

    // 当没有歌手 mid 时，后台轻量拉取
    LaunchedEffect(artist.name) {
        if (resolvedMid.isBlank() && artist.name.isNotBlank()) {
            withContext(Dispatchers.IO) {
                try {
                    val searchResult = MusicApiService.shared.search(artist.name, page = 1, pageSize = 5)
                    val matchedSong =
                        searchResult.firstOrNull { s ->
                            s.singerList.any { it.name.equals(artist.name, ignoreCase = true) }
                        }
                    val foundMid =
                        matchedSong
                            ?.singerList
                            ?.firstOrNull {
                                it.name.equals(artist.name, ignoreCase = true)
                            }?.mid
                            .orEmpty()
                    if (foundMid.isNotBlank()) {
                        resolvedMid = foundMid
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("SongArtistAlbumDialog", "Operation failed", e)
                }
            }
        }
    }

    val avatarUrl =
        remember(resolvedMid, artist.avatarUrl) {
            if (resolvedMid.isNotBlank()) {
                MusicApiService.getArtistAvatarUrl(resolvedMid)
            } else {
                artist.avatarUrl
            }
        }

    Card(
        onClick = { onClick(resolvedMid) },
        modifier =
            modifier
                .width(160.dp)
                .height(196.dp)
                .onFocusChanged { isFocused = it.isFocused },
        shape = CardDefaults.shape(MelodistShapes.CardCorner),
        colors =
            CardDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.08f),
                focusedContainerColor = Color.White,
            ),
        border =
            CardDefaults.border(
                border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)), shape = MelodistShapes.CardCorner),
                focusedBorder = Border(border = BorderStroke(2.5.dp, MelodistColors.FocusTeal), shape = MelodistShapes.CardCorner),
            ),
        scale = CardDefaults.scale(focusedScale = 1.06f),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // 圆形头像（默认人物矢量图标）
            Box(
                modifier =
                    Modifier
                        .size(100.dp)
                        .clip(CircleShape)
                        .background(if (isFocused) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.08f))
                        .border(
                            1.dp,
                            if (isFocused) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.22f),
                            CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                MelodistAsyncImage(
                    coverUrl = avatarUrl,
                    artistMid = resolvedMid,
                    contentDescription = artist.name,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxSize(),
                    errorContent = {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_person),
                            contentDescription = artist.name,
                            tint = if (isFocused) Color(0xFF1E232A) else Color.White.copy(alpha = 0.70f),
                            modifier = Modifier.size(46.dp),
                        )
                    },
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = artist.name,
                color = if (isFocused) Color.Black else Color.White,
                fontSize = 15.sp,
                fontWeight = if (isFocused) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )

            Text(
                text = "歌手",
                color = if (isFocused) Color.DarkGray else Color.White.copy(alpha = 0.70f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AlbumActionCard(
    albumTitle: String,
    albumMid: String,
    coverUrl: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }

    val resolvedCover =
        remember(albumMid, coverUrl) {
            if (albumMid.isNotBlank()) MusicApiService.getAlbumCoverUrl(albumMid) else coverUrl
        }

    Card(
        onClick = onClick,
        modifier =
            modifier
                .width(160.dp)
                .height(196.dp)
                .onFocusChanged { isFocused = it.isFocused },
        shape = CardDefaults.shape(MelodistShapes.CardCorner),
        colors =
            CardDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.08f),
                focusedContainerColor = Color.White,
            ),
        border =
            CardDefaults.border(
                border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)), shape = MelodistShapes.CardCorner),
                focusedBorder = Border(border = BorderStroke(2.5.dp, MelodistColors.FocusTeal), shape = MelodistShapes.CardCorner),
            ),
        scale = CardDefaults.scale(focusedScale = 1.06f),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // 方形圆角封面（默认专辑矢量图标）
            Box(
                modifier =
                    Modifier
                        .size(100.dp)
                        .clip(MelodistShapes.CardCorner)
                        .background(if (isFocused) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.08f))
                        .border(
                            1.dp,
                            if (isFocused) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.22f),
                            MelodistShapes.CardCorner,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                MelodistAsyncImage(
                    coverUrl = resolvedCover,
                    albumMid = albumMid,
                    contentDescription = albumTitle,
                    shape = MelodistShapes.CardCorner,
                    modifier = Modifier.fillMaxSize(),
                    errorContent = {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_album),
                            contentDescription = albumTitle,
                            tint = if (isFocused) Color(0xFF1E232A) else Color.White.copy(alpha = 0.70f),
                            modifier = Modifier.size(46.dp),
                        )
                    },
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = albumTitle,
                color = if (isFocused) Color.Black else Color.White,
                fontSize = 15.sp,
                fontWeight = if (isFocused) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )

            Text(
                text = "专辑",
                color = if (isFocused) Color.DarkGray else Color.White.copy(alpha = 0.70f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MvActionCard(
    songTitle: String,
    albumMid: String,
    coverUrl: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }

    val resolvedCover =
        remember(albumMid, coverUrl) {
            if (albumMid.isNotBlank()) MusicApiService.getAlbumCoverUrl(albumMid) else coverUrl
        }

    Card(
        onClick = onClick,
        modifier =
            modifier
                .width(160.dp)
                .height(196.dp)
                .onFocusChanged { isFocused = it.isFocused },
        shape = CardDefaults.shape(MelodistShapes.CardCorner),
        colors =
            CardDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.08f),
                focusedContainerColor = Color.White,
            ),
        border =
            CardDefaults.border(
                border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)), shape = MelodistShapes.CardCorner),
                focusedBorder = Border(border = BorderStroke(2.5.dp, MelodistColors.FocusTeal), shape = MelodistShapes.CardCorner),
            ),
        scale = CardDefaults.scale(focusedScale = 1.06f),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(100.dp)
                        .clip(MelodistShapes.CardCorner)
                        .background(if (isFocused) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.08f))
                        .border(
                            1.dp,
                            if (isFocused) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.22f),
                            MelodistShapes.CardCorner,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                MelodistAsyncImage(
                    coverUrl = resolvedCover,
                    albumMid = albumMid,
                    contentDescription = songTitle,
                    shape = MelodistShapes.CardCorner,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.62f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow),
                        contentDescription = "播放 MV",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = songTitle,
                color = if (isFocused) Color.Black else Color.White,
                fontSize = 15.sp,
                fontWeight = if (isFocused) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )

            Text(
                text = "播放 MV",
                color = if (isFocused) Color.DarkGray else Color.White.copy(alpha = 0.70f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
