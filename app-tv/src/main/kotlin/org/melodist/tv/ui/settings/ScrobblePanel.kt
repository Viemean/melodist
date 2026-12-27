package org.melodist.tv.ui.settings

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.connect.util.QrCodeUtils
import org.melodist.data.scrobble.ScrobbleManager
import org.melodist.data.scrobble.ScrobbleUiState
import org.melodist.tv.ui.components.Button
import org.melodist.tv.ui.theme.LocalMonetSurface
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import org.melodist.tv.ui.theme.toMonetContainer

private enum class TvScrobbleTab {
    LISTENBRAINZ,
    LASTFM,
}

private const val LASTFM_AUTH_POLL_INTERVAL_MS = 3_000L
private const val LASTFM_AUTH_MAX_POLL_ATTEMPTS = 60

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ScrobblePanel(menuRequester: FocusRequester) {
    val scrobbleState by ScrobbleManager.state.collectAsState()
    val scrollState = rememberScrollState()
    val surfaceColor = LocalMonetSurface.current
    var selectedTab by remember { mutableStateOf(TvScrobbleTab.LISTENBRAINZ) }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SettingPanelHeader(
            title = "听歌记录同步",
            description = "支持上报 QQ 听歌状态，并可同时启用 ListenBrainz 与 Last.fm",
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(MelodistShapes.CardCorner)
                    .background(surfaceColor.toMonetContainer(0.08f))
                    .border(
                        BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                        MelodistShapes.CardCorner,
                    ).padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "上报听歌状态",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                Text(
                    text = "仅QQ登录，需要在线状态为听歌中",
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
            ScrobbleTvActionButton(
                label = if (scrobbleState.qqListeningStatusEnabled) "已开启" else "已关闭",
                modifier = Modifier.focusProperties { left = menuRequester },
                onClick = {
                    ScrobbleManager.setQqListeningStatusEnabled(!scrobbleState.qqListeningStatusEnabled)
                },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScrobbleTvTabButton(
                label =
                    if (scrobbleState.listenBrainzEnabled) {
                        "ListenBrainz · 已启用"
                    } else {
                        "ListenBrainz"
                    },
                selected = selectedTab == TvScrobbleTab.LISTENBRAINZ,
                modifier = Modifier.focusProperties { left = menuRequester },
                onClick = { selectedTab = TvScrobbleTab.LISTENBRAINZ },
            )
            ScrobbleTvTabButton(
                label =
                    if (scrobbleState.lastFmEnabled) {
                        "Last.fm · 已启用"
                    } else {
                        "Last.fm"
                    },
                selected = selectedTab == TvScrobbleTab.LASTFM,
                onClick = { selectedTab = TvScrobbleTab.LASTFM },
            )
        }

        when (selectedTab) {
            TvScrobbleTab.LISTENBRAINZ -> {
                ListenBrainzTvSection(
                    scrobbleState = scrobbleState,
                    menuRequester = menuRequester,
                )
            }

            TvScrobbleTab.LASTFM -> {
                LastFmTvSection(
                    scrobbleState = scrobbleState,
                    menuRequester = menuRequester,
                )
            }
        }
    }
}

@Composable
private fun ListenBrainzTvSection(
    scrobbleState: ScrobbleUiState,
    menuRequester: FocusRequester,
) {
    val scope = rememberCoroutineScope()
    val surfaceColor = LocalMonetSurface.current

    val tokenFieldState = rememberTextFieldState()
    var isValidating by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf("") }

    LaunchedEffect(tokenFieldState.text) {
        if (tokenFieldState.text.isNotEmpty()) {
            feedbackMessage = ""
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(MelodistShapes.CardCorner)
                    .background(surfaceColor.toMonetContainer(0.08f))
                    .border(
                        BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                        MelodistShapes.CardCorner,
                    ).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val statusText =
                when {
                    scrobbleState.listenBrainzTokenConfigured && scrobbleState.listenBrainzUserName.isNotBlank() -> {
                        if (scrobbleState.listenBrainzEnabled) {
                            "已启用 · 账号：${scrobbleState.listenBrainzUserName}"
                        } else {
                            "已暂停 · 账号：${scrobbleState.listenBrainzUserName}"
                        }
                    }

                    scrobbleState.listenBrainzTokenConfigured -> {
                        if (scrobbleState.listenBrainzEnabled) "已启用" else "已暂停"
                    }

                    else -> {
                        "未配置 ListenBrainz Token"
                    }
                }

            Text(
                text = "ListenBrainz 状态",
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.7f),
            )
            Text(
                text = statusText,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (scrobbleState.listenBrainzEnabled) MelodistColors.AccentGreen else Color.White,
            )
            if (scrobbleState.pendingQueueCount > 0 || scrobbleState.lastSyncError != null) {
                val detail =
                    buildString {
                        append("离线待补传：${scrobbleState.pendingQueueCount} 条")
                        scrobbleState.lastSyncError?.let { err ->
                            append(" · ")
                            append(err)
                        }
                    }
                Text(
                    text = detail,
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.8f),
                )
            }
        }

        ScrobbleTvTextField(
            label = "ListenBrainz User Token",
            placeholder = "请输入 listenbrainz.org 个人设置页的 User Token",
            state = tokenFieldState,
            menuRequester = menuRequester,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScrobbleTvActionButton(
                label = if (isValidating) "验证中..." else "验证并保存",
                modifier = Modifier.focusProperties { left = menuRequester },
                enabled = !isValidating && tokenFieldState.text.isNotBlank(),
                onClick = {
                    val tokenInput = tokenFieldState.text.toString()
                    isValidating = true
                    feedbackMessage = ""
                    scope.launch {
                        val res = ScrobbleManager.saveAndValidateListenBrainzToken(tokenInput)
                        isValidating = false
                        if (res.valid) {
                            tokenFieldState.clearText()
                            feedbackMessage =
                                if (res.userName.isNotBlank()) {
                                    "验证成功，已绑定：${res.userName}"
                                } else {
                                    "Token 验证并保存成功"
                                }
                        } else {
                            feedbackMessage = "验证失败：${res.message}"
                        }
                    }
                },
            )

            if (scrobbleState.listenBrainzTokenConfigured) {
                ScrobbleTvActionButton(
                    label = if (scrobbleState.listenBrainzEnabled) "暂停同步" else "恢复同步",
                    onClick = {
                        val next = !scrobbleState.listenBrainzEnabled
                        ScrobbleManager.setListenBrainzEnabled(next)
                        feedbackMessage = if (next) "已恢复 ListenBrainz 同步" else "已暂停 ListenBrainz 同步"
                    },
                )

                if (scrobbleState.pendingQueueCount > 0) {
                    ScrobbleTvActionButton(
                        label = if (scrobbleState.isSyncing) "同步中..." else "立即补传",
                        enabled = !scrobbleState.isSyncing,
                        onClick = {
                            ScrobbleManager.flushListenBrainzQueue()
                            feedbackMessage = "已触发离线队列同步"
                        },
                    )
                }

                ScrobbleTvActionButton(
                    label = "解绑 Token",
                    onClick = {
                        ScrobbleManager.clearListenBrainzCredentials()
                        feedbackMessage = "已解绑 ListenBrainz"
                    },
                )
            }
        }

        if (feedbackMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = feedbackMessage,
                fontSize = 14.sp,
                color = MelodistColors.AccentGreen,
            )
        }
    }
}

@Composable
private fun LastFmTvSection(
    scrobbleState: ScrobbleUiState,
    menuRequester: FocusRequester,
) {
    val scope = rememberCoroutineScope()
    val surfaceColor = LocalMonetSurface.current

    val apiKeyState = rememberTextFieldState(initialText = ScrobbleManager.getSavedLastFmApiKey())
    val apiSecretState = rememberTextFieldState(initialText = ScrobbleManager.getSavedLastFmApiSecret())

    var pendingToken by remember { mutableStateOf<String?>(null) }
    var pendingAuthKey by remember { mutableStateOf("") }
    var pendingAuthSecret by remember { mutableStateOf("") }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf("") }

    LaunchedEffect(pendingToken, pendingAuthKey, pendingAuthSecret) {
        val token = pendingToken ?: return@LaunchedEffect
        val key = pendingAuthKey
        val secret = pendingAuthSecret
        repeat(LASTFM_AUTH_MAX_POLL_ATTEMPTS) {
            delay(LASTFM_AUTH_POLL_INTERVAL_MS)
            val res = ScrobbleManager.completeLastFmAuth(key, secret, token)
            if (res.success) {
                pendingToken = null
                qrBitmap = null
                feedbackMessage =
                    if (res.userName.isNotBlank()) {
                        "授权成功，已绑定 Last.fm：${res.userName}"
                    } else {
                        "Last.fm 授权绑定成功"
                    }
                return@LaunchedEffect
            }
            if (!res.pendingAuth && res.errorCode != 0) {
                pendingToken = null
                qrBitmap = null
                feedbackMessage = "授权失败：${res.message}"
                return@LaunchedEffect
            }
        }
        pendingToken = null
        qrBitmap = null
        feedbackMessage = "授权等待超时，请重新生成二维码"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(MelodistShapes.CardCorner)
                    .background(surfaceColor.toMonetContainer(0.08f))
                    .border(
                        BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                        MelodistShapes.CardCorner,
                    ).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val statusText =
                when {
                    scrobbleState.lastFmConfigured && scrobbleState.lastFmUserName.isNotBlank() -> {
                        if (scrobbleState.lastFmEnabled) {
                            "已启用 · 账号：${scrobbleState.lastFmUserName}"
                        } else {
                            "已暂停 · 账号：${scrobbleState.lastFmUserName}"
                        }
                    }

                    scrobbleState.lastFmConfigured -> {
                        if (scrobbleState.lastFmEnabled) "已启用" else "已暂停"
                    }

                    else -> {
                        "未配置 Last.fm"
                    }
                }

            Text(
                text = "Last.fm 状态",
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.7f),
            )
            Text(
                text = statusText,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (scrobbleState.lastFmEnabled) MelodistColors.AccentGreen else Color.White,
            )
            Text(
                text = "请填写你自己的 API Key 与 Shared Secret。新建 Key 需 Last.fm Pro，已有 Key 可免费上报。",
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.65f),
            )
            if (scrobbleState.lastFmPendingQueueCount > 0 || scrobbleState.lastFmSyncError != null) {
                val detail =
                    buildString {
                        append("离线待补传：${scrobbleState.lastFmPendingQueueCount} 条")
                        scrobbleState.lastFmSyncError?.let { err ->
                            append(" · ")
                            append(err)
                        }
                    }
                Text(
                    text = detail,
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.8f),
                )
            }
        }

        ScrobbleTvTextField(
            label = "Last.fm API Key",
            placeholder = "请输入 Last.fm API Key",
            state = apiKeyState,
            menuRequester = menuRequester,
        )

        ScrobbleTvTextField(
            label = "Last.fm Shared Secret",
            placeholder = "请输入 Last.fm Shared Secret",
            state = apiSecretState,
            menuRequester = menuRequester,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScrobbleTvActionButton(
                label = if (isWorking) "生成中..." else "生成授权二维码",
                modifier = Modifier.focusProperties { left = menuRequester },
                enabled = !isWorking && apiKeyState.text.isNotBlank() && apiSecretState.text.isNotBlank(),
                onClick = {
                    val key = apiKeyState.text.toString().trim()
                    val secret = apiSecretState.text.toString().trim()
                    isWorking = true
                    feedbackMessage = ""
                    scope.launch {
                        val res = ScrobbleManager.requestLastFmAuthToken(key, secret)
                        if (res.success) {
                            val bmp =
                                withContext(Dispatchers.Default) {
                                    QrCodeUtils.generateQrBitmap(res.authorizeUrl, sizePx = 360)
                                }
                            pendingAuthKey = key
                            pendingAuthSecret = secret
                            pendingToken = res.token
                            qrBitmap = bmp
                            feedbackMessage = "请用手机扫描下方二维码并在 Last.fm 页面确认授权，TV 端将自动完成绑定"
                        } else {
                            pendingToken = null
                            qrBitmap = null
                            feedbackMessage = "生成授权二维码失败：${res.message}"
                        }
                        isWorking = false
                    }
                },
            )

            if (pendingToken != null) {
                ScrobbleTvActionButton(
                    label = "取消扫码",
                    onClick = {
                        pendingToken = null
                        qrBitmap = null
                        feedbackMessage = "已取消授权"
                    },
                )
            }

            if (scrobbleState.lastFmConfigured) {
                ScrobbleTvActionButton(
                    label = if (scrobbleState.lastFmEnabled) "暂停同步" else "恢复同步",
                    onClick = {
                        val next = !scrobbleState.lastFmEnabled
                        ScrobbleManager.setLastFmEnabled(next)
                        feedbackMessage = if (next) "已恢复 Last.fm 同步" else "已暂停 Last.fm 同步"
                    },
                )

                if (scrobbleState.lastFmPendingQueueCount > 0) {
                    ScrobbleTvActionButton(
                        label = if (scrobbleState.isLastFmSyncing) "同步中..." else "立即补传",
                        enabled = !scrobbleState.isLastFmSyncing,
                        onClick = {
                            ScrobbleManager.flushLastFmPendingQueue()
                            feedbackMessage = "已触发 Last.fm 离线队列同步"
                        },
                    )
                }

                ScrobbleTvActionButton(
                    label = "解绑账号",
                    onClick = {
                        pendingToken = null
                        qrBitmap = null
                        ScrobbleManager.clearLastFmCredentials()
                        apiKeyState.clearText()
                        apiSecretState.clearText()
                        feedbackMessage = "已解绑 Last.fm"
                    },
                )
            }
        }

        val currentQr = qrBitmap
        if (pendingToken != null && currentQr != null) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(MelodistShapes.CardCorner)
                        .background(surfaceColor.toMonetContainer(0.08f))
                        .border(
                            BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                            MelodistShapes.CardCorner,
                        ).padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(180.dp)
                            .clip(MelodistShapes.ButtonCorner)
                            .background(Color.White)
                            .padding(8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = currentQr.asImageBitmap(),
                        contentDescription = "Last.fm 授权二维码",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "手机扫码完成 Last.fm 授权",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Text(
                        text = "使用手机浏览器或微信扫码打开 Last.fm 授权页并点击允许访问，TV 端每 3 秒自动检测并完成绑定。",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            }
        }

        if (feedbackMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = feedbackMessage,
                fontSize = 14.sp,
                color = MelodistColors.AccentGreen,
            )
        }
    }
}

@Composable
private fun ScrobbleTvTextField(
    label: String,
    placeholder: String,
    state: TextFieldState,
    menuRequester: FocusRequester,
) {
    var isInputFocused by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(MelodistShapes.ButtonCorner)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(
                        BorderStroke(
                            width = if (isInputFocused) 2.dp else 1.dp,
                            color = if (isInputFocused) MelodistColors.FocusTeal else Color.White.copy(alpha = 0.2f),
                        ),
                        MelodistShapes.ButtonCorner,
                    ).padding(horizontal = 16.dp)
                    .focusProperties { left = menuRequester },
            contentAlignment = Alignment.CenterStart,
        ) {
            if (state.text.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 14.sp,
                    color = Color.White.copy(alpha = 0.45f),
                    maxLines = 1,
                )
            }
            BasicTextField(
                state = state,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                cursorBrush = SolidColor(MelodistColors.AccentGreen),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isInputFocused = it.isFocused },
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ScrobbleTvTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        shape =
            ButtonDefaults.shape(
                shape = MelodistShapes.ButtonCorner,
                focusedShape = MelodistShapes.ButtonCorner,
            ),
        colors =
            ButtonDefaults.colors(
                containerColor = if (selected) MelodistColors.AccentGreen.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f),
                focusedContainerColor = Color.White,
                contentColor = if (selected) MelodistColors.AccentGreen else Color.White.copy(alpha = 0.85f),
                focusedContentColor = Color.Black,
            ),
        border =
            ButtonDefaults.border(
                border =
                    Border(
                        border =
                            BorderStroke(
                                1.dp,
                                if (selected) MelodistColors.AccentGreen.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.16f),
                            ),
                        shape = MelodistShapes.ButtonCorner,
                    ),
                focusedBorder = Border(border = BorderStroke(2.dp, MelodistColors.FocusTeal), shape = MelodistShapes.ButtonCorner),
            ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ScrobbleTvActionButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(44.dp),
        shape =
            ButtonDefaults.shape(
                shape = MelodistShapes.ButtonCorner,
                focusedShape = MelodistShapes.ButtonCorner,
            ),
        colors =
            ButtonDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.12f),
                focusedContainerColor = Color.White,
                contentColor = Color.White,
                focusedContentColor = Color.Black,
            ),
        border =
            ButtonDefaults.border(
                border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)), shape = MelodistShapes.ButtonCorner),
                focusedBorder = Border(border = BorderStroke(2.dp, MelodistColors.FocusTeal), shape = MelodistShapes.ButtonCorner),
            ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
