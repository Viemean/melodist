package org.melodist.mobile.ui.artist

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.searchArtistSongs
import org.melodist.mobile.ui.components.CommonSongList
import org.melodist.model.Song
import org.melodist.core.ui.R as CoreUiR

/**
 * 歌手详情页内曲库搜索底部弹窗（`search_type = 12`）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtistSongSearchBottomSheet(
    singerId: Long,
    artistName: String,
    apiService: MusicApiService,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )

    val queryState = remember { TextFieldState() }
    var activeQuery by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Song>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var hasSearched by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var loadMoreJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun triggerSearch(rawQuery: String) {
        val trimmed = rawQuery.trim()
        searchJob?.cancel()
        loadMoreJob?.cancel()
        isLoadingMore = false
        if (trimmed.isBlank()) {
            activeQuery = ""
            results = emptyList()
            hasSearched = false
            hasMore = false
            isLoading = false
            return
        }
        activeQuery = trimmed
        hasSearched = true
        page = 1
        searchJob =
            scope.launch {
                isLoading = true
                listState.requestScrollToItem(0)
                try {
                    val pageResult =
                        withContext(Dispatchers.IO) {
                            apiService.searchArtistSongs(
                                singerId = singerId,
                                query = trimmed,
                                page = 1,
                                pageSize = 30,
                            )
                        }
                    if (activeQuery == trimmed) {
                        results = pageResult.items.map { it.song }.distinctBy { it.songMid }
                        hasMore = pageResult.hasMore && results.isNotEmpty()
                    }
                } finally {
                    if (activeQuery == trimmed) {
                        isLoading = false
                    }
                }
            }
    }

    fun loadMore() {
        if (isLoading || isLoadingMore || !hasMore || activeQuery.isBlank()) return
        val targetQuery = activeQuery
        val nextPage = page + 1
        loadMoreJob =
            scope.launch {
                isLoadingMore = true
                try {
                    val pageResult =
                        withContext(Dispatchers.IO) {
                            apiService.searchArtistSongs(
                                singerId = singerId,
                                query = targetQuery,
                                page = nextPage,
                                pageSize = 30,
                            )
                        }
                    if (activeQuery == targetQuery) {
                        val existingMids = results.map { it.songMid }.toSet()
                        val newSongs =
                            pageResult.items
                                .map { it.song }
                                .filter { it.songMid !in existingMids }
                                .distinctBy { it.songMid }
                        results = results + newSongs
                        page = nextPage
                        hasMore = pageResult.hasMore && newSongs.isNotEmpty()
                    }
                } finally {
                    if (activeQuery == targetQuery) {
                        isLoadingMore = false
                    }
                }
            }
    }

    LaunchedEffect(Unit) {
        delay(120)
        try {
            focusRequester.requestFocus()
        } catch (e: IllegalStateException) {
            Log.d("ArtistSongSearch", "Focus request skipped", e)
        }
    }

    LaunchedEffect(listState, hasMore, isLoadingMore, isLoading) {
        snapshotFlow {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 4
        }.collect { shouldLoad ->
            if (shouldLoad && hasMore && !isLoadingMore && !isLoading) {
                loadMore()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.82f),
        ) {
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .height(44.dp),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border =
                    BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    ),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_search),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    BasicTextField(
                        state = queryState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier =
                            Modifier
                                .weight(1f)
                                .focusRequester(focusRequester),
                        textStyle =
                            MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        onKeyboardAction = { triggerSearch(queryState.text.toString()) },
                        decorator = { inner ->
                            if (queryState.text.isEmpty()) {
                                Text(
                                    text = "搜索 $artistName 的歌曲...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                )
                            }
                            inner()
                        },
                    )
                    if (queryState.text.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                queryState.clearText()
                                triggerSearch("")
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_clear),
                                contentDescription = "清除",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .navigationBarsPadding()
                        .imePadding(),
            ) {
                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }

                    !hasSearched -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "输入关键词搜索该歌手的歌曲",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    results.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "未找到相关歌曲",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> {
                        CommonSongList(
                            songs = results,
                            modifier = Modifier.fillMaxSize(),
                            state = listState,
                            enableFilter = false,
                            contentPadding = PaddingValues(bottom = 24.dp),
                            footerItems = {
                                if (isLoadingMore) {
                                    item(key = "artist_search_load_more") {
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
                            },
                        )
                    }
                }
            }
        }
    }
}
