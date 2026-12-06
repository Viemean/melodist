package org.melodist.mobile.ui.settings

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.melodist.api.MusicApiService
import org.melodist.api.PlaybackCredentialsManager
import org.melodist.api.UserSession
import org.melodist.data.AppSettingsManager
import org.melodist.data.MessageCenterCacheManager
import org.melodist.mobile.ui.navigation.QqMusicLinkCallbacks
import org.melodist.mobile.ui.settings.sections.SettingsAboutSection
import org.melodist.mobile.ui.settings.sections.SettingsAccountCard
import org.melodist.mobile.ui.settings.sections.SettingsAppearanceSection
import org.melodist.mobile.ui.settings.sections.SettingsCredentialsDialogs
import org.melodist.mobile.ui.settings.sections.SettingsMcpSection
import org.melodist.mobile.ui.settings.sections.SettingsPlaybackSection
import org.melodist.mobile.ui.settings.sections.SettingsStorageSection

@Composable
fun SettingsMobileScreen(
    onBack: () -> Unit,
    onOpenLogin: () -> Unit,
    showMessageCenter: Boolean = false,
    onShowMessageCenterChange: (Boolean) -> Unit = {},
    isBackHandlerEnabled: Boolean = true,
    linkCallbacks: QqMusicLinkCallbacks = QqMusicLinkCallbacks(),
    modifier: Modifier = Modifier,
) {
    val settings by AppSettingsManager.settings.collectAsState()
    val cacheUsage by AppSettingsManager.cacheUsage.collectAsState()
    val userProfile by UserSession.profileFlow.collectAsState()
    val isLoggedIn = UserSession.isLoggedIn
    val playbackCreds by PlaybackCredentialsManager.credentialsFlow.collectAsState()

    var showPlaybackCredsDialog by remember { mutableStateOf(false) }
    val messageCenterBackAnimatable = remember { Animatable(0f) }
    var isMessageCenterPredictiveBackCommit by remember { mutableStateOf(false) }
    val messageCenterState by MessageCenterCacheManager.stateFlow.collectAsState()
    val unreadMessageCount = messageCenterState.unreadCount
    val apiService = remember { MusicApiService() }

    LaunchedEffect(isLoggedIn, showMessageCenter) {
        if (isLoggedIn && !showMessageCenter) {
            MessageCenterCacheManager.refreshSessions(apiService)
        }
    }

    LaunchedEffect(showMessageCenter) {
        if (!showMessageCenter && isMessageCenterPredictiveBackCommit) {
            isMessageCenterPredictiveBackCommit = false
            messageCenterBackAnimatable.snapTo(0f)
        }
    }

    PredictiveBackHandler(enabled = showMessageCenter && isBackHandlerEnabled) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                val dragRatio = FastOutSlowInEasing.transform(backEvent.progress) * 0.42f
                messageCenterBackAnimatable.snapTo(dragRatio)
            }
            isMessageCenterPredictiveBackCommit = true
            messageCenterBackAnimatable.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
            onShowMessageCenterChange(false)
        } catch (_: CancellationException) {
            isMessageCenterPredictiveBackCommit = false
            messageCenterBackAnimatable.animateTo(0f, spring(dampingRatio = Spring.DampingRatioLowBouncy))
        }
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
                    .statusBarsPadding(),
        ) {
            // 顶部导航栏
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "设置",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            // 设置列表流
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 账号资料卡片
                item {
                    SettingsAccountCard(
                        userProfile = userProfile,
                        isLoggedIn = isLoggedIn,
                        onOpenLogin = onOpenLogin,
                    )
                }

                // 消息中心入口
                item {
                    val messageSubtitle =
                        when {
                            !isLoggedIn -> "未登录"
                            unreadMessageCount > 0 -> "$unreadMessageCount 条未读消息"
                            else -> null
                        }
                    SettingsGroupCard {
                        SettingsClickableRow(
                            icon = Icons.Rounded.Notifications,
                            title = "消息中心",
                            subtitle = messageSubtitle,
                            onClick = { onShowMessageCenterChange(true) },
                        )
                        SettingsSwitchRow(
                            icon = Icons.Rounded.NotificationsActive,
                            title = "后台通知",
                            subtitle = "关闭后后台不再拉取通知",
                            checked = settings.enableBackgroundMessageNotification,
                            onCheckedChange = {
                                AppSettingsManager.setEnableBackgroundMessageNotification(it)
                            },
                        )
                    }
                }

                // 外观与主题
                item {
                    SettingsAppearanceSection(settings = settings)
                }

                // 播放、音质与歌词显示
                item {
                    SettingsPlaybackSection(settings = settings)
                }

                // 下载与存储缓存
                item {
                    SettingsStorageSection(
                        settings = settings,
                        cacheUsage = cacheUsage,
                    )
                }

                // 局域网 AI 联动 (MCP 服务)
                item {
                    SettingsMcpSection(settings = settings)
                }

                // 关于应用
                item {
                    SettingsAboutSection(
                        playbackCreds = playbackCreds,
                        onTriggerCredsDialog = { showPlaybackCredsDialog = true },
                    )
                }
            }
        }
    }

    // 凭证管理系列弹窗
    SettingsCredentialsDialogs(
        showPlaybackCredsDialog = showPlaybackCredsDialog,
        onDismissCredsDialog = { showPlaybackCredsDialog = false },
        userProfile = userProfile,
        playbackCreds = playbackCreds,
        isLoggedIn = isLoggedIn,
    )

    AnimatedVisibility(
        visible = showMessageCenter,
        enter = slideInHorizontally(initialOffsetX = { it }),
        exit =
            if (isMessageCenterPredictiveBackCommit) {
                ExitTransition.None
            } else {
                slideOutHorizontally(targetOffsetX = { it })
            },
        modifier =
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val progress = messageCenterBackAnimatable.value
                    if (progress > 0f) {
                        translationX = size.width * progress
                    }
                },
    ) {
        MessageCenterScreen(
            onBack = { onShowMessageCenterChange(false) },
            isBackHandlerEnabled = isBackHandlerEnabled,
            linkCallbacks = linkCallbacks,
        )
    }
}
