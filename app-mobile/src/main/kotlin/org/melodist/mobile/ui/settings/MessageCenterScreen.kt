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
