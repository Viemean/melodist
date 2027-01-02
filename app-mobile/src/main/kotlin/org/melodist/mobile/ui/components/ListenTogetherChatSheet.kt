package org.melodist.mobile.ui.components

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.melodist.api.UserProfile
import org.melodist.api.UserSession
import org.melodist.mobile.notification.DirectMessageNotifier
import org.melodist.model.ListenTogetherMember
import org.melodist.model.PrivateMessageItem
import org.melodist.playback.ListenTogetherManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import org.melodist.core.ui.R as CoreUiR

/**
 * 一起听聊天与历史记录底部弹窗。
 * 发送走一起听房间接口（服务端自动同步双方私信），拉取与翻页复用私信消息流。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenTogetherChatSheet(
    onDismissRequest: () -> Unit,
    onOpenRoomSheet: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val coroutineScope = rememberCoroutineScope()

    val partner by ListenTogetherManager.chatPartner.collectAsState()
    val chatSessionId by ListenTogetherManager.chatSessionId.collectAsState()
    val messages by ListenTogetherManager.chatMessages.collectAsState()
    val hasMore by ListenTogetherManager.chatHasMore.collectAsState()
    val isLoadingMore by ListenTogetherManager.isChatLoadingMore.collectAsState()
    val isSending by ListenTogetherManager.isChatSending.collectAsState()
    val selfProfile by UserSession.profileFlow.collectAsState()

    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val inputState = rememberTextFieldState()
    val listState = rememberLazyListState()
    var previewImageCandidates by remember { mutableStateOf<List<String>?>(null) }
    var lastNewestKey by remember { mutableStateOf<String?>(null) }
    var hasPendingNewMessages by remember { mutableStateOf(false) }

    val imagePickerLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null || isSending) return@rememberLauncherForActivityResult
            coroutineScope.launch {
                val prepared = prepareChatImageForUpload(context, uri)
                if (prepared == null) {
                    Toast.makeText(context, "图片读取失败或超出大小限制", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val result =
                    ListenTogetherManager.sendChatImage(
                        bytes = prepared.bytes,
                        fileName = prepared.fileName,
                        contentType = prepared.contentType,
                        width = prepared.width,
                        height = prepared.height,
                    )
                result
                    .onSuccess {
                        hasPendingNewMessages = false
                        if (ListenTogetherManager.chatMessages.value.isNotEmpty()) {
                            listState.animateScrollToItem(0)
                        }
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "图片发送失败", Toast.LENGTH_SHORT).show()
                    }
            }
        }

    DisposableEffect(Unit) {
        ListenTogetherManager.setChatSheetOpen(true)
        onDispose {
            ListenTogetherManager.setChatSheetOpen(false)
        }
    }

    DisposableEffect(chatSessionId, partner?.encryptUin) {
        val partnerEnc = partner?.encryptUin.orEmpty()
        if (chatSessionId.isNotBlank() || partnerEnc.isNotBlank()) {
            DirectMessageNotifier.setActiveChat(
                sessionId = chatSessionId.ifBlank { null },
                userId = partnerEnc.ifBlank { null },
            )
        }
        onDispose {
            DirectMessageNotifier.setActiveChat(null, null)
        }
    }

    // 打开弹窗浏览时同步标记已读水位，避免系统私信通知重复提醒
    LaunchedEffect(messages, chatSessionId, partner?.encryptUin) {
        val sessionKey = chatSessionId.ifBlank { partner?.encryptUin.orEmpty() }
        val latest = messages.lastOrNull()
        if (sessionKey.isNotBlank() && latest != null && !latest.id.startsWith("local_")) {
            val marker = if (latest.sequence > 0L) latest.sequence else normalizeEpochMillis(latest.timeSec)
            DirectMessageNotifier.recordKnownSessionMarker(sessionKey, marker)
        }
    }

    val reversedMessages = remember(messages) { messages.asReversed() }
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

    val shouldLoadMore by remember(hasMore, isLoadingMore, reversedMessages.size) {
        derivedStateOf {
            if (!hasMore || isLoadingMore || reversedMessages.isEmpty()) return@derivedStateOf false
            val lastVisible =
                listState.layoutInfo.visibleItemsInfo
                    .lastOrNull()
                    ?.index ?: 0
            lastVisible >= reversedMessages.size - 3
        }
    }

    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) {
            ListenTogetherManager.loadMoreChatHistory()
        }
    }

    val sendAction: () -> Unit = {
        val text = inputState.text.toString().trim()
        if (text.isNotEmpty() && !isSending) {
            coroutineScope.launch {
                val result = ListenTogetherManager.sendChatMessage(text)
                result
                    .onSuccess {
                        inputState.clearText()
                        if (reversedMessages.isNotEmpty()) {
                            listState.animateScrollToItem(0)
                        }
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "发送失败", Toast.LENGTH_SHORT).show()
                    }
            }
        }
    }

    val sheetMaxWidth =
        if (isLandscape || configuration.screenWidthDp >= 600) {
            (configuration.screenWidthDp.dp * 0.78f).coerceIn(640.dp, 860.dp)
        } else {
            BottomSheetDefaults.SheetMaxWidth
        }
    val maxBubbleWidth = if (isLandscape || configuration.screenWidthDp >= 600) 380.dp else 264.dp

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        sheetMaxWidth = sheetMaxWidth,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() },
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(if (isLandscape) 0.86f else 0.72f)
                    .navigationBarsPadding()
                    .imePadding(),
        ) {
            // 顶栏：对方头像 + 昵称 + 切换房间管理按钮
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 10.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    DualMemberAvatars(
                        selfAvatarUrl = selfProfile.effectiveAvatarUrl,
                        partnerAvatarUrl = partner?.headUrl.orEmpty(),
                        avatarSize = 32.dp,
                        placeholderBg = MaterialTheme.colorScheme.surfaceContainerHighest,
                        placeholderTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = partner?.nick?.ifBlank { "一起听" } ?: "一起听",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(
                    onClick = {
                        onDismissRequest()
                        onOpenRoomSheet()
                    },
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_headphones),
                        contentDescription = "房间信息",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            // 聊天记录列表
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                if (reversedMessages.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "发句消息打个招呼吧",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(
                            items = reversedMessages,
                            key = { idx, item -> item.id.ifBlank { "${item.sequence}_${item.timeSec}_$idx" } },
                        ) { index, msg ->
                            val isSelf = isChatMessageFromSelf(msg, partner, selfProfile)
                            val olderMsg = reversedMessages.getOrNull(index + 1)
                            val showTimeDivider =
                                olderMsg == null ||
                                    abs(normalizeEpochMillis(msg.timeSec) - normalizeEpochMillis(olderMsg.timeSec)) >= 5 * 60 * 1000L
                            val avatarUrl =
                                if (isSelf) {
                                    selfProfile.effectiveAvatarUrl
                                } else {
                                    msg.fromUser?.avatarUrl?.takeIf { it.isNotBlank() } ?: partner?.headUrl.orEmpty()
                                }
                            RoomChatBubbleItem(
                                msg = msg,
                                isFromSelf = isSelf,
                                avatarUrl = avatarUrl,
                                showTimeDivider = showTimeDivider,
                                maxBubbleWidth = maxBubbleWidth,
                                onImageClick = { candidates ->
                                    if (candidates.isNotEmpty()) {
                                        previewImageCandidates = candidates
                                    }
                                },
                            )
                        }

                        if (isLoadingMore) {
                            item(key = "loading_more") {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                }
                            }
                        }
                    }
                }

                if (hasPendingNewMessages) {
                    NewMessagesScrollPill(
                        onClick = {
                            hasPendingNewMessages = false
                            coroutineScope.launch { listState.animateScrollToItem(0) }
                        },
                        modifier =
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 10.dp),
                    )
                }
            }

            // 底部单行输入栏
            val canSend = inputState.text.isNotBlank() && !isSending
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    enabled = !isSending,
                    onClick = {
                        imagePickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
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
                                text = "说点什么…",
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
                            onKeyboardAction = { if (canSend) sendAction() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledIconButton(
                    enabled = canSend,
                    onClick = sendAction,
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        ),
                    modifier = Modifier.size(42.dp),
                ) {
                    if (isSending) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_send),
                            contentDescription = "发送",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }

    previewImageCandidates?.let { candidates ->
        FullScreenImageViewer(
            imageUrl = candidates.first(),
            candidates = candidates,
            filePrefix = "melodist_chat",
            onDismissRequest = { previewImageCandidates = null },
        )
    }
}

@Composable
private fun RoomChatBubbleItem(
    msg: PrivateMessageItem,
    isFromSelf: Boolean,
    avatarUrl: String,
    showTimeDivider: Boolean,
    maxBubbleWidth: Dp,
    onImageClick: (List<String>) -> Unit,
) {
    val isImageMsg = isImagePrivateMessage(msg)
    val md = msg.metaData
    val bodyText =
        md?.content?.takeIf { it.isNotBlank() }
            ?: msg.tips.ifBlank { "[暂不支持的消息类型]" }
    val hasDistinctTitle = !md?.title.isNullOrBlank() && md.title.trim() != bodyText.trim()
    val isRichCard = md != null && (md.picUrl.isNotBlank() || hasDistinctTitle)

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
                        .padding(top = 4.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = formatChatTime(msg.timeSec),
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
                ChatAvatar(url = avatarUrl, size = 34.dp)
                Spacer(modifier = Modifier.width(8.dp))
            }

            if (isImageMsg) {
                ChatImageBubble(
                    msg = msg,
                    maxWidth = maxBubbleWidth,
                    onClick = { onImageClick(resolveImagePreviewCandidates(msg)) },
                )
            } else {
                Surface(
                    shape = bubbleShape,
                    color = bubbleColor,
                    contentColor = bubbleContentColor,
                    modifier =
                        Modifier.widthIn(
                            min = if (isRichCard) 180.dp else 0.dp,
                            max = maxBubbleWidth,
                        ),
                ) {
                    if (isRichCard) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (md.title.isNotBlank()) {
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
                            if (md.picUrl.isNotBlank()) {
                                Spacer(modifier = Modifier.width(10.dp))
                                AsyncImage(
                                    model = md.picUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier =
                                        Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(8.dp)),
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
                ChatAvatar(url = avatarUrl, size = 34.dp)
            }
        }
    }
}

@Composable
private fun ChatAvatar(
    url: String,
    size: Dp,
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
                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size * 0.56f),
            )
        }
    }
}

private fun isChatMessageFromSelf(
    msg: PrivateMessageItem,
    partner: ListenTogetherMember?,
    selfProfile: UserProfile,
): Boolean {
    val from = msg.fromUser ?: return false
    if (selfProfile.uin.isNotBlank() && from.uin == selfProfile.uin) return true
    if (selfProfile.encryptedUin.isNotBlank() &&
        (from.encryptUin == selfProfile.encryptedUin || from.uin == selfProfile.encryptedUin)
    ) {
        return true
    }
    if (partner != null && partner.encryptUin.isNotBlank() &&
        (from.encryptUin == partner.encryptUin || from.uin == partner.encryptUin)
    ) {
        return false
    }
    return selfProfile.nick.isNotBlank() && from.nick == selfProfile.nick && from.nick != partner?.nick
}

private fun normalizeEpochMillis(rawTimestamp: Long): Long = if (rawTimestamp in 1L..9_999_999_999L) rawTimestamp * 1000L else rawTimestamp

private fun formatChatTime(timeRaw: Long): String {
    if (timeRaw <= 0L) return ""
    val millis = normalizeEpochMillis(timeRaw)
    val now = System.currentTimeMillis()
    val sameYear =
        SimpleDateFormat("yyyy", Locale.getDefault()).format(Date(millis)) ==
            SimpleDateFormat("yyyy", Locale.getDefault()).format(Date(now))
    val pattern = if (sameYear) "MM-dd HH:mm" else "yyyy-MM-dd HH:mm"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
}
