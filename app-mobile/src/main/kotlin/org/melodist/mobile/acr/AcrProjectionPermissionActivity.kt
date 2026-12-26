package org.melodist.mobile.acr

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi

/**
 * MediaProjection 授权中转页，获取结果后回传给 AcrOverlayService。
 */
class AcrProjectionPermissionActivity : Activity() {
    private var resultDelivered = false
    private var requestLaunched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            finish()
            return
        }
        requestLaunched = savedInstanceState?.getBoolean(KEY_LAUNCHED, false) ?: false
        if (!requestLaunched) {
            requestLaunched = true
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(createScreenCaptureIntent(projectionManager), REQUEST_CODE_PROJECTION)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_LAUNCHED, requestLaunched)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_PROJECTION) {
            resultDelivered = true
            if (resultCode == RESULT_OK && data != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                AcrOverlayService.updateProjectionAndStart(
                    context = applicationContext,
                    resultCode = resultCode,
                    resultData = data,
                )
            } else {
                AcrOverlayService.notifyProjectionDenied(applicationContext)
            }
        }
        finish()
    }

    override fun onDestroy() {
        if (isFinishing && !resultDelivered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            AcrOverlayService.notifyProjectionDenied(applicationContext)
        }
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_CODE_PROJECTION = 10917
        private const val KEY_LAUNCHED = "key_projection_launched"

        fun createScreenCaptureIntent(manager: MediaProjectionManager): Intent =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }

        @RequiresApi(Build.VERSION_CODES.Q)
        fun launch(context: Context) {
            val intent =
                Intent(context, AcrProjectionPermissionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        }
    }
}
