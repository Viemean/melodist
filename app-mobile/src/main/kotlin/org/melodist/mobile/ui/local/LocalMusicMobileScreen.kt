package org.melodist.mobile.ui.local

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.melodist.data.LocalFileItem
import org.melodist.data.LocalMusicManager
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.mobile.ui.components.SongListDeleteType
import org.melodist.mobile.ui.storage.StorageDirectoryListView
import org.melodist.mobile.ui.storage.StorageItemModel
import org.melodist.mobile.ui.storage.StoragePathBreadcrumbs
import org.melodist.mobile.ui.storage.StorageScanProgressCard
import org.melodist.model.SongSortOrder
import org.melodist.playback.PlaybackManager
import java.io.File
import org.melodist.core.ui.R as CoreUiR

enum class LocalMusicViewMode {
    Library, // 已扫描本地音乐库
    Directory, // 本地目录树浏览
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalMusicMobileScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 检查与申请权限
    val permissionToRequest =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, permissionToRequest) == PackageManager.PERMISSION_GRANTED,
        )
    }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            hasPermission = granted
            if (!granted) {
                Toast.makeText(context, "未授予存储权限，无法读取本地音频", Toast.LENGTH_SHORT).show()
            }
        }

    val scannedSongs by LocalMusicManager.scannedSongsFlow.collectAsState()
    var sortOrder by remember { mutableStateOf(LocalMusicManager.getSortOrder()) }
    var viewMode by remember {
        mutableStateOf(if (scannedSongs.isNotEmpty()) LocalMusicViewMode.Library else LocalMusicViewMode.Directory)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewMode) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) {
                    LocalDirectoryCoverLoader.clear()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)

        if (viewMode != LocalMusicViewMode.Directory) {
            LocalDirectoryCoverLoader.clear()
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            LocalDirectoryCoverLoader.clear()
        }
    }

    val storageDrives =
        remember(hasPermission) {
            if (hasPermission) LocalMusicManager.detectStorageDrives(context) else emptyList()
        }
    var currentDrive by remember(storageDrives) {
        mutableStateOf(storageDrives.firstOrNull())
    }

    var currentPath by remember(currentDrive) {
        val last = LocalMusicManager.getLastDirectory()
        val defaultPath = currentDrive?.path ?: "/storage/emulated/0"
        mutableStateOf(if (File(last).exists()) last else defaultPath)
    }
    var pathHistory by remember(currentDrive) {
        mutableStateOf<List<String>>(listOf(currentPath))
    }

    var directoryItems by remember { mutableStateOf<List<LocalFileItem>>(emptyList()) }
    var isLoadingDirectory by remember { mutableStateOf(false) }

    var isScanning by remember { mutableStateOf(false) }
    var scanStatus by remember { mutableStateOf<String?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }

    var showClearConfirmDialog by remember { mutableStateOf(false) }

    fun refreshScannedSongs() {
        LocalMusicManager.notifyScannedSongsChanged()
    }

    fun loadDirectory(targetPath: String) {
        isLoadingDirectory = true
        scope.launch {
            try {
                directoryItems = LocalMusicManager.listDirectory(targetPath)
                currentPath = targetPath
                LocalMusicManager.setLastDirectory(targetPath)
            } catch (e: Exception) {
                Toast.makeText(context, "打开目录失败: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                isLoadingDirectory = false
            }
        }
    }

    fun startScan(targetFolder: String) {
        if (isScanning) return
        isScanning = true
        scanStatus = "正在检索目录中的音频文件..."
        scanJob =
            scope.launch {
                try {
                    LocalMusicManager.scanDirectory(targetFolder, forceRefresh = true) { title, cur, total ->
                        scanStatus = if (total > 0) "[$cur/$total] $title" else "[$cur] $title"
                    }
                    refreshScannedSongs()
                    viewMode = LocalMusicViewMode.Library
                    Toast.makeText(context, "本地音乐扫描完成", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "扫描失败: ${e.message}", Toast.LENGTH_SHORT).show()
                } finally {
                    isScanning = false
                    scanStatus = null
                }
            }
    }

    fun startSystemScan() {
        if (isScanning) return
        isScanning = true
        scanStatus = "正在检索系统媒体库中的音频..."
        scanJob =
            scope.launch {
                try {
                    val songs =
                        LocalMusicManager.scanSystemMediaStore(context, forceRefresh = true) { title, cur, total ->
                            scanStatus = if (total > 0) "[$cur/$total] $title" else "[$cur] $title"
                        }
                    refreshScannedSongs()
                    viewMode = LocalMusicViewMode.Library
                    Toast.makeText(context, "已导入 ${songs.size} 首歌曲", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "系统扫描失败: ${e.message}", Toast.LENGTH_SHORT).show()
                } finally {
                    isScanning = false
                    scanStatus = null
                }
            }
    }

    LaunchedEffect(hasPermission, viewMode) {
        if (hasPermission) {
            if (viewMode == LocalMusicViewMode.Directory) {
                loadDirectory(currentPath)
            } else if (viewMode == LocalMusicViewMode.Library) {
                LocalMusicManager.healMissingCovers()
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (!hasPermission) {
            // 未授权提示卡片
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(contentPadding),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_lock),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(64.dp),
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "需要存储访问权限",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "请授予读取音频文件权限，以扫描并播放本地音乐",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Button(onClick = { permissionLauncher.launch(permissionToRequest) }) {
                        Text("授权访问本地音乐")
                    }
                }
            }
        } else {
            when (viewMode) {
                LocalMusicViewMode.Library -> {
                    CommonSongList(
                        songs = scannedSongs,
                        sortOrder = sortOrder,
                        showLocalBadge = false,
                        deleteType = SongListDeleteType.LocalFile,
                        enableDownload = false,
                        contentPadding =
                            PaddingValues(
                                top = 2.dp,
                                bottom = contentPadding.calculateBottomPadding() + 16.dp,
                            ),
                        emptyContent = {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_library_music),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.outlineVariant,
                                        modifier = Modifier.size(56.dp),
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "暂无已扫描的本地歌曲",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(onClick = { startSystemScan() }) {
                                            Icon(
                                                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_sync),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("扫描系统音乐")
                                        }
                                        FilledTonalButton(onClick = {
                                            viewMode = LocalMusicViewMode.Directory
                                            loadDirectory(currentDrive?.path ?: "/storage/emulated/0")
                                        }) {
                                            Icon(
                                                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_folder),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("浏览文件夹")
                                        }
                                    }
                                }
                            }
                        },
                        headerItems = {
                            item(key = "local_top_header") {
                                LocalMusicTopHeader(
                                    viewMode = viewMode,
                                    scannedSongsCount = scannedSongs.size,
                                    isScanning = isScanning,
                                    scanStatus = scanStatus,
                                    onViewModeChange = { mode ->
                                        viewMode = mode
                                        if (mode == LocalMusicViewMode.Library) {
                                            refreshScannedSongs()
                                        } else {
                                            loadDirectory(currentPath)
                                        }
                                    },
                                    onScanClick = { startSystemScan() },
                                    onCancelScan = {
                                        scanJob?.cancel()
                                        isScanning = false
                                        scanStatus = null
                                        refreshScannedSongs()
                                    },
                                )
                            }
                            if (scannedSongs.isNotEmpty()) {
                                item(key = "local_library_sort_header") {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 2.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "共 ${scannedSongs.size} 首歌曲",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            var showSortMenu by remember { mutableStateOf(false) }
                                            Box {
                                                TextButton(
                                                    onClick = { showSortMenu = true },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_sort),
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(
                                                        text = sortOrder.label,
                                                        style = MaterialTheme.typography.labelMedium,
                                                    )
                                                }
                                                DropdownMenu(
                                                    expanded = showSortMenu,
                                                    onDismissRequest = { showSortMenu = false },
                                                ) {
                                                    SongSortOrder.entries.forEach { order ->
                                                        DropdownMenuItem(
                                                            text = {
                                                                Text(
                                                                    text = order.label,
                                                                    fontWeight = if (sortOrder == order) FontWeight.Bold else FontWeight.Normal,
                                                                    color =
                                                                        if (sortOrder ==
                                                                            order
                                                                        ) {
                                                                            MaterialTheme.colorScheme.primary
                                                                        } else {
                                                                            MaterialTheme.colorScheme.onSurface
                                                                        },
                                                                )
                                                            },
                                                            onClick = {
                                                                sortOrder = order
                                                                LocalMusicManager.setSortOrder(order)
                                                                showSortMenu = false
                                                            },
                                                            leadingIcon =
                                                                if (sortOrder == order) {
                                                                    {
                                                                        Icon(
                                                                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_check),
                                                                            contentDescription = null,
                                                                            tint = MaterialTheme.colorScheme.primary,
                                                                        )
                                                                    }
                                                                } else {
                                                                    null
                                                                },
                                                        )
                                                    }
                                                }
                                            }

                                            Spacer(modifier = Modifier.width(4.dp))

                                            TextButton(onClick = { showClearConfirmDialog = true }) {
                                                Text("清空库", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    )
                }

                LocalMusicViewMode.Directory -> {
                    val storageItems =
                        directoryItems.map { item ->
                            val detail =
                                if (item.isDirectory) {
                                    "文件夹"
                                } else {
                                    "%.1f MB".format(item.size / (1024f * 1024f))
                                }
                            val existingSong = if (!item.isDirectory) LocalMusicManager.findSongByPath(item.path) else null
                            StorageItemModel(
                                id = item.path,
                                name = item.name,
                                isDirectory = item.isDirectory,
                                detailText = detail,
                                coverUrl = existingSong?.coverUrl?.ifBlank { null },
                                raw = item,
                            )
                        }

                    StorageDirectoryListView(
                        items = storageItems,
                        isLoading = isLoadingDirectory,
                        onItemClick = { clicked ->
                            val item = clicked.raw as LocalFileItem
                            if (item.isDirectory) {
                                pathHistory = pathHistory + item.path
                                loadDirectory(item.path)
                            } else {
                                val audioItems = directoryItems.filter { !it.isDirectory && it.isAudio }
                                val folderSongs =
                                    audioItems.map { audioItem ->
                                        LocalMusicManager.findSongByPath(audioItem.path)
                                            ?: LocalMusicManager.buildTempSong(audioItem.path, audioItem.name)
                                    }
                                val targetIndex = audioItems.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
                                if (folderSongs.isNotEmpty()) {
                                    PlaybackManager.setPlaylist(folderSongs, startIndex = targetIndex)
                                }
                            }
                        },
                        contentPadding =
                            PaddingValues(
                                top = 2.dp,
                                bottom = contentPadding.calculateBottomPadding() + 16.dp,
                            ),
                        headerItems = {
                            item(key = "local_top_header") {
                                LocalMusicTopHeader(
                                    viewMode = viewMode,
                                    scannedSongsCount = scannedSongs.size,
                                    isScanning = isScanning,
                                    scanStatus = scanStatus,
                                    onViewModeChange = { mode ->
                                        viewMode = mode
                                        if (mode == LocalMusicViewMode.Library) {
                                            refreshScannedSongs()
                                        } else {
                                            loadDirectory(currentPath)
                                        }
                                    },
                                    onScanClick = { startSystemScan() },
                                    onCancelScan = {
                                        scanJob?.cancel()
                                        isScanning = false
                                        scanStatus = null
                                        refreshScannedSongs()
                                    },
                                )
                            }
                            item(key = "local_breadcrumbs") {
                                StoragePathBreadcrumbs(
                                    currentPath = currentPath,
                                    onNavigateToSegment = { segmentPath ->
                                        pathHistory = pathHistory.takeWhile { it != segmentPath } + segmentPath
                                        loadDirectory(segmentPath)
                                    },
                                    onNavigateUp = {
                                        if (pathHistory.size > 1) {
                                            val nextHist = pathHistory.dropLast(1)
                                            pathHistory = nextHist
                                            loadDirectory(nextHist.last())
                                        }
                                    },
                                    canNavigateUp = pathHistory.size > 1,
                                )
                            }
                            item(key = "local_dir_actions") {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "当前包含 ${directoryItems.size} 项",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    FilledTonalButton(
                                        onClick = { startScan(currentPath) },
                                        enabled = !isScanning,
                                    ) {
                                        Icon(
                                            ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_sync),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("扫描此目录到音乐库", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    // 存储盘选择底部弹窗
    // 清空本地音乐库缓存确认
    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("清空本地音乐库") },
            text = { Text("确定要清除本地音乐库的索引与缓存吗？设备中的实际音频文件不会被删除。") },
            confirmButton = {
                TextButton(onClick = {
                    LocalMusicManager.clearLibrary()
                    refreshScannedSongs()
                    showClearConfirmDialog = false
                }) {
                    Text("确认清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun LocalMusicTopHeader(
    viewMode: LocalMusicViewMode,
    scannedSongsCount: Int,
    isScanning: Boolean,
    scanStatus: String?,
    onViewModeChange: (LocalMusicViewMode) -> Unit,
    onScanClick: () -> Unit,
    onCancelScan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = viewMode == LocalMusicViewMode.Library,
                    onClick = { onViewModeChange(LocalMusicViewMode.Library) },
                    label = { Text("音乐库 ($scannedSongsCount)") },
                    leadingIcon = {
                        Icon(ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_library_music), contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    shape = RoundedCornerShape(8.dp),
                )
                FilterChip(
                    selected = viewMode == LocalMusicViewMode.Directory,
                    onClick = { onViewModeChange(LocalMusicViewMode.Directory) },
                    label = { Text("文件目录") },
                    leadingIcon = {
                        Icon(ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_folder), contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    shape = RoundedCornerShape(8.dp),
                )
            }

            // 扫描系统音乐选项
            FilledTonalButton(
                onClick = onScanClick,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Icon(ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_sync), contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("扫描", style = MaterialTheme.typography.labelSmall)
            }
        }

        // 扫描进度卡片
        if (isScanning && scanStatus != null) {
            StorageScanProgressCard(
                scanStatus = scanStatus,
                onCancel = onCancelScan,
            )
        }
    }
}
