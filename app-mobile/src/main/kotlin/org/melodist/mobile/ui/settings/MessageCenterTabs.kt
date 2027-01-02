package org.melodist.mobile.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.data.MessageInteractCategory
import org.melodist.mobile.ui.components.UserAvatarImage
import org.melodist.mobile.ui.navigation.QqMusicLinkCallbacks
import org.melodist.mobile.ui.navigation.QqMusicLinkNavigator
import org.melodist.model.MessageSession
import org.melodist.model.NewSongFeedItem
import org.melodist.model.NoticeMessageItem
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import org.melodist.core.ui.R as CoreUiR

internal enum class MessageCenterTab(
    val label: String,
) {
    DIRECT("私信"),
    NEW_SONG("新歌"),
    INTERACT("互动"),
    OFFICIAL("通知"),
}

internal enum class InteractFilter(
    val label: String,
    val category: MessageInteractCategory,
) {
    COMMENT("评论", MessageInteractCategory.COMMENT),
    AT_ME("@我", MessageInteractCategory.AT_ME),
    PRAISE("赞", MessageInteractCategory.PRAISE),
    COLLECT("收藏", MessageInteractCategory.COLLECT),
}

@Composable
internal fun ExpressiveTabSelector(
    pagerState: PagerState,
    onSelectTab: (MessageCenterTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs = MessageCenterTab.entries
    val selectedContentColor = MaterialTheme.colorScheme.onPrimary
    val unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        modifier = modifier.height(44.dp),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    ) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(4.dp),
        ) {
            val spacing = 4.dp
            val totalSpacing = spacing * (tabs.size - 1)
            val tabWidth = (maxWidth - totalSpacing) / tabs.size
            val exactPage = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, (tabs.size - 1).toFloat())
            val indicatorOffset = (tabWidth + spacing) * exactPage

            Box(
                modifier =
                    Modifier
                        .offset(x = indicatorOffset)
                        .width(tabWidth)
                        .fillMaxSize()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.primary),
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selectionFraction = (1f - abs(exactPage - index)).coerceIn(0f, 1f)
                    val textColor = lerp(unselectedContentColor, selectedContentColor, selectionFraction)
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onSelectTab(tab) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selectionFraction > 0.5f) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun NewSongFeedTabContent(
    items: List<NewSongFeedItem>,
    isLoading: Boolean,
    isLoadingMore: Boolean,
    hasMore: Boolean,
    onAlbumClick: (albumMid: String, albumName: String) -> Unit,
    onArtistClick: (artistMid: String, artistName: String) -> Unit,
    onLoadMore: () -> Unit,
) {
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    when {
        isLoading && items.isEmpty() -> {
            LoadingCenterState()
        }

        items.isEmpty() -> {
            EmptyCenterState(text = "暂无关注歌手的新歌动态")
        }

        else -> {
            val groups =
                remember(items) {
                    items
                        .groupBy { it.singerMid.ifBlank { it.singerName.ifBlank { "未知歌手" } } }
                        .entries
                        .map { (key, list) -> key to list.sortedByDescending { it.timeSec } }
                }
            val expandedMap = remember { mutableStateMapOf<String, Boolean>() }
            val showAllMap = remember { mutableStateMapOf<String, Boolean>() }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(groups, key = { index, (key, _) -> "singer_${index}_$key" }) { groupIndex, (groupKey, groupItems) ->
                    val firstItem = groupItems.first()
                    val isExpanded = expandedMap[groupKey] ?: (groupIndex == 0)
                    val showAll = showAllMap[groupKey] == true
                    val visibleItems =
                        if (showAll || groupItems.size <= 6) {
                            groupItems
                        } else {
                            groupItems.take(6)
                        }
                    val chevronRotation by animateFloatAsState(
                        targetValue = if (isExpanded) 180f else 0f,
                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                        label = "chevronRotation",
                    )

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable { expandedMap[groupKey] = !isExpanded }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .clip(CircleShape)
                                            .then(
                                                if (firstItem.singerMid.isNotBlank()) {
                                                    Modifier.clickable {
                                                        onArtistClick(
                                                            firstItem.singerMid,
                                                            firstItem.singerName.ifBlank { "歌手详情" },
                                                        )
                                                    }
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                ) {
                                    UserAvatarImage(
                                        url = firstItem.singerAvatarUrl,
                                        size = 42.dp,
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = firstItem.singerName.ifBlank { "关注歌手" },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                        ) {
                                            Text(
                                                text = "${groupItems.size} 条",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                        Text(
                                            text = "最新 ${formatMessageTime(firstItem.timeSec)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_expand_more),
                                    contentDescription = if (isExpanded) "收起" else "展开",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .size(24.dp)
                                            .graphicsLayer { rotationZ = chevronRotation },
                                )
                            }

                            AnimatedVisibility(
                                visible = isExpanded,
                                enter =
                                    expandVertically(
                                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                                    ) + fadeIn(animationSpec = tween(durationMillis = 150)),
                                exit =
                                    shrinkVertically(
                                        animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
                                    ) + fadeOut(animationSpec = tween(durationMillis = 110)),
                            ) {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    visibleItems.forEach { item ->
                                        val resolvedAlbumMid = resolveNewSongAlbumMid(item)
                                        Row(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .then(
                                                        if (resolvedAlbumMid.isNotBlank()) {
                                                            Modifier.clickable {
                                                                onAlbumClick(resolvedAlbumMid, item.albumTitle.ifBlank { "专辑详情" })
                                                            }
                                                        } else {
                                                            Modifier
                                                        },
                                                    ).padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(50.dp)
                                                        .clip(RoundedCornerShape(12.dp))
                                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (item.albumCoverUrl.isNotBlank()) {
                                                    AsyncImage(
                                                        model = item.albumCoverUrl,
                                                        contentDescription = item.albumTitle,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                } else {
                                                    Icon(
                                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_album),
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = item.albumTitle.ifBlank { "新歌发布" },
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                val meta =
                                                    buildString {
                                                        if (item.trackCount > 0) append("共 ${item.trackCount} 首 · ")
                                                        append(formatMessageTime(item.timeSec))
                                                    }
                                                Text(
                                                    text = meta,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                    if (groupItems.size > 6) {
                                        Box(
                                            modifier = Modifier.fillMaxWidth(),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            TextButton(
                                                onClick = { showAllMap[groupKey] = !showAll },
                                            ) {
                                                Text(
                                                    text =
                                                        if (showAll) {
                                                            "收起部分动态"
                                                        } else {
                                                            "查看其余 ${groupItems.size - 6} 条"
                                                        },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (hasMore) {
                    item(key = "new_song_load_more") {
                        LaunchedEffect(items.size) {
                            currentOnLoadMore()
                        }
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isLoadingMore) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            } else {
                                TextButton(onClick = onLoadMore) {
                                    Text("加载更多")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InteractNoticeTabContent(
    selectedFilter: InteractFilter,
    onSelectFilter: (InteractFilter) -> Unit,
    items: List<NoticeMessageItem>,
    isLoading: Boolean,
    apiService: MusicApiService,
    linkCallbacks: QqMusicLinkCallbacks,
    onOpenWebPage: (url: String, title: String) -> Unit,
    onLongClickNotice: ((NoticeMessageItem) -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InteractFilter.entries.forEach { filter ->
                val selected = selectedFilter == filter
                val bgColor by animateColorAsState(
                    targetValue =
                        if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        },
                    label = "interactFilterBg",
                )
                val textColor by animateColorAsState(
                    targetValue =
                        if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    label = "interactFilterText",
                )
                Surface(
                    shape = CircleShape,
                    color = bgColor,
                    modifier =
                        Modifier
                            .clip(CircleShape)
                            .clickable { onSelectFilter(filter) },
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = textColor,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        NoticeMessageList(
            items = items,
            isLoading = isLoading,
            emptyText = "暂无${selectedFilter.label}消息",
            apiService = apiService,
            linkCallbacks = linkCallbacks,
            onOpenWebPage = onOpenWebPage,
            onLongClickNotice = onLongClickNotice,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NoticeMessageList(
    items: List<NoticeMessageItem>,
    isLoading: Boolean,
    emptyText: String,
    apiService: MusicApiService,
    linkCallbacks: QqMusicLinkCallbacks,
    onOpenWebPage: (url: String, title: String) -> Unit,
    onLongClickNotice: ((NoticeMessageItem) -> Unit)? = null,
    alwaysExpand: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when {
        isLoading && items.isEmpty() -> {
            LoadingCenterState()
        }

        items.isEmpty() -> {
            EmptyCenterState(text = emptyText)
        }

        else -> {
            val expandedMap = remember { mutableStateMapOf<String, Boolean>() }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                itemsIndexed(items, key = { index, item -> "${index}_${item.id}_${item.seq}_${item.timeSec}" }) { index, item ->
                    val itemKey = "${index}_${item.id}_${item.seq}_${item.timeSec}"
                    val isExpanded = alwaysExpand || expandedMap[itemKey] == true
                    var hasOverflow by remember(itemKey, item.text) { mutableStateOf(false) }
                    val actionLabel = remember(item) { QqMusicLinkNavigator.resolveNoticeActionLabel(item) }
                    val openNoticeAction: () -> Unit = {
                        scope.launch {
                            QqMusicLinkNavigator.openNotice(
                                item = item,
                                context = context,
                                apiService = apiService,
                                callbacks = linkCallbacks,
                                fallbackToBrowser = { url ->
                                    onOpenWebPage(url, item.title.ifBlank { item.user?.nick.orEmpty() })
                                },
                            )
                        }
                    }
                    val onCardClick: (() -> Unit)? =
                        when {
                            !alwaysExpand && (hasOverflow || isExpanded) -> {
                                { expandedMap[itemKey] = !isExpanded }
                            }

                            actionLabel != null -> {
                                openNoticeAction
                            }

                            else -> {
                                null
                            }
                        }
                    val onCardLongClick: (() -> Unit)? =
                        if (onLongClickNotice != null && item.id.isNotBlank()) {
                            { onLongClickNotice(item) }
                        } else {
                            null
                        }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (onCardClick != null || onCardLongClick != null) {
                                            Modifier.combinedClickable(
                                                onClick = { onCardClick?.invoke() },
                                                onLongClick = onCardLongClick,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    ).padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            UserAvatarImage(
                                url = item.user?.avatarUrl?.takeIf { it.isNotBlank() } ?: item.picUrl,
                                size = 44.dp,
                                fallbackIcon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_notifications),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text =
                                            item.user?.nick?.takeIf { it.isNotBlank() }
                                                ?: item.title.ifBlank { "系统消息" },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = formatSessionTime(item.timeSec),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    )
                                }
                                if (item.title.isNotBlank() && item.user?.nick?.isNotBlank() == true) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (item.text.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = item.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = if (isExpanded) Int.MAX_VALUE else 3,
                                        overflow = TextOverflow.Ellipsis,
                                        onTextLayout = { result ->
                                            if (!alwaysExpand && !isExpanded) {
                                                hasOverflow = result.hasVisualOverflow
                                            }
                                        },
                                    )
                                }
                                val showExpandAction = !alwaysExpand && (hasOverflow || isExpanded)
                                val showJumpAction = actionLabel != null && (showExpandAction || alwaysExpand)
                                if (showExpandAction || showJumpAction) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (showExpandAction) {
                                            Text(
                                                text = if (isExpanded) "收起" else "展开",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier =
                                                    Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .clickable { expandedMap[itemKey] = !isExpanded }
                                                        .padding(vertical = 2.dp),
                                            )
                                        }
                                        if (showJumpAction) {
                                            Text(
                                                text = actionLabel.orEmpty(),
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier =
                                                    Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .clickable { openNoticeAction() }
                                                        .padding(vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                if (item.repliedContent.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .width(2.5.dp)
                                                    .height(14.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = item.repliedContent,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = if (isExpanded) Int.MAX_VALUE else 2,
                                            overflow = TextOverflow.Ellipsis,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DirectSessionTabContent(
    sessions: List<MessageSession>,
    isLoading: Boolean,
    onSessionClick: (MessageSession) -> Unit,
    onSessionLongClick: (MessageSession) -> Unit,
    onStartNewChat: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        when {
            isLoading && sessions.isEmpty() -> {
                LoadingCenterState()
            }

            sessions.isEmpty() -> {
                EmptyCenterState(text = "暂无私信会话")
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 92.dp),
                ) {
                    itemsIndexed(sessions, key = { index, session -> "${index}_${session.sessionId}" }) { _, session ->
                        val latest = session.latestMessage
                        val preview =
                            latest?.metaData?.content?.takeIf { it.isNotBlank() }
                                ?: latest?.metaData?.title?.takeIf { it.isNotBlank() }
                                ?: latest?.tips.orEmpty()
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                            onClick = { onSessionClick(session) },
                                            onLongClick = { onSessionLongClick(session) },
                                        ).padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                UserAvatarImage(
                                    url = session.user?.avatarUrl.orEmpty(),
                                    size = 50.dp,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = session.user?.nick?.ifBlank { "未知用户" } ?: "未知用户",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = formatSessionTime(latest?.timeSec?.takeIf { it > 0L } ?: session.sortTimeSec),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = preview.ifBlank { "点击查看消息" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (session.unreadCount > 0) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Badge(
                                                containerColor = MaterialTheme.colorScheme.primary,
                                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                            ) {
                                                Text(text = session.unreadCount.coerceAtMost(99).toString())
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

        FloatingActionButton(
            onClick = onStartNewChat,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 20.dp, bottom = 20.dp),
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_add),
                contentDescription = "发起私信",
            )
        }
    }
}

@Composable
internal fun LoadingCenterState() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
internal fun EmptyCenterState(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val NEW_SONG_ALBUM_MID_REGEX = Regex("T002R[^/]*M000([A-Za-z0-9]+)")

private fun resolveNewSongAlbumMid(item: NewSongFeedItem): String =
    item.albumMid.ifBlank {
        NEW_SONG_ALBUM_MID_REGEX
            .find(item.albumCoverUrl)
            ?.groupValues
            ?.getOrNull(1)
            .orEmpty()
    }

internal fun normalizeEpochMillis(rawTimestamp: Long): Long =
    when {
        rawTimestamp >= 1_000_000_000_000_000L -> rawTimestamp / 1_000L
        rawTimestamp >= 1_000_000_000_000L -> rawTimestamp
        else -> rawTimestamp * 1_000L
    }

internal fun formatSessionTime(timeRaw: Long): String {
    if (timeRaw <= 0L) return ""
    val msgDate = Date(normalizeEpochMillis(timeRaw))
    val nowCal = Calendar.getInstance()
    val msgCal = Calendar.getInstance().apply { time = msgDate }
    val pattern =
        when {
            nowCal.get(Calendar.YEAR) == msgCal.get(Calendar.YEAR) &&
                nowCal.get(Calendar.DAY_OF_YEAR) == msgCal.get(Calendar.DAY_OF_YEAR) -> "HH:mm"

            nowCal.get(Calendar.YEAR) == msgCal.get(Calendar.YEAR) -> "MM-dd"

            else -> "yyyy/MM/dd"
        }
    return SimpleDateFormat(pattern, Locale.getDefault()).format(msgDate)
}

internal fun formatMessageTime(timeRaw: Long): String {
    if (timeRaw <= 0L) return ""
    val formatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    return formatter.format(Date(normalizeEpochMillis(timeRaw)))
}
