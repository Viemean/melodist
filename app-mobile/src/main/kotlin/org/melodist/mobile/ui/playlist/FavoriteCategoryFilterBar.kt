package org.melodist.mobile.ui.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.melodist.model.FavoriteCategoryFolder
import org.melodist.model.FavoriteCategoryResult
import java.util.Locale

private val DEFAULT_SUGGEST_CATEGORY_KEYS = setOf("3", "4", "7")

private val GENRE_ZH_MAP: Map<String, String> =
    mapOf(
        "pop" to "流行",
        "electronic" to "电子",
        "classical" to "古典",
        "ambient" to "氛围音乐",
        "edm" to "电子舞曲",
        "electropop" to "流行电音",
        "dance pop" to "舞曲流行",
        "folk" to "民谣",
        "punk" to "朋克",
        "rock" to "摇滚",
        "r&b" to "节奏布鲁斯",
        "r&b/soul" to "节奏布鲁斯",
        "new age" to "新世纪",
        "k-pop" to "韩语流行",
        "j-pop" to "日语流行",
        "c-pop" to "华语流行",
        "synthpop" to "合成器流行",
        "hip-hop" to "说唱",
        "hip hop" to "说唱",
        "rap" to "说唱",
        "jazz" to "爵士",
        "blues" to "蓝调",
        "country" to "乡村",
        "metal" to "金属",
        "soul" to "灵魂乐",
        "indie" to "独立音乐",
        "indie pop" to "独立流行",
        "indie rock" to "独立摇滚",
        "alternative" to "另类音乐",
        "alternative rock" to "另类摇滚",
        "acoustic" to "原声",
        "soundtrack" to "原声配乐",
        "ost" to "原声配乐",
        "anime" to "动漫",
        "light music" to "轻音乐",
        "easy listening" to "轻音乐",
        "dance" to "舞曲",
        "reggae" to "雷鬼",
        "latin" to "拉丁",
        "funk" to "放克",
        "disco" to "迪斯科",
        "house" to "浩室电子",
        "trance" to "出神电子",
        "dubstep" to "回响贝斯",
        "lo-fi" to "低保真",
        "post-rock" to "后摇",
        "ballad" to "抒情",
        "world" to "世界音乐",
        "opera" to "歌剧",
        "choral" to "合唱",
        "instrumental" to "纯音乐",
    )

private fun formatFolderTitle(
    folder: FavoriteCategoryFolder,
    isGenreTab: Boolean = false,
): String {
    val raw = folder.title.trim()
    val translated = GENRE_ZH_MAP[raw.lowercase(Locale.US)]
    return if (isGenreTab || translated != null) {
        translated ?: raw
    } else {
        raw
    }
}

private fun isSameFolder(
    a: FavoriteCategoryFolder?,
    b: FavoriteCategoryFolder,
): Boolean = a != null && a.id == b.id && a.categoryKey == b.categoryKey && a.title == b.title

@Composable
fun FavoriteCategoryFilterBar(
    categories: FavoriteCategoryResult,
    selectedFolder: FavoriteCategoryFolder?,
    totalSongCount: Int,
    onSelectFolder: (FavoriteCategoryFolder?) -> Unit,
    onOpenAllCategories: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (categories.isEmpty) return

    val quickFolders =
        remember(categories, selectedFolder) {
            val suggestFolders =
                categories.tabs
                    .find { it.key == "t_Suggest" }
                    ?.folders
                    ?.filter { folder ->
                        !folder.title.startsWith("红心足迹") &&
                            (
                                folder.categoryKey in DEFAULT_SUGGEST_CATEGORY_KEYS ||
                                    folder.title.contains("近期常听") ||
                                    folder.title.contains("好久没听") ||
                                    folder.title.contains("曾经")
                            )
                    }?.take(3)
                    .orEmpty()

            if (selectedFolder != null && suggestFolders.none { isSameFolder(selectedFolder, it) }) {
                listOf(selectedFolder) + suggestFolders
            } else {
                suggestFolders
            }
        }

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "fav_cat_all") {
            FilterChip(
                selected = selectedFolder == null,
                onClick = { onSelectFolder(null) },
                label = { Text("全部 ($totalSongCount)") },
            )
        }

        item(key = "fav_cat_more") {
            FilterChip(
                selected = false,
                onClick = onOpenAllCategories,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text("分类") },
            )
        }

        items(
            items = quickFolders,
            key = { "${it.categoryKey}_${it.id}_${it.title}" },
        ) { folder ->
            val isSelected = isSameFolder(selectedFolder, folder)
            val displayTitle = formatFolderTitle(folder)
            FilterChip(
                selected = isSelected,
                onClick = { onSelectFolder(if (isSelected) null else folder) },
                label = { Text("$displayTitle (${folder.songIds.size})") },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FavoriteCategoryBottomSheet(
    categories: FavoriteCategoryResult,
    selectedFolder: FavoriteCategoryFolder?,
    onSelectFolder: (FavoriteCategoryFolder?) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.72f

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我喜欢 · 分类",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (selectedFolder != null) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            onSelectFolder(null)
                            onDismissRequest()
                        },
                        label = { Text("重置筛选") },
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            categories.tabs.forEach { tab ->
                if (tab.folders.isEmpty()) return@forEach
                val isGenreTab = tab.key == "t_Genre"
                val orderedFolders =
                    remember(tab) {
                        if (isGenreTab) {
                            tab.folders.sortedByDescending { it.songIds.size }
                        } else {
                            tab.folders
                        }
                    }

                Text(
                    text = tab.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    orderedFolders.forEach { folder ->
                        val isSelected = isSameFolder(selectedFolder, folder)
                        val displayTitle = formatFolderTitle(folder, isGenreTab = isGenreTab)
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                onSelectFolder(if (isSelected) null else folder)
                                onDismissRequest()
                            },
                            label = { Text("$displayTitle (${folder.songIds.size})") },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
