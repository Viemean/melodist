package org.melodist.mobile.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.melodist.mobile.notification.IncomingListenTogetherInvite
import org.melodist.mobile.ui.player.LocalTopSheetDragController
import org.melodist.mobile.ui.theme.AppMotion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import org.melodist.core.ui.R as CoreUiR

/**
 * 首页顶部胶囊槽位的一起听邀请胶囊条（与 AcrPillBar 同尺寸同风格）。
 * - showBriefInvite = true（卡片展开期）：MD3 耳机图标 + 「好友 邀请一起听」 + 关闭按钮
 * - showBriefInvite = false（卡片收起后）：专辑封面缩略图 + 「好友发来一起听邀请」 + 关闭按钮，点击直接加入并打开播放页
 */
@Composable
fun ListenTogetherInvitePillBar(
    invite: IncomingListenTogetherInvite,
    showBriefInvite: Boolean,
    onJoin: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier =
            modifier
                .height(44.dp)
                .clip(RoundedCornerShape(22.dp))
                .clickable(onClick = onJoin),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(start = 7.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AnimatedContent(
                targetState = showBriefInvite,
                transitionSpec = {
                    fadeIn(AppMotion.microEnterSpec()) togetherWith fadeOut(AppMotion.microExitSpec())
                },
                label = "lt_pill_content",
                modifier = Modifier.weight(1f),
            ) { isBrief ->
                if (isBrief) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(primaryColor.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_headphones),
                                contentDescription = null,
                                tint = primaryColor,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        Text(
                            text = "${invite.senderNick} 邀请一起听",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (invite.coverUrl.isNotBlank()) {
                                AsyncImage(
                                    model = invite.coverUrl,
                                    contentDescription = invite.songName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(
                                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_headphones),
                                    contentDescription = null,
                                    tint = primaryColor,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Text(
                            text = "${invite.senderNick}发来一起听邀请",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Box(
                modifier =
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.8f))
                        .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                    contentDescription = "关闭",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * 首页顶部胶囊下方展开的一起听邀请卡片（与 AcrResultCard 一致接入 LocalTopSheetDragController）。
 * 下滑直接跟手拉出全屏播放界面并在后台自动加入一起听；左右滑出收起至顶部胶囊。
 */
@Composable
fun ListenTogetherInviteBanner(
    invite: IncomingListenTogetherInvite,
    onJoin: () -> Unit,
    onPrepareJoin: () -> Unit,
    onCompleteDragJoin: () -> Unit,
    onDismiss: () -> Unit,
    onInteractionChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val topSheetDragController = LocalTopSheetDragController.current
    val velocityTracker = remember { VelocityTracker() }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val cardOffsetX = remember(invite.id) { Animatable(0f) }
    var isHorizontalDrag by remember(invite.id) { mutableStateOf<Boolean?>(null) }
    var totalDragX by remember(invite.id) { mutableFloatStateOf(0f) }
    var totalDragY by remember(invite.id) { mutableFloatStateOf(0f) }

    LaunchedEffect(invite.id) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        shadowElevation = 4.dp,
        modifier =
            modifier
                .fillMaxWidth()
                .offset { IntOffset(cardOffsetX.value.roundToInt(), 0) }
                .graphicsLayer {
                    val progress = (abs(cardOffsetX.value) / with(density) { 160.dp.toPx() }).coerceIn(0f, 1f)
                    alpha = 1f - progress * 0.5f
                }.pointerInput(invite.id) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val isPressed = event.changes.any { it.pressed }
                            onInteractionChange(isPressed)
                        }
                    }
                }.pointerInput(invite.id) {
                    detectDragGestures(
                        onDragStart = {
                            isHorizontalDrag = null
                            totalDragX = 0f
                            totalDragY = 0f
                            onInteractionChange(true)
                            velocityTracker.resetTracking()
                        },
                        onDrag = { change, dragAmount ->
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            totalDragX += dragAmount.x
                            totalDragY += dragAmount.y

                            if (isHorizontalDrag == null) {
                                val absX = abs(totalDragX)
                                val absY = abs(totalDragY)
                                val lockThreshold = with(density) { 6.dp.toPx() }
                                if (absX > lockThreshold || absY > lockThreshold) {
                                    if (absX > absY) {
                                        isHorizontalDrag = true
                                    } else {
                                        isHorizontalDrag = false
                                        if (totalDragY > 0f) {
                                            onPrepareJoin()
                                            topSheetDragController?.onDragStart?.invoke()
                                        }
                                    }
                                }
                            }

                            when (isHorizontalDrag) {
                                true -> {
                                    scope.launch {
                                        cardOffsetX.snapTo(cardOffsetX.value + dragAmount.x)
                                    }
                                }

                                false -> {
                                    if (totalDragY >= 0f) {
                                        topSheetDragController?.onDrag?.invoke(dragAmount.y)
                                    }
                                }

                                null -> {}
                            }
                        },
                        onDragEnd = {
                            onInteractionChange(false)
                            val velocity = velocityTracker.calculateVelocity()
                            val velocityX = velocity.x
                            val velocityY = velocity.y
                            val dismissThresholdX = with(density) { 48.dp.toPx() }

                            when (isHorizontalDrag) {
                                true -> {
                                    val shouldDismiss = abs(cardOffsetX.value) > dismissThresholdX || abs(velocityX) > 450f
                                    if (shouldDismiss) {
                                        scope.launch {
                                            val dir =
                                                if (cardOffsetX.value != 0f) {
                                                    sign(cardOffsetX.value)
                                                } else {
                                                    sign(velocityX).coerceAtLeast(1f)
                                                }
                                            val targetX = cardOffsetX.value + dir * with(density) { 260.dp.toPx() }
                                            cardOffsetX.animateTo(targetX, tween(160, easing = FastOutSlowInEasing))
                                            onDismiss()
                                            cardOffsetX.snapTo(0f)
                                        }
                                    } else {
                                        scope.launch {
                                            cardOffsetX.animateTo(0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
                                        }
                                    }
                                }

                                false -> {
                                    if (totalDragY > 0f) {
                                        topSheetDragController?.onDragEnd?.invoke(velocityY, onCompleteDragJoin)
                                    } else {
                                        topSheetDragController?.onDragCancel?.invoke(onDismiss)
                                    }
                                }

                                null -> {
                                    if (abs(velocityX) > 450f) {
                                        onDismiss()
                                    }
                                }
                            }
                        },
                        onDragCancel = {
                            onInteractionChange(false)
                            scope.launch {
                                cardOffsetX.snapTo(0f)
                            }
                            topSheetDragController?.onDragCancel?.invoke(onDismiss)
                        },
                    )
                }.clip(RoundedCornerShape(16.dp)),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            colors =
                                listOf(
                                    primaryContainer.copy(alpha = 0.35f),
                                    Color.Transparent,
                                ),
                        ),
                    ).padding(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (invite.coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = invite.coverUrl,
                            contentDescription = invite.songName,
                            contentScale = ContentScale.Crop,
                            modifier =
                                Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                        )
                    } else {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_music_note),
                            contentDescription = null,
                            tint = primaryColor,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            color = primaryColor.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(4.dp),
                        ) {
                            Text(
                                text = "一起听",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = primaryColor,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                fontSize = 11.sp,
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "下滑打开",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            fontSize = 11.sp,
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = invite.songName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = invite.senderNick,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                FilledTonalIconButton(
                    onClick = onJoin,
                    modifier = Modifier.size(42.dp),
                    colors =
                        IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_play_arrow),
                        contentDescription = "加入一起听",
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}
