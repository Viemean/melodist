package org.melodist.mobile.ui.settings.sections

import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.StayCurrentPortrait
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.melodist.data.AppSettings
import org.melodist.data.AppSettingsManager
import org.melodist.data.LyricFontSize
import org.melodist.mobile.hyper.HyperOsCapability
import org.melodist.mobile.hyper.ShizukuAuthStatus
import org.melodist.mobile.hyper.ShizukuXmsfBypass
import org.melodist.mobile.lyricisland.LyricIslandCoordinator
import org.melodist.mobile.ui.components.AudioQualityBottomSheet
import org.melodist.mobile.ui.settings.SettingsClickableRow
import org.melodist.mobile.ui.settings.SettingsGroupCard
import org.melodist.mobile.ui.settings.SettingsGroupTitle
import org.melodist.mobile.ui.settings.SettingsSwitchRow
import org.melodist.mobile.ui.settings.getQualityTierDetailedLabel
import org.melodist.model.AudioQualityTier
import org.melodist.playback.PlaybackManager

@Composable
fun SettingsPlaybackSection(
    settings: AppSettings,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var showQualityDialog by remember { mutableStateOf(false) }
    var showCellularQualityDialog by remember { mutableStateOf(false) }
    var showFontSizeDialog by remember { mutableStateOf(false) }

    val usbBitPerfectStatus by PlaybackManager.usbBitPerfectStatus.collectAsState()

    val usbSubtitle =
        when {
            !settings.enableUsbBitPerfect || !usbBitPerfectStatus.isConnected -> {
                "可能无法兼容全部设备"
            }

            usbBitPerfectStatus.isStreaming && usbBitPerfectStatus.sampleRate > 0 -> {
                val rateFormatted =
                    if (usbBitPerfectStatus.sampleRate >= 1000) {
                        val khz = usbBitPerfectStatus.sampleRate / 1000.0
                        if (khz % 1.0 == 0.0) "${khz.toInt()}kHz" else "${khz}kHz"
                    } else {
                        "${usbBitPerfectStatus.sampleRate}Hz"
                    }
                val bitDepthStr = if (usbBitPerfectStatus.bitDepth > 0) "${usbBitPerfectStatus.bitDepth}bit / " else ""
                "已连接: ${usbBitPerfectStatus.deviceName ?: "USB 音频设备"} ($bitDepthStr$rateFormatted)"
            }

            else -> {
                "已连接: ${usbBitPerfectStatus.deviceName ?: "USB 音频设备"}"
            }
        }

    Column(modifier = modifier) {
        SettingsGroupTitle(title = "播放与音质")
        SettingsGroupCard {
            SettingsClickableRow(
                icon = Icons.Rounded.HighQuality,
                title = "默认优先音质",
                subtitle = getQualityTierDetailedLabel(settings.preferredQualityTier),
                onClick = { showQualityDialog = true },
            )

            SettingsClickableRow(
                icon = Icons.Rounded.SignalCellularAlt,
                title = "移动网络音质",
                subtitle = getQualityTierDetailedLabel(settings.cellularQualityTier),
                onClick = { showCellularQualityDialog = true },
            )

            SettingsSwitchRow(
                icon = Icons.Rounded.Usb,
                title = "USB独占输出",
                subtitle = usbSubtitle,
                checked = settings.enableUsbBitPerfect,
                onCheckedChange = {
                    AppSettingsManager.setEnableUsbBitPerfect(it)
                    org.melodist.mobile.usb.UsbAttachComponentManager
                        .setEnabled(context, it)
                    if (it && context is org.melodist.mobile.MainActivity) {
                        context.checkAndRequestUsbAudioPermission(forcePrompt = true)
                    }
                },
            )

            SettingsSwitchRow(
                icon = Icons.Rounded.GraphicEq,
                title = "USB DAC音量控制",
                checked = settings.enableUsbVolumeControl,
                enabled = settings.enableUsbBitPerfect,
                onCheckedChange = {
                    AppSettingsManager.setEnableUsbVolumeControl(it)
                },
            )

            SettingsSwitchRow(
                icon = Icons.Rounded.GraphicEq,
                title = "响度均衡",
                subtitle = "USB 独占输出时不生效",
                checked = settings.enableLoudnessNormalization,
                onCheckedChange = {
                    AppSettingsManager.setEnableLoudnessNormalization(it)
                },
            )

            SettingsSwitchRow(
                icon = Icons.Rounded.Layers,
                title = "与其他应用同时播放",
                subtitle = "不处于 USB 独占输出时生效",
                checked = settings.allowSimultaneousPlayback,
                onCheckedChange = {
                    AppSettingsManager.setAllowSimultaneousPlayback(it)
                },
            )

            var isBatteryWhitelisted by remember {
                val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
            }
            val batteryLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            androidx.compose.runtime.DisposableEffect(batteryLifecycleOwner) {
                val observer =
                    androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                            val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                            isBatteryWhitelisted = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                        }
                    }
                batteryLifecycleOwner.lifecycle.addObserver(observer)
                onDispose { batteryLifecycleOwner.lifecycle.removeObserver(observer) }
            }
            SettingsClickableRow(
                icon = Icons.Rounded.BatteryChargingFull,
                title = "后台优化",
                subtitle =
                    if (isBatteryWhitelisted) {
                        "已加入电池优化白名单"
                    } else {
                        "未加入电池优化白名单"
                    },
                onClick = {
                    try {
                        val intent =
                            if (!isBatteryWhitelisted) {
                                android.content
                                    .Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                    .apply {
                                        data = android.net.Uri.parse("package:${context.packageName}")
                                    }
                            } else {
                                android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            }
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        try {
                            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
                        } catch (e: Exception) {
                            Log.w("SettingsPlaybackSection", "Operation failed", e)
                        }
                    }
                },
            )

            SettingsFloatingAcrRow()
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 歌词分组
        SettingsGroupTitle(title = "歌词")
        SettingsGroupCard {
            val isHyperOs3 = remember(context) { HyperOsCapability.isHyperOs3(context) }
            if (isHyperOs3) {
                var shizukuStatus by remember { mutableStateOf(ShizukuXmsfBypass.getAuthStatus()) }
                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer =
                        LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) {
                                val updated = ShizukuXmsfBypass.getAuthStatus()
                                if (updated != shizukuStatus) {
                                    shizukuStatus = updated
                                    if (updated == ShizukuAuthStatus.GRANTED) {
                                        LyricIslandCoordinator.onShizukuPermissionChanged()
                                    }
                                }
                            }
                        }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val hasFocusPermission =
                    remember(context) { HyperOsCapability.hasFocusPermission(context) }
                val shizukuText =
                    when (shizukuStatus) {
                        ShizukuAuthStatus.GRANTED -> "Shizuku 已授权"
                        ShizukuAuthStatus.NOT_GRANTED -> "Shizuku 未授权"
                        ShizukuAuthStatus.UNAVAILABLE -> "Shizuku 未启动"
                    }
                val hyperIslandSubtitle =
                    when {
                        !HyperOsCapability.hasNotificationPermission(context) -> {
                            "缺少通知权限，无法显示超级岛歌词"
                        }

                        hasFocusPermission -> {
                            "已获焦点权限 · $shizukuText"
                        }

                        shizukuStatus == ShizukuAuthStatus.GRANTED -> {
                            "$shizukuText，播放时显示歌词"
                        }

                        shizukuStatus == ShizukuAuthStatus.NOT_GRANTED -> {
                            "$shizukuText，开启将申请授权"
                        }

                        else -> {
                            "未检测到 Shizuku，请先启动"
                        }
                    }

                SettingsSwitchRow(
                    icon = Icons.Rounded.MusicNote,
                    title = "Hyper 超级岛",
                    subtitle = hyperIslandSubtitle,
                    checked = settings.enableHyperSuperIsland,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setEnableHyperSuperIsland(enabled)
                        if (enabled) {
                            shizukuStatus = ShizukuXmsfBypass.getAuthStatus()
                            if (shizukuStatus == ShizukuAuthStatus.NOT_GRANTED) {
                                ShizukuXmsfBypass.requestPermission { granted ->
                                    shizukuStatus = ShizukuXmsfBypass.getAuthStatus()
                                    if (granted) {
                                        LyricIslandCoordinator.onShizukuPermissionChanged()
                                    }
                                }
                            }
                        }
                    },
                )
            }

            val supportsLiveUpdate =
                remember { HyperOsCapability.isLiveUpdateSupported() }
            SettingsSwitchRow(
                icon = Icons.Rounded.MusicNote,
                title = "实况歌词",
                subtitle = if (supportsLiveUpdate) null else "需 Android 16+",
                checked = supportsLiveUpdate && settings.enableLiveUpdateLyrics,
                enabled = supportsLiveUpdate,
                onCheckedChange = { AppSettingsManager.setEnableLiveUpdateLyrics(it) },
            )

            SettingsSwitchRow(
                icon = Icons.Rounded.Translate,
                title = "歌词翻译",
                checked = settings.showBilingualLyrics,
                onCheckedChange = { AppSettingsManager.setShowBilingualTranslation(it) },
            )

            SettingsSwitchRow(
                icon = Icons.Rounded.Translate,
                title = "歌词音译",
                subtitle = "显示日韩等外语歌曲罗马音 / 音译",
                checked = settings.showRomajiLyrics,
                onCheckedChange = { AppSettingsManager.setShowRomajiLyrics(it) },
            )

            if (settings.showBilingualLyrics) {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Translate,
                    title = "实况仅显示翻译",
                    subtitle = "同时作用于超级岛",
                    checked = settings.islandLyricTransOnly,
                    onCheckedChange = { AppSettingsManager.setIslandLyricTransOnly(it) },
                )
            }

            SettingsSwitchRow(
                icon = Icons.Rounded.Sync,
                title = "自动匹配歌词",
                subtitle = "仅对本地与 WebDAV 生效",
                checked = settings.enableAutoMatchLyrics,
                onCheckedChange = { AppSettingsManager.updateAutoMatchLyrics(it) },
            )

            if (settings.enableAutoMatchLyrics) {
                SettingsSwitchRow(
                    icon = Icons.Rounded.MusicNote,
                    title = "忽略内嵌歌词",
                    checked = settings.ignoreEmbeddedLyrics,
                    onCheckedChange = { AppSettingsManager.updateIgnoreEmbeddedLyrics(it) },
                )
            }

            SettingsSwitchRow(
                icon = Icons.Rounded.StayCurrentPortrait,
                title = "歌词界面阻止熄屏",
                checked = settings.keepScreenOnOnLyrics,
                onCheckedChange = { AppSettingsManager.setKeepScreenOnOnLyrics(it) },
            )

            SettingsClickableRow(
                icon = Icons.Rounded.Palette,
                title = "歌词字号",
                subtitle =
                    if (settings.lyricFontSize == LyricFontSize.Custom) {
                        "自定义 (${settings.customLyricFontSizeSp}sp)"
                    } else {
                        "${settings.lyricFontSize.label} (${settings.effectiveLyricTitleSp}sp)"
                    },
                onClick = { showFontSizeDialog = true },
            )
        }
    }

    if (showQualityDialog) {
        AudioQualityBottomSheet(
            currentTier = settings.preferredQualityTier,
            availableTiers = AudioQualityTier.entries.toSet(),
            title = "默认选择音质",
            enforceCellularRestriction = false,
            showSubtitle = false,
            onSelectTier = { tier ->
                AppSettingsManager.setPreferredQualityTier(tier)
                PlaybackManager.setPreferredQualityTier(tier)
            },
            onDismissRequest = { showQualityDialog = false },
        )
    }

    if (showCellularQualityDialog) {
        AudioQualityBottomSheet(
            currentTier = settings.cellularQualityTier,
            availableTiers = AudioQualityTier.entries.toSet(),
            title = "移动网络音质上限",
            enforceCellularRestriction = false,
            showSubtitle = false,
            onSelectTier = { tier ->
                AppSettingsManager.setCellularQualityTier(tier)
            },
            onDismissRequest = { showCellularQualityDialog = false },
        )
    }

    if (showFontSizeDialog) {
        var selectedFont by remember { mutableStateOf(settings.lyricFontSize) }
        var customSp by remember { mutableIntStateOf(settings.customLyricFontSizeSp) }

        val previewTitleSp =
            if (selectedFont == LyricFontSize.Custom) {
                customSp
            } else {
                selectedFont.titleSp
            }
        val previewSubSp =
            if (selectedFont == LyricFontSize.Custom) {
                (customSp * 0.68f).toInt().coerceAtLeast(10)
            } else {
                selectedFont.subSp
            }

        AlertDialog(
            onDismissRequest = { showFontSizeDialog = false },
            title = { Text("选择歌词字号") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    LyricFontSize.entries.forEach { font ->
                        val labelText =
                            if (font == LyricFontSize.Custom) {
                                "${font.label} (${customSp}sp)"
                            } else {
                                "${font.label} (${font.spValue}sp)"
                            }
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedFont = font
                                        if (font != LyricFontSize.Custom) {
                                            AppSettingsManager.setLyricFontSize(font)
                                        } else {
                                            AppSettingsManager.setCustomLyricFontSize(customSp)
                                        }
                                    }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedFont == font,
                                onClick = {
                                    selectedFont = font
                                    if (font != LyricFontSize.Custom) {
                                        AppSettingsManager.setLyricFontSize(font)
                                    } else {
                                        AppSettingsManager.setCustomLyricFontSize(customSp)
                                    }
                                },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = labelText,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }

                    if (selectedFont == LyricFontSize.Custom) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "字号微调: ${customSp}sp",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        if (customSp > 14) {
                                            customSp -= 1
                                            AppSettingsManager.setCustomLyricFontSize(customSp)
                                        }
                                    },
                                    enabled = customSp > 14,
                                ) {
                                    Icon(Icons.Rounded.Remove, contentDescription = "减小字号")
                                }
                                IconButton(
                                    onClick = {
                                        if (customSp < 48) {
                                            customSp += 1
                                            AppSettingsManager.setCustomLyricFontSize(customSp)
                                        }
                                    },
                                    enabled = customSp < 48,
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = "增大字号")
                                }
                            }
                        }

                        val lyricSliderState =
                            rememberSliderState(
                                value = customSp.toFloat(),
                                steps = 33,
                                trackRange = 14f..48f,
                            )
                        LaunchedEffect(customSp) {
                            if (lyricSliderState.value.toInt() != customSp) {
                                lyricSliderState.value = customSp.toFloat()
                            }
                        }

                        Slider(
                            state = lyricSliderState,
                            onValueChange = {
                                customSp = it.toInt().coerceIn(14, 48)
                                AppSettingsManager.setCustomLyricFontSize(customSp)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // 实时预览卡片
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "歌词效果实时预览",
                                fontSize = previewTitleSp.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Lyrics Preview Translation",
                                fontSize = previewSubSp.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFontSizeDialog = false }) {
                    Text("完成")
                }
            },
        )
    }
}
