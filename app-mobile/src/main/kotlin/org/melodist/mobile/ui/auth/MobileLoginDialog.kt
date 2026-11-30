package org.melodist.mobile.ui.auth

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.melodist.api.ApiLogger
import org.melodist.api.LoginApiService
import org.melodist.api.MusicApiService
import org.melodist.api.PhoneAuthCodeResult
import org.melodist.api.PhoneLoginResult
import org.melodist.api.QrStatus
import org.melodist.api.UserSession
import org.melodist.api.refreshCurrentUserProfile
import org.melodist.data.UserSessionManager
import java.util.Locale

enum class MobileLoginChannel(
    val label: String,
    val appName: String,
) {
    QQ("QQ", "手机 QQ"),
    WeChat("微信", "手机微信"),
    QQMusic("QQ音乐", "QQ 音乐"),
    Phone("手机号", "手机验证码"),
}

@Composable
fun MobileLoginDialog(
    onDismissRequest: () -> Unit,
    onLoginSuccess: () -> Unit,
) {
    val context = LocalContext.current
    val userProfile by UserSession.profileFlow.collectAsState()
    val isLoggedIn = UserSession.isLoggedIn

    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 顶栏关闭与标题
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (isLoggedIn) "账号信息" else "账号登录",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    IconButton(onClick = onDismissRequest) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                if (isLoggedIn) {
                    // 已登录状态
                    val avatarUrl = userProfile.effectiveAvatarUrl
                    Box(
                        modifier =
                            Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (avatarUrl.isNotBlank()) {
                            AsyncImage(
                                model = avatarUrl,
                                contentDescription = "头像",
                                modifier = Modifier.size(72.dp),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(48.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = userProfile.nick.ifBlank { "已登录用户" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "UIN: ${userProfile.uin}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(24.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(0.9f),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                UserSession.clear()
                                UserSessionManager.save(context)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("切换账号")
                        }
                        OutlinedButton(
                            onClick = {
                                UserSession.clear()
                                UserSessionManager.save(context)
                                onDismissRequest()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("退出登录", color = MaterialTheme.colorScheme.error)
                        }
                    }
                } else {
                    // 未登录扫码流程
                    var selectedChannel by remember { mutableStateOf(MobileLoginChannel.QQ) }
                    val loginService = remember { LoginApiService() }
                    var refreshTrigger by remember(selectedChannel) { mutableIntStateOf(0) }
                    var remainingSeconds by remember(selectedChannel, refreshTrigger) { mutableIntStateOf(180) }
                    var qrImageBitmap by remember(selectedChannel, refreshTrigger) { mutableStateOf<ImageBitmap?>(null) }
                    var statusText by remember(selectedChannel, refreshTrigger) { mutableStateOf("正在获取二维码...") }
                    var isPolling by remember(selectedChannel, refreshTrigger) { mutableStateOf(false) }

                    fun refreshQr() {
                        refreshTrigger++
                    }

                    // 渠道切换分段器
                    ChannelSegmentedTabs(
                        selectedChannel = selectedChannel,
                        onSelect = { channel ->
                            if (selectedChannel != channel) {
                                selectedChannel = channel
                            }
                        },
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // 倒计时
                    LaunchedEffect(selectedChannel, refreshTrigger) {
                        if (selectedChannel == MobileLoginChannel.Phone) return@LaunchedEffect
                        remainingSeconds = 180
                        while (remainingSeconds > 0) {
                            delay(1000L)
                            remainingSeconds--
                        }
                        refreshQr()
                    }

                    // 拉取与轮询二维码
                    LaunchedEffect(selectedChannel, refreshTrigger) {
                        if (selectedChannel == MobileLoginChannel.Phone) {
                            isPolling = false
                            return@LaunchedEffect
                        }
                        isPolling = true
                        qrImageBitmap = null
                        statusText = "正在生成登录二维码..."

                        try {
                            when (selectedChannel) {
                                MobileLoginChannel.Phone -> {
                                    isPolling = false
                                }

                                MobileLoginChannel.QQ -> {
                                    val qrInfo = loginService.fetchQqQrCode()
                                    val bitmap = BitmapFactory.decodeByteArray(qrInfo.imageBytes, 0, qrInfo.imageBytes.size)
                                    if (bitmap != null) {
                                        qrImageBitmap = bitmap.asImageBitmap()
                                        statusText = "请使用 ${selectedChannel.appName} 扫码"
                                    }

                                    while (isPolling) {
                                        delay(1500L)
                                        val poll = loginService.pollQqQrStatus(qrInfo.identifier)
                                        when (poll.status) {
                                            QrStatus.Waiting -> {
                                                statusText = "请使用 ${selectedChannel.appName} 扫码"
                                            }

                                            QrStatus.Confirming -> {
                                                statusText = "已扫码，请在手机端确认授权"
                                            }

                                            QrStatus.Success -> {
                                                statusText = "登录成功"
                                                try {
                                                    MusicApiService().refreshCurrentUserProfile()
                                                } catch (e: Exception) {
                                                    ApiLogger.w("MobileLoginDialog", "Failed to refresh user profile after QQ login", e)
                                                }
                                                UserSessionManager.save(context)
                                                isPolling = false
                                                onLoginSuccess()
                                                break
                                            }

                                            QrStatus.Expired -> {
                                                statusText = "二维码已过期，点击刷新"
                                                isPolling = false
                                                break
                                            }

                                            QrStatus.Canceled -> {
                                                statusText = "已取消授权"
                                                isPolling = false
                                                break
                                            }

                                            QrStatus.Error -> {
                                                statusText = poll.message
                                            }
                                        }
                                    }
                                }

                                MobileLoginChannel.WeChat -> {
                                    val qrInfo = loginService.fetchWeChatQrCode()
                                    val bitmap = BitmapFactory.decodeByteArray(qrInfo.imageBytes, 0, qrInfo.imageBytes.size)
                                    if (bitmap != null) {
                                        qrImageBitmap = bitmap.asImageBitmap()
                                        statusText = "请使用 ${selectedChannel.appName} 扫码"
                                    }

                                    while (isPolling) {
                                        delay(1500L)
                                        val poll = loginService.pollWeChatQrStatus(qrInfo.identifier)
                                        when (poll.status) {
                                            QrStatus.Waiting -> {
                                                statusText = "请使用 ${selectedChannel.appName} 扫码"
                                            }

                                            QrStatus.Confirming -> {
                                                statusText = "已扫码，请在手机端确认授权"
                                            }

                                            QrStatus.Success -> {
                                                statusText = "登录成功"
                                                try {
                                                    MusicApiService().refreshCurrentUserProfile()
                                                } catch (e: Exception) {
                                                    ApiLogger.w("MobileLoginDialog", "Failed to refresh user profile after WeChat login", e)
                                                }
                                                UserSessionManager.save(context)
                                                isPolling = false
                                                onLoginSuccess()
                                                break
                                            }

                                            QrStatus.Expired -> {
                                                statusText = "二维码已过期，点击刷新"
                                                isPolling = false
                                                break
                                            }

                                            QrStatus.Canceled -> {
                                                statusText = "已取消授权"
                                                isPolling = false
                                                break
                                            }

                                            QrStatus.Error -> {
                                                statusText = poll.message
                                            }
                                        }
                                    }
                                }

                                MobileLoginChannel.QQMusic -> {
                                    val qrInfo = loginService.fetchOfficialAppQrCode()
                                    val bitmap = BitmapFactory.decodeByteArray(qrInfo.imageBytes, 0, qrInfo.imageBytes.size)
                                    if (bitmap != null) {
                                        qrImageBitmap = bitmap.asImageBitmap()
                                        statusText = "请使用 ${selectedChannel.appName} 扫码"
                                    }

                                    while (isPolling) {
                                        delay(1500L)
                                        val poll = loginService.pollOfficialAppQrStatus(qrInfo.identifier)
                                        when (poll.status) {
                                            QrStatus.Waiting -> {
                                                statusText = "请使用 ${selectedChannel.appName} 扫码"
                                            }

                                            QrStatus.Confirming -> {
                                                statusText = "已扫码，请在手机端确认授权"
                                            }

                                            QrStatus.Success -> {
                                                statusText = "登录成功"
                                                try {
                                                    MusicApiService().refreshCurrentUserProfile()
                                                } catch (e: Exception) {
                                                    ApiLogger.w("MobileLoginDialog", "Failed to refresh user profile after official app login", e)
                                                }
                                                UserSessionManager.save(context)
                                                isPolling = false
                                                onLoginSuccess()
                                                break
                                            }

                                            QrStatus.Expired -> {
                                                statusText = "二维码已过期，点击刷新"
                                                isPolling = false
                                                break
                                            }

                                            QrStatus.Canceled -> {
                                                statusText = "已取消授权"
                                                isPolling = false
                                                break
                                            }

                                            QrStatus.Error -> {
                                                statusText = poll.message
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            statusText = "拉取二维码失败: ${e.message ?: "网络异常"}"
                        }
                    }

                    if (selectedChannel == MobileLoginChannel.Phone) {
                        PhoneLoginSection(
                            loginService = loginService,
                            onLoginSuccess = onLoginSuccess,
                        )
                    } else {
                        // 二维码展示卡片
                        Box(
                            modifier =
                                Modifier
                                    .size(190.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White)
                                    .padding(8.dp)
                                    .clickable {
                                        if (!isPolling) refreshQr()
                                    },
                            contentAlignment = Alignment.Center,
                        ) {
                            val bitmap = qrImageBitmap
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = "登录二维码",
                                    filterQuality = FilterQuality.None,
                                    modifier = Modifier.size(174.dp),
                                )
                            } else {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(36.dp),
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        val minutes = remainingSeconds / 60
                        val seconds = remainingSeconds % 60
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "有效时间 ${String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            IconButton(
                                onClick = { refreshQr() },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "刷新二维码",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        if (selectedChannel == MobileLoginChannel.WeChat) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "若您只有单设备可尝试微信登录官方APP后再使用QQ音乐扫码登录",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneLoginSection(
    loginService: LoginApiService,
    onLoginSuccess: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var countryCodeInput by remember { mutableStateOf("86") }
    var phoneInput by remember { mutableStateOf("") }
    var authCodeInput by remember { mutableStateOf("") }
    var isSendingCode by remember { mutableStateOf(false) }
    var isLoggingIn by remember { mutableStateOf(false) }
    var cooldownSeconds by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf("") }
    var isErrorStatus by remember { mutableStateOf(false) }
    var captchaUrl by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(cooldownSeconds) {
        if (cooldownSeconds > 0) {
            delay(1000L)
            cooldownSeconds--
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = countryCodeInput,
                onValueChange = { value ->
                    countryCodeInput = value.filter { it.isDigit() }.take(4)
                },
                label = { Text("区号") },
                prefix = { Text("+") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = !isLoggingIn,
                modifier = Modifier.width(92.dp),
            )

            OutlinedTextField(
                value = phoneInput,
                onValueChange = { value ->
                    phoneInput = value.filter { it.isDigit() }
                },
                label = { Text("手机号") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                enabled = !isLoggingIn,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = authCodeInput,
                onValueChange = { value ->
                    authCodeInput = value.filter { it.isDigit() }.take(8)
                },
                label = { Text("短信验证码") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = !isLoggingIn,
                modifier = Modifier.weight(1f),
            )

            FilledTonalButton(
                onClick = {
                    val trimmedPhone = phoneInput.trim()
                    if (trimmedPhone.isEmpty()) {
                        statusText = "请输入手机号"
                        isErrorStatus = true
                        return@FilledTonalButton
                    }
                    isSendingCode = true
                    captchaUrl = null
                    statusText = ""
                    isErrorStatus = false
                    val countryCode = countryCodeInput.toIntOrNull() ?: 86
                    scope.launch {
                        when (val result = loginService.sendPhoneAuthCode(trimmedPhone, countryCode)) {
                            PhoneAuthCodeResult.Sent -> {
                                statusText = "验证码已发送，请查收短信"
                                isErrorStatus = false
                                cooldownSeconds = 60
                            }

                            is PhoneAuthCodeResult.NeedCaptcha -> {
                                captchaUrl = result.securityUrl
                                statusText = "需要进行安全验证，验证后请重新获取验证码"
                                isErrorStatus = true
                            }

                            PhoneAuthCodeResult.FrequencyLimit -> {
                                statusText = "操作过于频繁，请稍后再试"
                                isErrorStatus = true
                            }

                            is PhoneAuthCodeResult.Error -> {
                                statusText = result.message
                                isErrorStatus = true
                            }
                        }
                        isSendingCode = false
                    }
                },
                enabled = !isSendingCode && !isLoggingIn && cooldownSeconds == 0 && phoneInput.isNotBlank(),
                modifier = Modifier.height(56.dp),
            ) {
                Text(
                    text =
                        when {
                            isSendingCode -> "发送中"
                            cooldownSeconds > 0 -> "${cooldownSeconds}s"
                            else -> "获取验证码"
                        },
                    maxLines = 1,
                )
            }
        }

        if (statusText.isNotEmpty()) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isErrorStatus) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val pendingCaptchaUrl = captchaUrl
        if (!pendingCaptchaUrl.isNullOrBlank()) {
            OutlinedButton(
                onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pendingCaptchaUrl)))
                    } catch (_: Exception) {
                        statusText = "无法打开系统浏览器，请检查浏览器设置"
                        isErrorStatus = true
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("前往浏览器完成安全验证")
            }
        }

        Button(
            onClick = {
                val trimmedPhone = phoneInput.trim()
                val trimmedCode = authCodeInput.trim()
                if (trimmedPhone.isEmpty() || trimmedCode.isEmpty()) {
                    statusText = "请输入手机号和验证码"
                    isErrorStatus = true
                    return@Button
                }
                isLoggingIn = true
                statusText = ""
                isErrorStatus = false
                scope.launch {
                    when (val result = loginService.loginWithPhoneAuthCode(trimmedPhone, trimmedCode)) {
                        PhoneLoginResult.Success -> {
                            try {
                                MusicApiService().refreshCurrentUserProfile()
                            } catch (e: Exception) {
                                ApiLogger.w("MobileLoginDialog", "Failed to refresh user profile after phone login", e)
                            }
                            UserSessionManager.save(context)
                            isLoggingIn = false
                            onLoginSuccess()
                        }

                        is PhoneLoginResult.Error -> {
                            statusText = result.message
                            isErrorStatus = true
                            isLoggingIn = false
                        }
                    }
                }
            },
            enabled = !isLoggingIn && phoneInput.isNotBlank() && authCodeInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isLoggingIn) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("登录中...")
            } else {
                Text("登录")
            }
        }
    }
}

@Composable
private fun ChannelSegmentedTabs(
    selectedChannel: MobileLoginChannel,
    onSelect: (MobileLoginChannel) -> Unit,
) {
    val entries = remember { MobileLoginChannel.entries }
    val selectedIndex = entries.indexOf(selectedChannel).coerceAtLeast(0)

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth().height(44.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier.padding(4.dp).fillMaxSize(),
        ) {
            val count = entries.size
            val spacing = 4.dp
            val totalSpacing = spacing * (count - 1)
            val tabWidth = (maxWidth - totalSpacing) / count

            val animatedIndex by animateFloatAsState(
                targetValue = selectedIndex.toFloat(),
                animationSpec =
                    spring(
                        dampingRatio = 0.82f,
                        stiffness = 380f,
                    ),
                label = "login_channel_indicator_index",
            )

            Box(
                modifier =
                    Modifier
                        .offset(x = (tabWidth + spacing) * animatedIndex)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.primary),
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                entries.forEach { channel ->
                    val selected = channel == selectedChannel
                    val textColor by animateColorAsState(
                        targetValue =
                            if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        animationSpec = tween(durationMillis = 200),
                        label = "login_channel_text_color",
                    )

                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { onSelect(channel) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = channel.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
