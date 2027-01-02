package org.melodist.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.melodist.api.ApiLogger
import org.melodist.api.MusicApiService
import org.melodist.api.PRIVATE_MSG_TYPE_IMAGE
import org.melodist.api.UserSession
import org.melodist.api.getPrivateMessages
import org.melodist.api.sendListenTogetherChat
import org.melodist.api.sendPrivateImageMessage
import org.melodist.data.AppLifecycleManager
import org.melodist.model.ListenTogetherMember
import org.melodist.model.ListenTogetherRoomInfo
import org.melodist.model.MessageUser
import org.melodist.model.PrivateMessageItem
import org.melodist.model.PrivateMessageMetaData
import kotlin.math.abs

/**
 * 一起听房间内实时聊天子系统：负责对端私信轮询、文本/图片发送、历史翻页与未读状态管理。
 */
internal class ListenTogetherChatController(
    private val scope: CoroutineScope,
    private val apiService: MusicApiService,
    private val currentRoomProvider: () -> ListenTogetherRoomInfo?,
    private val currentSongIdProvider: () -> Long,
    private val onPartnerAvatarResolved: (partnerEncUin: String, resolvedHeadUrl: String) -> Unit,
    private val onBackgroundPartnerMessageProvider: () -> ((ListenTogetherMember, String, PrivateMessageItem) -> Unit)?,
) {
    private val _chatPartner = MutableStateFlow<ListenTogetherMember?>(null)
    val chatPartner: StateFlow<ListenTogetherMember?> = _chatPartner.asStateFlow()

    private val _chatSessionId = MutableStateFlow("")
    val chatSessionId: StateFlow<String> = _chatSessionId.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<PrivateMessageItem>>(emptyList())
    val chatMessages: StateFlow<List<PrivateMessageItem>> = _chatMessages.asStateFlow()

    private val _chatHasMore = MutableStateFlow(false)
    val chatHasMore: StateFlow<Boolean> = _chatHasMore.asStateFlow()

    private val _isChatLoadingMore = MutableStateFlow(false)
    val isChatLoadingMore: StateFlow<Boolean> = _isChatLoadingMore.asStateFlow()

    private val _isChatSending = MutableStateFlow(false)
    val isChatSending: StateFlow<Boolean> = _isChatSending.asStateFlow()

    private val _chatUnreadCount = MutableStateFlow(0)
    val chatUnreadCount: StateFlow<Int> = _chatUnreadCount.asStateFlow()

    private val _latestPartnerMessage = MutableStateFlow<PrivateMessageItem?>(null)
    val latestPartnerMessage: StateFlow<PrivateMessageItem?> = _latestPartnerMessage.asStateFlow()

    private val chatMutex = Mutex()
    private var chatPollJob: Job? = null

    @Volatile
    private var activeChatPartnerEncUin: String = ""

    @Volatile
    private var isChatSheetVisible: Boolean = false
    private var hasChatBaseline: Boolean = false
    private var lastSeenPartnerMarker: Long = 0L
    private val seenPartnerMessageIds = mutableSetOf<String>()

    fun updatePartner(partner: ListenTogetherMember?) {
        if (partner == null) {
            stopPolling()
            _chatPartner.value = null
            return
        }
        if (_chatPartner.value != partner) {
            _chatPartner.value = partner
        }
        ensurePolling(partner.encryptUin)
    }

    fun setChatSheetOpen(isOpen: Boolean) {
        isChatSheetVisible = isOpen
        if (isOpen) {
            _chatUnreadCount.value = 0
            _latestPartnerMessage.value = null
            val partnerEnc = activeChatPartnerEncUin
            if (partnerEnc.isNotBlank()) {
                scope.launch(Dispatchers.IO) {
                    refreshChatMessages(partnerEnc)
                }
            }
        }
    }

    fun consumeLatestPartnerMessage() {
        _latestPartnerMessage.value = null
    }

    suspend fun sendChatMessage(content: String): Result<Unit> {
        val room = currentRoomProvider() ?: return Result.failure(IllegalStateException("当前未在一起听房间内"))
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("消息不能为空"))
        if (trimmed.codePointCount(0, trimmed.length) > 100) {
            return Result.failure(IllegalArgumentException("单条消息最多 100 字"))
        }
        if (_isChatSending.value) return Result.failure(IllegalStateException("正在发送中"))

        _isChatSending.value = true
        return try {
            val currentSongId = currentSongIdProvider().takeIf { it > 0L } ?: room.currentSongId
            val ok = apiService.sendListenTogetherChat(room.showId, trimmed, currentSongId)
            if (ok) {
                if (currentRoomProvider()?.showId != room.showId) {
                    return Result.success(Unit)
                }
                val profile = UserSession.profileFlow.value
                val nowSec = System.currentTimeMillis() / 1000L
                val optimistic =
                    PrivateMessageItem(
                        id = "local_${System.nanoTime()}",
                        msgType = 0,
                        timeSec = nowSec,
                        fromUser =
                            MessageUser(
                                uin = profile.uin,
                                encryptUin = profile.encryptedUin,
                                nick = profile.nick,
                                avatarUrl = profile.avatarUrl,
                            ),
                        metaData = PrivateMessageMetaData(content = trimmed),
                    )
                val partnerEnc = activeChatPartnerEncUin
                _chatMessages.update { existing -> mergeChatMessages(existing, listOf(optimistic), partnerEnc) }
                if (partnerEnc.isNotBlank()) {
                    scope.launch(Dispatchers.IO) {
                        delay(450L)
                        refreshChatMessages(partnerEnc)
                    }
                }
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("发送失败"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("ListenTogetherManager", "sendChatMessage failed", e)
            Result.failure(e)
        } finally {
            _isChatSending.value = false
        }
    }

    suspend fun sendChatImage(
        bytes: ByteArray,
        fileName: String,
        contentType: String,
        width: Int,
        height: Int,
    ): Result<Unit> {
        val room = currentRoomProvider() ?: return Result.failure(IllegalStateException("当前未在一起听房间内"))
        val partnerEnc = activeChatPartnerEncUin.ifBlank { _chatPartner.value?.encryptUin.orEmpty() }
        if (partnerEnc.isBlank()) return Result.failure(IllegalStateException("当前没有在线的好友"))
        if (bytes.isEmpty()) return Result.failure(IllegalArgumentException("图片内容为空"))
        if (_isChatSending.value) return Result.failure(IllegalStateException("正在发送中"))

        _isChatSending.value = true
        return try {
            val latest = _chatMessages.value.lastOrNull { !it.id.startsWith("local_") }
            val uploadedUrl =
                apiService.sendPrivateImageMessage(
                    userId = partnerEnc,
                    bytes = bytes,
                    fileName = fileName,
                    contentType = contentType,
                    width = width,
                    height = height,
                    sessionId = _chatSessionId.value,
                    lastId = latest?.id.orEmpty(),
                    lastMsgSeq = latest?.sequence ?: 0L,
                )
            if (!uploadedUrl.isNullOrBlank()) {
                if (currentRoomProvider()?.showId != room.showId) {
                    return Result.success(Unit)
                }
                val profile = UserSession.profileFlow.value
                val nowSec = System.currentTimeMillis() / 1000L
                val optimistic =
                    PrivateMessageItem(
                        id = "local_${System.nanoTime()}",
                        msgType = PRIVATE_MSG_TYPE_IMAGE,
                        timeSec = nowSec,
                        fromUser =
                            MessageUser(
                                uin = profile.uin,
                                encryptUin = profile.encryptedUin,
                                nick = profile.nick,
                                avatarUrl = profile.avatarUrl,
                            ),
                        metaData =
                            PrivateMessageMetaData(
                                content = "[图片]",
                                picUrl = uploadedUrl,
                                url = uploadedUrl,
                                width = width,
                                height = height,
                            ),
                    )
                _chatMessages.update { existing -> mergeChatMessages(existing, listOf(optimistic), partnerEnc) }
                scope.launch(Dispatchers.IO) {
                    delay(450L)
                    refreshChatMessages(partnerEnc)
                }
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("图片发送失败"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("ListenTogetherManager", "sendChatImage failed", e)
            Result.failure(e)
        } finally {
            _isChatSending.value = false
        }
    }

    fun loadMoreChatHistory() {
        val partnerEnc = activeChatPartnerEncUin
        if (partnerEnc.isBlank() || _isChatLoadingMore.value || !_chatHasMore.value) return
        val oldestId =
            _chatMessages.value
                .firstOrNull { it.id.isNotBlank() && !it.id.startsWith("local_") }
                ?.id
                .orEmpty()
        if (oldestId.isBlank()) return

        _isChatLoadingMore.value = true
        scope.launch(Dispatchers.IO) {
            try {
                val page =
                    apiService.getPrivateMessages(
                        sessionId = _chatSessionId.value,
                        userId = partnerEnc,
                        lastId = oldestId,
                        size = 30,
                    )
                chatMutex.withLock {
                    if (activeChatPartnerEncUin != partnerEnc || currentRoomProvider() == null) return@withLock
                    if (page.errorCode != 0) return@withLock
                    if (page.sessionId.isNotBlank()) {
                        _chatSessionId.value = page.sessionId
                    }
                    if (page.messages.isNotEmpty()) {
                        _chatMessages.update { existing -> mergeChatMessages(page.messages, existing, partnerEnc) }
                    }
                    val newOldestId =
                        _chatMessages.value
                            .firstOrNull { it.id.isNotBlank() && !it.id.startsWith("local_") }
                            ?.id
                            .orEmpty()
                    _chatHasMore.value = page.hasMore && page.messages.isNotEmpty() && newOldestId != oldestId
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("ListenTogetherManager", "loadMoreChatHistory failed", e)
            } finally {
                if (activeChatPartnerEncUin == partnerEnc) {
                    _isChatLoadingMore.value = false
                }
            }
        }
    }

    fun stopPolling() {
        chatPollJob?.cancel()
        chatPollJob = null
        activeChatPartnerEncUin = ""
    }

    fun reset() {
        stopPolling()
        isChatSheetVisible = false
        _chatPartner.value = null
        _chatSessionId.value = ""
        _chatMessages.value = emptyList()
        _chatHasMore.value = false
        _isChatLoadingMore.value = false
        _isChatSending.value = false
        _chatUnreadCount.value = 0
        _latestPartnerMessage.value = null
        scope.launch(Dispatchers.IO) {
            chatMutex.withLock {
                if (activeChatPartnerEncUin.isBlank()) {
                    hasChatBaseline = false
                    lastSeenPartnerMarker = 0L
                    seenPartnerMessageIds.clear()
                }
            }
        }
    }

    private fun ensurePolling(partnerEncUin: String) {
        if (partnerEncUin.isBlank()) return
        if (activeChatPartnerEncUin == partnerEncUin && chatPollJob?.isActive == true) return
        stopPolling()
        activeChatPartnerEncUin = partnerEncUin
        _chatSessionId.value = ""
        _chatMessages.value = emptyList()
        _chatHasMore.value = false
        _isChatLoadingMore.value = false
        _chatUnreadCount.value = 0
        _latestPartnerMessage.value = null

        chatPollJob =
            scope.launch(Dispatchers.IO) {
                chatMutex.withLock {
                    hasChatBaseline = false
                    lastSeenPartnerMarker = 0L
                    seenPartnerMessageIds.clear()
                }
                while (isActive && activeChatPartnerEncUin == partnerEncUin && currentRoomProvider() != null) {
                    refreshChatMessages(partnerEncUin)
                    val intervalMs =
                        when {
                            isChatSheetVisible -> 1500L
                            AppLifecycleManager.isForeground.value -> 3500L
                            else -> 5000L
                        }
                    delay(intervalMs)
                }
            }
    }

    private suspend fun refreshChatMessages(partnerEncUin: String) {
        try {
            val page =
                apiService.getPrivateMessages(
                    sessionId = _chatSessionId.value,
                    userId = partnerEncUin,
                    size = 30,
                )
            chatMutex.withLock {
                if (activeChatPartnerEncUin != partnerEncUin || currentRoomProvider() == null) return@withLock
                if (page.errorCode != 0) return@withLock
                if (page.sessionId.isNotBlank()) {
                    _chatSessionId.value = page.sessionId
                }

                val partnerUser =
                    page.sessionUser
                        ?: page.messages.lastOrNull { isFromPartner(it, partnerEncUin) }?.fromUser
                partnerUser?.let { resolvedUser ->
                    val curr = _chatPartner.value
                    if (curr != null && (curr.nick.isBlank() || curr.headUrl.isBlank())) {
                        val updatedPartner =
                            curr.copy(
                                nick = curr.nick.ifBlank { resolvedUser.nick },
                                headUrl = curr.headUrl.ifBlank { resolvedUser.avatarUrl },
                            )
                        if (updatedPartner != curr) {
                            _chatPartner.value = updatedPartner
                            if (updatedPartner.headUrl.isNotBlank()) {
                                onPartnerAvatarResolved(partnerEncUin, updatedPartner.headUrl)
                            }
                        }
                    }
                }

                val incoming = page.messages.sortedWith(compareBy<PrivateMessageItem> { it.timeSec }.thenBy { it.sequence })
                if (!hasChatBaseline) {
                    hasChatBaseline = true
                    _chatHasMore.value = page.hasMore && incoming.isNotEmpty()
                    incoming.filter { isFromPartner(it, partnerEncUin) }.forEach { msg ->
                        val marker = messageMarker(msg)
                        if (marker > lastSeenPartnerMarker) lastSeenPartnerMarker = marker
                        if (msg.id.isNotBlank()) seenPartnerMessageIds.add(msg.id)
                    }
                    _chatMessages.update { existing -> mergeChatMessages(existing, incoming, partnerEncUin) }
                    return@withLock
                }

                val newPartnerMsgs =
                    incoming.filter { msg ->
                        if (!isFromPartner(msg, partnerEncUin)) return@filter false
                        val idKnown = msg.id.isNotBlank() && seenPartnerMessageIds.contains(msg.id)
                        !idKnown && messageMarker(msg) > lastSeenPartnerMarker
                    }

                if (newPartnerMsgs.isNotEmpty()) {
                    newPartnerMsgs.forEach { msg ->
                        val marker = messageMarker(msg)
                        if (marker > lastSeenPartnerMarker) lastSeenPartnerMarker = marker
                        if (msg.id.isNotBlank()) seenPartnerMessageIds.add(msg.id)
                    }
                    val latestMsg = newPartnerMsgs.last()
                    if (!isChatSheetVisible) {
                        _chatUnreadCount.value += newPartnerMsgs.size
                        _latestPartnerMessage.value = latestMsg
                    }
                    if (!AppLifecycleManager.isForeground.value) {
                        val partnerSnapshot = _chatPartner.value
                        if (partnerSnapshot != null) {
                            onBackgroundPartnerMessageProvider()?.invoke(partnerSnapshot, _chatSessionId.value, latestMsg)
                        }
                    }
                }

                if (incoming.isNotEmpty()) {
                    _chatMessages.update { existing -> mergeChatMessages(existing, incoming, partnerEncUin) }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("ListenTogetherManager", "refreshChatMessages failed", e)
        }
    }

    private fun isFromPartner(
        msg: PrivateMessageItem,
        partnerEncUin: String,
    ): Boolean {
        val from = msg.fromUser ?: return false
        val selfProfile = UserSession.profileFlow.value
        if (selfProfile.uin.isNotBlank() && from.uin == selfProfile.uin) return false
        if (selfProfile.encryptedUin.isNotBlank() &&
            (from.encryptUin == selfProfile.encryptedUin || from.uin == selfProfile.encryptedUin)
        ) {
            return false
        }
        return from.encryptUin == partnerEncUin || from.uin == partnerEncUin || partnerEncUin.isNotBlank()
    }

    private fun messageMarker(msg: PrivateMessageItem): Long = if (msg.sequence > 0L) msg.sequence else msg.timeSec

    private fun mergeChatMessages(
        existing: List<PrivateMessageItem>,
        incoming: List<PrivateMessageItem>,
        partnerEncUin: String,
    ): List<PrivateMessageItem> {
        val byKey = LinkedHashMap<String, PrivateMessageItem>()
        val existingRealIds =
            existing
                .asSequence()
                .filter { it.id.isNotBlank() && !it.id.startsWith("local_") }
                .map { it.id }
                .toHashSet()
        val realSelfIncoming =
            incoming.filter { !it.id.startsWith("local_") && !isFromPartner(it, partnerEncUin) }
        val realSelfIncomingTexts =
            realSelfIncoming.mapNotNull { msg ->
                val text =
                    msg.metaData
                        ?.content
                        ?.trim()
                        .orEmpty()
                if (text.isBlank()) null else text to msg.timeSec
            }
        val realSelfIncomingImages =
            realSelfIncoming.filter { it.msgType == PRIVATE_MSG_TYPE_IMAGE }

        fun keyOf(msg: PrivateMessageItem): String =
            when {
                msg.id.isNotBlank() -> "id:${msg.id}"
                msg.sequence > 0L -> "seq:${msg.sequence}"
                else -> "ts:${msg.timeSec}:${msg.metaData?.content.orEmpty()}"
            }

        for (msg in existing) {
            if (msg.id.startsWith("local_")) {
                val matchedServer =
                    if (msg.msgType == PRIVATE_MSG_TYPE_IMAGE) {
                        val localUrl = msg.metaData?.url.orEmpty()
                        realSelfIncomingImages.any { serverImg ->
                            val sameUrl =
                                localUrl.isNotBlank() &&
                                    (serverImg.metaData?.url == localUrl || serverImg.metaData?.picUrl == localUrl)
                            val isNewlyConfirmed = serverImg.id.isBlank() || serverImg.id !in existingRealIds
                            sameUrl || (isNewlyConfirmed && abs(serverImg.timeSec - msg.timeSec) <= 30L)
                        }
                    } else {
                        val localText =
                            msg.metaData
                                ?.content
                                ?.trim()
                                .orEmpty()
                        realSelfIncomingTexts.any { (serverText, serverSec) ->
                            serverText == localText && abs(serverSec - msg.timeSec) <= 30L
                        }
                    }
                if (matchedServer) continue
            }
            byKey[keyOf(msg)] = msg
        }
        for (msg in incoming) {
            byKey[keyOf(msg)] = msg
        }
        return byKey.values.sortedWith(compareBy<PrivateMessageItem> { it.timeSec }.thenBy { it.sequence })
    }
}
