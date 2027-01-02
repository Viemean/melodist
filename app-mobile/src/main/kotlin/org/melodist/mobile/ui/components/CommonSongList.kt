package org.melodist.mobile.ui.components

import android.content.res.Configuration
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.PlaybackCredentialsManager
import org.melodist.api.PlaybackVipTier
import org.melodist.mobile.ui.components.songlist.SongListBatchDialogs
import org.melodist.mobile.ui.components.songlist.SongListFastScroller
import org.melodist.mobile.ui.components.songlist.SongListFloatingActions
import org.melodist.mobile.util.SongSorter
import org.melodist.model.Song
import org.melodist.model.SongSortOrder
import org.melodist.playback.ListenTogetherManager
import org.melodist.playback.PlaybackManager
import org.melodist.playback.QueuePaginationSource

enum class SongListDeleteType {
    None,
    PlaylistTrack,
    LocalFile,
    WebDavFile,
    RecentHistory,
    PlayerQueue,
}

/**
 * 通用歌曲列表组件。
 * 统一管理歌单、每日推荐、搜索结果、歌手与专辑详情中的歌曲行渲染、
 * 播放状态高亮、即时过滤、多选批量操作以及单曲更多操作弹窗 (SongActionBottomSheet)。
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CommonSongList(
    songs: List<Song>,
    modifier: Modifier = Modifier,
    sortOrder: SongSortOrder = SongSortOrder.DEFAULT,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    state: LazyListState = rememberLazyListState(),
    headerItems: (LazyListScope.() -> Unit)? = null,
    footerItems: (LazyListScope.() -> Unit)? = null,
    emptyContent: (@Composable () -> Unit)? = null,
    showLocalBadge: Boolean = true,
    showWebDavBadge: Boolean = true,
    showQualityBadge: Boolean = false,
    sectionHeaderProvider: ((Song) -> String?)? = null,
    paginationSource: QueuePaginationSource? = null,
    deleteType: SongListDeleteType = SongListDeleteType.None,
    enableDownload: Boolean = true,
    enableFilter: Boolean = true,
    onFilterClick: (() -> Unit)? = null,
    playlistDirId: Long = 0L,
    onDeleteSelected: (suspend (List<Song>) -> Unit)? = null,
    onSongClick: ((songs: List<Song>, index: Int) -> Unit)? = null,
    onMoreClick: ((Song) -> Unit)? = null,
    onDeleteLocalFile: ((Song) -> Unit)? = null,
    itemExtraContent: (@Composable (song: Song, onOpenMore: (Song) -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val apiService = remember { MusicApiService.shared }

    val rawCurrentSong by PlaybackManager.currentSong.collectAsState()
    val rawIsPlaying by PlaybackManager.isPlaying.collectAsState()
    val currentPlayingMid by remember {
        derivedStateOf {
            if (rawIsPlaying) rawCurrentSong?.songMid.orEmpty() else ""
        }
    }
    val effectiveVipTier by PlaybackCredentialsManager.effectiveVipTierFlow.collectAsState()
    val currentRoom by ListenTogetherManager.currentRoom.collectAsState()
    val isBothVip by ListenTogetherManager.isBothVip.collectAsState()
    val showVipForPaidSongs =
        if (currentRoom != null) {
            !effectiveVipTier.isFormalVip || !isBothVip
        } else {
            !effectiveVipTier.canPlayVipFull
        }

    var internalActionSong by remember { mutableStateOf<Song?>(null) }
    var isFloatingButtonsVisible by remember { mutableStateOf(false) }
    var keepAliveTrigger by remember { mutableIntStateOf(0) }

    var isFilterExpanded by remember { mutableStateOf(false) }
    var filterQuery by remember { mutableStateOf("") }
    val filterFocusRequester = remember { FocusRequester() }

    var isMultiSelectMode by remember { mutableStateOf(false) }
    val selectedMids = remember { mutableStateMapOf<String, Song>() }

    var showBatchDeleteDialog by remember { mutableStateOf(false) }
    var showBatchDownloadDialog by remember { mutableStateOf(false) }
    var showAddToMenuDialog by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }

    LaunchedEffect(isFilterExpanded) {
        if (isFilterExpanded) {
            delay(120)
            try {
                filterFocusRequester.requestFocus()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("SongListDeleteType", "Operation failed", e)
            }
        }
    }

    var isFastScrolling by remember { mutableStateOf(false) }

    val displaySongs by remember(songs, filterQuery, sortOrder) {
        derivedStateOf {
            val q = filterQuery.trim().lowercase()
            val filtered =
                if (q.isEmpty()) {
                    songs
                } else {
                    songs.filter { song ->
                        song.name.lowercase().contains(q) ||
                            song.singer.lowercase().contains(q) ||
                            song.album.lowercase().contains(q)
                    }
                }
            SongSorter.sort(filtered, sortOrder)
        }
    }

    val getSongItemKey: (Song) -> String = { song ->
        song.localFilePath?.takeIf { it.isNotBlank() } ?: song.songMid.ifBlank { song.songId.toString() }
    }

    val songItemKeys =
        remember(displaySongs) {
            val occurrences = mutableMapOf<String, Int>()
            displaySongs.map { song ->
                val baseKey = getSongItemKey(song).ifBlank { "song_${System.identityHashCode(song)}" }
                val count = occurrences.getOrDefault(baseKey, 0)
                occurrences[baseKey] = count + 1
                if (count == 0) baseKey else "${baseKey}_#$count"
            }
        }

    val isAllSelected =
        remember(displaySongs, selectedMids.size) {
            displaySongs.isNotEmpty() &&
                displaySongs.all {
                    selectedMids.containsKey(getSongItemKey(it))
                }
        }

    fun toggleSongSelection(song: Song) {
        val key = getSongItemKey(song)
        if (selectedMids.containsKey(key)) {
            selectedMids.remove(key)
        } else {
            selectedMids[key] = song
        }
    }

    fun selectAll() {
        displaySongs.forEach { song ->
            val key = getSongItemKey(song)
            selectedMids[key] = song
        }
    }

    fun clearSelection() {
        selectedMids.clear()
    }

    fun exitMultiSelect() {
        selectedMids.clear()
        isMultiSelectMode = false
    }

    BackHandler(enabled = isMultiSelectMode) {
        exitMultiSelect()
    }

    LaunchedEffect(state.isScrollInProgress, keepAliveTrigger) {
        if (state.isScrollInProgress) {
            isFloatingButtonsVisible = true
        } else if (isFloatingButtonsVisible) {
            delay(3000L)
            isFloatingButtonsVisible = false
        }
    }

    val handleSongClick =
        remember(songs, sortOrder, filterQuery, onSongClick, paginationSource) {
            { song: Song, displayIndex: Int ->
                val targetSongs =
                    if (sortOrder == SongSortOrder.DEFAULT) {
                        songs
                    } else {
                        SongSorter.sort(songs, sortOrder)
                    }

                val songKey = getSongItemKey(song)
                val fullIndex =
                    if (filterQuery.isBlank() && sortOrder == SongSortOrder.DEFAULT) {
                        displayIndex
                    } else {
                        val idx = targetSongs.indexOfFirst { target -> getSongItemKey(target) == songKey }
                        if (idx >= 0) idx else displayIndex
                    }

                if (onSongClick != null) {
                    onSongClick(targetSongs, fullIndex)
                } else {
                    PlaybackManager.setPlaylist(targetSongs, startIndex = fullIndex, paginationSource = paginationSource)
                }
            }
        }

    val handleMoreClick =
        remember(onMoreClick) {
            { song: Song ->
                if (onMoreClick != null) {
                    onMoreClick(song)
                } else {
                    internalActionSong = song
                }
            }
        }

    Box(modifier = modifier.fillMaxSize()) {
        if (songs.isEmpty() && headerItems == null && emptyContent != null) {
            emptyContent()
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = state,
                contentPadding = contentPadding,
            ) {
                headerItems?.invoke(this)

                if (songs.isEmpty() && emptyContent != null) {
                    item(key = "empty_placeholder") {
                        emptyContent()
                    }
                } else if (displaySongs.isEmpty() && filterQuery.isNotBlank()) {
                    item(key = "filter_empty_placeholder") {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "未找到与 \"$filterQuery\" 相关的歌曲",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            )
                        }
                    }
                }

                itemsIndexed(
                    items = displaySongs,
                    key = { index, _ -> songItemKeys.getOrElse(index) { "item_$index" } },
                    contentType = { _, _ -> "song_row" },
                ) { index, song ->
                    val songKey = getSongItemKey(song)
                    val isSelected = selectedMids.containsKey(songKey)
                    val sectionTitle =
                        if (sectionHeaderProvider != null) {
                            val currentHeader = sectionHeaderProvider(song)
                            val prevHeader = displaySongs.getOrNull(index - 1)?.let(sectionHeaderProvider)
                            if (!currentHeader.isNullOrBlank() && currentHeader != prevHeader) {
                                currentHeader
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                    val rowContent: @Composable () -> Unit = {
                        SongItemRow(
                            song = song,
                            isPlayingThis = song.songMid.isNotBlank() && song.songMid == currentPlayingMid,
                            highlightQuery = filterQuery,
                            showLocalBadge = showLocalBadge,
                            showWebDavBadge = showWebDavBadge,
                            showQualityBadge = showQualityBadge,
                            showVipForPaidSongs = showVipForPaidSongs,
                            isMultiSelectMode = isMultiSelectMode,
                            isSelected = isSelected,
                            onClick = { handleSongClick(song, index) },
                            onSelectToggle = { toggleSongSelection(song) },
                            onLongClick = {
                                if (!isMultiSelectMode) {
                                    isMultiSelectMode = true
                                    selectedMids[songKey] = song
                                }
                            },
                            onMoreClick = { handleMoreClick(song) },
                        )
                    }
                    if (sectionTitle != null || itemExtraContent != null) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (sectionTitle != null) {
                                Text(
                                    text = sectionTitle,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                start = 16.dp,
                                                end = 16.dp,
                                                top = if (index == 0) 8.dp else 14.dp,
                                                bottom = 4.dp,
                                            ),
                                )
                            }
                            rowContent()
                            itemExtraContent?.invoke(song, handleMoreClick)
                        }
                    } else {
                        rowContent()
                    }
                }

                footerItems?.invoke(this)
            }
        }

        val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val bottomPadding = contentPadding.calculateBottomPadding()
        val isImeVisible = WindowInsets.isImeVisible
        val effectiveBottomPadding = if (isImeVisible || isLandscape) 16.dp else bottomPadding.coerceAtLeast(16.dp)
        val isFloatingVisible =
            ((songs.isNotEmpty() && isFloatingButtonsVisible) || isFilterExpanded || filterQuery.isNotEmpty() || isMultiSelectMode) && !isFastScrolling

        SongListFloatingActions(
            visible = isFloatingVisible,
            bottomPadding = effectiveBottomPadding,
            enableFilter = enableFilter,
            customFilterClick = onFilterClick,
            isFilterExpanded = isFilterExpanded,
            filterQuery = filterQuery,
            filterFocusRequester = filterFocusRequester,
            onFilterQueryChange = {
                filterQuery = it
                keepAliveTrigger++
            },
            onExpandFilter = {
                isFilterExpanded = true
                keepAliveTrigger++
            },
            onCollapseFilter = {
                isFilterExpanded = false
                filterQuery = ""
                focusManager.clearFocus()
                keepAliveTrigger++
            },
            onClearFilter = {
                filterQuery = ""
                keepAliveTrigger++
            },
            isMultiSelectMode = isMultiSelectMode,
            isAllSelected = isAllSelected,
            enableDownload = enableDownload,
            deleteType = deleteType,
            onToggleSelectAll = {
                keepAliveTrigger++
                if (isAllSelected) {
                    clearSelection()
                } else {
                    selectAll()
                }
            },
            onBatchDownloadClick = {
                keepAliveTrigger++
                showBatchDownloadDialog = true
            },
            onBatchDeleteClick = {
                keepAliveTrigger++
                showBatchDeleteDialog = true
            },
            onBatchAddClick = {
                keepAliveTrigger++
                showAddToMenuDialog = true
            },
            onExitMultiSelect = {
                keepAliveTrigger++
                exitMultiSelect()
            },
            onScrollToTop = {
                keepAliveTrigger++
                scope.launch {
                    state.animateScrollToItem(0)
                }
            },
            onLocateCurrentPlaying = {
                keepAliveTrigger++
                val currentSongMid = PlaybackManager.currentSong.value?.songMid
                val activeIndex =
                    if (currentSongMid.isNullOrBlank()) {
                        -1
                    } else {
                        displaySongs.indexOfFirst { it.songMid == currentSongMid }
                    }

                if (activeIndex != -1) {
                    val footerCount = if (footerItems != null) 1 else 0
                    val headerCount = (state.layoutInfo.totalItemsCount - displaySongs.size - footerCount).coerceAtLeast(0)
                    scope.launch {
                        state.animateScrollToItem(headerCount + activeIndex)
                    }
                } else {
                    val msg =
                        if (filterQuery.isNotEmpty()) {
                            "当前在播歌曲不在过滤结果中"
                        } else {
                            "当前在播歌曲不在列表中"
                        }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.align(Alignment.BottomEnd),
        )

        // 超过 50 首歌曲时显示右侧快速滚动条
        if (displaySongs.size >= 50) {
            val hasFooter = footerItems != null
            val headerCount by remember(state, displaySongs.size, hasFooter) {
                derivedStateOf {
                    val footerCount = if (hasFooter) 1 else 0
                    (state.layoutInfo.totalItemsCount - displaySongs.size - footerCount).coerceAtLeast(0)
                }
            }
            SongListFastScroller(
                listState = state,
                totalItems = displaySongs.size,
                headerCount = headerCount,
                currentSongProvider = { index -> displaySongs.getOrNull(index) },
                sortOrder = sortOrder,
                onDragStateChanged = { isFastScrolling = it },
                modifier =
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = 16.dp, bottom = effectiveBottomPadding),
            )
        }

        // 单曲更多操作弹窗
        internalActionSong?.let { song ->
            SongActionBottomSheet(
                song = song,
                playlistContext = displaySongs,
                onDismissRequest = { internalActionSong = null },
                onDeleteLocalFile = onDeleteLocalFile,
            )
        }

        // 批量操作弹窗群组
        SongListBatchDialogs(
            showBatchDownloadDialog = showBatchDownloadDialog,
            onDismissBatchDownload = { showBatchDownloadDialog = false },
            showBatchDeleteDialog = showBatchDeleteDialog,
            onDismissBatchDelete = { showBatchDeleteDialog = false },
            showAddToMenuDialog = showAddToMenuDialog,
            onDismissAddToMenu = { showAddToMenuDialog = false },
            showAddToPlaylistDialog = showAddToPlaylistDialog,
            onDismissAddToPlaylist = { showAddToPlaylistDialog = false },
            onOpenAddToPlaylist = { showAddToPlaylistDialog = true },
            selectedSongs = selectedMids.values.toList(),
            deleteType = deleteType,
            playlistDirId = playlistDirId,
            apiService = apiService,
            onDeleteSelected = onDeleteSelected,
            onExitMultiSelect = { exitMultiSelect() },
        )
    }
}
