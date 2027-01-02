package org.melodist.mobile.ui.acr

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * 无 UI 的识曲控制器。挂载到 Composition 后，检查麦克风权限并自动触发识别。
 */
@Composable
fun AcrRecognitionController(
    onStartRecognition: () -> Unit,
    onPermissionDenied: () -> Unit,
    onDisposeCleanup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val currentOnStartRecognition by rememberUpdatedState(onStartRecognition)
    val currentOnPermissionDenied by rememberUpdatedState(onPermissionDenied)
    val currentOnDisposeCleanup by rememberUpdatedState(onDisposeCleanup)
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    DisposableEffect(Unit) {
        onDispose {
            currentOnDisposeCleanup()
        }
    }

    val micPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { isGranted ->
            if (isGranted) {
                currentOnStartRecognition()
            } else {
                currentOnPermissionDenied()
                currentOnDismiss()
            }
        }

    LaunchedEffect(Unit) {
        val hasPermission =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED

        if (hasPermission) {
            currentOnStartRecognition()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
