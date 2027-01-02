package org.melodist.mobile.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.createPlaylist
import org.melodist.api.editPlaylist
import org.melodist.api.uploadPlaylistCover
import org.melodist.data.UserLibraryCacheManager
import org.melodist.model.Playlist
import java.io.ByteArrayOutputStream
import org.melodist.core.ui.R as CoreUiR

/**
 * 通用歌单编辑 / 新建对话框（统一编辑歌单、新建歌单、新建并添加）。
 *
 * @param onDismissRequest 关闭对话框时的回调
 * @param editingPlaylist 传入现有歌单时进入编辑模式；为 null 时进入新建模式
 * @param title 对话框标题文本
 * @param confirmButtonText 确认按钮文本
 * @param onCreated 新建模式创建成功后的回调函数，参数为新建歌单的 dirId 与名称，返回值表示是否关闭对话框
 */
@Composable
fun PlaylistEditorDialog(
    onDismissRequest: () -> Unit,
    editingPlaylist: Playlist? = null,
    title: String = if (editingPlaylist != null) "编辑歌单" else "新建歌单",
    confirmButtonText: String = if (editingPlaylist != null) "保存" else "创建",
    onCreated: (suspend (dirId: Long, name: String) -> Boolean)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiService = remember { MusicApiService.shared }

    var playlistName by remember(editingPlaylist) { mutableStateOf(editingPlaylist?.name.orEmpty()) }
    var playlistDesc by remember(editingPlaylist) { mutableStateOf(editingPlaylist?.description.orEmpty()) }
    var selectedCoverUri by remember(editingPlaylist) { mutableStateOf<Uri?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }

    val coverPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
            if (uri != null) {
                selectedCoverUri = uri
            }
        }

    val nameChanged = editingPlaylist != null && playlistName.trim() != editingPlaylist.name
    val descChanged = editingPlaylist != null && playlistDesc.trim() != editingPlaylist.description.trim()
    val coverChanged = selectedCoverUri != null
    val canSubmit =
        if (editingPlaylist != null) {
            playlistName.isNotBlank() && (nameChanged || descChanged || coverChanged) && !isSubmitting
        } else {
            playlistName.isNotBlank() && !isSubmitting
        }

    AlertDialog(
        onDismissRequest = {
            if (!isSubmitting) {
                onDismissRequest()
            }
        },
        title = {
            Text(
                text = title,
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
                            .clickable(enabled = !isSubmitting) {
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
                    } else if (editingPlaylist != null) {
                        AlbumArtImage(
                            coverUrl = editingPlaylist.picUrl,
                            contentDescription = editingPlaylist.name,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_add_photo_alternate),
                                contentDescription = "选择歌单封面",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp),
                            )
                        }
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
                            text =
                                when {
                                    coverChanged -> "已选新图"
                                    editingPlaylist != null -> "更换封面"
                                    else -> "选择封面"
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                        )
                    }
                }

                OutlinedTextField(
                    value = playlistName,
                    onValueChange = { playlistName = it },
                    label = { Text("歌单名称") },
                    placeholder = { Text("请输入歌单名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isSubmitting,
                )

                OutlinedTextField(
                    value = playlistDesc,
                    onValueChange = { playlistDesc = it },
                    label = { Text("歌单简介") },
                    placeholder = { Text("介绍一下这个歌单...") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isSubmitting,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                onClick = {
                    val trimmedName = playlistName.trim()
                    val trimmedDesc = playlistDesc.trim()
                    isSubmitting = true
                    scope.launch {
                        try {
                            if (editingPlaylist != null) {
                                var uploadedPicUrl: String? = null
                                val coverUri = selectedCoverUri
                                if (coverUri != null) {
                                    val compressed =
                                        withContext(Dispatchers.IO) {
                                            compressCoverImageToJpeg(context, coverUri)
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
                                        playlist = editingPlaylist,
                                        newName = if (nameChanged) trimmedName else null,
                                        newDesc = if (descChanged) trimmedDesc else null,
                                        newPicUrl = uploadedPicUrl,
                                    )
                                if (success) {
                                    UserLibraryCacheManager.saveCachedPlaylistMetadata(
                                        editingPlaylist.copy(
                                            name = if (nameChanged) trimmedName else editingPlaylist.name,
                                            description = if (descChanged) trimmedDesc else editingPlaylist.description,
                                            picUrl = uploadedPicUrl ?: editingPlaylist.picUrl,
                                        ),
                                    )
                                    Toast.makeText(context, "歌单信息已更新", Toast.LENGTH_SHORT).show()
                                    onDismissRequest()
                                    UserLibraryCacheManager.loadLibrary(apiService, forceRefresh = true)
                                } else {
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                val (success, dirId, msg) = apiService.createPlaylist(trimmedName)
                                if (!success) {
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    return@launch
                                }

                                if (dirId > 0L && (selectedCoverUri != null || trimmedDesc.isNotBlank())) {
                                    var uploadedPicUrl: String? = null
                                    val coverUri = selectedCoverUri
                                    if (coverUri != null) {
                                        val compressed =
                                            withContext(Dispatchers.IO) {
                                                compressCoverImageToJpeg(context, coverUri)
                                            }
                                        val uploadResult =
                                            if (compressed != null) {
                                                apiService.uploadPlaylistCover(compressed)
                                            } else {
                                                null
                                            }
                                        if (uploadResult == null || uploadResult.isFailure) {
                                            Toast.makeText(context, "歌单已创建，但封面上传失败", Toast.LENGTH_SHORT).show()
                                        } else {
                                            uploadedPicUrl = uploadResult.getOrNull()
                                        }
                                    }

                                    if (trimmedDesc.isNotBlank() || uploadedPicUrl != null) {
                                        val (editSuccess, _) =
                                            apiService.editPlaylist(
                                                dirId = dirId,
                                                newDesc = trimmedDesc.takeIf { it.isNotBlank() },
                                                newPicUrl = uploadedPicUrl,
                                            )
                                        if (!editSuccess) {
                                            Toast.makeText(context, "歌单已创建，但补充信息保存失败", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }

                                UserLibraryCacheManager.loadLibrary(apiService, forceRefresh = true)
                                val shouldDismiss =
                                    if (onCreated != null) {
                                        onCreated(dirId, trimmedName)
                                    } else {
                                        Toast.makeText(context, "歌单创建成功", Toast.LENGTH_SHORT).show()
                                        true
                                    }
                                if (shouldDismiss) {
                                    onDismissRequest()
                                }
                            }
                        } finally {
                            isSubmitting = false
                        }
                    }
                },
            ) {
                val submittingText = if (editingPlaylist != null) "保存中..." else "创建中..."
                Text(if (isSubmitting) submittingText else confirmButtonText)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSubmitting,
                onClick = onDismissRequest,
            ) {
                Text("取消")
            }
        },
    )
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
        android.util.Log.w("PlaylistEditorDialog", "compressCoverImageToJpeg OOM", e)
        null
    } catch (e: Exception) {
        android.util.Log.w("PlaylistEditorDialog", "compressCoverImageToJpeg failed", e)
        null
    }
