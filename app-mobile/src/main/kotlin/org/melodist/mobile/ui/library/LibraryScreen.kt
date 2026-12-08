package org.melodist.mobile.ui.library

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.deletePlaylist
import org.melodist.api.editPlaylist
import org.melodist.api.setPlaylistPrivacy
import org.melodist.api.uploadPlaylistCover
import org.melodist.data.UserLibraryCacheManager
import org.melodist.mobile.ui.components.AdaptiveHeroCardRow
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.CreatePlaylistDialog
import org.melodist.mobile.ui.components.RotatingCardCoordinator
import org.melodist.mobile.ui.library.components.FavoriteAlbumsCard
import org.melodist.mobile.ui.library.components.FavoriteMusicCard
import org.melodist.mobile.ui.navigation.LocalAppNavigation
import org.melodist.model.Playlist
import org.melodist.playback.PlaybackManager
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    contentPadding: PaddingValues,
    onOpenPlaylist: (Playlist) -> Unit,
    isPageVisible: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val navigation = LocalAppNavigation.current
    val apiService = remember { MusicApiService() }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var selectedPlaylistForAction by remember { mutableStateOf<Playlist?>(null) }
    var playlistToEdit by remember { mutableStateOf<Playlist?>(null) }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }
    val userProfile by UserSession.profileFlow.collectAsState()
    val isLoggedIn = UserSession.isLoggedIn
    val favoriteMids by PlaybackManager.favoriteSongMids.collectAsState()

    val libraryData by UserLibraryCacheManager.libraryFlow.collectAsState()
    val playlists = libraryData.playlists
    val favoriteCount = libraryData.favoriteCount

    var isRefreshing by remember { mutableStateOf(false) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }

    val onRefresh: () -> Unit = {
        if (UserSession.isLoggedIn) {
            refreshJob?.cancel()
            isRefreshing = true
            refreshJob =
                scope.launch {
                    try {
                        UserLibraryCacheManager.loadLibrary(apiService, forceRefresh = true)
                        UserLibraryCacheManager.loadFavoriteSongs(apiService, forceRefresh = true)
                    } finally {
                        isRefreshing = false
                    }
                }
        }
    }

    val nestedScrollConnection =
        remember {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (isRefreshing && available.y < -10f) {
                        refreshJob?.cancel()
                        isRefreshing = false
                    }
                    return Offset.Zero
                }
            }
        }

    var hasBeenVisible by remember { mutableStateOf(isPageVisible) }
    LaunchedEffect(isPageVisible) {
        if (isPageVisible) hasBeenVisible = true
    }

    LaunchedEffect(userProfile.uin, isLoggedIn, hasBeenVisible) {
        if (isLoggedIn && hasBeenVisible) {
            UserLibraryCacheManager.loadLibrary(apiService, forceRefresh = false)
            if (UserLibraryCacheManager.favoriteSongsFlow.value.isEmpty()) {
                UserLibraryCacheManager.loadFavoriteSongs(apiService, forceRefresh = false)
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(nestedScrollConnection),
    ) {
        val listState = remember { RotatingCardCoordinator.getOrCreateLazyListState("library_content_list") }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    top = 2.dp,
                    bottom = contentPadding.calculateBottomPadding() + 16.dp,
                ),
        ) {
            // 特色卡片横向并排区域（“我的喜欢”与“收藏专辑”）
            item(key = "library_hero_cards_row") {
                val effectiveFavCount = if (favoriteCount > 0) favoriteCount else favoriteMids.size
                AdaptiveHeroCardRow(
                    scrollKey = "library_hero_cards_row",
                    firstKey = "library_favorite_music_card",
                    secondKey = "library_favorite_albums_card",
                    firstCard = { cardModifier ->
                        FavoriteMusicCard(
                            totalCount = effectiveFavCount,
                            onCardClick = {
                                val favPlaylist =
                                    Playlist(
                                        dirId = 201L,
                                        name = "我喜欢的音乐",
                                        songCount = effectiveFavCount,
                                        isFav = true,
                                    )
                                onOpenPlaylist(favPlaylist)
                            },
                            isPageVisible = isPageVisible,
                            modifier = cardModifier,
                        )
                    },
                    secondCard = { cardModifier ->
                        FavoriteAlbumsCard(
                            onCardClick = {
                                navigation.navigateToFavoriteAlbums()
                            },
                            isPageVisible = isPageVisible,
                            modifier = cardModifier,
                        )
                    },
                )
            }

            // 歌单标题
            if (isLoggedIn) {
                item {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (playlists.isNotEmpty()) "创建与收藏的歌单 (${playlists.size})" else "创建与收藏的歌单",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { showCreatePlaylistDialog = true },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "新建歌单",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                items(playlists, key = { it.dirId.toString() + "_" + it.tid }) { playlist ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onOpenPlaylist(playlist) },
                                    onLongClick = {
                                        if (!playlist.isMyFavorite) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selectedPlaylistForAction = playlist
                                        }
                                    },
                                ).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AlbumArtImage(
                            coverUrl = playlist.thumbnailPicUrl,
                            candidates = playlist.thumbnailCandidates,
                            contentDescription = playlist.name,
                            shape = RoundedCornerShape(8.dp),
                            elevation = 2.dp,
                            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.12f)),
                            placeholderIconSize = 24.dp,
                            modifier = Modifier.size(48.dp),
                        )

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = playlist.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${playlist.songCount} 首",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        IconButton(
                            onClick = { selectedPlaylistForAction = playlist },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "更多操作",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    // 歌单长按操作弹窗
    if (selectedPlaylistForAction != null) {
        val playlist = selectedPlaylistForAction!!
        ModalBottomSheet(
            onDismissRequest = { selectedPlaylistForAction = null },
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
                        .padding(bottom = 32.dp),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AlbumArtImage(
                        coverUrl = playlist.thumbnailPicUrl,
                        candidates = playlist.thumbnailCandidates,
                        contentDescription = playlist.name,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = playlist.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text =
                                if (playlist.isPrivate) {
                                    "私密歌单 · ${playlist.songCount} 首"
                                } else if (playlist.isCreated) {
                                    "自建歌单 · ${playlist.songCount} 首"
                                } else {
                                    "收藏歌单 · ${playlist.songCount} 首"
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                val isShareable = playlist.tid > 0L && !playlist.isPrivate
                val copyTextColor =
                    if (isShareable) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = isShareable) {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val url = "https://i.y.qq.com/n2/m/share/details/taoge.html?id=${playlist.tid}"
                                val text = "${playlist.name}\n$url"
                                val clip = ClipData.newPlainText("playlist", text)
                                clipboard.setPrimaryClip(clip)
                                Toast.makeText(context, "已复制分享链接", Toast.LENGTH_SHORT).show()
                                selectedPlaylistForAction = null
                            }.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "分享链接",
                        tint = copyTextColor,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "分享链接",
                            style = MaterialTheme.typography.bodyLarge,
                            color = copyTextColor,
                        )
                        if (!isShareable) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (playlist.isPrivate) "私密歌单无法获取分享链接" else "私人歌单无法获取分享链接",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            )
                        }
                    }
                }

                if (playlist.isCreated && !playlist.isMyFavorite) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val target = playlist
                                    selectedPlaylistForAction = null
                                    playlistToEdit = target
                                }.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "编辑歌单",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = "编辑歌单",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    val isPrivate = playlist.isPrivate
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val target = playlist
                                    val targetNewPrivate = !isPrivate
                                    selectedPlaylistForAction = null
                                    scope.launch {
                                        val (success, msg) = apiService.setPlaylistPrivacy(target, targetNewPrivate)
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        if (success) {
                                            UserLibraryCacheManager.loadLibrary(apiService, forceRefresh = true)
                                        }
                                    }
                                }.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (isPrivate) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                            contentDescription = if (isPrivate) "公开歌单" else "私密此歌单",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = if (isPrivate) "公开歌单" else "私密此歌单",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                val target = playlist
                                selectedPlaylistForAction = null
                                playlistToDelete = target
                            }.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = if (playlist.isCreated) "删除歌单" else "取消收藏歌单",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }

    if (playlistToDelete != null) {
        val target = playlistToDelete!!
        val isCreated = target.isCreated
        AlertDialog(
            onDismissRequest = { playlistToDelete = null },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = {
                Text(
                    text = if (isCreated) "删除歌单" else "取消收藏歌单",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "确定要${if (isCreated) "删除自建歌单" else "取消收藏歌单"}《${target.name}》吗？${if (isCreated) "删除后不可恢复。" else ""}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val toDel = target
                        playlistToDelete = null
                        scope.launch {
                            val success = apiService.deletePlaylist(toDel)
                            if (success) {
                                Toast.makeText(context, if (isCreated) "已删除歌单" else "已取消收藏", Toast.LENGTH_SHORT).show()
                                UserLibraryCacheManager.loadLibrary(apiService, forceRefresh = true)
                            } else {
                                Toast.makeText(context, "操作失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text(
                        text = if (isCreated) "删除" else "取消收藏",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToDelete = null }) {
                    Text("取消")
                }
            },
        )
    }

    if (playlistToEdit != null) {
        val target = playlistToEdit!!
        var newName by remember(target) { mutableStateOf(target.name) }
        var newDesc by remember(target) { mutableStateOf(target.description) }
        var selectedCoverUri by remember(target) { mutableStateOf<Uri?>(null) }
        var isSaving by remember { mutableStateOf(false) }

        val coverPickerLauncher =
            rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickVisualMedia(),
            ) { uri ->
                if (uri != null) {
                    selectedCoverUri = uri
                }
            }

        val nameChanged = newName.trim() != target.name
        val descChanged = newDesc.trim() != target.description.trim()
        val coverChanged = selectedCoverUri != null
        val canSave = newName.isNotBlank() && (nameChanged || descChanged || coverChanged) && !isSaving

        AlertDialog(
            onDismissRequest = {
                if (!isSaving) playlistToEdit = null
            },
            title = {
                Text(
                    text = "编辑歌单",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(96.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !isSaving) {
                                    coverPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selectedCoverUri != null) {
                            AsyncImage(
                                model = selectedCoverUri,
                                contentDescription = "新歌单封面",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            AlbumArtImage(
                                coverUrl = target.picUrl,
                                contentDescription = target.name,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                                    .background(Color.Black.copy(alpha = 0.52f))
                                    .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (coverChanged) "已选新图" else "更换封面",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }
                    }

                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("歌单名称") },
                        placeholder = { Text("请输入歌单名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isSaving,
                    )

                    OutlinedTextField(
                        value = newDesc,
                        onValueChange = { newDesc = it },
                        label = { Text("歌单简介") },
                        placeholder = { Text("介绍一下这个歌单...") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isSaving,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        isSaving = true
                        scope.launch {
                            try {
                                var uploadedPicUrl: String? = null
                                if (selectedCoverUri != null) {
                                    val compressed =
                                        withContext(Dispatchers.IO) {
                                            compressCoverImageToJpeg(context, selectedCoverUri!!)
                                        }
                                    if (compressed == null) {
                                        Toast.makeText(context, "读取所选图片失败", Toast.LENGTH_SHORT).show()
                                        return@launch
                                    }
                                    val uploadResult = apiService.uploadPlaylistCover(compressed)
                                    if (uploadResult.isFailure) {
                                        Toast
                                            .makeText(
                                                context,
                                                uploadResult.exceptionOrNull()?.message ?: "封面上传失败",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        return@launch
                                    }
                                    uploadedPicUrl = uploadResult.getOrNull()
                                }

                                val (success, msg) =
                                    apiService.editPlaylist(
                                        playlist = target,
                                        newName = if (nameChanged) newName.trim() else null,
                                        newDesc = if (descChanged) newDesc.trim() else null,
                                        newPicUrl = uploadedPicUrl,
                                    )
                                if (success) {
                                    UserLibraryCacheManager.saveCachedPlaylistMetadata(
                                        target.copy(
                                            name = if (nameChanged) newName.trim() else target.name,
                                            description = if (descChanged) newDesc.trim() else target.description,
                                            picUrl = uploadedPicUrl ?: target.picUrl,
                                        ),
                                    )
                                    Toast.makeText(context, "歌单信息已更新", Toast.LENGTH_SHORT).show()
                                    playlistToEdit = null
                                    UserLibraryCacheManager.loadLibrary(apiService, forceRefresh = true)
                                } else {
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            } finally {
                                isSaving = false
                            }
                        }
                    },
                ) {
                    Text(if (isSaving) "保存中..." else "保存")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isSaving,
                    onClick = { playlistToEdit = null },
                ) {
                    Text("取消")
                }
            },
        )
    }

    // 新建歌单弹窗
    if (showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
        )
    }
}

private const val MAX_PLAYLIST_COVER_PX = 1080
private const val PLAYLIST_COVER_JPEG_QUALITY = 88

private fun compressCoverImageToJpeg(
    context: Context,
    uri: Uri,
): ByteArray? =
    try {
        val finalBitmap =
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
                android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    val maxSide = maxOf(w, h)
                    if (maxSide > MAX_PLAYLIST_COVER_PX && maxSide > 0) {
                        val scale = MAX_PLAYLIST_COVER_PX.toFloat() / maxSide
                        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    }
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
                val origW = bounds.outWidth
                val origH = bounds.outHeight
                if (origW <= 0 || origH <= 0) return null

                var sampleSize = 1
                while (origW / (sampleSize * 2) >= MAX_PLAYLIST_COVER_PX || origH / (sampleSize * 2) >= MAX_PLAYLIST_COVER_PX) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val decoded =
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, decodeOpts)
                    } ?: return null

                val maxSide = maxOf(decoded.width, decoded.height)
                if (maxSide > MAX_PLAYLIST_COVER_PX) {
                    val scale = MAX_PLAYLIST_COVER_PX.toFloat() / maxSide
                    val scaledW = (decoded.width * scale).toInt().coerceAtLeast(1)
                    val scaledH = (decoded.height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, scaledW, scaledH, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
            }

        try {
            ByteArrayOutputStream().use { bos ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, PLAYLIST_COVER_JPEG_QUALITY, bos)
                bos.toByteArray()
            }
        } finally {
            finalBitmap.recycle()
        }
    } catch (e: OutOfMemoryError) {
        android.util.Log.w("LibraryScreen", "compressCoverImageToJpeg OOM", e)
        null
    } catch (e: Exception) {
        android.util.Log.w("LibraryScreen", "compressCoverImageToJpeg failed", e)
        null
    }
