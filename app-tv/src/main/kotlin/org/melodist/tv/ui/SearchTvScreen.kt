package org.melodist.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.searchSongsDetailed
import org.melodist.data.SearchKeywordHistoryManager
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import org.melodist.tv.ui.components.Button
import org.melodist.tv.ui.components.Card
import org.melodist.tv.ui.components.MelodistAsyncImage
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import org.melodist.tv.ui.theme.rememberTvWindowMetrics
import org.melodist.core.ui.R as CoreUiR

internal object SearchStateHolder {
    var searchQuery by mutableStateOf("")
    var searchResults by mutableStateOf<List<Song>>(emptyList())
    var correctedQuery by mutableStateOf("")
    var disableCorrection by mutableStateOf(false)
    var hasSearched by mutableStateOf(false)
    var currentPage by mutableIntStateOf(1)
    var hasMore by mutableStateOf(true)

    fun reset() {
        searchQuery = ""
        searchResults = emptyList()
        correctedQuery = ""
        disableCorrection = false
        hasSearched = false
        currentPage = 1
        hasMore = true
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SearchTvScreen(
    surfaceColor: Color,
    onNavigateToPlayer: () -> Unit = {},
    onNavigateToArtist: (String, String) -> Unit = { _, _ -> },
    onNavigateToAlbum: (String, String) -> Unit = { _, _ -> },
    onBack: () -> Unit,
) {
    val metrics = rememberTvWindowMetrics()
    val scope = rememberCoroutineScope()
    val apiService = remember { MusicApiService.shared }

    var actionSong by remember { mutableStateOf<Song?>(null) }
    var searchQuery by SearchStateHolder::searchQuery
    var searchResults by SearchStateHolder::searchResults
    var correctedQuery by SearchStateHolder::correctedQuery
    var disableCorrection by SearchStateHolder::disableCorrection
    var hasSearched by SearchStateHolder::hasSearched
    var currentPage by SearchStateHolder::currentPage
    var hasMore by SearchStateHolder::hasMore

    var isSearching by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    val searchContext = androidx.compose.ui.platform.LocalContext.current
    remember(searchContext) {
        SearchKeywordHistoryManager.init(searchContext)
        true
    }
    var historyKeywords by remember { mutableStateOf(SearchKeywordHistoryManager.getKeywords()) }

    var searchJob by remember { mutableStateOf<Job?>(null) }
    var loadMoreJob by remember { mutableStateOf<Job?>(null) }
    val listState = rememberLazyListState()

    fun performSearch(
        queryText: String,
        forceNoCorrection: Boolean = false,
    ) {
        val trimmed = queryText.trim()
        loadMoreJob?.cancel()
        isLoadingMore = false
        if (trimmed.length < 2) {
            searchJob?.cancel()
            isSearching = false
            searchResults = emptyList()
            correctedQuery = ""
            disableCorrection = false
            hasSearched = false
            currentPage = 1
            hasMore = true
            return
        }

        disableCorrection = forceNoCorrection
        searchJob?.cancel()
        searchJob =
            scope.launch {
                isSearching = true
                hasSearched = true
                currentPage = 1
                hasMore = true
                try {
                    val pageResult =
                        apiService.searchSongsDetailed(
                            query = trimmed,
                            page = 1,
                            pageSize = 50,
                            disableCorrection = forceNoCorrection,
                        )
                    if (searchQuery.trim() == trimmed) {
                        searchResults = pageResult.items.map { it.song }.distinctBy { it.songMid }
                        correctedQuery = if (forceNoCorrection) "" else pageResult.correctedQuery
                        hasMore = pageResult.hasMore && searchResults.isNotEmpty()
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    searchResults = emptyList()
                    correctedQuery = ""
                    hasMore = false
                } finally {
                    if (isActive) {
                        isSearching = false
                    }
                }
            }
    }

    fun loadMoreResults() {
        val trimmed = searchQuery.trim()
        val reqDisableCorrection = disableCorrection
        if (isLoadingMore || isSearching || !hasMore || trimmed.length < 2) return

        loadMoreJob?.cancel()
        loadMoreJob =
            scope.launch {
                isLoadingMore = true
                try {
                    val nextPage = currentPage + 1
                    val pageResult =
                        apiService.searchSongsDetailed(
                            query = trimmed,
                            page = nextPage,
                            pageSize = 50,
                            disableCorrection = reqDisableCorrection,
                        )
                    if (searchQuery.trim() == trimmed && disableCorrection == reqDisableCorrection) {
                        val existingMids = searchResults.map { it.songMid }.toSet()
                        val newSongs =
                            pageResult.items
                                .map { it.song }
                                .filter { it.songMid !in existingMids }
                                .distinctBy { it.songMid }
                        if (newSongs.isNotEmpty()) {
                            searchResults = searchResults + newSongs
                            currentPage = nextPage
                            hasMore = pageResult.hasMore
                        } else {
                            hasMore = false
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    hasMore = false
                } finally {
                    isLoadingMore = false
                }
            }
    }

    // 焦点分配
    val backButtonRequester = remember { FocusRequester() }
    val searchFieldRequester = remember { FocusRequester() }
    val searchButtonRequester = remember { FocusRequester() }
    val resultListRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var isSearchFieldFocused by remember { mutableStateOf(false) }
    var isContentFocused by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!hasSearched) {
            try {
                searchFieldRequester.requestFocus()
            } catch (_: Exception) {
            }
        }
    }

    BackHandler {
        if (isContentFocused) {
            try {
                searchFieldRequester.requestFocus()
            } catch (_: Exception) {
            }
        } else {
            onBack()
        }
    }

    val currentPlayingSong by PlaybackManager.currentSong.collectAsState()

    fun triggerSearchImmediate() {
        searchJob?.cancel()
        if (searchQuery.trim().length >= 2) {
            keyboardController?.hide()
            performSearch(searchQuery)
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(surfaceColor)
                .padding(
                    horizontal = metrics.horizontalSafePadding,
                    vertical = metrics.verticalSafePadding,
                ),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 顶部全宽搜索栏：返回 + 标题 + 系统输入法搜索框 + 搜索按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SearchBackButton(
                    onClick = onBack,
                    modifier =
                        Modifier
                            .focusRequester(backButtonRequester)
                            .focusProperties {
                                right = searchFieldRequester
                                down = resultListRequester
                            },
                )

                Text(
                    text = "曲库搜索",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MelodistColors.TextPrimary,
                )

                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .background(
                                color = if (isSearchFieldFocused) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.10f),
                                shape = MelodistShapes.PillCorner,
                            ).border(
                                width = if (isSearchFieldFocused) 2.dp else 1.dp,
                                color = if (isSearchFieldFocused) MelodistColors.FocusTeal else Color.White.copy(alpha = 0.18f),
                                shape = MelodistShapes.PillCorner,
                            ).clickable {
                                searchFieldRequester.requestFocus()
                                keyboardController?.show()
                            }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_search),
                        contentDescription = null,
                        tint = MelodistColors.AccentGreen,
                        modifier = Modifier.size(20.dp),
                    )

                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        val queryFieldState = rememberTextFieldState(searchQuery)
                        LaunchedEffect(searchQuery) {
                            if (queryFieldState.text.toString() != searchQuery) {
                                queryFieldState.setTextAndPlaceCursorAtEnd(searchQuery)
                            }
                        }
                        LaunchedEffect(queryFieldState) {
                            snapshotFlow { queryFieldState.text.toString() }.collect { newValue ->
                                if (newValue != searchQuery) {
                                    searchQuery = newValue
                                    searchJob?.cancel()
                                    if (newValue.trim().length >= 2) {
                                        searchJob =
                                            scope.launch {
                                                delay(500)
                                                performSearch(newValue)
                                            }
                                    } else {
                                        hasSearched = false
                                        searchResults = emptyList()
                                    }
                                }
                            }
                        }
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "输入歌曲、歌手或专辑名称...",
                                fontSize = 15.sp,
                                color = Color.White.copy(alpha = 0.65f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            state = queryFieldState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle =
                                TextStyle(
                                    color = MelodistColors.TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            cursorBrush = SolidColor(MelodistColors.AccentGreen),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            onKeyboardAction = { triggerSearchImmediate() },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFieldRequester)
                                    .onFocusChanged { state ->
                                        isSearchFieldFocused = state.hasFocus
                                    }.focusProperties {
                                        left = backButtonRequester
                                        right = searchButtonRequester
                                        down = resultListRequester
                                    }.onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown) {
                                            when (event.key) {
                                                Key.DirectionDown -> {
                                                    try {
                                                        resultListRequester.requestFocus()
                                                        true
                                                    } catch (_: Exception) {
                                                        false
                                                    }
                                                }

                                                Key.Enter, Key.NumPadEnter -> {
                                                    triggerSearchImmediate()
                                                    true
                                                }

                                                else -> {
                                                    false
                                                }
                                            }
                                        } else {
                                            false
                                        }
                                    },
                        )
                    }

                    if (searchQuery.isNotEmpty()) {
                        Box(
                            modifier =
                                Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .clickable {
                                        searchJob?.cancel()
                                        loadMoreJob?.cancel()
                                        isSearching = false
                                        isLoadingMore = false
                                        searchQuery = ""
                                        searchResults = emptyList()
                                        correctedQuery = ""
                                        disableCorrection = false
                                        currentPage = 1
                                        hasMore = true
                                        hasSearched = false
                                        try {
                                            searchFieldRequester.requestFocus()
                                        } catch (_: Exception) {
                                        }
                                    },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_close),
                                contentDescription = "清空",
                                tint = MelodistColors.TextSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }

                Button(
                    onClick = { triggerSearchImmediate() },
                    modifier =
                        Modifier
                            .height(48.dp)
                            .focusRequester(searchButtonRequester)
                            .focusProperties {
                                left = searchFieldRequester
                                down = resultListRequester
                            },
                    shape =
                        ButtonDefaults.shape(
                            shape = MelodistShapes.PillCorner,
                            focusedShape = MelodistShapes.PillCorner,
                        ),
                    colors =
                        ButtonDefaults.colors(
                            containerColor = MelodistColors.AccentGreen.copy(alpha = 0.20f),
                            focusedContainerColor = Color.White,
                            contentColor = MelodistColors.AccentGreen,
                            focusedContentColor = Color.Black,
                        ),
                    border =
                        ButtonDefaults.border(
                            border =
                                Border(
                                    border = BorderStroke(1.dp, MelodistColors.AccentGreen.copy(alpha = 0.55f)),
                                    shape = MelodistShapes.PillCorner,
                                ),
                            focusedBorder =
                                Border(
                                    border = BorderStroke(2.dp, MelodistColors.FocusTeal),
                                    shape = MelodistShapes.PillCorner,
                                ),
                        ),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "搜索",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .onFocusChanged { state ->
                            isContentFocused = state.hasFocus
                        },
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val isShowingKeywords = !hasSearched || searchQuery.trim().length < 2

                // 表头
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text =
                            if (isShowingKeywords) {
                                if (historyKeywords.isNotEmpty()) "搜索关键词记录 (${historyKeywords.size} 条)" else "搜索关键词记录"
                            } else {
                                "搜索结果 (${searchResults.size} 首)"
                            },
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MelodistColors.TextPrimary,
                    )

                    if (isSearching) {
                        Text(
                            text = "正在检索曲库...",
                            fontSize = 13.sp,
                            color = MelodistColors.AccentGreen,
                        )
                    } else if (isShowingKeywords && historyKeywords.isNotEmpty()) {
                        ClearHistoryButton(
                            onClick = {
                                SearchKeywordHistoryManager.clearKeywords()
                                historyKeywords = emptyList()
                            },
                        )
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                ) {
                    if (isSearching && searchResults.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "正在搜索中...",
                                fontSize = 16.sp,
                                color = MelodistColors.TextSecondary,
                            )
                        }
                    } else if (!isShowingKeywords && searchResults.isEmpty() && !isSearching) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_search_off),
                                    contentDescription = null,
                                    tint = MelodistColors.TextMuted,
                                    modifier = Modifier.size(48.dp),
                                )
                                Text(
                                    text = "未找到与 \"$searchQuery\" 相关的歌曲",
                                    fontSize = 15.sp,
                                    color = MelodistColors.TextSecondary,
                                )
                            }
                        }
                    } else if (isShowingKeywords) {
                        if (historyKeywords.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_history),
                                        contentDescription = null,
                                        tint = MelodistColors.AccentGreen.copy(alpha = 0.6f),
                                        modifier = Modifier.size(54.dp),
                                    )
                                    Text(
                                        text = "暂无搜索关键词记录，搜索后播放歌曲将记录关键词",
                                        fontSize = 15.sp,
                                        color = MelodistColors.TextSecondary,
                                    )
                                }
                            }
                        } else {
                            // 全宽历史关键词网格展示
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(4),
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .focusRequester(resultListRequester),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(historyKeywords) { keyword ->
                                    KeywordChip(
                                        keyword = keyword,
                                        onSelect = {
                                            searchQuery = keyword
                                            performSearch(keyword)
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        // 全宽搜索结果歌曲列表
                        LazyColumn(
                            state = listState,
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .focusRequester(resultListRequester)
                                    .onPreviewKeyEvent { keyEvent ->
                                        if (keyEvent.type == KeyEventType.KeyDown) {
                                            when (keyEvent.key) {
                                                // 按 ← 快速向上翻页
                                                Key.DirectionLeft -> {
                                                    val step = 7
                                                    val target = (listState.firstVisibleItemIndex - step).coerceAtLeast(0)
                                                    scope.launch {
                                                        listState.animateScrollToItem(target)
                                                    }
                                                    true
                                                }

                                                // 按 → 快速向下翻页
                                                Key.DirectionRight -> {
                                                    val step = 7
                                                    val target =
                                                        (listState.firstVisibleItemIndex + step).coerceAtMost(
                                                            searchResults.size - 1,
                                                        )
                                                    scope.launch {
                                                        listState.animateScrollToItem(target)
                                                    }
                                                    true
                                                }

                                                else -> {
                                                    false
                                                }
                                            }
                                        } else {
                                            false
                                        }
                                    },
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (correctedQuery.isNotBlank() &&
                                !correctedQuery.equals(searchQuery.trim(), ignoreCase = true) &&
                                !disableCorrection
                            ) {
                                item(key = "tv_search_correction") {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Text(
                                            text = "已为你展示「$correctedQuery」的结果",
                                            color = MelodistColors.TextSecondary,
                                            fontSize = 14.sp,
                                        )
                                        Button(
                                            onClick = { performSearch(searchQuery, forceNoCorrection = true) },
                                        ) {
                                            Text(text = "仍搜原词", fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                            itemsIndexed(searchResults) { index, song ->
                                val isPlaying = currentPlayingSong?.songMid == song.songMid
                                SearchResultSongItem(
                                    index = index + 1,
                                    song = song,
                                    isPlaying = isPlaying,
                                    onPlay = {
                                        // 仅当用户搜索后点击播放单曲时，记录当前的搜索关键词
                                        if (searchQuery.trim().length >= 2) {
                                            SearchKeywordHistoryManager.recordKeyword(searchQuery.trim())
                                            historyKeywords = SearchKeywordHistoryManager.getKeywords()
                                        }

                                        PlaybackManager.setPlaylist(searchResults, startIndex = index)
                                        onNavigateToPlayer()
                                    },
                                    onLongClick = {
                                        if (song.canShowArtistAlbumDialog) {
                                            actionSong = song
                                        }
                                    },
                                )

                                // 触底加载更多
                                if (index >= searchResults.size - 3 && hasMore && !isLoadingMore && !isSearching) {
                                    LaunchedEffect(index) {
                                        loadMoreResults()
                                    }
                                }
                            }

                            item {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isLoadingMore) {
                                        Text(
                                            text = "正在载入更多搜索结果...",
                                            color = MelodistColors.AccentGreen,
                                            fontSize = 14.sp,
                                        )
                                    } else if (!hasMore) {
                                        Text(
                                            text = "已展示全部 ${searchResults.size} 条搜索结果",
                                            color = MelodistColors.TextMuted,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 歌曲关联资产弹窗（长按呼出）
        actionSong?.let { song ->
            org.melodist.tv.ui.components.SongArtistAlbumDialog(
                song = song,
                onDismissRequest = { actionSong = null },
                onSelectArtist = { mid, name ->
                    onNavigateToArtist(mid, name)
                },
                onSelectAlbum = { mid, name ->
                    onNavigateToAlbum(mid, name)
                },
            )
        }
    }
}

@Composable
private fun KeywordChip(
    keyword: String,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .height(44.dp)
                .border(
                    border =
                        BorderStroke(
                            width = if (isFocused) 2.dp else 1.dp,
                            color = if (isFocused) MelodistColors.FocusTeal else Color.White.copy(alpha = 0.18f),
                        ),
                    shape = MelodistShapes.PillCorner,
                ).background(
                    color = if (isFocused) Color.White else Color.White.copy(alpha = 0.12f),
                    shape = MelodistShapes.PillCorner,
                ).clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onSelect,
                ).focusable(interactionSource = interactionSource)
                .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_search),
            contentDescription = null,
            tint = if (isFocused) Color.Black else MelodistColors.AccentGreen,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = keyword,
            fontSize = 14.sp,
            fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Medium,
            color = if (isFocused) Color.Black else MelodistColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ClearHistoryButton(onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier =
            Modifier
                .height(36.dp)
                .border(
                    border =
                        BorderStroke(
                            width = if (isFocused) 2.dp else 1.dp,
                            color = if (isFocused) MelodistColors.FocusTeal else Color.White.copy(alpha = 0.18f),
                        ),
                    shape = MelodistShapes.PillCorner,
                ).background(
                    color = if (isFocused) Color.White else Color.White.copy(alpha = 0.12f),
                    shape = MelodistShapes.PillCorner,
                ).clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ).focusable(interactionSource = interactionSource)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_delete_outline),
            contentDescription = "清空历史",
            tint = if (isFocused) Color.Black else MelodistColors.TextPrimary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = "清空记录",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (isFocused) Color.Black else MelodistColors.TextPrimary,
        )
    }
}

@Composable
private fun SearchBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier =
            modifier
                .border(
                    border =
                        BorderStroke(
                            width = if (isFocused) 2.dp else 1.dp,
                            color = if (isFocused) MelodistColors.FocusTeal else Color.White.copy(alpha = 0.18f),
                        ),
                    shape = MelodistShapes.PillCorner,
                ).background(
                    color = if (isFocused) Color.White else Color.White.copy(alpha = 0.12f),
                    shape = MelodistShapes.PillCorner,
                ).clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ).focusable(interactionSource = interactionSource)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_filled_arrow_back),
            contentDescription = "返回",
            tint = if (isFocused) Color.Black else MelodistColors.TextPrimary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = "返回",
            fontSize = 14.sp,
            color = if (isFocused) Color.Black else MelodistColors.TextPrimary,
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SearchResultSongItem(
    index: Int,
    song: Song,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    Card(
        onClick = onPlay,
        onLongClick = onLongClick,
        modifier =
            Modifier
                .fillMaxWidth()
                .height(52.dp),
        shape =
            CardDefaults.shape(
                shape = RoundedCornerShape(8.dp),
                focusedShape = RoundedCornerShape(8.dp),
            ),
        colors =
            CardDefaults.colors(
                containerColor = Color.Transparent,
                focusedContainerColor = Color.White,
                contentColor = if (isPlaying) MelodistColors.AccentGreen else Color.White,
                focusedContentColor = Color.Black,
            ),
        border =
            CardDefaults.border(
                border =
                    Border(
                        border = BorderStroke(0.dp, Color.Transparent),
                        shape = RoundedCornerShape(8.dp),
                    ),
                focusedBorder =
                    Border(
                        border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                        shape = RoundedCornerShape(8.dp),
                    ),
            ),
        scale = CardDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 序号
            Text(
                text = String.format("%02d", index),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (isPlaying) MelodistColors.AccentGreen else LocalContentColor.current,
                modifier = Modifier.width(36.dp),
            )

            // 封面小图
            Box(
                modifier =
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White.copy(alpha = 0.08f)),
            ) {
                MelodistAsyncImage(
                    coverUrl = song.coverUrl,
                    albumMid = song.albumMid,
                    contentDescription = null,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            // 歌名
            Text(
                text = song.name,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isPlaying) MelodistColors.AccentGreen else LocalContentColor.current,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.45f),
            )

            // 歌手
            Text(
                text = song.singer,
                fontSize = 14.sp,
                color = LocalContentColor.current.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.32f),
            )

            // 专辑
            Text(
                text = song.album,
                fontSize = 13.sp,
                color = LocalContentColor.current.copy(alpha = 0.70f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.23f),
            )
        }
    }
}
