package org.melodist.mobile.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.UserProfile
import org.melodist.api.UserSession
import org.melodist.api.getFansList
import org.melodist.api.getPrivateMessages
import org.melodist.api.sendPrivateImageMessage
import org.melodist.api.sendPrivateMessage
import org.melodist.data.AppLifecycleManager
import org.melodist.mobile.notification.DirectMessageNotifier
import org.melodist.mobile.ui.components.ChatImageBubble
import org.melodist.mobile.ui.components.FullScreenImageViewer
import org.melodist.mobile.ui.components.NewMessagesScrollPill
import org.melodist.mobile.ui.components.UserAvatarImage
import org.melodist.mobile.ui.components.isImagePrivateMessage
import org.melodist.mobile.ui.components.prepareChatImageForUpload
import org.melodist.mobile.ui.components.resolveImagePreviewCandidates
import org.melodist.mobile.ui.navigation.QqMusicLinkCallbacks
import org.melodist.mobile.ui.navigation.QqMusicLinkNavigator
import org.melodist.model.MessageSession
import org.melodist.model.MessageUser
import org.melodist.model.PrivateMessageItem
import kotlin.math.abs
import org.melodist.core.ui.R as CoreUiR

private const val CHAT_TIME_GROUP_INTERVAL_SEC = 300L
private const val ACTIVE_CHAT_POLL_INTERVAL_MS = 6_000L

@Composable
internal fun PrivateSessionDetailScreen(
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
                UserAvatarImage(
                    url = session.user?.avatarUrl.orEmpty(),
                    size = 34.dp,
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
                UserAvatarImage(
                    url = avatarUrl,
                    size = 36.dp,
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
                UserAvatarImage(
                    url = avatarUrl,
                    size = 36.dp,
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
