package org.melodist.mobile.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.sendPrivateMessage
import org.melodist.data.MessageCenterCacheManager

class DirectMessageReplyReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != DirectMessageNotifier.ACTION_DIRECT_REPLY) return
        val replyText =
            RemoteInput
                .getResultsFromIntent(intent)
                ?.getCharSequence(DirectMessageNotifier.KEY_TEXT_REPLY)
                ?.toString()
                ?.trim()
                .orEmpty()
        if (replyText.isEmpty()) return

        val sessionId = intent.getStringExtra(DirectMessageNotifier.EXTRA_SESSION_ID).orEmpty()
        val userId = intent.getStringExtra(DirectMessageNotifier.EXTRA_USER_ID).orEmpty()
        val lastMsgId = intent.getStringExtra(DirectMessageNotifier.EXTRA_LAST_MSG_ID).orEmpty()
        val lastMsgSeq = intent.getLongExtra(DirectMessageNotifier.EXTRA_LAST_MSG_SEQ, 0L)
        val notificationId = intent.getIntExtra(DirectMessageNotifier.EXTRA_NOTIFICATION_ID, 0)
        if (userId.isBlank()) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val apiService = MusicApiService.shared
                val ok =
                    apiService.sendPrivateMessage(
                        userId = userId,
                        content = replyText,
                        sessionId = sessionId,
                        lastId = lastMsgId,
                        lastMsgSeq = lastMsgSeq,
                    )
                if (ok) {
                    val sessionKey = sessionId.ifBlank { userId }
                    DirectMessageNotifier.recordKnownSessionMarker(
                        sessionKey = sessionKey,
                        marker = if (lastMsgSeq > 0L) lastMsgSeq + 1L else System.currentTimeMillis(),
                    )
                    DirectMessageNotifier.onUserReplied()
                    MessageCenterCacheManager.refreshSessions(
                        apiService = apiService,
                        forceRefresh = true,
                        silent = true,
                    )
                    if (notificationId != 0) {
                        NotificationManagerCompat.from(appContext).cancel(notificationId)
                    }
                    mainHandler.post {
                        Toast.makeText(appContext, "已回复", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    if (notificationId != 0) {
                        NotificationManagerCompat.from(appContext).cancel(notificationId)
                    }
                    mainHandler.post {
                        Toast.makeText(appContext, "回复失败，请进入应用重试", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.w("DirectMessageReply", "Failed to send direct reply", e)
                if (notificationId != 0) {
                    NotificationManagerCompat.from(appContext).cancel(notificationId)
                }
                mainHandler.post {
                    Toast.makeText(appContext, "回复失败", Toast.LENGTH_SHORT).show()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
