package org.melodist.mobile.acr

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.acr.AcousticFingerprintExtractor
import org.melodist.api.acr.AcousticRecognizeClient
import org.melodist.data.acr.AudioRecordingManager
import org.melodist.mobile.R
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager
import java.lang.ref.WeakReference

/**
 * 系统音频内录听歌识曲悬浮窗前台服务。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class AcrOverlayService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recordingManager = AudioRecordingManager()
    private val recognizeClient = AcousticRecognizeClient()

    private var overlayView: AcrFloatingOverlayView? = null
    private var mediaProjection: MediaProjection? = null
    private var recognitionJob: Job? = null
    private var transitionJob: Job? = null
    private var isForegroundStarted = false
    private var isAwaitingReauth = false

    private val projectionCallback = ProjectionCallback(this)

    private fun handleProjectionStopped() {
        Log.i(TAG, "MediaProjection stopped by system")
        val projection = mediaProjection
        mediaProjection = null
        if (projection != null) {
            try {
                projection.unregisterCallback(projectionCallback)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister MediaProjection callback on stop", e)
            }
        }
        if (recognitionJob?.isActive == true) {
            cancelRecognition(showMessage = "内录权限已失效")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopOverlayAndSelf()
                return START_NOT_STICKY
            }

            ACTION_PROJECTION_DENIED -> {
                isAwaitingReauth = false
                if (!isForegroundStarted && overlayView == null) {
                    stopSelf()
                } else {
                    showTransientFailure("未授予系统内录权限")
                }
                return START_NOT_STICKY
            }

            ACTION_START, ACTION_UPDATE_PROJECTION -> {
                if (!ensureForegroundStarted()) {
                    stopOverlayAndSelf()
                    return START_NOT_STICKY
                }
                if (!Settings.canDrawOverlays(this)) {
                    Log.w(TAG, "Overlay permission missing, stopping service")
                    stopOverlayAndSelf()
                    return START_NOT_STICKY
                }
                if (!ensureOverlayAttached()) {
                    stopOverlayAndSelf()
                    return START_NOT_STICKY
                }

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = getParcelableIntentExtra(intent, EXTRA_RESULT_DATA)
                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    initMediaProjection(resultCode, resultData)
                }

                _isRunning.value = true
                if (intent.action == ACTION_UPDATE_PROJECTION) {
                    isAwaitingReauth = false
                    if (mediaProjection != null) {
                        startInternalRecognition(allowReauth = false)
                    } else {
                        showTransientFailure("无法启动系统内录")
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureForegroundStarted(): Boolean {
        if (isForegroundStarted) return true
        return try {
            ensureNotificationChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start foreground service for ACR overlay", e)
            false
        }
    }

    private fun ensureOverlayAttached(): Boolean {
        val existing = overlayView
        if (existing != null) return true
        val view =
            AcrFloatingOverlayView(
                context = this,
                onIconClick = { onOverlayIconTapped() },
                onCancelClick = { cancelRecognition() },
                onPlayClick = { song -> onPlayRecognizedSong(song) },
                onCollapseClick = { collapseToIcon() },
                onDismissOverlay = { stopOverlayAndSelf() },
            )
        if (!view.show()) {
            return false
        }
        overlayView = view
        return true
    }

    private fun initMediaProjection(
        resultCode: Int,
        resultData: Intent,
    ) {
        releaseMediaProjection()
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(projectionCallback, mainHandler)
            mediaProjection = projection
            Log.i(TAG, "MediaProjection acquired for floating ACR session")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to obtain MediaProjection", e)
            mediaProjection = null
        }
    }

    private fun onOverlayIconTapped() {
        if (recognitionJob?.isActive == true || isAwaitingReauth) return
        transitionJob?.cancel()
        transitionJob = null

        val currentProjection = mediaProjection
        if (currentProjection != null) {
            startInternalRecognition()
        } else {
            requestProjectionReauth()
        }
    }

    private fun requestProjectionReauth() {
        isAwaitingReauth = true
        try {
            AcrProjectionPermissionActivity.launch(this)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch projection permission activity", e)
            isAwaitingReauth = false
            showTransientFailure("无法发起系统内录授权")
        }
    }

    private fun startInternalRecognition(allowReauth: Boolean = true) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            showTransientFailure("未授予麦克风/音频录制权限")
            return
        }
        val projection = mediaProjection
        if (projection == null) {
            if (allowReauth) {
                requestProjectionReauth()
            } else {
                showTransientFailure("无法启动系统内录")
            }
            return
        }

        val started = recordingManager.startWithMediaProjection(projection)
        if (!started) {
            // 系统收回投影会话时需释放旧句柄并重新申请授权
            releaseMediaProjection()
            if (allowReauth) {
                requestProjectionReauth()
            } else {
                showTransientFailure("系统内录启动失败")
            }
            return
        }

        overlayView?.updateState(FloatingAcrState.Listening(0f))

        recognitionJob?.cancel()
        recognitionJob =
            serviceScope.launch {
                val startTime = System.currentTimeMillis()
                val sessionUniqueId = startTime
                var nextProbeIndex = 0
                var isSearching = false
                var lastSearchFinishTime = 0L

                while (isActive) {
                    delay(100)
                    val elapsedMs = System.currentTimeMillis() - startTime
                    overlayView?.updateState(
                        FloatingAcrState.Listening(
                            audioEnergy = recordingManager.audioEnergy.value,
                        ),
                    )

                    val canLaunchProbe =
                        !isSearching &&
                            nextProbeIndex < PROBE_MILESTONES.size &&
                            elapsedMs >= PROBE_MILESTONES[nextProbeIndex] &&
                            (System.currentTimeMillis() - lastSearchFinishTime >= MIN_REQUEST_GAP_MS)

                    if (canLaunchProbe) {
                        val milestone = PROBE_MILESTONES[nextProbeIndex]
                        nextProbeIndex++
                        isSearching = true
                        launch {
                            try {
                                val raw = withContext(Dispatchers.Default) { recordingManager.getRawSnapshotSamples() }
                                val hasSignal = recordingManager.hasMeaningfulSignal()
                                val result =
                                    if (raw.isEmpty()) {
                                        null
                                    } else {
                                        val pcm8k =
                                            withContext(Dispatchers.Default) {
                                                AcousticFingerprintExtractor.downsample16kTo8k(raw)
                                            }
                                        withContext(Dispatchers.IO) {
                                            recognizeClient.searchPcm(pcm8k, sessionUniqueId)
                                        }
                                    }

                                Log.i(
                                    TAG,
                                    "probe milestone=${milestone}ms samples=${raw.size} hasSignal=$hasSignal " +
                                        "success=${result?.success} inlier=${result?.inlier} title=${result?.title}",
                                )

                                val matchedSong = result?.song
                                val accepted =
                                    result != null &&
                                        result.success &&
                                        matchedSong != null &&
                                        result.inlier >= MIN_INLIER

                                if (accepted && isActive) {
                                    handleRecognitionSuccess(matchedSong)
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.w(TAG, "Floating ACR probe failed", e)
                            } finally {
                                lastSearchFinishTime = System.currentTimeMillis()
                                isSearching = false
                            }
                        }
                    }

                    if (elapsedMs >= MAX_DURATION_MS) {
                        val hasSignal = recordingManager.hasMeaningfulSignal()
                        val sampleCount = recordingManager.getRawSnapshotSamples().size
                        withContext(Dispatchers.IO) {
                            recordingManager.stop()
                        }
                        Log.i(TAG, "timeout samples=$sampleCount hasSignal=$hasSignal")
                        val msg = if (hasSignal) "未识别到匹配歌曲" else "未检测到可内录音频"
                        showTransientFailure(msg)
                        return@launch
                    }
                }
            }
    }

    private fun handleRecognitionSuccess(song: Song) {
        recognitionJob?.cancel()
        recognitionJob = null
        // 仅停止采集以保留 MediaProjection 会话供后续复用
        serviceScope.launch(Dispatchers.IO) { recordingManager.stop() }

        transitionJob?.cancel()
        overlayView?.updateState(FloatingAcrState.ExpandedResult(song))
        transitionJob =
            serviceScope.launch {
                delay(RESULT_AUTO_COLLAPSE_MS)
                overlayView?.updateState(FloatingAcrState.Collapsed)
            }
    }

    private fun cancelRecognition(showMessage: String? = null) {
        recognitionJob?.cancel()
        recognitionJob = null
        serviceScope.launch(Dispatchers.IO) { recordingManager.stop() }
        if (showMessage.isNullOrBlank()) {
            collapseToIcon()
        } else {
            showTransientFailure(showMessage)
        }
    }

    private fun showTransientFailure(message: String) {
        transitionJob?.cancel()
        transitionJob =
            serviceScope.launch {
                overlayView?.updateState(FloatingAcrState.Failed(message))
                delay(FAILURE_BANNER_DURATION_MS)
                overlayView?.updateState(FloatingAcrState.Collapsed)
            }
    }

    private fun collapseToIcon() {
        transitionJob?.cancel()
        transitionJob = null
        overlayView?.updateState(FloatingAcrState.Collapsed)
    }

    private fun onPlayRecognizedSong(song: Song) {
        PlaybackManager.playSong(song)
        collapseToIcon()
    }

    private fun releaseMediaProjection() {
        val projection = mediaProjection ?: return
        mediaProjection = null
        try {
            projection.unregisterCallback(projectionCallback)
        } catch (_: Exception) {
        }
        try {
            projection.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to stop MediaProjection", e)
        }
    }

    private fun stopOverlayAndSelf() {
        recognitionJob?.cancel()
        recognitionJob = null
        transitionJob?.cancel()
        transitionJob = null
        CoroutineScope(Dispatchers.IO).launch { recordingManager.stop() }
        releaseMediaProjection()
        overlayView?.dismiss()
        overlayView = null
        _isRunning.value = false
        if (isForegroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        stopOverlayAndSelf()
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private class ProjectionCallback(
        service: AcrOverlayService,
    ) : MediaProjection.Callback() {
        private val serviceRef = WeakReference(service)

        override fun onStop() {
            serviceRef.get()?.handleProjectionStopped()
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                "听歌识别悬浮窗",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "系统音频内录听歌识曲运行状态"
                setShowBadge(false)
            }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent =
            Intent(this, AcrOverlayService::class.java).apply {
                action = ACTION_STOP
            }
        val stopPendingIntent =
            PendingIntent.getService(
                this,
                0,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shortcut_recognize)
            .setContentTitle("听歌识别悬浮窗已开启")
            .setContentText("点击悬浮图标可识别系统内录音频")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "关闭悬浮窗", stopPendingIntent)
            .build()
    }

    @Suppress("DEPRECATION")
    private fun getParcelableIntentExtra(
        intent: Intent,
        key: String,
    ): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Intent::class.java)
        } else {
            intent.getParcelableExtra(key)
        }

    companion object {
        private const val TAG = "AcrOverlayService"
        private const val CHANNEL_ID = "acr_overlay_channel"
        private const val NOTIFICATION_ID = 10917

        private const val ACTION_START = "org.melodist.mobile.acr.ACTION_START"
        private const val ACTION_UPDATE_PROJECTION = "org.melodist.mobile.acr.ACTION_UPDATE_PROJECTION"
        private const val ACTION_PROJECTION_DENIED = "org.melodist.mobile.acr.ACTION_PROJECTION_DENIED"
        private const val ACTION_STOP = "org.melodist.mobile.acr.ACTION_STOP"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"

        private val PROBE_MILESTONES = listOf(3000L, 5500L, 8500L, 12000L)
        private const val MAX_DURATION_MS = 15000L
        private const val MIN_INLIER = 10
        private const val MIN_REQUEST_GAP_MS = 300L
        private const val RESULT_AUTO_COLLAPSE_MS = 8000L
        private const val FAILURE_BANNER_DURATION_MS = 1800L

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(
            context: Context,
            resultCode: Int,
            resultData: Intent,
        ) {
            if (!Settings.canDrawOverlays(context)) return
            val intent =
                Intent(context, AcrOverlayService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_RESULT_CODE, resultCode)
                    putExtra(EXTRA_RESULT_DATA, resultData)
                }
            context.startForegroundService(intent)
        }

        fun updateProjectionAndStart(
            context: Context,
            resultCode: Int,
            resultData: Intent,
        ) {
            if (!Settings.canDrawOverlays(context)) return
            val intent =
                Intent(context, AcrOverlayService::class.java).apply {
                    action = ACTION_UPDATE_PROJECTION
                    putExtra(EXTRA_RESULT_CODE, resultCode)
                    putExtra(EXTRA_RESULT_DATA, resultData)
                }
            context.startForegroundService(intent)
        }

        fun notifyProjectionDenied(context: Context) {
            if (!_isRunning.value) return
            val intent =
                Intent(context, AcrOverlayService::class.java).apply {
                    action = ACTION_PROJECTION_DENIED
                }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            val intent =
                Intent(context, AcrOverlayService::class.java).apply {
                    action = ACTION_STOP
                }
            context.startService(intent)
        }
    }
}
