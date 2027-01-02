package org.melodist.mobile.ui.settings

import android.widget.Toast
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.PlaybackCredentialsManager
import org.melodist.api.UserSession
import org.melodist.api.getAllArtistMedals
import org.melodist.api.getArtistMedalInfoByMedalId
import org.melodist.api.receiveArtistMedal
import org.melodist.data.AppSettingsManager
import org.melodist.data.MessageCenterCacheManager
import org.melodist.mobile.ui.artist.ArtistMedalBottomSheet
import org.melodist.mobile.ui.navigation.QqMusicLinkCallbacks
import org.melodist.mobile.ui.settings.sections.SettingsAboutSection
import org.melodist.mobile.ui.settings.sections.SettingsAccountCard
import org.melodist.mobile.ui.settings.sections.SettingsAppearanceSection
import org.melodist.mobile.ui.settings.sections.SettingsCredentialsDialogs
import org.melodist.mobile.ui.settings.sections.SettingsMcpSection
import org.melodist.mobile.ui.settings.sections.SettingsPlaybackSection
import org.melodist.mobile.ui.settings.sections.SettingsScrobbleSection
import org.melodist.mobile.ui.settings.sections.SettingsStorageSection
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.model.ArtistMedalInfo
import org.melodist.model.ArtistMedalSummary
import org.melodist.core.ui.R as CoreUiR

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
    val isMessageCenterBackDragging by remember {
        derivedStateOf { messageCenterBackAnimatable.value > 0f && messageCenterBackAnimatable.value < 1f }
    }
    val messageCenterState by MessageCenterCacheManager.stateFlow.collectAsState()
    val unreadMessageCount = messageCenterState.unreadCount
    val apiService = remember { MusicApiService.shared }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showMedalSheet by remember { mutableStateOf(false) }
    var showingAllMedals by remember { mutableStateOf(true) }
    var medalInfo by remember { mutableStateOf<ArtistMedalInfo?>(null) }
    var isLoadingMedal by remember { mutableStateOf(false) }
    var isClaimingMedal by remember { mutableStateOf(false) }
    var allMedals by remember { mutableStateOf<List<ArtistMedalSummary>>(emptyList()) }
    var isLoadingAllMedals by remember { mutableStateOf(false) }

    fun loadAllMedals() {
        showingAllMedals = true
        if (!isLoadingAllMedals) {
            isLoadingAllMedals = allMedals.isEmpty()
            scope.launch {
                val latest = withContext(Dispatchers.IO) { apiService.getAllArtistMedals() }
                if (latest.isNotEmpty() || allMedals.isEmpty()) {
                    allMedals = latest
                }
                isLoadingAllMedals = false
            }
        }
    }

    fun openAllMedalsSheet() {
        if (!isLoggedIn) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        showMedalSheet = true
        loadAllMedals()
    }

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
                val dragRatio = FastOutSlowInEasing.transform(backEvent.progress) * 0.60f
                messageCenterBackAnimatable.snapTo(dragRatio)
            }
            isMessageCenterPredictiveBackCommit = true
            messageCenterBackAnimatable.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            onShowMessageCenterChange(false)
        } catch (_: CancellationException) {
            isMessageCenterPredictiveBackCommit = false
            withContext(NonCancellable) {
                messageCenterBackAnimatable.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Surface(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val progress = messageCenterBackAnimatable.value
                        if (showMessageCenter && progress > 0f) {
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
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_arrow_back),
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
                                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_notifications),
                                title = "消息中心",
                                subtitle = messageSubtitle,
                                onClick = { onShowMessageCenterChange(true) },
                            )
                            SettingsClickableRow(
                                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_workspace_premium),
                                title = "乐迷勋章",
                                subtitle = if (isLoggedIn) null else "未登录",
                                onClick = ::openAllMedalsSheet,
                            )
                            SettingsSwitchRow(
                                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_notifications_active),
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

                    // 听歌记录与 ListenBrainz 同步
                    item {
                        SettingsScrobbleSection()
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

        if (showMedalSheet) {
            ArtistMedalBottomSheet(
                artistName = medalInfo?.name.orEmpty(),
                medalInfo = medalInfo,
                isLoading = isLoadingMedal,
                isClaiming = isClaimingMedal,
                showingAllMedals = showingAllMedals,
                allMedals = allMedals,
                isLoadingAllMedals = isLoadingAllMedals,
                onClaimMedal = { targetMedalId ->
                    if (!isClaimingMedal) {
                        isClaimingMedal = true
                        scope.launch {
                            val success = withContext(Dispatchers.IO) { apiService.receiveArtistMedal(targetMedalId) }
                            if (success) {
                                Toast.makeText(context, "领取成功", Toast.LENGTH_SHORT).show()
                                medalInfo = withContext(Dispatchers.IO) { apiService.getArtistMedalInfoByMedalId(targetMedalId) }
                            } else {
                                Toast.makeText(context, "领取失败，请稍后重试", Toast.LENGTH_SHORT).show()
                            }
                            isClaimingMedal = false
                        }
                    }
                },
                onOpenAllMedals = ::loadAllMedals,
                onBackToDetail = null,
                onSelectMedal = { summary ->
                    if (!isLoadingMedal) {
                        isLoadingMedal = true
                        scope.launch {
                            val info = withContext(Dispatchers.IO) { apiService.getArtistMedalInfoByMedalId(summary.medalId) }
                            if (info != null) {
                                medalInfo = info
                                showingAllMedals = false
                            } else {
                                Toast.makeText(context, "获取勋章详情失败", Toast.LENGTH_SHORT).show()
                            }
                            isLoadingMedal = false
                        }
                    }
                },
                onDismissRequest = {
                    showMedalSheet = false
                    showingAllMedals = true
                },
            )
        }

        if (showMessageCenter && isMessageCenterBackDragging) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = 0.22f * (1f - messageCenterBackAnimatable.value)
                        }.background(Color.Black),
            )
        }

        AnimatedVisibility(
            visible = showMessageCenter,
            enter =
                slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = AppMotion.pageSlideSpec(),
                ),
            exit =
                if (isMessageCenterPredictiveBackCommit) {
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
                        val progress = messageCenterBackAnimatable.value
                        if (progress > 0f) {
                            translationX = size.width * progress
                            val cornerFactor = (progress / 0.60f).coerceIn(0f, 1f)
                            shape = RoundedCornerShape((cornerFactor * 24).dp)
                            clip = true
                            shadowElevation = (cornerFactor * 16).dp.toPx()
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
}
