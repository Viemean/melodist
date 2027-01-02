package org.melodist.mobile.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import org.melodist.api.PRIVATE_MSG_TYPE_IMAGE
import org.melodist.api.UserSession
import org.melodist.model.ListenTogetherRoomInfo
import org.melodist.playback.ListenTogetherManager
import org.melodist.core.ui.R as CoreUiR

/**
 * 播放页顶部极简一起听状态与新消息预览胶囊。
 *
 * - 1 人等待态：显示“等待加入”，点击打开房间管理弹窗。
 * - 2 人同步态：并排显示本人与对方头像及对方昵称，收到对方新消息时切出 5 秒正文预览并保留未读圆点；
 *   单击打开聊天弹窗，长按打开房间管理弹窗。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListenTogetherPreviewPill(
    room: ListenTogetherRoomInfo,
    contentPrimary: Color,
    contentSecondary: Color,
    accentColor: Color,
    onOpenChatSheet: () -> Unit,
    onOpenRoomSheet: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    maxWidth: Dp = 260.dp,
) {
    val partner by ListenTogetherManager.chatPartner.collectAsState()
    val unreadCount by ListenTogetherManager.chatUnreadCount.collectAsState()
    val latestPartnerMessage by ListenTogetherManager.latestPartnerMessage.collectAsState()
    val isMatchingStranger by ListenTogetherManager.isMatchingStranger.collectAsState()
    val selfProfile by UserSession.profileFlow.collectAsState()

    var previewText by remember(room.showId) { mutableStateOf<String?>(null) }
    val latestMsgKey =
        remember(latestPartnerMessage) {
            latestPartnerMessage?.let { msg ->
                msg.id.ifBlank { "${msg.sequence}_${msg.timeSec}" }
            }
        }

    LaunchedEffect(latestMsgKey) {
        val msg = latestPartnerMessage
        if (msg == null) {
            previewText = null
            return@LaunchedEffect
        }
        val text =
            if (msg.msgType == PRIVATE_MSG_TYPE_IMAGE) {
                "[图片]"
            } else {
                msg.metaData?.content?.takeIf { it.isNotBlank() }
                    ?: msg.tips.takeIf { it.isNotBlank() }
                    ?: return@LaunchedEffect
            }
        previewText = text
        delay(5000L)
        previewText = null
        ListenTogetherManager.consumeLatestPartnerMessage()
    }

    val isPartnerJoined = room.usersCount >= 2 && partner != null
    val pillHeight = if (compact) 28.dp else 32.dp
    val avatarSize = if (compact) 18.dp else 20.dp
    val labelText =
        when {
            !isPartnerJoined -> if (isMatchingStranger) "匹配中" else "等待加入"
            !previewText.isNullOrBlank() -> previewText!!
            else -> partner?.nick?.ifBlank { "一起听" } ?: "一起听"
        }

    Surface(
        color = contentPrimary.copy(alpha = 0.11f),
        shape = CircleShape,
        modifier =
            modifier
                .height(pillHeight)
                .widthIn(max = maxWidth)
                .clip(CircleShape)
                .combinedClickable(
                    onClick = {
                        if (isPartnerJoined) {
                            onOpenChatSheet()
                        } else {
                            onOpenRoomSheet()
                        }
                    },
                    onLongClick = onOpenRoomSheet,
                ),
    ) {
        Row(
            modifier =
                Modifier
                    .animateContentSize()
                    .padding(start = if (compact) 7.dp else 8.dp, end = if (compact) 10.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 7.dp),
        ) {
            if (isPartnerJoined) {
                Box {
                    DualMemberAvatars(
                        selfAvatarUrl = selfProfile.effectiveAvatarUrl,
                        partnerAvatarUrl = partner?.headUrl.orEmpty(),
                        avatarSize = avatarSize,
                        placeholderBg = contentPrimary.copy(alpha = 0.16f),
                        placeholderTint = contentSecondary,
                    )
                    if (unreadCount > 0) {
                        Box(
                            modifier =
                                Modifier
                                    .size(7.dp)
                                    .align(Alignment.TopEnd)
                                    .clip(CircleShape)
                                    .background(accentColor),
                        )
                    }
                }
            } else if (isMatchingStranger) {
                CircularProgressIndicator(
                    modifier = Modifier.size(if (compact) 12.dp else 13.dp),
                    strokeWidth = 1.6.dp,
                    color = accentColor,
                )
            } else {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_headphones),
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(if (compact) 15.dp else 16.dp),
                )
            }

            AnimatedContent(
                targetState = labelText,
                transitionSpec = {
                    (fadeIn() + slideInVertically { it / 2 })
                        .togetherWith(fadeOut() + slideOutVertically { -it / 2 })
                },
                label = "ListenTogetherPillText",
            ) { text ->
                Text(
                    text = text,
                    style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                    fontWeight = if (!previewText.isNullOrBlank()) FontWeight.Medium else FontWeight.Normal,
                    color = if (!previewText.isNullOrBlank()) contentPrimary else contentPrimary.copy(alpha = 0.88f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun DualMemberAvatars(
    selfAvatarUrl: String,
    partnerAvatarUrl: String,
    avatarSize: Dp,
    placeholderBg: Color,
    placeholderTint: Color,
    modifier: Modifier = Modifier,
) {
    val step = avatarSize * 0.72f
    val totalWidth = avatarSize + step
    Box(
        modifier = modifier.width(totalWidth).height(avatarSize),
        contentAlignment = Alignment.CenterStart,
    ) {
        SingleSmallAvatar(
            url = selfAvatarUrl,
            size = avatarSize,
            placeholderBg = placeholderBg,
            placeholderTint = placeholderTint,
        )
        SingleSmallAvatar(
            url = partnerAvatarUrl,
            size = avatarSize,
            placeholderBg = placeholderBg,
            placeholderTint = placeholderTint,
            modifier = Modifier.offset(x = step),
        )
    }
}

@Composable
private fun SingleSmallAvatar(
    url: String,
    size: Dp,
    placeholderBg: Color,
    placeholderTint: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .size(size)
                .clip(CircleShape)
                .background(placeholderBg),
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
                tint = placeholderTint,
                modifier = Modifier.size(size * 0.62f),
            )
        }
    }
}
