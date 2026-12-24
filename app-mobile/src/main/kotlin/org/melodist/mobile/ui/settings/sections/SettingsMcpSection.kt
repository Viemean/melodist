package org.melodist.mobile.ui.settings.sections

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import org.melodist.data.AppSettings
import org.melodist.data.AppSettingsManager
import org.melodist.mobile.mcp.McpServerManager
import org.melodist.mobile.ui.settings.SettingsClickableRow
import org.melodist.mobile.ui.settings.SettingsGroupCard
import org.melodist.mobile.ui.settings.SettingsGroupTitle
import org.melodist.mobile.ui.settings.SettingsSwitchRow
import org.melodist.core.ui.R as CoreUiR

@Composable
fun SettingsMcpSection(
    settings: AppSettings,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    val isRunning by McpServerManager.isServerRunning.collectAsState()
    val serverUrl by McpServerManager.serverUrl.collectAsState()
    val actualPort by McpServerManager.actualPort.collectAsState()

    var showRegenerateTokenDialog by remember { mutableStateOf(false) }
    var showConnectionGuideDialog by remember { mutableStateOf(false) }

    val mcpEndpointUrl = if (serverUrl.isNotBlank()) "$serverUrl/mcp" else ""

    val statusSubtitle =
        when {
            !settings.enableMcpServer -> null
            isRunning -> "运行中: $serverUrl"
            else -> "正在启动服务..."
        }

    Column(modifier = modifier) {
        SettingsGroupTitle(title = "MCP服务")
        SettingsGroupCard {
            SettingsSwitchRow(
                icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_hub),
                title = "MCP服务",
                subtitle = statusSubtitle,
                checked = settings.enableMcpServer,
                onCheckedChange = { AppSettingsManager.setEnableMcpServer(it) },
            )

            if (settings.enableMcpServer) {
                SettingsClickableRow(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_link),
                    title = "MCP 连接地址",
                    subtitle = if (isRunning) mcpEndpointUrl else "未运行",
                    onClick = {
                        if (isRunning) {
                            showConnectionGuideDialog = true
                        } else {
                            Toast.makeText(context, "服务未运行，暂无连接地址", Toast.LENGTH_SHORT).show()
                        }
                    },
                )

                SettingsClickableRow(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_vpn_key),
                    title = "鉴权 Token",
                    subtitle =
                        if (settings.mcpAuthToken.isNotBlank()) {
                            "••••••••${settings.mcpAuthToken.takeLast(4)}"
                        } else {
                            "未设置"
                        },
                    onClick = {
                        showRegenerateTokenDialog = true
                    },
                )

                SettingsSwitchRow(
                    icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_delete_forever),
                    title = "允许删除内容",
                    subtitle = "允许通过 MCP 取消收藏歌曲",
                    checked = settings.mcpAllowDelete,
                    onCheckedChange = { AppSettingsManager.setMcpAllowDelete(it) },
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showConnectionGuideDialog) {
        val token = settings.mcpAuthToken
        val authHeaderValue = "Bearer $token"
        val sseBaseUrl = if (serverUrl.isNotBlank()) "$serverUrl/sse" else ""
        val sseFullUrl =
            if (sseBaseUrl.isNotBlank() && token.isNotBlank()) {
                "$sseBaseUrl?token=$token"
            } else {
                sseBaseUrl
            }
        val loopbackMcpUrl = "http://127.0.0.1:$actualPort/mcp"

        AlertDialog(
            onDismissRequest = { showConnectionGuideDialog = false },
            title = { Text(text = "MCP 连接配置指南") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = "方式一：Streamable HTTP（推荐）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "URL: $mcpEndpointUrl",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (token.isNotBlank()) {
                        Text(
                            text = "请求头: Authorization = $authHeaderValue",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row {
                        TextButton(
                            onClick = {
                                if (mcpEndpointUrl.isNotBlank()) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("mcpUrl", mcpEndpointUrl))
                                    Toast.makeText(context, "已复制 MCP URL", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Text(text = "复制 URL")
                        }
                        if (token.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("authHeader", authHeaderValue))
                                    Toast.makeText(context, "已复制请求头", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Text(text = "复制请求头")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "方式二：旧版 SSE 协议（兼容）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = sseFullUrl.ifBlank { "服务未运行" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            if (sseFullUrl.isNotBlank()) {
                                clipboard.setPrimaryClip(ClipData.newPlainText("sseUrl", sseFullUrl))
                                Toast.makeText(context, "已复制 SSE URL", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) {
                        Text(text = "复制 SSE URL")
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "方式三：手机本机直连",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = loopbackMcpUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            clipboard.setPrimaryClip(ClipData.newPlainText("loopbackUrl", loopbackMcpUrl))
                            Toast.makeText(context, "已复制本机直连 URL", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Text(text = "复制本机 URL")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showConnectionGuideDialog = false }) {
                    Text(text = "关闭")
                }
            },
        )
    }

    if (showRegenerateTokenDialog) {
        AlertDialog(
            onDismissRequest = { showRegenerateTokenDialog = false },
            title = { Text(text = "重新生成 Token") },
            text = { Text(text = "重新生成后，当前已连接的 MCP 客户端将立即断开，需使用新 Token 重新连接。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        AppSettingsManager.regenerateMcpAuthToken()
                        showRegenerateTokenDialog = false
                        Toast.makeText(context, "Token 已更新", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text(text = "确认")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRegenerateTokenDialog = false }) {
                    Text(text = "取消")
                }
            },
        )
    }
}
