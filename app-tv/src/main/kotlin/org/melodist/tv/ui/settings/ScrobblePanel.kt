package org.melodist.tv.ui.settings

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.melodist.data.scrobble.ScrobbleManager
import org.melodist.tv.ui.components.Button
import org.melodist.tv.ui.theme.LocalMonetSurface
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import org.melodist.tv.ui.theme.toMonetContainer

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ScrobblePanel(menuRequester: FocusRequester) {
    val scope = rememberCoroutineScope()
    val scrobbleState by ScrobbleManager.state.collectAsState()
    val scrollState = rememberScrollState()
    val surfaceColor = LocalMonetSurface.current

    val tokenFieldState = rememberTextFieldState()
    var isInputFocused by remember { mutableStateOf(false) }
    var isValidating by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf("") }

    LaunchedEffect(tokenFieldState.text) {
        if (tokenFieldState.text.isNotEmpty()) {
            feedbackMessage = ""
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SettingPanelHeader(
            title = "听歌记录同步",
            description = "将达标播放同步到 ListenBrainz（上传歌名、歌手、专辑、播放时长、音源类型与客户端标识）",
        )

        // 当前状态卡片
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

        // Token 输入框
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "ListenBrainz User Token",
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
                if (tokenFieldState.text.isEmpty()) {
                    Text(
                        text = "请输入 listenbrainz.org 个人设置页的 User Token",
                        fontSize = 14.sp,
                        color = Color.White.copy(alpha = 0.45f),
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    state = tokenFieldState,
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

        // 操作按钮行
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
                            ScrobbleManager.flushPendingQueue()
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
