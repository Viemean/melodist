package org.melodist.mobile.ui.settings.sections

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.melodist.mobile.acr.AcrOverlayService
import org.melodist.mobile.acr.AcrProjectionPermissionActivity
import org.melodist.mobile.ui.settings.SettingsSwitchRow
import org.melodist.core.ui.R as CoreUiR

@Composable
internal fun SettingsFloatingAcrRow() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

    val context = LocalContext.current
    val isOverlayRunning by AcrOverlayService.isRunning.collectAsState()

    var pendingAfterOverlaySettings by remember { mutableStateOf(false) }

    val projectionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                AcrOverlayService.start(context.applicationContext, result.resultCode, data)
            } else {
                Toast.makeText(context, "未授予系统内录权限，无法开启悬浮识曲", Toast.LENGTH_SHORT).show()
            }
        }

    fun launchProjectionRequest() {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(AcrProjectionPermissionActivity.createScreenCaptureIntent(manager))
    }

    val recordAudioLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (granted) {
                launchProjectionRequest()
            } else {
                Toast.makeText(context, "需要音频采集权限才能开启内录识曲", Toast.LENGTH_SHORT).show()
            }
        }

    fun proceedAfterOverlayPermission() {
        val hasAudioPermission =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        if (hasAudioPermission) {
            launchProjectionRequest()
        } else {
            recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && pendingAfterOverlaySettings) {
                    pendingAfterOverlaySettings = false
                    if (Settings.canDrawOverlays(context)) {
                        proceedAfterOverlayPermission()
                    } else {
                        Toast.makeText(context, "未开启悬浮窗权限", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SettingsSwitchRow(
        icon = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_graphic_eq),
        title = "听歌识曲悬浮窗",
        subtitle = "仅支持内录",
        checked = isOverlayRunning,
        onCheckedChange = { enabled ->
            if (!enabled) {
                AcrOverlayService.stop(context.applicationContext)
                return@SettingsSwitchRow
            }
            if (!Settings.canDrawOverlays(context)) {
                pendingAfterOverlaySettings = true
                Toast.makeText(context, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                try {
                    val intent =
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        )
                    context.startActivity(intent)
                } catch (_: Exception) {
                    pendingAfterOverlaySettings = false
                    Toast.makeText(context, "无法打开悬浮窗权限设置", Toast.LENGTH_SHORT).show()
                }
            } else {
                proceedAfterOverlayPermission()
            }
        },
    )
}
