package org.melodist.mobile.ui.connect.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.melodist.connect.client.MobileConnectionState
import org.melodist.connect.model.ConnectDevice
import org.melodist.connect.model.DeviceType
import org.melodist.mobile.connect.ActiveControlTarget
import org.melodist.mobile.connect.dlna.DlnaDevice
import org.melodist.core.ui.R as CoreUiR

/**
 * 局域网发现设备（Melodist Connect 与 DLNA）及记忆配对历史列表条目扩展
 */
fun LazyListScope.remoteDeviceListSection(
    discoveredDevices: List<ConnectDevice>,
    pairedDevices: List<ConnectDevice>,
    sessionsState: Map<String, MobileConnectionState>,
    activeControlTarget: ActiveControlTarget,
    dlnaDevices: List<DlnaDevice>,
    castingDlnaDevice: DlnaDevice?,
    isDlnaScanning: Boolean,
    onRequestRefresh: () -> Unit,
    onSelectDeviceToConnect: (ConnectDevice) -> Unit,
    onConnectToPairedDevice: (ConnectDevice) -> Unit,
    onSwitchActiveConnectDevice: (deviceId: String) -> Unit,
    onDisconnectConnectDevice: (deviceId: String) -> Unit,
    onRemovePairedDevice: (deviceId: String) -> Unit,
    onSelectDlnaDevice: (DlnaDevice) -> Unit,
) {
    // 标题与操作栏
    item {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "局域网设备",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            TextButton(
                onClick = onRequestRefresh,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Icon(ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_refresh), contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(2.dp))
                Text("刷新", fontSize = 12.sp, maxLines = 1, softWrap = false)
            }
        }
    }

    // 扫描中或无设备占位
    if (discoveredDevices.isEmpty() && pairedDevices.isEmpty() && dlnaDevices.isEmpty()) {
        item {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "正在扫描局域网设备...\n请确保目标设备与手机处于相同 Wi-Fi 网络",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    // 附近发现的未配对 Melodist Connect 设备列表
    val unpairedDiscoveredDevices =
        discoveredDevices.filter { discovered ->
            pairedDevices.none { paired ->
                paired.id == discovered.id ||
                    (paired.host.isNotBlank() && paired.host == discovered.host && paired.port == discovered.port)
            }
        }
    if (unpairedDiscoveredDevices.isNotEmpty()) {
        item {
            Text(
                text = "发现附近设备 (${unpairedDiscoveredDevices.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        items(unpairedDiscoveredDevices, key = { it.id }) { device ->
            val sessionState = sessionsState[device.id]
            val isConnected = sessionState is MobileConnectionState.Paired
            val isActive = isConnected && activeControlTarget is ActiveControlTarget.Connect && activeControlTarget.deviceId == device.id
            val deviceIcon =
                if (device.type ==
                    DeviceType.MOBILE
                ) {
                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_smartphone)
                } else {
                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv)
                }

            Surface(
                onClick = {
                    if (isConnected) {
                        if (!isActive) onSwitchActiveConnectDevice(device.id)
                    } else {
                        onSelectDeviceToConnect(device)
                    }
                },
                shape = RoundedCornerShape(12.dp),
                color =
                    if (isActive) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(deviceIcon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = device.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${device.host}:${device.port}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    when {
                        isActive -> {
                            Text("当前控制", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                        }

                        isConnected -> {
                            FilledTonalButton(
                                onClick = { onSwitchActiveConnectDevice(device.id) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("切换", fontSize = 12.sp)
                            }
                        }

                        else -> {
                            FilledTonalButton(
                                onClick = { onSelectDeviceToConnect(device) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Text("连接", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    // DLNA 投屏设备列表
    if (dlnaDevices.isNotEmpty() || isDlnaScanning) {
        item {
            Text(
                text =
                    if (isDlnaScanning && dlnaDevices.isEmpty()) {
                        "DLNA 投屏设备 (扫描中...)"
                    } else {
                        "DLNA 投屏设备 (${dlnaDevices.size})"
                    },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        items(dlnaDevices, key = { "dlna_${it.id}" }) { dlna ->
            val isCasting = castingDlnaDevice?.id == dlna.id
            val isActive = isCasting && activeControlTarget is ActiveControlTarget.Dlna
            val subtitle =
                listOf(dlna.manufacturer, dlna.modelName)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                    .ifBlank { "DLNA 音频渲染设备" }

            Surface(
                onClick = { onSelectDlnaDevice(dlna) },
                shape = RoundedCornerShape(12.dp),
                color =
                    if (isCasting) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector =
                                if (isCasting) {
                                    ImageVector.vectorResource(
                                        CoreUiR.drawable.ic_rounded_cast_connected,
                                    )
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_cast)
                                },
                            contentDescription = null,
                            tint = if (isCasting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = dlna.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCasting) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (isCasting) "正在投屏 · $subtitle" else subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isCasting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    when {
                        isActive -> {
                            Text("投屏中", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                        }

                        isCasting -> {
                            FilledTonalButton(
                                onClick = { onSelectDlnaDevice(dlna) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("切换", fontSize = 12.sp)
                            }
                        }

                        else -> {
                            FilledTonalButton(
                                onClick = { onSelectDlnaDevice(dlna) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Text("投屏", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    // 已记忆配对历史设备列表
    if (pairedDevices.isNotEmpty()) {
        item {
            Text(
                text = "已记忆配对历史 (${pairedDevices.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        items(pairedDevices, key = { "paired_${it.id}" }) { device ->
            val liveDevice = discoveredDevices.find { it.id == device.id }
            val target = liveDevice ?: device
            val sessionState = sessionsState[device.id]
            val isConnected = sessionState is MobileConnectionState.Paired
            val isActive = isConnected && activeControlTarget is ActiveControlTarget.Connect && activeControlTarget.deviceId == device.id
            val connectedIcon =
                if (target.type ==
                    DeviceType.MOBILE
                ) {
                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_smartphone)
                } else {
                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_tv)
                }

            Surface(
                onClick = {
                    if (isConnected) {
                        if (!isActive) onSwitchActiveConnectDevice(device.id)
                    } else {
                        onConnectToPairedDevice(target)
                    }
                },
                shape = RoundedCornerShape(12.dp),
                color =
                    if (isConnected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isActive) 0.4f else 0.2f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = if (isConnected) connectedIcon else ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_history),
                            contentDescription = null,
                            tint = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = target.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isConnected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text =
                                    when {
                                        isActive -> "当前控制"
                                        isConnected -> "已连接"
                                        else -> "地址: ${target.host.ifBlank { "局域网已记忆" }}:${target.port}"
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            isActive -> {}

                            isConnected -> {
                                FilledTonalButton(
                                    onClick = { onSwitchActiveConnectDevice(device.id) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("切换", fontSize = 12.sp)
                                }
                            }

                            else -> {
                                FilledTonalButton(
                                    onClick = { onConnectToPairedDevice(target) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("连接", fontSize = 12.sp)
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                if (isConnected) {
                                    onDisconnectConnectDevice(device.id)
                                } else {
                                    onRemovePairedDevice(device.id)
                                }
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                                contentDescription = if (isConnected) "断开设备" else "删除记录",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
