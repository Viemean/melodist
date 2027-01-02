package org.melodist.mobile.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.PRIVATE_MSG_TYPE_IMAGE
import org.melodist.api.UserProfile
import org.melodist.api.UserSession
import org.melodist.data.AppLifecycleManager
import org.melodist.data.AppSettingsManager
import org.melodist.data.MessageCenterCacheManager
import org.melodist.mobile.MainActivity
import org.melodist.mobile.ui.navigation.QqMusicLinkNavigator
import org.melodist.model.ListenTogetherMember
import org.melodist.model.MessageSession
import org.melodist.model.MessageUser
import org.melodist.model.PrivateMessageItem
import org.melodist.playback.ListenTogetherManager
import org.melodist.playback.PlaybackManager
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

private data class PollSchedule(
    val accountUin: String,
    val intervalMs: Long,
    val isLoggedIn: Boolean,
    val allowBackgroundPoll: Boolean,
    val delayFirstPoll: Boolean,
)

data class PendingDirectChatTarget(
    val sessionId: String,
    val userId: String,
)

data class IncomingListenTogetherInvite(
    val id: String,
    val songName: String,
    val senderNick: String,
    val coverUrl: String,
    val shareUrl: String,
    val receivedAtMs: Long = System.currentTimeMillis(),
)

object DirectMessageNotifier {
    private const val TAG = "DirectMessageNotifier"
    const val CHANNEL_ID = "melodist_direct_messages"
    const val ACTION_OPEN_DIRECT_CHAT = "org.melodist.mobile.action.OPEN_DIRECT_CHAT"
    const val ACTION_JOIN_LISTEN_TOGETHER = "org.melodist.mobile.action.JOIN_LISTEN_TOGETHER"
    const val ACTION_DIRECT_REPLY = "org.melodist.mobile.action.DIRECT_REPLY"

    const val KEY_TEXT_REPLY = "key_direct_message_reply"
    const val EXTRA_SESSION_ID = "extra_session_id"
    const val EXTRA_USER_ID = "extra_user_id"
    const val EXTRA_USER_NICK = "extra_user_nick"
    const val EXTRA_LAST_MSG_ID = "extra_last_msg_id"
    const val EXTRA_LAST_MSG_SEQ = "extra_last_msg_seq"
    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    const val EXTRA_LISTEN_TOGETHER_URL = "extra_listen_together_url"

    private const val REPLY_BOOST_POLL_INTERVAL_MS = 10_000L
    private const val REPLY_BOOST_EMPTY_LIMIT = 3
    private const val FOREGROUND_POLL_INTERVAL_MS = 20_000L
    private const val PLAYING_BACKGROUND_POLL_INTERVAL_MS = 20_000L
    private const val BACKGROUND_JOB_PERIOD_MS = 15 * 60 * 1000L
    private const val BACKGROUND_JOB_ID = 41901
    private const val PREFS_NAME = "direct_message_notifier_state"
    private const val PREF_KEY_ACCOUNT = "baseline_account"
    private const val PREF_MARKER_PREFIX = "marker_"
    private const val OFFICIAL_USER_TYPE = 21
    private const val NOTIFICATION_ID_BASE = 41000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val apiService = MusicApiService.shared
    private val knownMarkers = ConcurrentHashMap<String, Long>()
    private val markerClaimLock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var isInitialized = false

    @Volatile
    private var baselineInitializedForUin: String = ""

    @Volatile
    private var activeChatSessionId: String? = null

    @Volatile
    private var activeChatUserId: String? = null

    private var pollJob: Job? = null

    private val replyBoostRemaining = MutableStateFlow(0)
    private val _pendingOpenChat = MutableStateFlow<PendingDirectChatTarget?>(null)
    val pendingOpenChat: StateFlow<PendingDirectChatTarget?> = _pendingOpenChat.asStateFlow()

    private val _incomingListenTogetherInvite = MutableStateFlow<IncomingListenTogetherInvite?>(null)
    val incomingListenTogetherInvite: StateFlow<IncomingListenTogetherInvite?> =
        _incomingListenTogetherInvite.asStateFlow()

    fun init(context: Context) {
        if (isInitialized) return
        isInitialized = true
        val app = context.applicationContext
        appContext = app
        ensureNotificationChannel(app)

        ListenTogetherManager.onBackgroundPartnerMessage = { partner, sessionId, message ->
            scope.launch {
                notifyListenTogetherPartnerMessage(app, partner, sessionId, message)
            }
        }
        ListenTogetherManager.onBackgroundRoomEvent = { text ->
            scope.launch(Dispatchers.Main) {
                Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
            }
        }

        scope.launch {
            combine(
                AppLifecycleManager.isForeground,
                PlaybackManager.isPlaying,
                UserSession.profileFlow,
                replyBoostRemaining,
                AppSettingsManager.settings.map { it.enableBackgroundMessageNotification }.distinctUntilChanged(),
            ) { isForeground, isPlaying, profile, boostRemaining, allowBackground ->
                val activeUin = profile.uin.ifBlank { profile.encryptedUin }
                val isBoost = activeUin.isNotBlank() && boostRemaining > 0 && (isForeground || allowBackground)
                val intervalMs =
                    when {
                        activeUin.isBlank() -> 0L
                        isBoost -> REPLY_BOOST_POLL_INTERVAL_MS
                        isForeground -> FOREGROUND_POLL_INTERVAL_MS
                        allowBackground && isPlaying -> PLAYING_BACKGROUND_POLL_INTERVAL_MS
                        else -> 0L
                    }
                PollSchedule(
                    accountUin = activeUin,
                    intervalMs = intervalMs,
                    isLoggedIn = activeUin.isNotBlank(),
                    allowBackgroundPoll = allowBackground,
                    delayFirstPoll = isBoost,
                )
            }.distinctUntilChanged()
                .collect { schedule ->
                    if (schedule.isLoggedIn) {
                        ensureMarkersLoadedFromDisk(app, schedule.accountUin)
                        if (schedule.allowBackgroundPoll) {
                            scheduleBackgroundJob(app)
                        } else {
                            cancelBackgroundJob(app)
                        }
                    } else {
                        knownMarkers.clear()
                        baselineInitializedForUin = ""
                        replyBoostRemaining.value = 0
                        cancelBackgroundJob(app)
                    }

                    if (schedule.intervalMs > 0L) {
                        restartPolling(
                            accountUin = schedule.accountUin,
                            intervalMs = schedule.intervalMs,
                            delayFirstPoll = schedule.delayFirstPoll,
                        )
                    } else {
                        stopPolling()
                    }
                }
        }
    }

    fun onUserReplied() {
        if (!UserSession.isLoggedIn) return
        replyBoostRemaining.value = REPLY_BOOST_EMPTY_LIMIT
    }

    fun setActiveChat(
        sessionId: String?,
        userId: String?,
    ) {
        activeChatSessionId = sessionId?.takeIf { it.isNotBlank() }
        activeChatUserId = userId?.takeIf { it.isNotBlank() }
        val ctx = appContext ?: return
        val key = sessionId?.takeIf { it.isNotBlank() } ?: userId?.takeIf { it.isNotBlank() } ?: return
        NotificationManagerCompat.from(ctx).cancel(notificationIdForKey(key))
    }

    fun requestOpenChat(
        sessionId: String,
        userId: String,
    ) {
        if (sessionId.isBlank() && userId.isBlank()) return
        _pendingOpenChat.value = PendingDirectChatTarget(sessionId = sessionId, userId = userId)
    }

    fun consumePendingOpenChat(target: PendingDirectChatTarget) {
        if (_pendingOpenChat.value == target) {
            _pendingOpenChat.value = null
        }
    }

    fun dismissIncomingListenTogetherInvite(invite: IncomingListenTogetherInvite) {
        if (_incomingListenTogetherInvite.value == invite) {
            _incomingListenTogetherInvite.value = null
        }
    }

    fun recordKnownSessionMarker(
        sessionKey: String,
        marker: Long,
    ) {
        if (sessionKey.isBlank() || marker <= 0L) return
        val prev = knownMarkers[sessionKey] ?: 0L
        if (marker > prev) {
            knownMarkers[sessionKey] = marker
            appContext?.let { ctx ->
                ctx
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong("$PREF_MARKER_PREFIX$sessionKey", marker)
                    .apply()
            }
        }
    }

    suspend fun pollOnceFromBackgroundJob(context: Context) {
        if (!AppSettingsManager.settings.value.enableBackgroundMessageNotification) return
        val app = context.applicationContext
        if (appContext == null) {
            appContext = app
            ensureNotificationChannel(app)
        }
        val profile = UserSession.profile
        val activeUin = profile.uin.ifBlank { profile.encryptedUin }
        if (activeUin.isBlank() || !UserSession.isLoggedIn) return
        if (pollJob?.isActive == true) return
        ensureMarkersLoadedFromDisk(app, activeUin)
        pollOnce(activeUin)
    }

    private fun restartPolling(
        accountUin: String,
        intervalMs: Long,
        delayFirstPoll: Boolean,
    ) {
        pollJob?.cancel()
        pollJob =
            scope.launch {
                if (delayFirstPoll) {
                    delay(intervalMs)
                }
                while (true) {
                    var hasIncoming = false
                    try {
                        hasIncoming = pollOnce(accountUin)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Silent direct message poll failed", e)
                    }
                    val remaining = replyBoostRemaining.value
                    if (remaining > 0) {
                        replyBoostRemaining.value =
                            if (hasIncoming) {
                                REPLY_BOOST_EMPTY_LIMIT
                            } else {
                                (remaining - 1).coerceAtLeast(0)
                            }
                    }
                    delay(intervalMs)
                }
            }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun scheduleBackgroundJob(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(BACKGROUND_JOB_ID) != null) return
        val jobInfo =
            JobInfo
                .Builder(BACKGROUND_JOB_ID, ComponentName(context, DirectMessagePollJobService::class.java))
                .setPeriodic(BACKGROUND_JOB_PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setRequiresBatteryNotLow(true)
                .setPersisted(false)
                .build()
        scheduler.schedule(jobInfo)
    }

    private fun cancelBackgroundJob(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        scheduler.cancel(BACKGROUND_JOB_ID)
    }

    private fun ensureMarkersLoadedFromDisk(
        context: Context,
        accountUin: String,
    ) {
        if (baselineInitializedForUin == accountUin) return
        knownMarkers.clear()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedAccount = prefs.getString(PREF_KEY_ACCOUNT, "").orEmpty()
        if (savedAccount == accountUin) {
            for ((k, v) in prefs.all) {
                if (k.startsWith(PREF_MARKER_PREFIX) && v is Long && v > 0L) {
                    knownMarkers[k.removePrefix(PREF_MARKER_PREFIX)] = v
                }
            }
            baselineInitializedForUin = accountUin
        } else {
            baselineInitializedForUin = ""
        }
    }

    private suspend fun pollOnce(accountUin: String): Boolean {
        val ctx = appContext ?: return false
        if (!UserSession.isLoggedIn) return false
        MessageCenterCacheManager.refreshSessions(
            apiService = apiService,
            forceRefresh = true,
            silent = true,
        )
        val sessions = MessageCenterCacheManager.stateFlow.value.sessions
        val selfProfile = UserSession.profile
        val isFirstBaseline = baselineInitializedForUin != accountUin
        val updatedMarkers = mutableMapOf<String, Long>()
        var hasNewIncoming = false

        for (session in sessions) {
            if (!isHumanDirectSession(session)) continue
            val latest = session.latestMessage ?: continue
            val key = sessionKeyOf(session)
            if (key.isBlank()) continue
            val marker = messageMarker(latest)
            if (marker <= 0L) continue

            val markerKeys =
                buildList {
                    add(key)
                    val encUin = session.user?.encryptUin.orEmpty()
                    if (encUin.isNotBlank() && encUin != key) add(encUin)
                }
            val claimedNew = tryClaimNotificationMarker(markerKeys, marker)
            if (claimedNew) {
                markerKeys.forEach { k -> updatedMarkers[k] = marker }
            }

            if (isFirstBaseline) continue
            if (!claimedNew) continue
            if (isFromSelf(latest, session.user, selfProfile)) continue
            hasNewIncoming = true
            if (isCurrentlyViewingSession(session)) continue

            val foregroundInvite = extractForegroundListenTogetherInvite(session, latest)
            if (foregroundInvite != null && AppLifecycleManager.isForeground.value) {
                if (!isAlreadyInSameRoom(foregroundInvite.shareUrl)) {
                    _incomingListenTogetherInvite.value = foregroundInvite
                }
                continue
            }

            showDirectMessageNotification(ctx, session, latest)
        }

        if (isFirstBaseline || updatedMarkers.isNotEmpty()) {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            if (isFirstBaseline) {
                editor.clear()
                editor.putString(PREF_KEY_ACCOUNT, accountUin)
                for ((k, v) in knownMarkers) {
                    editor.putLong("$PREF_MARKER_PREFIX$k", v)
                }
                baselineInitializedForUin = accountUin
            } else {
                for ((k, v) in updatedMarkers) {
                    editor.putLong("$PREF_MARKER_PREFIX$k", v)
                }
            }
            editor.apply()
        }
        return hasNewIncoming
    }

    private suspend fun showDirectMessageNotification(
        context: Context,
        session: MessageSession,
        latest: PrivateMessageItem,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val sessionKey = sessionKeyOf(session)
        val notificationId = notificationIdForKey(sessionKey)
        val peerUser = session.user
        val peerNick = peerUser?.nick?.ifBlank { "新私信" } ?: "新私信"
        val targetUin = peerUser?.let { it.uin.ifBlank { it.encryptUin } }.orEmpty()
        val md = latest.metaData

        val actionTarget =
            QqMusicLinkNavigator.extractActionableTarget(
                md?.url,
                md?.content,
                latest.tips,
            )
        val actionLabel =
            QqMusicLinkNavigator.resolveActionLabel(
                rawTarget = actionTarget,
                bizType = md?.bizType ?: 0,
                bizId = md?.bizId.orEmpty(),
                picUrl = md?.picUrl.orEmpty(),
            )
        val isListenTogether = actionLabel == "加入一起听" && !actionTarget.isNullOrBlank()

        val openIntent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_DIRECT_CHAT
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SESSION_ID, session.sessionId)
                putExtra(EXTRA_USER_ID, targetUin)
            }
        val contentPendingIntent =
            PendingIntent.getActivity(
                context,
                notificationId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val replyAction = buildDirectReplyAction(context, session, latest, targetUin, peerNick, notificationId)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(org.melodist.core.playback.R.drawable.ic_notification)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(contentPendingIntent)

        if (isListenTogether) {
            val coverUrl = md?.picUrl?.takeIf { it.isNotBlank() } ?: peerUser?.avatarUrl.orEmpty()
            val coverBitmap = loadBitmap(context, coverUrl, sizePx = 512, circleCrop = false)
            val title = md?.title?.takeIf { it.isNotBlank() } ?: "$peerNick 邀请你一起听"
            val body = md?.content?.takeIf { it.isNotBlank() } ?: "$peerNick 正在等你加入"

            val joinIntent =
                Intent(context, MainActivity::class.java).apply {
                    action = ACTION_JOIN_LISTEN_TOGETHER
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_LISTEN_TOGETHER_URL, actionTarget)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                }
            val joinPendingIntent =
                PendingIntent.getActivity(
                    context,
                    notificationId + 10000,
                    joinIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            builder
                .setContentTitle(title)
                .setContentText(body)
                .addAction(0, "加入一起听", joinPendingIntent)
                .addAction(replyAction)

            if (coverBitmap != null) {
                builder
                    .setLargeIcon(coverBitmap)
                    .setStyle(
                        NotificationCompat
                            .BigPictureStyle()
                            .bigPicture(coverBitmap)
                            .bigLargeIcon(null as Bitmap?)
                            .setBigContentTitle(title)
                            .setSummaryText(body),
                    )
            }
        } else {
            val avatarUrl = latest.fromUser?.avatarUrl?.takeIf { it.isNotBlank() } ?: peerUser?.avatarUrl.orEmpty()
            val avatarBitmap = loadBitmap(context, avatarUrl, sizePx = 192, circleCrop = true)
            val isImageMsg = latest.msgType == PRIVATE_MSG_TYPE_IMAGE
            val imageUrl =
                if (isImageMsg) {
                    md?.picUrl?.takeIf { it.startsWith("http", ignoreCase = true) }
                        ?: md?.url?.takeIf { it.startsWith("http", ignoreCase = true) }
                        ?: ""
                } else {
                    ""
                }
            val imageBitmap =
                if (imageUrl.isNotBlank()) {
                    loadBitmap(context, imageUrl, sizePx = 512, circleCrop = false)
                } else {
                    null
                }
            val bodyText =
                if (isImageMsg) {
                    "[图片]"
                } else {
                    md?.content?.takeIf { it.isNotBlank() }
                        ?: md?.title?.takeIf { it.isNotBlank() }
                        ?: latest.tips.ifBlank { "发来一条新消息" }
                }

            if (imageBitmap != null) {
                builder
                    .setContentTitle(peerNick)
                    .setContentText(bodyText)
                    .setLargeIcon(avatarBitmap ?: imageBitmap)
                    .setStyle(
                        NotificationCompat
                            .BigPictureStyle()
                            .bigPicture(imageBitmap)
                            .bigLargeIcon(avatarBitmap)
                            .setBigContentTitle(peerNick)
                            .setSummaryText(bodyText),
                    ).addAction(replyAction)
            } else {
                val senderPerson =
                    Person
                        .Builder()
                        .setName(peerNick)
                        .setKey(sessionKey)
                        .apply {
                            if (avatarBitmap != null) {
                                setIcon(IconCompat.createWithBitmap(avatarBitmap))
                            }
                        }.build()
                val mePerson = Person.Builder().setName(UserSession.profile.nick.ifBlank { "我" }).build()
                val timestampMs = normalizeEpochMillis(latest.timeSec)
                val messagingStyle =
                    NotificationCompat
                        .MessagingStyle(mePerson)
                        .addMessage(bodyText, timestampMs, senderPerson)

                builder
                    .setContentTitle(peerNick)
                    .setContentText(bodyText)
                    .setStyle(messagingStyle)
                    .addAction(replyAction)
                if (avatarBitmap != null) {
                    builder.setLargeIcon(avatarBitmap)
                }
            }
        }

        try {
            NotificationManagerCompat.from(context).notify(notificationId, builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing notification permission", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to post direct message notification", e)
        }
    }

    private fun tryClaimNotificationMarker(
        keys: List<String>,
        marker: Long,
    ): Boolean {
        val validKeys = keys.filter { it.isNotBlank() }.distinct()
        if (validKeys.isEmpty() || marker <= 0L) return false
        synchronized(markerClaimLock) {
            val maxPrev = validKeys.maxOfOrNull { knownMarkers[it] ?: 0L } ?: 0L
            if (marker <= maxPrev) return false
            validKeys.forEach { k -> knownMarkers[k] = marker }
            return true
        }
    }

    private suspend fun notifyListenTogetherPartnerMessage(
        context: Context,
        partner: ListenTogetherMember,
        sessionId: String,
        latest: PrivateMessageItem,
    ) {
        if (AppLifecycleManager.isForeground.value) return
        if (!AppSettingsManager.settings.value.enableBackgroundMessageNotification) return
        if (!UserSession.isLoggedIn) return
        val marker = messageMarker(latest)
        val primaryKey = sessionId.ifBlank { partner.encryptUin }
        if (primaryKey.isBlank() || marker <= 0L) return
        val markerKeys =
            buildList {
                add(primaryKey)
                if (partner.encryptUin.isNotBlank() && partner.encryptUin != primaryKey) {
                    add(partner.encryptUin)
                }
            }
        if (!tryClaimNotificationMarker(markerKeys, marker)) return

        appContext?.let { ctx ->
            val editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            markerKeys.forEach { k -> editor.putLong("$PREF_MARKER_PREFIX$k", marker) }
            editor.apply()
        }

        val session =
            MessageSession(
                sessionId = sessionId,
                user =
                    MessageUser(
                        uin = partner.encryptUin,
                        encryptUin = partner.encryptUin,
                        nick = partner.nick,
                        avatarUrl = partner.headUrl,
                    ),
                latestMessage = latest,
            )
        showDirectMessageNotification(context, session, latest)
    }

    private fun buildDirectReplyAction(
        context: Context,
        session: MessageSession,
        latest: PrivateMessageItem,
        targetUin: String,
        peerNick: String,
        notificationId: Int,
    ): NotificationCompat.Action {
        val remoteInput =
            RemoteInput
                .Builder(KEY_TEXT_REPLY)
                .setLabel("回复 $peerNick…")
                .build()
        val replyIntent =
            Intent(context, DirectMessageReplyReceiver::class.java).apply {
                action = ACTION_DIRECT_REPLY
                putExtra(EXTRA_SESSION_ID, session.sessionId)
                putExtra(EXTRA_USER_ID, targetUin)
                putExtra(EXTRA_USER_NICK, peerNick)
                putExtra(EXTRA_LAST_MSG_ID, latest.id)
                putExtra(EXTRA_LAST_MSG_SEQ, latest.sequence)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }
        val replyPendingIntent =
            PendingIntent.getBroadcast(
                context,
                notificationId + 20000,
                replyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
        return NotificationCompat.Action
            .Builder(0, "回复", replyPendingIntent)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()
    }

    private fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                "私信与一起听",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "仅推送真人私信与一起听房间邀请"
            }
        manager.createNotificationChannel(channel)
    }

    private val listenTogetherTitleSongRegex = Regex("《([^》]+)》")

    private fun extractForegroundListenTogetherInvite(
        session: MessageSession,
        latest: PrivateMessageItem,
    ): IncomingListenTogetherInvite? {
        val md = latest.metaData
        val actionTarget =
            QqMusicLinkNavigator.extractActionableTarget(
                md?.url,
                md?.content,
                latest.tips,
            )
        val actionLabel =
            QqMusicLinkNavigator.resolveActionLabel(
                rawTarget = actionTarget,
                bizType = md?.bizType ?: 0,
                bizId = md?.bizId.orEmpty(),
                picUrl = md?.picUrl.orEmpty(),
            )
        if (actionLabel != "加入一起听" || actionTarget.isNullOrBlank()) return null

        val peerNick = session.user?.nick?.ifBlank { "好友" } ?: "好友"
        val rawTitle = md?.title.orEmpty()
        val songName =
            listenTogetherTitleSongRegex
                .find(rawTitle)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: rawTitle.ifBlank { "一起听房间" }
        val coverUrl = md?.picUrl?.takeIf { it.isNotBlank() } ?: session.user?.avatarUrl.orEmpty()
        val inviteId = "${sessionKeyOf(session)}_${messageMarker(latest)}"
        return IncomingListenTogetherInvite(
            id = inviteId,
            songName = songName,
            senderNick = peerNick,
            coverUrl = coverUrl,
            shareUrl = actionTarget,
        )
    }

    private fun isAlreadyInSameRoom(shareUrl: String): Boolean {
        val currentRoom = ListenTogetherManager.currentRoom.value ?: return false
        if (currentRoom.showId.isBlank()) return false
        return shareUrl.contains(currentRoom.showId, ignoreCase = true)
    }

    private fun isHumanDirectSession(session: MessageSession): Boolean {
        if (session.isVirtualEntry) return false
        val user = session.user ?: return false
        if (user.userType == OFFICIAL_USER_TYPE) return false
        return user.uin.isNotBlank() || user.encryptUin.isNotBlank()
    }

    private fun isCurrentlyViewingSession(session: MessageSession): Boolean {
        if (!AppLifecycleManager.isForeground.value) return false
        val activeSid = activeChatSessionId
        val activeUid = activeChatUserId
        if (activeSid != null && session.sessionId.isNotBlank() && activeSid == session.sessionId) {
            return true
        }
        val peer = session.user ?: return false
        if (activeUid != null && (activeUid == peer.uin || activeUid == peer.encryptUin)) {
            return true
        }
        if (ListenTogetherManager.isInRoom) {
            val partnerEnc =
                ListenTogetherManager.chatPartner.value
                    ?.encryptUin
                    .orEmpty()
            if (partnerEnc.isNotBlank() && (partnerEnc == peer.encryptUin || partnerEnc == peer.uin)) {
                return true
            }
            val roomSessionId = ListenTogetherManager.chatSessionId.value.orEmpty()
            if (roomSessionId.isNotBlank() && roomSessionId == session.sessionId) {
                return true
            }
        }
        return false
    }

    private fun isFromSelf(
        msg: PrivateMessageItem,
        peerUser: MessageUser?,
        selfProfile: UserProfile,
    ): Boolean {
        val from = msg.fromUser ?: return false
        if (selfProfile.uin.isNotBlank() && from.uin == selfProfile.uin) return true
        if (selfProfile.encryptedUin.isNotBlank() &&
            (from.encryptUin == selfProfile.encryptedUin || from.uin == selfProfile.encryptedUin)
        ) {
            return true
        }
        if (peerUser != null) {
            val peerMatchesUin = peerUser.uin.isNotBlank() && (from.uin == peerUser.uin || from.encryptUin == peerUser.uin)
            val peerMatchesEnc = peerUser.encryptUin.isNotBlank() && (from.encryptUin == peerUser.encryptUin || from.uin == peerUser.encryptUin)
            if (peerMatchesUin || peerMatchesEnc) return false
        }
        return selfProfile.nick.isNotBlank() && from.nick == selfProfile.nick && from.nick != peerUser?.nick
    }

    private fun sessionKeyOf(session: MessageSession): String =
        session.sessionId.ifBlank {
            session.user?.let { it.uin.ifBlank { it.encryptUin } }.orEmpty()
        }

    private fun messageMarker(msg: PrivateMessageItem): Long = if (msg.sequence > 0L) msg.sequence else normalizeEpochMillis(msg.timeSec)

    private fun notificationIdForKey(key: String): Int = NOTIFICATION_ID_BASE + (abs(key.hashCode()) % 9000)

    private fun normalizeEpochMillis(rawTimestamp: Long): Long =
        when {
            rawTimestamp <= 0L -> System.currentTimeMillis()
            rawTimestamp >= 1_000_000_000_000_000L -> rawTimestamp / 1_000L
            rawTimestamp >= 1_000_000_000_000L -> rawTimestamp
            else -> rawTimestamp * 1_000L
        }

    private suspend fun loadBitmap(
        context: Context,
        url: String,
        sizePx: Int,
        circleCrop: Boolean,
    ): Bitmap? {
        if (url.isBlank()) return null
        return try {
            val req =
                ImageRequest
                    .Builder(context)
                    .data(url)
                    .size(sizePx)
                    .allowHardware(false)
                    .build()
            val result = SingletonImageLoader.get(context).execute(req)
            val bitmap = (result as? SuccessResult)?.image?.toBitmap() ?: return null
            if (circleCrop) toCircleBitmap(bitmap) else bitmap
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    private fun toCircleBitmap(source: Bitmap): Bitmap {
        val size = minOf(source.width, source.height).coerceAtLeast(1)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = size / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val left = (source.width - size) / 2
        val top = (source.height - size) / 2
        canvas.drawBitmap(source, Rect(left, top, left + size, top + size), Rect(0, 0, size, size), paint)
        return output
    }
}
