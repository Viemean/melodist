package org.melodist.mobile.ui.settings.sections

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import org.melodist.data.scrobble.ScrobbleManager
import org.melodist.mobile.ui.settings.SettingsClickableRow
import org.melodist.mobile.ui.settings.SettingsGroupCard
import org.melodist.mobile.ui.settings.SettingsGroupTitle
import org.melodist.mobile.ui.settings.SettingsSwitchRow
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.melodist.core.ui.R as CoreUiR

@Composable
fun SettingsScrobbleSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrobbleState by ScrobbleManager.state.collectAsState()

    var showListenBrainzDialog by remember { mutableStateOf(false) }
    var showLastFmDialog by remember { mutableStateOf(false) }
    var showClearLogsDialog by remember { mutableStateOf(false) }

    val exportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/x-ndjson"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val exported =
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            ScrobbleManager.exportLocalLogs(out)
                        } ?: 0
                    }.getOrElse { -1 }
                val message =
                    when {
                        exported < 0 -> "导出失败，请重试"
                        exported == 0 -> "当前没有可导出的本地记录"
                        else -> "已导出 $exported 条听歌记录"
                    }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }

    val lbSubtitle =
        when {
            scrobbleState.listenBrainzTokenConfigured && scrobbleState.listenBrainzUserName.isNotBlank() -> {
                "已绑定：${scrobbleState.listenBrainzUserName} · 点击配置"
            }

            scrobbleState.listenBrainzTokenConfigured -> {
                "已配置 Token · 点击配置"
            }

            else -> {
                "未配置 · 点击绑定"
            }
        }

    val lastFmSubtitle =
        when {
            scrobbleState.lastFmConfigured && scrobbleState.lastFmUserName.isNotBlank() -> {
                "已绑定：${scrobbleState.lastFmUserName} · 点击配置"
            }

            scrobbleState.lastFmConfigured -> {
                "已绑定 · 点击配置"
            }

            else -> {
                "未配置 · 需自带 API Key"
            }
        }

    Column(modifier = modifier) {
        SettingsGroupTitle(title = "听歌记录")
        SettingsGroupCard {
            SettingsSwitchRow(
                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_graphic_eq),
                title = "上报听歌状态",
                subtitle = "仅QQ登录，需要在线状态为听歌中",
                checked = scrobbleState.qqListeningStatusEnabled,
                onCheckedChange = { ScrobbleManager.setQqListeningStatusEnabled(it) },
            )

            SettingsSwitchRow(
                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_history),
                title = "本地听歌记录",
                subtitle =
                    if (scrobbleState.localLogEnabled) {
                        "已记录 ${scrobbleState.localRecordCount} 条"
                    } else {
                        "已关闭"
                    },
                checked = scrobbleState.localLogEnabled,
                onCheckedChange = { ScrobbleManager.setLocalLogEnabled(it) },
            )

            SettingsClickableRow(
                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_download),
                title = "导出听歌记录",
                subtitle =
                    if (scrobbleState.localRecordCount > 0) {
                        "导出全部 ${scrobbleState.localRecordCount} 条记录"
                    } else {
                        "暂无记录"
                    },
                onClick = {
                    if (scrobbleState.localRecordCount <= 0) {
                        Toast.makeText(context, "暂无可导出的本地听歌记录", Toast.LENGTH_SHORT).show()
                    } else {
                        scope.launch {
                            val startDate =
                                ScrobbleManager.getExportStartDateKey()
                                    ?: LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
                            exportLauncher.launch("melodist_listening_history_$startDate.jsonl")
                        }
                    }
                },
            )

            if (scrobbleState.localRecordCount > 0) {
                SettingsClickableRow(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_delete_outline),
                    title = "清空本地记录",
                    subtitle = "仅清除本地记录，不影响云端",
                    onClick = { showClearLogsDialog = true },
                )
            }

            SettingsSwitchRow(
                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cloud),
                title = "ListenBrainz",
                subtitle = lbSubtitle,
                checked = scrobbleState.listenBrainzEnabled,
                onCheckedChange = { enabled ->
                    if (enabled && !scrobbleState.listenBrainzTokenConfigured) {
                        showListenBrainzDialog = true
                    } else {
                        ScrobbleManager.setListenBrainzEnabled(enabled)
                    }
                },
                onRowClick = { showListenBrainzDialog = true },
            )

            SettingsSwitchRow(
                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cloud),
                title = "Last.fm",
                subtitle = lastFmSubtitle,
                checked = scrobbleState.lastFmEnabled,
                onCheckedChange = { enabled ->
                    if (enabled && !scrobbleState.lastFmConfigured) {
                        showLastFmDialog = true
                    } else {
                        ScrobbleManager.setLastFmEnabled(enabled)
                    }
                },
                onRowClick = { showLastFmDialog = true },
            )

            val hasPendingOrError =
                scrobbleState.totalPendingQueueCount > 0 ||
                    scrobbleState.lastSyncError != null ||
                    scrobbleState.lastFmSyncError != null
            if (hasPendingOrError) {
                val queueSubtitle =
                    buildString {
                        if (scrobbleState.isAnySyncing) {
                            append("正在同步...")
                        } else {
                            append("待补传 ${scrobbleState.totalPendingQueueCount} 条")
                        }
                        val errors =
                            listOfNotNull(
                                scrobbleState.lastSyncError?.let { "ListenBrainz: $it" },
                                scrobbleState.lastFmSyncError?.let { "Last.fm: $it" },
                            )
                        if (errors.isNotEmpty()) {
                            append(" · ")
                            append(errors.joinToString("；"))
                        }
                    }
                SettingsClickableRow(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_sync),
                    title = "同步离线队列",
                    subtitle = queueSubtitle,
                    onClick = {
                        if (!scrobbleState.isAnySyncing) {
                            ScrobbleManager.flushPendingQueue()
                            Toast.makeText(context, "已触发离线队列同步", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }

    if (showListenBrainzDialog) {
        ListenBrainzTokenDialog(
            initialToken = ScrobbleManager.getSavedListenBrainzToken(),
            isConfigured = scrobbleState.listenBrainzTokenConfigured,
            boundUserName = scrobbleState.listenBrainzUserName,
            onDismiss = { showListenBrainzDialog = false },
            onSaveSuccess = { userName ->
                showListenBrainzDialog = false
                val text = if (userName.isNotBlank()) "已绑定 ListenBrainz：$userName" else "Token 验证成功"
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            },
            onCleared = {
                showListenBrainzDialog = false
                Toast.makeText(context, "已解绑 ListenBrainz", Toast.LENGTH_SHORT).show()
            },
        )
    }

    if (showLastFmDialog) {
        LastFmConfigDialog(
            initialApiKey = ScrobbleManager.getSavedLastFmApiKey(),
            initialApiSecret = ScrobbleManager.getSavedLastFmApiSecret(),
            isConfigured = scrobbleState.lastFmConfigured,
            boundUserName = scrobbleState.lastFmUserName,
            onDismiss = { showLastFmDialog = false },
            onAuthSuccess = { userName ->
                showLastFmDialog = false
                val text = if (userName.isNotBlank()) "已绑定 Last.fm：$userName" else "Last.fm 绑定成功"
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            },
            onCleared = {
                showLastFmDialog = false
                Toast.makeText(context, "已解绑 Last.fm", Toast.LENGTH_SHORT).show()
            },
        )
    }

    if (showClearLogsDialog) {
        AlertDialog(
            onDismissRequest = { showClearLogsDialog = false },
            title = { Text("清空本地记录") },
            text = { Text("将删除本地保存的 ${scrobbleState.localRecordCount} 条听歌记录，操作不可恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLogsDialog = false
                        scope.launch {
                            ScrobbleManager.clearLocalLogs()
                            Toast.makeText(context, "已清空本地听歌记录", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearLogsDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun ListenBrainzTokenDialog(
    initialToken: String,
    isConfigured: Boolean,
    boundUserName: String,
    onDismiss: () -> Unit,
    onSaveSuccess: (String) -> Unit,
    onCleared: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tokenInput by remember(initialToken) { mutableStateOf(initialToken) }
    var isValidating by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = {
            if (!isValidating) onDismiss()
        },
        title = { Text("配置 ListenBrainz") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text =
                        if (isConfigured && boundUserName.isNotBlank()) {
                            "当前已绑定：$boundUserName。上传信息：歌名、歌手、专辑、播放时长、音源类型与客户端标识。"
                        } else {
                            "在 listenbrainz.org 个人设置页复制 User Token 粘贴到下方。上传信息：歌名、歌手、专辑、播放时长、音源类型与客户端标识。"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = {
                        tokenInput = it
                        errorText = null
                    },
                    label = { Text("User Token") },
                    singleLine = true,
                    enabled = !isValidating,
                    modifier = Modifier.fillMaxWidth(),
                )
                errorText?.let { err ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isConfigured) {
                    TextButton(
                        enabled = !isValidating,
                        onClick = {
                            ScrobbleManager.clearListenBrainzCredentials()
                            onCleared()
                        },
                    ) {
                        Text("解绑账号", color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    enabled = !isValidating,
                    onClick = onDismiss,
                ) {
                    Text("取消")
                }
                TextButton(
                    enabled = !isValidating && tokenInput.isNotBlank(),
                    onClick = {
                        isValidating = true
                        errorText = null
                        scope.launch {
                            val res = ScrobbleManager.saveAndValidateListenBrainzToken(tokenInput)
                            isValidating = false
                            if (res.valid) {
                                onSaveSuccess(res.userName)
                            } else {
                                errorText = res.message.ifBlank { "Token 校验失败" }
                            }
                        }
                    },
                ) {
                    Text(if (isValidating) "验证中..." else "验证并保存")
                }
            }
        },
    )
}

@Composable
private fun LastFmConfigDialog(
    initialApiKey: String,
    initialApiSecret: String,
    isConfigured: Boolean,
    boundUserName: String,
    onDismiss: () -> Unit,
    onAuthSuccess: (String) -> Unit,
    onCleared: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apiKeyInput by remember(initialApiKey) { mutableStateOf(initialApiKey) }
    val apiSecretState = rememberTextFieldState(initialText = initialApiSecret)
    var pendingToken by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(apiSecretState.text) {
        pendingToken = null
        statusText = null
        errorText = null
    }

    AlertDialog(
        onDismissRequest = {
            if (!isWorking) onDismiss()
        },
        title = { Text("配置 Last.fm") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text =
                        buildString {
                            if (isConfigured && boundUserName.isNotBlank()) {
                                append("当前已绑定：$boundUserName。\n")
                            } else {
                                append("请填写你自己的 API Key 与 Shared Secret。\n")
                            }
                            append("新建 API Key 需要 Last.fm Pro，已有 Key 可直接免费上报。")
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = {
                        apiKeyInput = it
                        pendingToken = null
                        statusText = null
                        errorText = null
                    },
                    label = { Text("API Key") },
                    singleLine = true,
                    enabled = !isWorking,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedSecureTextField(
                    state = apiSecretState,
                    label = { Text("Shared Secret") },
                    enabled = !isWorking,
                    modifier = Modifier.fillMaxWidth(),
                )
                statusText?.let { msg ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                errorText?.let { err ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isConfigured) {
                    TextButton(
                        enabled = !isWorking,
                        onClick = {
                            ScrobbleManager.clearLastFmCredentials()
                            onCleared()
                        },
                    ) {
                        Text("解绑账号", color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    enabled = !isWorking,
                    onClick = onDismiss,
                ) {
                    Text("取消")
                }
                if (pendingToken == null) {
                    TextButton(
                        enabled = !isWorking && apiKeyInput.isNotBlank() && apiSecretState.text.isNotBlank(),
                        onClick = {
                            isWorking = true
                            errorText = null
                            statusText = null
                            val secret = apiSecretState.text.toString()
                            scope.launch {
                                val res = ScrobbleManager.requestLastFmAuthToken(apiKeyInput, secret)
                                isWorking = false
                                if (res.success) {
                                    pendingToken = res.token
                                    statusText = "请在浏览器确认授权，完成后返回点击「完成绑定」。"
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, res.authorizeUrl.toUri()))
                                    }.onFailure {
                                        errorText = "无法打开浏览器，请手动访问：${res.authorizeUrl}"
                                    }
                                } else {
                                    errorText = res.message.ifBlank { "获取授权链接失败" }
                                }
                            }
                        },
                    ) {
                        Text(if (isWorking) "请求中..." else "前往授权")
                    }
                } else {
                    TextButton(
                        enabled = !isWorking,
                        onClick = {
                            val token = pendingToken ?: return@TextButton
                            val secret = apiSecretState.text.toString()
                            isWorking = true
                            errorText = null
                            scope.launch {
                                val res = ScrobbleManager.completeLastFmAuth(apiKeyInput, secret, token)
                                isWorking = false
                                if (res.success) {
                                    onAuthSuccess(res.userName)
                                } else {
                                    errorText = res.message.ifBlank { "授权确认失败" }
                                    if (!res.pendingAuth) {
                                        pendingToken = null
                                        statusText = null
                                    }
                                }
                            }
                        },
                    ) {
                        Text(if (isWorking) "确认中..." else "完成绑定")
                    }
                }
            }
        },
    )
}
