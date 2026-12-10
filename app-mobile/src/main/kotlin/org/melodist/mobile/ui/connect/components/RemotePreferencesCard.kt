package org.melodist.mobile.ui.connect.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.melodist.connect.model.RemoteControlMode
import org.melodist.mobile.connect.MobileConnectManager

/**
 * 远程互联偏好设置卡片组件（控制模式切换、本地静音开关与中转媒体流开关）
 */
@Composable
fun RemotePreferencesCard(
    remoteControlMode: RemoteControlMode,
    localMute: Boolean,
    tvOfflineProxy: Boolean,
    isReceiverModeEnabled: Boolean,
    onToggleReceiverMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "互联偏好设置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 12.dp),
            )

            // 控制模式选择
            Text(
                text = "联动控制模式",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val isTakeover = remoteControlMode == RemoteControlMode.TAKEOVER
                Surface(
                    modifier =
                        Modifier
                            .weight(1f)
                            .clickable {
                                MobileConnectManager.setRemoteControlMode(RemoteControlMode.TAKEOVER)
                            },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isTakeover) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = if (isTakeover) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RadioButton(
                                selected = isTakeover,
                                onClick = { MobileConnectManager.setRemoteControlMode(RemoteControlMode.TAKEOVER) },
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "全面接管",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (isTakeover) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "选歌与控制直接由远端设备播放响应",
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.sp,
                            color =
                                if (isTakeover) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(
                                        alpha = 0.8f,
                                    )
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                }

                val isBrowse = remoteControlMode == RemoteControlMode.BROWSE
                Surface(
                    modifier =
                        Modifier
                            .weight(1f)
                            .clickable {
                                MobileConnectManager.setRemoteControlMode(RemoteControlMode.BROWSE)
                            },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isBrowse) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = if (isBrowse) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RadioButton(
                                selected = isBrowse,
                                onClick = { MobileConnectManager.setRemoteControlMode(RemoteControlMode.BROWSE) },
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "浏览模式",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (isBrowse) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "手机本地播放，仅在手动投送时切至远端设备",
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.sp,
                            color =
                                if (isBrowse) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(
                                        alpha = 0.8f,
                                    )
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 本地静音开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("本地静音", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "联动时手机保持静音，避免双端同时发声",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = localMute,
                    onCheckedChange = { MobileConnectManager.setLocalMute(it) },
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 中转媒体流开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("中转媒体流", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "本机代理传输音频与数据",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = tvOfflineProxy,
                    onCheckedChange = { MobileConnectManager.setTvOfflineProxy(it) },
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 被控模式开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("被控模式", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "允许其他 Melodist 设备控制本机",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = isReceiverModeEnabled,
                    onCheckedChange = onToggleReceiverMode,
                )
            }
        }
    }
}
