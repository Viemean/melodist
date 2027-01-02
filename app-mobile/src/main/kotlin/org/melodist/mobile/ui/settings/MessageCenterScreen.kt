package org.melodist.mobile.ui.settings

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.UserProfile
import org.melodist.api.UserSession
import org.melodist.api.getFansList
import org.melodist.api.getPrivateMessages
import org.melodist.api.sendPrivateImageMessage
import org.melodist.api.sendPrivateMessage
import org.melodist.data.AppLifecycleManager
import org.melodist.data.MessageCenterCacheManager
import org.melodist.data.MessageInteractCategory
import org.melodist.mobile.notification.DirectMessageNotifier
import org.melodist.mobile.ui.components.ChatImageBubble
import org.melodist.mobile.ui.components.FullScreenImageViewer
import org.melodist.mobile.ui.components.InAppWebViewActivity
import org.melodist.mobile.ui.components.NewMessagesScrollPill
import org.melodist.mobile.ui.components.RelationUserPickerSheet
import org.melodist.mobile.ui.components.isImagePrivateMessage
import org.melodist.mobile.ui.components.prepareChatImageForUpload
import org.melodist.mobile.ui.components.resolveImagePreviewCandidates
import org.melodist.mobile.ui.navigation.QqMusicLinkCallbacks
import org.melodist.mobile.ui.navigation.QqMusicLinkNavigator
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.model.MessageSession
import org.melodist.model.MessageUser
import org.melodist.model.NewSongFeedItem
import org.melodist.model.NoticeMessageItem
import org.melodist.model.PrivateMessageItem
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import org.melodist.core.ui.R as CoreUiR

private enum class MessageCenterTab(
    val label: String,
) {
    DIRECT("私信"),
    NEW_SONG("新歌"),
    INTERACT("互动"),
    OFFICIAL("通知"),
}

private enum class InteractFilter(
    val label: String,
    val category: MessageInteractCategory,
) {
    COMMENT("评论", MessageInteractCategory.COMMENT),
    AT_ME("@我", MessageInteractCategory.AT_ME),
    PRAISE("赞", MessageInteractCategory.PRAISE),
    COLLECT("收藏", MessageInteractCategory.COLLECT),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageCenterScreen(
    onBack: () -> Unit,
    isBackHandlerEnabled: Boolean = true,
    linkCallbacks: QqMusicLinkCallbacks = QqMusicLinkCallbacks(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiService = remember { MusicApiService.shared }
    val cacheState by MessageCenterCacheManager.stateFlow.collectAsState()

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { MessageCenterTab.entries.size })
    val selectedTab = MessageCenterTab.entries[pagerState.currentPage]
    var selectedSession by remember { mutableStateOf<MessageSession?>(null) }
    var renderedSession by remember { mutableStateOf<MessageSession?>(null) }
    var sessionNeedsSyncOnClose by remember { mutableStateOf(false) }
    if (selectedSession != null) {
        renderedSession = selectedSession
    }
    val openSession: (MessageSession) -> Unit = { session ->
        sessionNeedsSyncOnClose = session.unreadCount > 0
        selectedSession = session
    }
    val closeSession: () -> Unit = {
        val shouldSync = sessionNeedsSyncOnClose
        sessionNeedsSyncOnClose = false
        selectedSession = null
        if (shouldSync) {
            scope.launch {
                MessageCenterCacheManager.refreshSessions(
                    apiService = apiService,
                    forceRefresh = true,
                    silent = true,
                )
            }
        }
    }
    val sessionBackAnimatable = remember { Animatable(0f) }
    var isSessionPredictiveBackCommit by remember { mutableStateOf(false) }
    val isSessionBackDragging by remember {
        derivedStateOf { sessionBackAnimatable.value > 0f && sessionBackAnimatable.value < 1f }
    }

    val webViewLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val interceptedUrl = result.data?.getStringExtra(InAppWebViewActivity.EXTRA_INTERCEPTED_URL)
                if (!interceptedUrl.isNullOrBlank()) {
                    scope.launch {
                        QqMusicLinkNavigator.openLink(
                            rawInput = interceptedUrl,
                            context = context,
                            apiService = apiService,
                            callbacks = linkCallbacks,
                        )
                    }
                }
            }
        }
    val openWebPage: (String, String) -> Unit = { url, _ ->
        webViewLauncher.launch(InAppWebViewActivity.createIntent(context, url))
    }
    var interactFilter by remember { mutableStateOf(InteractFilter.COMMENT) }
    var showStartChatSheet by remember { mutableStateOf(false) }
    var pendingDeleteSession by remember { mutableStateOf<MessageSession?>(null) }
    var pendingDeleteNotice by remember { mutableStateOf<Pair<MessageInteractCategory?, NoticeMessageItem>?>(null) }

    LaunchedEffect(selectedSession) {
        if (selectedSession == null && isSessionPredictiveBackCommit) {
            isSessionPredictiveBackCommit = false
            sessionBackAnimatable.snapTo(0f)
        }
    }

    PredictiveBackHandler(enabled = selectedSession != null && isBackHandlerEnabled) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                val dragRatio = FastOutSlowInEasing.transform(backEvent.progress) * 0.60f
                sessionBackAnimatable.snapTo(dragRatio)
            }
            isSessionPredictiveBackCommit = true
            sessionBackAnimatable.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            closeSession()
        } catch (_: CancellationException) {
            isSessionPredictiveBackCommit = false
            withContext(NonCancellable) {
                sessionBackAnimatable.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            }
        }
    }

    LaunchedEffect(selectedTab, interactFilter) {
        if (!UserSession.isLoggedIn) return@LaunchedEffect
        when (selectedTab) {
            MessageCenterTab.NEW_SONG -> MessageCenterCacheManager.refreshNewSongs(apiService)
            MessageCenterTab.OFFICIAL -> MessageCenterCacheManager.refreshOfficialNotices(apiService)
            MessageCenterTab.INTERACT -> MessageCenterCacheManager.refreshInteractNotices(apiService, interactFilter.category)
            MessageCenterTab.DIRECT -> MessageCenterCacheManager.refreshSessions(apiService)
        }
    }

    val pendingOpenChat by DirectMessageNotifier.pendingOpenChat.collectAsState()
    LaunchedEffect(pendingOpenChat, cacheState.sessions) {
        val target = pendingOpenChat ?: return@LaunchedEffect
        if (!UserSession.isLoggedIn) return@LaunchedEffect
        if (pagerState.currentPage != MessageCenterTab.DIRECT.ordinal) {
            pagerState.scrollToPage(MessageCenterTab.DIRECT.ordinal)
        }
        val matched =
            cacheState.sessions.firstOrNull { s ->
                (target.sessionId.isNotBlank() && s.sessionId == target.sessionId) ||
                    (
                        target.userId.isNotBlank() &&
                            (s.user?.uin == target.userId || s.user?.encryptUin == target.userId)
                    )
            }
        val resolvedTarget =
            matched
                ?: MessageSession(
                    sessionId = target.sessionId,
                    user = MessageUser(uin = target.userId, encryptUin = target.userId),
                )
        DirectMessageNotifier.consumePendingOpenChat(target)
        openSession(resolvedTarget)
    }

    Box(modifier = modifier.fillMaxSize()) {
        Surface(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val progress =
                            if (selectedSession != null && sessionBackAnimatable.value > 0f) {
                                sessionBackAnimatable.value
                            } else {
                                0f
                            }
                        if (progress > 0f) {
                            translationX = -size.width * 0.28f * (1f - progress)
                        }
                    },
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding(),
            ) {
                // MD3E 顶部栏：左侧返回 + 标题，右侧胶囊色调“全部已读”按钮
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_arrow_back),
                            contentDescription = "返回",
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "消息中心",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    if (UserSession.isLoggedIn) {
                        FilledTonalButton(
                            onClick = {
                                scope.launch {
                                    val ok = MessageCenterCacheManager.markAllRead(apiService)
                                    val msg = if (ok) "已全部标为已读" else "标记已读失败"
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_done_all),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "全部已读",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }

                if (!UserSession.isLoggedIn) {
                    EmptyCenterState(text = "请先登录 QQ 音乐账号以查看消息与通知")
                    return@Surface
                }

                // MD3E 胶囊分段选择器（单滑块跟手插值，与 HorizontalPager 双向联动）
                ExpressiveTabSelector(
                    pagerState = pagerState,
                    onSelectTab = { tab ->
                        scope.launch { pagerState.animateScrollToPage(tab.ordinal) }
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                )

                HorizontalPager(
                    state = pagerState,
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                ) { pageIndex ->
                    val pageTab = MessageCenterTab.entries[pageIndex]
                    val isPageRefreshing =
                        when (pageTab) {
                            MessageCenterTab.NEW_SONG -> cacheState.newSongLoading
                            MessageCenterTab.OFFICIAL -> cacheState.officialLoading
                            MessageCenterTab.INTERACT -> cacheState.interactLoading
                            MessageCenterTab.DIRECT -> cacheState.sessionsLoading
                        }

                    PullToRefreshBox(
                        isRefreshing = isPageRefreshing,
                        onRefresh = {
                            scope.launch {
                                when (pageTab) {
                                    MessageCenterTab.NEW_SONG -> {
                                        MessageCenterCacheManager.refreshNewSongs(apiService, forceRefresh = true)
                                    }

                                    MessageCenterTab.OFFICIAL -> {
                                        MessageCenterCacheManager.refreshOfficialNotices(apiService, forceRefresh = true)
                                    }

                                    MessageCenterTab.INTERACT -> {
                                        MessageCenterCacheManager.refreshInteractNotices(
                                            apiService,
                                            interactFilter.category,
                                            forceRefresh = true,
                                        )
                                    }

                                    MessageCenterTab.DIRECT -> {
                                        MessageCenterCacheManager.refreshSessions(apiService, forceRefresh = true)
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        when (pageTab) {
                            MessageCenterTab.NEW_SONG -> {
                                NewSongFeedTabContent(
                                    items = cacheState.newSongs,
                                    isLoading = cacheState.newSongLoading,
                                    isLoadingMore = cacheState.newSongLoadingMore,
                                    hasMore = cacheState.newSongHasMore,
                                    onAlbumClick = { albumMid, albumName ->
                                        linkCallbacks.onOpenAlbum(albumMid, albumName)
                                    },
                                    onArtistClick = { artistMid, artistName ->
                                        linkCallbacks.onOpenArtist(artistMid, artistName)
                                    },
                                    onLoadMore = {
                                        scope.launch { MessageCenterCacheManager.loadMoreNewSongs(apiService) }
                                    },
                                )
                            }

                            MessageCenterTab.OFFICIAL -> {
                                NoticeMessageList(
                                    items = cacheState.officialNotices,
                                    isLoading = cacheState.officialLoading,
                                    emptyText = "暂无官方通知",
                                    apiService = apiService,
                                    linkCallbacks = linkCallbacks,
                                    onOpenWebPage = openWebPage,
                                    onLongClickNotice = { item ->
                                        if (item.id.isNotBlank()) {
                                            pendingDeleteNotice = null to item
                                        }
                                    },
                                    alwaysExpand = true,
                                )
                            }

                            MessageCenterTab.INTERACT -> {
                                InteractNoticeTabContent(
                                    selectedFilter = interactFilter,
                                    onSelectFilter = { interactFilter = it },
                                    items = cacheState.interactNotices[interactFilter.category].orEmpty(),
                                    isLoading = cacheState.interactLoading,
                                    apiService = apiService,
                                    linkCallbacks = linkCallbacks,
                                    onOpenWebPage = openWebPage,
                                    onLongClickNotice =
                                        if (interactFilter.category == MessageInteractCategory.COMMENT) {
                                            { item ->
                                                if (item.id.isNotBlank()) {
                                                    pendingDeleteNotice = interactFilter.category to item
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                )
                            }

                            MessageCenterTab.DIRECT -> {
                                DirectSessionTabContent(
                                    sessions = cacheState.sessions,
                                    isLoading = cacheState.sessionsLoading,
                                    onSessionClick = openSession,
                                    onSessionLongClick = { pendingDeleteSession = it },
                                    onStartNewChat = { showStartChatSheet = true },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (selectedSession != null && isSessionBackDragging) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = 0.22f * (1f - sessionBackAnimatable.value)
                        }.background(Color.Black),
            )
        }

        AnimatedVisibility(
            visible = selectedSession != null,
            enter =
                slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = AppMotion.pageSlideSpec(),
                ),
            exit =
                if (isSessionPredictiveBackCommit) {
                    ExitTransition.None
                } else {
                    slideOutHorizontally(
                        targetOffsetX = { it },
                        animationSpec = AppMotion.pageSlideSpec(),
                    )
                },
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val progress = sessionBackAnimatable.value
                        if (progress > 0f) {
                            translationX = size.width * progress
                            val cornerFactor = (progress / 0.60f).coerceIn(0f, 1f)
                            shape = RoundedCornerShape((cornerFactor * 24).dp)
                            clip = true
                            shadowElevation = (cornerFactor * 16).dp.toPx()
                        }
                    },
        ) {
            val activeSession = renderedSession
            if (activeSession != null) {
                PrivateSessionDetailScreen(
                    session = activeSession,
                    apiService = apiService,
                    linkCallbacks = linkCallbacks,
                    onOpenWebPage = openWebPage,
                    onMessageSent = { sessionNeedsSyncOnClose = true },
                    onBack = closeSession,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        pendingDeleteSession?.let { sessionToDelete ->
            val nick = sessionToDelete.user?.nick?.ifBlank { "该会话" } ?: "该会话"
            AlertDialog(
                onDismissRequest = { pendingDeleteSession = null },
                title = { Text("删除会话") },
                text = { Text("删除后与「$nick」的聊天记录不可恢复，确认是否删除？") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingDeleteSession = null
                            scope.launch {
                                val ok = MessageCenterCacheManager.deleteSession(apiService, sessionToDelete)
                                Toast
                                    .makeText(
                                        context,
                                        if (ok) "已删除会话" else "删除失败，请稍后重试",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                            }
                        },
                    ) {
                        Text("确认删除", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteSession = null }) {
                        Text("取消")
                    }
                },
            )
        }

        pendingDeleteNotice?.let { (category, noticeToDelete) ->
            AlertDialog(
                onDismissRequest = { pendingDeleteNotice = null },
                title = { Text("删除消息") },
                text = { Text("删除后该条消息将不可恢复，确认是否删除？") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingDeleteNotice = null
                            scope.launch {
                                val ok =
                                    if (category == null) {
                                        MessageCenterCacheManager.deleteOfficialNotice(apiService, noticeToDelete)
                                    } else {
                                        MessageCenterCacheManager.deleteInteractNotice(apiService, category, noticeToDelete)
                                    }
                                Toast
                                    .makeText(
                                        context,
                                        if (ok) "已删除消息" else "删除失败，请稍后重试",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                            }
                        },
                    ) {
                        Text("确认删除", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteNotice = null }) {
                        Text("取消")
                    }
                },
            )
        }

        if (showStartChatSheet) {
            RelationUserPickerSheet(
                title = "发起私信",
                apiService = apiService,
                onDismiss = { showStartChatSheet = false },
                onSelectUser = { relationUser ->
                    showStartChatSheet = false
                    val existing =
                        cacheState.sessions.firstOrNull { session ->
                            session.user?.encryptUin == relationUser.encryptUin ||
                                session.user?.uin == relationUser.encryptUin
                        }
                    openSession(
                        existing
                            ?: MessageSession(
                                sessionId = "",
                                user =
                                    MessageUser(
                                        uin = relationUser.encryptUin,
                                        encryptUin = relationUser.encryptUin,
                                        nick = relationUser.nick,
                                        avatarUrl = relationUser.avatarUrl,
                                        isConcern = if (relationUser.isFollow) 1 else 0,
                                    ),
                            ),
                    )
                },
            )
        }
    }
}

@Composable
private fun ExpressiveTabSelector(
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
private fun NewSongFeedTabContent(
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
                                    AvatarImage(
                                        url = firstItem.singerAvatarUrl,
                                        size = 42.dp,
                                        fallbackIcon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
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
private fun InteractNoticeTabContent(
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
private fun NoticeMessageList(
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
                            AvatarImage(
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
private fun DirectSessionTabContent(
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
                    itemsIndexed(sessions, key = { index, session -> "${index}_${session.sessionId}" }) { index, session ->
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
                                AvatarImage(
                                    url = session.user?.avatarUrl.orEmpty(),
                                    size = 50.dp,
                                    fallbackIcon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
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
private fun PrivateSessionDetailScreen(
    session: MessageSession,
    apiService: MusicApiService,
    linkCallbacks: QqMusicLinkCallbacks,
    onOpenWebPage: (url: String, title: String) -> Unit,
    onMessageSent: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var messages by remember { mutableStateOf<List<PrivateMessageItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    val inputState = rememberTextFieldState()
    var isSending by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val reversedMessages = remember(messages) { messages.asReversed() }
    val targetUin = session.user?.let { it.uin.ifBlank { it.encryptUin } }.orEmpty()
    var resolvedUser by remember(session.sessionId, targetUin) { mutableStateOf(session.user) }
    var isMutualFollow by remember(session.sessionId, targetUin) { mutableStateOf(false) }
    var previewImageCandidates by remember { mutableStateOf<List<String>?>(null) }
    var lastNewestKey by remember(session.sessionId, targetUin) { mutableStateOf<String?>(null) }
    var hasPendingNewMessages by remember(session.sessionId, targetUin) { mutableStateOf(false) }

    val newestMessageKey =
        reversedMessages.firstOrNull()?.let { newest ->
            newest.id.ifBlank { "${newest.sequence}_${newest.timeSec}" }
        }
    val isNearBottom by remember {
        derivedStateOf { listState.firstVisibleItemIndex <= 1 }
    }

    LaunchedEffect(isNearBottom) {
        if (isNearBottom) {
            hasPendingNewMessages = false
        }
    }

    LaunchedEffect(newestMessageKey) {
        if (newestMessageKey == null) {
            lastNewestKey = null
            hasPendingNewMessages = false
            return@LaunchedEffect
        }
        val prev = lastNewestKey
        lastNewestKey = newestMessageKey
        if (prev != null && prev != newestMessageKey) {
            if (listState.firstVisibleItemIndex <= 1) {
                listState.animateScrollToItem(0)
                hasPendingNewMessages = false
            } else {
                hasPendingNewMessages = true
            }
        }
    }

    val imagePickerLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null || isSending || targetUin.isBlank()) return@rememberLauncherForActivityResult
            isSending = true
            scope.launch {
                try {
                    val prepared = prepareChatImageForUpload(context, uri)
                    if (prepared == null) {
                        Toast.makeText(context, "图片读取失败或超出大小限制", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    val lastMsg = messages.lastOrNull()
                    val uploadedUrl =
                        apiService.sendPrivateImageMessage(
                            userId = targetUin,
                            bytes = prepared.bytes,
                            fileName = prepared.fileName,
                            contentType = prepared.contentType,
                            width = prepared.width,
                            height = prepared.height,
                            sessionId = session.sessionId,
                            lastId = lastMsg?.id.orEmpty(),
                            lastMsgSeq = lastMsg?.sequence ?: 0L,
                        )
                    if (!uploadedUrl.isNullOrBlank()) {
                        onMessageSent()
                        DirectMessageNotifier.onUserReplied()
                        hasPendingNewMessages = false
                        messages =
                            apiService
                                .getPrivateMessages(sessionId = session.sessionId, userId = targetUin)
                                .messages
                                .sortedBy { it.timeSec }
                        if (messages.isNotEmpty()) {
                            listState.animateScrollToItem(0)
                        }
                    } else {
                        Toast.makeText(context, "图片发送失败", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    isSending = false
                }
            }
        }

    DisposableEffect(session.sessionId, targetUin) {
        DirectMessageNotifier.setActiveChat(sessionId = session.sessionId, userId = targetUin)
        onDispose {
            DirectMessageNotifier.setActiveChat(sessionId = null, userId = null)
        }
    }

    LaunchedEffect(session.sessionId, targetUin) {
        isLoading = true
        val page = apiService.getPrivateMessages(sessionId = session.sessionId, userId = targetUin)
        messages = page.messages.sortedBy { it.timeSec }
        page.sessionUser?.let { resolvedUser = it }
        messages.lastOrNull()?.let { latest ->
            val marker = if (latest.sequence > 0L) latest.sequence else normalizeEpochMillis(latest.timeSec)
            DirectMessageNotifier.recordKnownSessionMarker(session.sessionId.ifBlank { targetUin }, marker)
        }
        isLoading = false

        val currentUser = resolvedUser
        val encUin = currentUser?.encryptUin.orEmpty()
        if (currentUser?.isConcern == 1 && encUin.isNotBlank()) {
            val fans = apiService.getFansList(from = 0, size = 50).users
            isMutualFollow = fans.any { it.encryptUin == encUin }
        }

        // 停留在私聊页时按 8 秒间隔静默轮询新消息
        while (true) {
            delay(ACTIVE_CHAT_POLL_INTERVAL_MS)
            if (!AppLifecycleManager.isForeground.value) continue
            val refreshed = apiService.getPrivateMessages(sessionId = session.sessionId, userId = targetUin)
            val sorted = refreshed.messages.sortedBy { it.timeSec }
            if (sorted.isNotEmpty() &&
                (sorted.size != messages.size || sorted.lastOrNull()?.sequence != messages.lastOrNull()?.sequence)
            ) {
                messages = sorted
                sorted.lastOrNull()?.let { latest ->
                    val marker = if (latest.sequence > 0L) latest.sequence else normalizeEpochMillis(latest.timeSec)
                    DirectMessageNotifier.recordKnownSessionMarker(session.sessionId.ifBlank { targetUin }, marker)
                }
            }
        }
    }

    val followBadgeText =
        when {
            resolvedUser == null -> null
            resolvedUser?.userType == 21 -> null
            isMutualFollow -> "互关"
            resolvedUser?.isConcern == 1 -> "已关注"
            else -> "未关注"
        }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_arrow_back),
                        contentDescription = "返回",
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                AvatarImage(
                    url = session.user?.avatarUrl.orEmpty(),
                    size = 34.dp,
                    fallbackIcon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = resolvedUser?.nick?.ifBlank { "会话详情" } ?: "会话详情",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (followBadgeText != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    val isFollowed = isMutualFollow || resolvedUser?.isConcern == 1
                    Surface(
                        shape = CircleShape,
                        color =
                            if (isFollowed) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                    ) {
                        Text(
                            text = followBadgeText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color =
                                if (isFollowed) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                val selfProfile = UserSession.profile
                when {
                    isLoading && messages.isEmpty() -> {
                        LoadingCenterState()
                    }

                    messages.isEmpty() -> {
                        EmptyCenterState(text = "暂无聊天记录")
                    }

                    else -> {
                        LazyColumn(
                            state = listState,
                            reverseLayout = true,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Top),
                        ) {
                            itemsIndexed(
                                reversedMessages,
                                key = { index, msg -> "${index}_${msg.id}_${msg.sequence}_${msg.timeSec}" },
                            ) { index, msg ->
                                // reverseLayout=true 时，时间上更早的一条位于 index + 1
                                val olderMsg = reversedMessages.getOrNull(index + 1)
                                val showTimeDivider =
                                    msg.timeSec > 0L &&
                                        (olderMsg == null || abs(msg.timeSec - olderMsg.timeSec) >= CHAT_TIME_GROUP_INTERVAL_SEC)
                                val isFromSelf = isMessageFromSelf(msg, resolvedUser, selfProfile)
                                val avatarUrl =
                                    if (isFromSelf) {
                                        msg.fromUser?.avatarUrl?.takeIf { it.isNotBlank() } ?: selfProfile.avatarUrl
                                    } else {
                                        msg.fromUser?.avatarUrl?.takeIf { it.isNotBlank() }
                                            ?: resolvedUser?.avatarUrl.orEmpty()
                                    }
                                ChatMessageBubbleItem(
                                    msg = msg,
                                    isFromSelf = isFromSelf,
                                    avatarUrl = avatarUrl,
                                    showTimeDivider = showTimeDivider,
                                    onImageClick = { candidates ->
                                        if (candidates.isNotEmpty()) {
                                            previewImageCandidates = candidates
                                        }
                                    },
                                    onActionClick = { actionTarget ->
                                        val md = msg.metaData
                                        scope.launch {
                                            QqMusicLinkNavigator.openLink(
                                                rawInput = actionTarget,
                                                context = context,
                                                apiService = apiService,
                                                callbacks = linkCallbacks,
                                                bizType = md?.bizType ?: 0,
                                                bizId = md?.bizId.orEmpty(),
                                                picUrl = md?.picUrl.orEmpty(),
                                                fallbackToBrowser = { url ->
                                                    onOpenWebPage(url, md?.title.orEmpty().ifBlank { session.user?.nick.orEmpty() })
                                                },
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                if (hasPendingNewMessages) {
                    NewMessagesScrollPill(
                        onClick = {
                            hasPendingNewMessages = false
                            scope.launch { listState.animateScrollToItem(0) }
                        },
                        modifier =
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 10.dp),
                    )
                }
            }

            if (targetUin.isNotBlank()) {
                val submitMessage: () -> Unit = {
                    val textToSend = inputState.text.toString().trim()
                    if (textToSend.isNotEmpty() && !isSending) {
                        isSending = true
                        scope.launch {
                            val lastMsg = messages.lastOrNull()
                            val ok =
                                apiService.sendPrivateMessage(
                                    userId = targetUin,
                                    content = textToSend,
                                    sessionId = session.sessionId,
                                    lastId = lastMsg?.id.orEmpty(),
                                    lastMsgSeq = lastMsg?.sequence ?: 0L,
                                )
                            if (ok) {
                                onMessageSent()
                                DirectMessageNotifier.onUserReplied()
                                inputState.clearText()
                                messages =
                                    apiService
                                        .getPrivateMessages(sessionId = session.sessionId, userId = targetUin)
                                        .messages
                                        .sortedBy { it.timeSec }
                                if (messages.isNotEmpty()) {
                                    listState.animateScrollToItem(0)
                                }
                            } else {
                                Toast.makeText(context, "发送失败", Toast.LENGTH_SHORT).show()
                            }
                            isSending = false
                        }
                    }
                }
                ChatInputBar(
                    inputState = inputState,
                    isSending = isSending,
                    onPickImage = {
                        imagePickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    onSend = submitMessage,
                )
            }
        }
    }

    previewImageCandidates?.let { candidates ->
        FullScreenImageViewer(
            imageUrl = candidates.first(),
            candidates = candidates,
            filePrefix = "melodist_dm",
            onDismissRequest = { previewImageCandidates = null },
        )
    }
}

private const val CHAT_TIME_GROUP_INTERVAL_SEC = 300L
private const val ACTIVE_CHAT_POLL_INTERVAL_MS = 6_000L

@Composable
private fun ChatMessageBubbleItem(
    msg: PrivateMessageItem,
    isFromSelf: Boolean,
    avatarUrl: String,
    showTimeDivider: Boolean,
    onImageClick: (List<String>) -> Unit,
    onActionClick: (String?) -> Unit,
) {
    val isImageMsg = isImagePrivateMessage(msg)
    val md = msg.metaData
    val actionTarget =
        remember(msg) {
            QqMusicLinkNavigator.extractActionableTarget(
                md?.url,
                md?.content,
                msg.tips,
            )
        }
    val actionLabel =
        remember(msg, actionTarget) {
            QqMusicLinkNavigator.resolveActionLabel(
                rawTarget = actionTarget,
                bizType = md?.bizType ?: 0,
                bizId = md?.bizId.orEmpty(),
                picUrl = md?.picUrl.orEmpty(),
            )
        }
    val bodyText =
        md?.content?.takeIf { it.isNotBlank() }
            ?: msg.tips.ifBlank { "[暂不支持的消息类型: ${msg.msgType}]" }
    val hasDistinctTitle = !md?.title.isNullOrBlank() && md.title.trim() != bodyText.trim()
    val isRichCard = hasDistinctTitle || !md?.picUrl.isNullOrBlank() || actionLabel != null

    val bubbleShape =
        if (isFromSelf) {
            RoundedCornerShape(topStart = 18.dp, topEnd = 6.dp, bottomEnd = 18.dp, bottomStart = 18.dp)
        } else {
            RoundedCornerShape(topStart = 6.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 18.dp)
        }
    val bubbleColor =
        when {
            isRichCard -> MaterialTheme.colorScheme.surfaceContainerHigh
            isFromSelf -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        }
    val bubbleContentColor =
        when {
            isRichCard -> MaterialTheme.colorScheme.onSurface
            isFromSelf -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurface
        }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (showTimeDivider) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = formatMessageTime(msg.timeSec),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (isFromSelf) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top,
        ) {
            if (!isFromSelf) {
                AvatarImage(
                    url = avatarUrl,
                    size = 36.dp,
                    fallbackIcon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                )
                Spacer(modifier = Modifier.width(8.dp))
            }

            if (isImageMsg) {
                ChatImageBubble(
                    msg = msg,
                    maxWidth = 220.dp,
                    onClick = { onImageClick(resolveImagePreviewCandidates(msg)) },
                )
            } else {
                Surface(
                    shape = bubbleShape,
                    color = bubbleColor,
                    contentColor = bubbleContentColor,
                    modifier =
                        Modifier
                            .then(
                                if (isRichCard) {
                                    Modifier.widthIn(min = 200.dp, max = 272.dp)
                                } else {
                                    Modifier.widthIn(max = 264.dp)
                                },
                            ).clip(bubbleShape)
                            .then(
                                if (actionLabel != null) {
                                    Modifier.clickable { onActionClick(actionTarget) }
                                } else {
                                    Modifier
                                },
                            ),
                ) {
                    if (isRichCard) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    if (hasDistinctTitle) {
                                        Text(
                                            text = md.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                    }
                                    Text(
                                        text = bodyText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (!md?.picUrl.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.width(10.dp))
                                    AsyncImage(
                                        model = md.picUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier =
                                            Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                    )
                                }
                            }
                            if (actionLabel != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = actionLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    } else {
                        Text(
                            text = bodyText,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            if (isFromSelf) {
                Spacer(modifier = Modifier.width(8.dp))
                AvatarImage(
                    url = avatarUrl,
                    size = 36.dp,
                    fallbackIcon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                )
            }
        }
    }
}

@Composable
private fun ChatInputBar(
    inputState: TextFieldState,
    isSending: Boolean,
    onPickImage: () -> Unit,
    onSend: () -> Unit,
) {
    val canSend = inputState.text.isNotBlank() && !isSending
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            enabled = !isSending,
            onClick = onPickImage,
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_add_photo_alternate),
                contentDescription = "发送图片",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (inputState.text.isEmpty()) {
                    Text(
                        text = "发送私信…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
                BasicTextField(
                    state = inputState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    onKeyboardAction = { if (canSend) onSend() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        FilledIconButton(
            enabled = canSend,
            onClick = onSend,
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                ),
            modifier = Modifier.size(42.dp),
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_send),
                contentDescription = "发送",
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun isMessageFromSelf(
    msg: PrivateMessageItem,
    peerUser: MessageUser?,
    selfProfile: UserProfile,
): Boolean {
    val from = msg.fromUser ?: return false
    if (selfProfile.uin.isNotBlank() && from.uin == selfProfile.uin) return true
    if (selfProfile.encryptedUin.isNotBlank() &&
        (from.encryptUin == selfProfile.encryptedUin || from.uin == selfProfile.encryptedUin)
    ) {
        return true
    }
    if (peerUser != null) {
        val peerMatchesUin = peerUser.uin.isNotBlank() && (from.uin == peerUser.uin || from.encryptUin == peerUser.uin)
        val peerMatchesEnc = peerUser.encryptUin.isNotBlank() && (from.encryptUin == peerUser.encryptUin || from.uin == peerUser.encryptUin)
        if (peerMatchesUin || peerMatchesEnc) return false
    }
    return selfProfile.nick.isNotBlank() && from.nick == selfProfile.nick && from.nick != peerUser?.nick
}

@Composable
private fun AvatarImage(
    url: String,
    size: androidx.compose.ui.unit.Dp,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    Box(
        modifier =
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (url.isNotBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size * 0.55f),
            )
        }
    }
}

@Composable
private fun LoadingCenterState() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun EmptyCenterState(text: String) {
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

private fun normalizeEpochMillis(rawTimestamp: Long): Long =
    when {
        rawTimestamp >= 1_000_000_000_000_000L -> rawTimestamp / 1_000L
        rawTimestamp >= 1_000_000_000_000L -> rawTimestamp
        else -> rawTimestamp * 1_000L
    }

private fun formatSessionTime(timeRaw: Long): String {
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

private fun formatMessageTime(timeRaw: Long): String {
    if (timeRaw <= 0L) return ""
    val formatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    return formatter.format(Date(normalizeEpochMillis(timeRaw)))
}
