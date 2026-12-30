package org.melodist.mobile.ui.settings.sections

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.melodist.api.PlaybackCredentials
import org.melodist.api.PlaybackCredentialsManager
import org.melodist.data.diag.DiagnosticExportResult
import org.melodist.data.diag.DiagnosticReportExporter
import org.melodist.data.update.UpdateChecker
import org.melodist.data.update.UpdateResult
import org.melodist.mobile.BuildConfig
import org.melodist.mobile.ui.settings.SettingsGroupCard
import org.melodist.mobile.ui.settings.SettingsGroupTitle
import org.melodist.core.ui.R as CoreUiR

@Composable
fun SettingsAboutSection(
    playbackCreds: PlaybackCredentials?,
    onTriggerCredsDialog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var versionClickCount by remember { mutableIntStateOf(0) }
    var lastVersionClickTime by remember { mutableLongStateOf(0L) }

    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var newVersionDialogResult by remember { mutableStateOf<UpdateResult.NewVersion?>(null) }
    var isExportingDiag by remember { mutableStateOf(false) }

    val diagExportFallbackLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            coroutineScope.launch {
                isExportingDiag = true
                val bytes =
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            DiagnosticReportExporter.exportToOutputStream(context, out)
                        } ?: -1
                    }.getOrDefault(-1)
                isExportingDiag = false
                val msg = if (bytes > 0) "诊断日志已导出" else "导出诊断日志失败"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }

    Column(modifier = modifier) {
        SettingsGroupTitle(title = "关于")
        SettingsGroupCard {
            // 应用与版本详情行（保留连击凭证彩蛋）
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val now = System.currentTimeMillis()
                            if (now - lastVersionClickTime > 2500L) {
                                versionClickCount = 1
                            } else {
                                versionClickCount++
                            }
                            lastVersionClickTime = now
                            if (versionClickCount in 7..9) {
                                Toast
                                    .makeText(
                                        context,
                                        "再点击 ${10 - versionClickCount} 次开启凭据管理",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                            } else if (versionClickCount >= 10) {
                                versionClickCount = 0
                                onTriggerCredsDialog()
                            }
                        }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_info),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Melodist Mobile",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (playbackCreds != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        val isInvalid = PlaybackCredentialsManager.isCredentialInvalid(playbackCreds)
                        Text(
                            text =
                                if (isInvalid) {
                                    "导入的凭证为已失效: ${playbackCreds.nick.ifBlank { playbackCreds.uin }}"
                                } else {
                                    "已启用独立播放凭证: ${playbackCreds.nick.ifBlank { playbackCreds.uin }}"
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isInvalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !isCheckingUpdate) {
                            isCheckingUpdate = true
                            updateStatusText = "正在检查更新..."
                            coroutineScope.launch {
                                val targetKw = if (context.packageName == "com.tencent.qqmusic") "originos" else "mobile"
                                val result =
                                    UpdateChecker.checkUpdate(
                                        currentVersion = BuildConfig.MELODIST_VERSION_NAME,
                                        targetKeyword = targetKw,
                                    )
                                isCheckingUpdate = false
                                when (result) {
                                    is UpdateResult.NewVersion -> {
                                        updateStatusText = "发现新版本 ${result.tagName}"
                                        newVersionDialogResult = result
                                    }

                                    is UpdateResult.Latest -> {
                                        updateStatusText = "已是最新版本"
                                        Toast
                                            .makeText(
                                                context,
                                                "当前已是最新版本 (v${result.currentVersion})",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                    }

                                    is UpdateResult.Error -> {
                                        updateStatusText = "检查失败"
                                        Toast
                                            .makeText(
                                                context,
                                                "检查更新失败: ${result.message}",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                    }
                                }
                            }
                        }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_system_update_alt),
                    contentDescription = "检查更新",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = "检查更新",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                if (isCheckingUpdate) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else if (updateStatusText != null) {
                    Text(
                        text = updateStatusText.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color =
                            if (newVersionDialogResult != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                } else {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_right),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !isExportingDiag) {
                            isExportingDiag = true
                            coroutineScope.launch {
                                val result =
                                    DiagnosticReportExporter.exportToDownloads(
                                        context = context,
                                        appName = "Melodist",
                                        versionName = BuildConfig.MELODIST_VERSION_NAME,
                                    )
                                isExportingDiag = false
                                when (result) {
                                    is DiagnosticExportResult.SavedToDownloads -> {
                                        Toast
                                            .makeText(
                                                context,
                                                "已导出至 ${result.displayPath}",
                                                Toast.LENGTH_LONG,
                                            ).show()
                                    }

                                    is DiagnosticExportResult.RequiresDocumentPicker -> {
                                        diagExportFallbackLauncher.launch(result.suggestedFileName)
                                    }

                                    is DiagnosticExportResult.Failure -> {
                                        Toast
                                            .makeText(
                                                context,
                                                "导出失败: ${result.message}",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                    }
                                }
                            }
                        }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_download),
                    contentDescription = "导出诊断日志",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "导出诊断日志",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "仅含设备与播放状态，不含账号或歌单，保存至下载目录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isExportingDiag) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_right),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // 开源仓库链接行
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val intent =
                                Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.REPO_WEB_URL)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            context.startActivity(intent)
                        }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_open_in_browser),
                    contentDescription = "开源仓库",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "开源仓库",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "github.com/Viemean/melodist",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }

    // 发现新版本弹窗
    newVersionDialogResult?.let { newVersion ->
        org.melodist.mobile.ui.components.NewVersionDialog(
            newVersion = newVersion,
            onDismissRequest = { newVersionDialogResult = null },
        )
    }
}
