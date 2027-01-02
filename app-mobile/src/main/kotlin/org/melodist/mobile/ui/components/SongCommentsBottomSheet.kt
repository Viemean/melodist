package org.melodist.mobile.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.deleteComment
import org.melodist.api.deleteSongComment
import org.melodist.api.getComments
import org.melodist.api.getListeningNowDetail
import org.melodist.api.getReplyComments
import org.melodist.api.getSongComments
import org.melodist.api.praiseComment
import org.melodist.api.praiseSongComment
import org.melodist.api.sendComment
import org.melodist.api.sendSongComment
import org.melodist.model.CommentTarget
import org.melodist.model.ListeningNowDetailPage
import org.melodist.model.Song
import org.melodist.model.SongComment
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.absoluteValue
import org.melodist.core.ui.R as CoreUiR

/**
 * 评论区通用弹窗抽屉组件。
 *
 * @param target 评论目标（歌曲/专辑/歌单）
 * @param onDismissRequest 关闭抽屉回调
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongCommentsBottomSheet(
    target: CommentTarget,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    // 绑定打开弹窗时的目标对象
    val currentTarget = remember(target.id, target.bizType) { target }
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val scope = rememberCoroutineScope()
    val apiService = remember { MusicApiService.shared }
    val listState = rememberLazyListState()

    val hotComments = remember { mutableStateListOf<SongComment>() }
    val normalComments = remember { mutableStateListOf<SongComment>() }
    val seenCommentIds = remember { mutableSetOf<String>() }
    val subCommentStates = remember { mutableStateMapOf<String, SubCommentsState>() }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    var totalCommentCount by remember { mutableIntStateOf(0) }
    var currentPage by remember { mutableIntStateOf(0) }
    var lastCommentSeqNo by remember { mutableStateOf("") }
    var hasMore by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var isError by remember { mutableStateOf(false) }
    var isHotCommentsExpanded by remember { mutableStateOf(false) }

    var replyingTo by remember { mutableStateOf<SongComment?>(null) }
    val inputState = rememberTextFieldState()
    var isSending by remember { mutableStateOf(false) }
    var commentToDelete by remember { mutableStateOf<SongComment?>(null) }
    var isDeleting by remember { mutableStateOf(false) }

    val listeningSongId = (currentTarget as? CommentTarget.Song)?.bizId ?: 0L
    var showListeningNow by remember { mutableStateOf(false) }
    var listeningNowCount by remember { mutableIntStateOf(0) }
    var cachedListeningDetail by remember { mutableStateOf<ListeningNowDetailPage?>(null) }

    fun loadSubComments(
        rootCommentId: String,
        isInitial: Boolean,
    ) {
        val state = subCommentStates.getOrPut(rootCommentId) { SubCommentsState() }
        if (state.isLoading) return
        state.isLoading = true
        val pageToLoad = if (isInitial) 0 else state.currentPage + 1
        val seqNoToUse = if (isInitial) "" else state.lastSeqNo

        scope.launch {
            try {
                val res =
                    apiService.getReplyComments(
                        rootCommentId = rootCommentId,
                        pageNum = pageToLoad,
                        pageSize = 10,
                        lastCommentSeqNo = seqNoToUse,
                    )
                if (res != null) {
                    if (isInitial) {
                        state.comments.clear()
                        state.comments.addAll(res.comments)
                    } else {
                        state.comments.addAll(res.comments.filter { newCmt -> state.comments.none { it.commentId == newCmt.commentId } })
                    }
                    state.totalCount = res.totalCount
                    state.hasMore = res.hasMore
                    state.lastSeqNo = res.lastSeqNo
                    state.currentPage = pageToLoad
                } else {
                    if (isInitial) {
                        Toast.makeText(context, "加载回复失败", Toast.LENGTH_SHORT).show()
                    }
                    state.hasMore = false
                }
            } catch (_: Exception) {
                state.hasMore = false
            } finally {
                state.isLoading = false
            }
        }
    }

    fun toggleSubComments(rootComment: SongComment) {
        val state = subCommentStates.getOrPut(rootComment.commentId) { SubCommentsState() }
        if (state.isExpanded) {
            state.isExpanded = false
            return
        }
        state.isExpanded = true
        if (state.comments.isEmpty()) {
            loadSubComments(rootComment.commentId, isInitial = true)
        }
    }

    fun togglePraise(comment: SongComment) {
        if (!UserSession.isLoggedIn) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val oldPraised = comment.isPraised
        val newPraised = !oldPraised
        val newPraiseNum = if (newPraised) comment.praiseNum + 1 else (comment.praiseNum - 1).coerceAtLeast(0)

        fun updateList(list: MutableList<SongComment>) {
            val index = list.indexOfFirst { it.commentId == comment.commentId }
            if (index != -1) {
                list[index] = list[index].copy(isPraised = newPraised, praiseNum = newPraiseNum)
            }
        }
        updateList(hotComments)
        updateList(normalComments)
        subCommentStates.values.forEach { updateList(it.comments) }

        scope.launch {
            val result =
                apiService.praiseComment(
                    target = currentTarget,
                    commentId = comment.commentId,
                    isPraise = newPraised,
                )
            if (result.isFailure) {
                fun revertList(list: MutableList<SongComment>) {
                    val index = list.indexOfFirst { it.commentId == comment.commentId }
                    if (index != -1) {
                        list[index] = list[index].copy(isPraised = oldPraised, praiseNum = comment.praiseNum)
                    }
                }
                revertList(hotComments)
                revertList(normalComments)
                subCommentStates.values.forEach { revertList(it.comments) }
                val msg = result.exceptionOrNull()?.message ?: "操作失败"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun startReply(comment: SongComment) {
        replyingTo = comment
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    fun doSend() {
        val content = inputState.text.toString().trim()
        if (content.isEmpty()) return
        if (!UserSession.isLoggedIn) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        if (isSending) return
        isSending = true
        keyboardController?.hide()

        val targetReply = replyingTo
        scope.launch {
            try {
                val result =
                    apiService.sendComment(
                        target = currentTarget,
                        content = content,
                        replyCommentId = targetReply?.commentId,
                    )
                if (result.isSuccess) {
                    val newCommentId = result.getOrNull().orEmpty().ifBlank { System.currentTimeMillis().toString() }
                    Toast.makeText(context, "发布成功", Toast.LENGTH_SHORT).show()
                    inputState.clearText()
                    replyingTo = null

                    val newComment =
                        SongComment(
                            commentId = newCommentId,
                            nick = UserSession.profile.nick.ifBlank { "我" },
                            avatarUrl = UserSession.profile.avatarUrl,
                            content = content,
                            timeSec = System.currentTimeMillis() / 1000L,
                            praiseNum = 0,
                            isPraised = false,
                            location = "刚刚",
                            isHot = false,
                            isSelf = true,
                        )

                    val rootId =
                        when {
                            targetReply == null -> {
                                null
                            }

                            hotComments.any { it.commentId == targetReply.commentId } -> {
                                targetReply.commentId
                            }

                            normalComments.any { it.commentId == targetReply.commentId } -> {
                                targetReply.commentId
                            }

                            else -> {
                                subCommentStates.entries
                                    .firstOrNull { (_, state) ->
                                        state.comments.any { it.commentId == targetReply.commentId }
                                    }?.key
                            }
                        }

                    if (rootId != null) {
                        val state = subCommentStates.getOrPut(rootId) { SubCommentsState() }
                        state.comments.add(newComment)
                        state.isExpanded = true
                        state.totalCount++

                        fun incReply(list: MutableList<SongComment>) {
                            val idx = list.indexOfFirst { it.commentId == rootId }
                            if (idx != -1) {
                                list[idx] = list[idx].copy(replyCnt = list[idx].replyCnt + 1)
                            }
                        }
                        incReply(hotComments)
                        incReply(normalComments)
                        totalCommentCount++
                    } else {
                        seenCommentIds.add(newCommentId)
                        normalComments.add(0, newComment)
                        totalCommentCount++
                        listState.animateScrollToItem(0)
                    }
                } else {
                    val msg = result.exceptionOrNull()?.message ?: "发布失败"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(context, e.message ?: "发布失败", Toast.LENGTH_SHORT).show()
            } finally {
                isSending = false
            }
        }
    }

    fun doDeleteComment(comment: SongComment) {
        if (isDeleting) return
        isDeleting = true
        scope.launch {
            try {
                val result =
                    apiService.deleteComment(
                        target = currentTarget,
                        commentId = comment.commentId,
                    )
                if (result.isSuccess) {
                    normalComments.removeAll { it.commentId == comment.commentId }
                    hotComments.removeAll { it.commentId == comment.commentId }
                    subCommentStates.forEach { (rootId, state) ->
                        val removed = state.comments.removeAll { it.commentId == comment.commentId }
                        if (removed) {
                            state.totalCount = (state.totalCount - 1).coerceAtLeast(0)

                            fun decReply(list: MutableList<SongComment>) {
                                val idx = list.indexOfFirst { it.commentId == rootId }
                                if (idx != -1) {
                                    list[idx] = list[idx].copy(replyCnt = (list[idx].replyCnt - 1).coerceAtLeast(0))
                                }
                            }
                            decReply(hotComments)
                            decReply(normalComments)
                        }
                    }
                    totalCommentCount = (totalCommentCount - 1).coerceAtLeast(0)
                    Toast.makeText(context, "评论已删除", Toast.LENGTH_SHORT).show()
                } else {
                    val msg = result.exceptionOrNull()?.message ?: "删除失败"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(context, e.message ?: "删除失败", Toast.LENGTH_SHORT).show()
            } finally {
                isDeleting = false
                commentToDelete = null
            }
        }
    }

    fun loadComments(
        page: Int,
        isInitial: Boolean,
    ) {
        if (isInitial) {
            isLoading = true
            isError = false
            lastCommentSeqNo = ""
            isHotCommentsExpanded = false
            subCommentStates.clear()
        } else {
            if (isLoading || isLoadingMore || !hasMore) return
            isLoadingMore = true
        }
        scope.launch {
            try {
                val pageResult =
                    apiService.getComments(
                        target = currentTarget,
                        pageNum = page,
                        pageSize = 25,
                        lastCommentSeqNo = if (isInitial) "" else lastCommentSeqNo,
                    )
                if (pageResult != null) {
                    if (isInitial) {
                        seenCommentIds.clear()
                        hotComments.clear()
                        pageResult.hotComments.forEach { hot ->
                            seenCommentIds.add(hot.commentId)
                            hotComments.add(hot)
                        }
                        normalComments.clear()
                        val initialNormal = pageResult.comments.filter { seenCommentIds.add(it.commentId) }
                        normalComments.addAll(initialNormal)
                        totalCommentCount = pageResult.totalCount
                        hasMore = pageResult.hasMore
                        lastCommentSeqNo = pageResult.lastSeqNo
                    } else {
                        if (pageResult.comments.isEmpty()) {
                            hasMore = false
                        } else {
                            val newComments = pageResult.comments.filter { seenCommentIds.add(it.commentId) }
                            if (newComments.isEmpty()) {
                                hasMore = false
                            } else {
                                normalComments.addAll(newComments)
                                hasMore = pageResult.hasMore
                                if (pageResult.lastSeqNo.isNotBlank()) {
                                    lastCommentSeqNo = pageResult.lastSeqNo
                                }
                            }
                        }
                    }
                    currentPage = page
                    isError = false
                } else {
                    if (isInitial) {
                        isError = true
                    } else {
                        hasMore = false
                    }
                }
            } catch (_: Exception) {
                if (isInitial) {
                    isError = true
                } else {
                    hasMore = false
                }
            } finally {
                isLoading = false
                isLoadingMore = false
            }
        }
    }

    LaunchedEffect(currentTarget.id, currentTarget.bizType) {
        loadComments(page = 0, isInitial = true)
    }

    // 仅在已登录且为单曲评论时预拉在听人数，未登录不发无效请求
    LaunchedEffect(listeningSongId) {
        showListeningNow = false
        listeningNowCount = 0
        cachedListeningDetail = null
        if (listeningSongId > 0L && UserSession.isLoggedIn) {
            val detail = apiService.getListeningNowDetail(songId = listeningSongId)
            if (detail != null) {
                cachedListeningDetail = detail
                listeningNowCount = detail.totalCount
            }
        }
    }

    val sheetMaxWidth = (LocalConfiguration.current.screenWidthDp.dp * 0.78f).coerceIn(640.dp, 860.dp)

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        sheetMaxWidth = sheetMaxWidth,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.92f)
                    .navigationBarsPadding(),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
            ) {
                val titleText =
                    when (currentTarget) {
                        is CommentTarget.Song -> "歌曲评论"
                        is CommentTarget.Album -> "专辑评论"
                        is CommentTarget.Playlist -> "歌单评论"
                    }
                val subtitleText =
                    if (currentTarget.subtitle.isNotBlank()) {
                        "${currentTarget.title} · ${currentTarget.subtitle}"
                    } else {
                        currentTarget.title
                    }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        AnimatedContent(
                            targetState = showListeningNow,
                            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                            label = "CommentSheetTitleTransition",
                        ) { isListeningPage ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (isListeningPage) "当前在听" else titleText,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                val headerCount = if (isListeningPage) listeningNowCount else totalCommentCount
                                if (headerCount > 0) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "(${formatCount(headerCount)})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (listeningSongId > 0L) {
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = {
                                if (showListeningNow) {
                                    showListeningNow = false
                                } else if (!UserSession.isLoggedIn) {
                                    Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
                                } else {
                                    showListeningNow = true
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector =
                                    ImageVector.vectorResource(
                                        if (showListeningNow) {
                                            CoreUiR.drawable.ic_rounded_arrow_back
                                        } else {
                                            CoreUiR.drawable.ic_rounded_headphones
                                        },
                                    ),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text =
                                    when {
                                        showListeningNow -> "返回评论"
                                        listeningNowCount > 0 -> "${formatCount(listeningNowCount)}人在听"
                                        else -> "在听"
                                    },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = showListeningNow && listeningSongId > 0L,
                transitionSpec = {
                    if (targetState) {
                        (slideInHorizontally(tween(220)) { it / 6 } + fadeIn(tween(220)))
                            .togetherWith(slideOutHorizontally(tween(180)) { -it / 6 } + fadeOut(tween(150)))
                    } else {
                        (slideInHorizontally(tween(220)) { -it / 6 } + fadeIn(tween(220)))
                            .togetherWith(slideOutHorizontally(tween(180)) { it / 6 } + fadeOut(tween(150)))
                    }
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                label = "CommentSheetContentTransition",
            ) { isListeningPage ->
                if (isListeningPage) {
                    SongListeningNowView(
                        songId = listeningSongId,
                        apiService = apiService,
                        initialDetail = cachedListeningDetail,
                        onCountUpdated = { listeningNowCount = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    // 内容与悬浮底栏层叠容器
                    Box(modifier = Modifier.fillMaxSize()) {
                        when {
                            isLoading -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(32.dp),
                                        strokeWidth = 3.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }

                            isError -> {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        text = "加载评论失败，请检查网络",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    TextButton(onClick = { loadComments(page = 0, isInitial = true) }) {
                                        Icon(
                                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_refresh),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("点击重试")
                                    }
                                }
                            }

                            hotComments.isEmpty() && normalComments.isEmpty() -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "暂无评论，快去留下第一条评论吧",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            else -> {
                                val showScrollToTop by remember {
                                    derivedStateOf {
                                        listState.firstVisibleItemIndex > 3
                                    }
                                }

                                // 滑动到底部触发加载下一页
                                LaunchedEffect(listState, hasMore) {
                                    snapshotFlow {
                                        val layoutInfo = listState.layoutInfo
                                        val totalItems = layoutInfo.totalItemsCount
                                        val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                                        hasMore && !isLoading && !isLoadingMore && totalItems > 0 && lastVisibleItemIndex >= totalItems - 2
                                    }.distinctUntilChanged()
                                        .collect { shouldLoad ->
                                            if (shouldLoad) {
                                                loadComments(page = currentPage + 1, isInitial = false)
                                            }
                                        }
                                }

                                // 拦截底部未消费的向上滑动手势，滑动时收起软键盘
                                val listNestedScrollConnection =
                                    remember {
                                        object : NestedScrollConnection {
                                            override fun onPreScroll(
                                                available: Offset,
                                                source: NestedScrollSource,
                                            ): Offset {
                                                if (available.y.absoluteValue > 4f) {
                                                    keyboardController?.hide()
                                                }
                                                return Offset.Zero
                                            }

                                            override fun onPostScroll(
                                                consumed: Offset,
                                                available: Offset,
                                                source: NestedScrollSource,
                                            ): Offset =
                                                if (available.y < 0f) {
                                                    Offset(0f, available.y)
                                                } else {
                                                    Offset.Zero
                                                }
                                        }
                                    }

                                LazyColumn(
                                    state = listState,
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .nestedScroll(listNestedScrollConnection),
                                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 84.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    if (hotComments.isNotEmpty()) {
                                        val hasMoreHot = hotComments.size > 3
                                        val displayedHot =
                                            if (isHotCommentsExpanded || !hasMoreHot) {
                                                hotComments
                                            } else {
                                                hotComments.take(3)
                                            }

                                        item(key = "header_hot") {
                                            Row(
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .padding(top = 8.dp, bottom = 4.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = "精彩评论",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                if (hasMoreHot) {
                                                    Row(
                                                        modifier =
                                                            Modifier
                                                                .clip(RoundedCornerShape(6.dp))
                                                                .clickable { isHotCommentsExpanded = !isHotCommentsExpanded }
                                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text(
                                                            text = if (isHotCommentsExpanded) "收起" else "共 ${hotComments.size} 条",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
                                                        )
                                                        Spacer(modifier = Modifier.width(2.dp))
                                                        Icon(
                                                            imageVector =
                                                                if (isHotCommentsExpanded) {
                                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_up)
                                                                } else {
                                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_down)
                                                                },
                                                            contentDescription = null,
                                                            modifier = Modifier.size(14.dp),
                                                            tint = MaterialTheme.colorScheme.primary,
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        items(
                                            items = displayedHot,
                                            key = { "hot_${it.commentId}" },
                                        ) { comment ->
                                            SongCommentItem(
                                                comment = comment,
                                                onReplyClick = ::startReply,
                                                onPraiseClick = ::togglePraise,
                                                onDeleteClick = { commentToDelete = it },
                                                onImageClick = { previewImageUrl = it },
                                                subCommentsState = subCommentStates[comment.commentId],
                                                onToggleSubComments = { toggleSubComments(comment) },
                                                onLoadMoreSubComments = { loadSubComments(comment.commentId, isInitial = false) },
                                            )
                                        }

                                        if (hasMoreHot) {
                                            item(key = "hot_toggle_footer") {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                                            .clickable { isHotCommentsExpanded = !isHotCommentsExpanded }
                                                            .padding(vertical = 8.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Text(
                                                            text =
                                                                if (isHotCommentsExpanded) {
                                                                    "收起精彩评论"
                                                                } else {
                                                                    "展开更多精彩评论 (还有 ${hotComments.size - 3} 条)"
                                                                },
                                                            style = MaterialTheme.typography.labelMedium,
                                                            fontWeight = FontWeight.Medium,
                                                            color = MaterialTheme.colorScheme.primary,
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Icon(
                                                            imageVector =
                                                                if (isHotCommentsExpanded) {
                                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_up)
                                                                } else {
                                                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_down)
                                                                },
                                                            contentDescription = null,
                                                            modifier = Modifier.size(16.dp),
                                                            tint = MaterialTheme.colorScheme.primary,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (normalComments.isNotEmpty()) {
                                        item(key = "header_normal") {
                                            Text(
                                                text = "最新评论",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                                            )
                                        }
                                        items(
                                            items = normalComments,
                                            key = { "normal_${it.commentId}" },
                                        ) { comment ->
                                            SongCommentItem(
                                                comment = comment,
                                                onReplyClick = ::startReply,
                                                onPraiseClick = ::togglePraise,
                                                onDeleteClick = { commentToDelete = it },
                                                onImageClick = { previewImageUrl = it },
                                                subCommentsState = subCommentStates[comment.commentId],
                                                onToggleSubComments = { toggleSubComments(comment) },
                                                onLoadMoreSubComments = { loadSubComments(comment.commentId, isInitial = false) },
                                            )
                                        }
                                    }

                                    item(key = "footer_loading") {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(48.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (isLoadingMore) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(20.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            } else if (!hasMore) {
                                                Text(
                                                    text = "已显示全部评论",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                )
                                            }
                                        }
                                    }
                                }

                                androidx.compose.animation.AnimatedVisibility(
                                    visible = showScrollToTop,
                                    enter = fadeIn() + scaleIn(),
                                    exit = fadeOut() + scaleOut(),
                                    modifier =
                                        Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(end = 16.dp, bottom = 80.dp),
                                ) {
                                    SmallFloatingActionButton(
                                        onClick = {
                                            scope.launch {
                                                listState.animateScrollToItem(0)
                                            }
                                        },
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        shape = CircleShape,
                                    ) {
                                        Icon(
                                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_up),
                                            contentDescription = "返回顶部",
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // 悬浮输入条：样式与 MiniPlayerBar 一致，半透明悬浮不挡字
                        CommentInputBottomBar(
                            inputState = inputState,
                            replyingTo = replyingTo,
                            onCancelReply = { replyingTo = null },
                            isSending = isSending,
                            onSend = { doSend() },
                            focusRequester = focusRequester,
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .imePadding(),
                        )
                    }
                }
            }
        }
    }

    previewImageUrl?.let { imgUrl ->
        FullScreenImageViewer(
            imageUrl = imgUrl,
            title = "保存评论图片",
            subTitle = "${currentTarget.title} · 评论配图",
            filePrefix = "comment_${currentTarget.title}",
            saveTipText = "是否保存当前评论图片到系统相册？",
            onDismissRequest = { previewImageUrl = null },
        )
    }

    // 删除评论二次确认弹窗
    commentToDelete?.let { comment ->
        AlertDialog(
            onDismissRequest = {
                if (!isDeleting) {
                    commentToDelete = null
                }
            },
            title = {
                Text(
                    text = "删除评论",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "确定要删除这条评论吗？删除后将无法恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { doDeleteComment(comment) },
                    enabled = !isDeleting,
                ) {
                    Text(
                        text = if (isDeleting) "正在删除..." else "删除",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { commentToDelete = null },
                    enabled = !isDeleting,
                ) {
                    Text("取消")
                }
            },
        )
    }
}

/**
 * 歌曲评论区通用弹窗抽屉组件。
 *
 * @param song 目标歌曲
 * @param onDismissRequest 关闭抽屉回调
 */
@Composable
fun SongCommentsBottomSheet(
    song: Song,
    onDismissRequest: () -> Unit,
) {
    SongCommentsBottomSheet(
        target = CommentTarget.Song(song),
        onDismissRequest = onDismissRequest,
    )
}
