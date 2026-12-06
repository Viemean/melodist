package org.melodist.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.deleteMessageSession
import org.melodist.api.deleteNoticeMessage
import org.melodist.api.getAtMeNotices
import org.melodist.api.getCollectNotices
import org.melodist.api.getMessageCenterNotices
import org.melodist.api.getMessageSessions
import org.melodist.api.getNewSongFeed
import org.melodist.api.getPraiseNotices
import org.melodist.api.markAllMessagesRead
import org.melodist.data.cache.MemoryCacheRegistry
import org.melodist.model.MessageSession
import org.melodist.model.NewSongFeedItem
import org.melodist.model.NoticeMessageItem
import org.melodist.model.OfficialNoticeTab
import java.io.File

enum class MessageInteractCategory {
    COMMENT,
    AT_ME,
    PRAISE,
    COLLECT,
}

@Serializable
data class MessageCenterCacheData(
    val accountUin: String = "",
    val newSongs: List<NewSongFeedItem> = emptyList(),
    val newSongHasMore: Boolean = false,
    val newSongLastId: String = "",
    val newSongFetchTimeMs: Long = 0L,
    val officialNotices: List<NoticeMessageItem> = emptyList(),
    val officialFetchTimeMs: Long = 0L,
    val interactNotices: Map<String, List<NoticeMessageItem>> = emptyMap(),
    val interactFetchTimesMs: Map<String, Long> = emptyMap(),
    val sessions: List<MessageSession> = emptyList(),
    val unreadCount: Int = 0,
    val sessionsFetchTimeMs: Long = 0L,
)

data class MessageCenterUiState(
    val newSongs: List<NewSongFeedItem> = emptyList(),
    val newSongHasMore: Boolean = false,
    val newSongLoading: Boolean = false,
    val newSongLoadingMore: Boolean = false,
    val officialNotices: List<NoticeMessageItem> = emptyList(),
    val officialLoading: Boolean = false,
    val interactNotices: Map<MessageInteractCategory, List<NoticeMessageItem>> = emptyMap(),
    val interactLoading: Boolean = false,
    val sessions: List<MessageSession> = emptyList(),
    val unreadCount: Int = 0,
    val sessionsLoading: Boolean = false,
)

object MessageCenterCacheManager {
    private const val TAG = "MessageCenterCacheManager"
    private const val CACHE_FILE_NAME = "message_center_cache.json"
    private const val REFRESH_COOLDOWN_MS = 3 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val newSongMutex = Mutex()
    private val officialMutex = Mutex()
    private val interactMutex = Mutex()
    private val sessionsMutex = Mutex()

    private val _stateFlow = MutableStateFlow(MessageCenterUiState())
    val stateFlow: StateFlow<MessageCenterUiState> = _stateFlow.asStateFlow()

    @Volatile
    private var cacheFile: File? = null

    @Volatile
    private var isInitialized = false

    @Volatile
    private var cacheData = MessageCenterCacheData()

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            isInitialized = true
            cacheFile = File(context.applicationContext.cacheDir, CACHE_FILE_NAME)
            MemoryCacheRegistry.register(TAG, onClear = { clearMemory() })
            loadFromDisk()
            observeUserSession()
        }
    }

    private fun currentAccountUin(): String = if (UserSession.isLoggedIn) UserSession.profile.uin else ""

    private fun loadFromDisk() {
        scope.launch {
            val loaded = JsonCacheFileHelper.read(cacheFile, MessageCenterCacheData.serializer(), TAG) ?: return@launch
            val uin = currentAccountUin()
            if (uin.isNotBlank() && loaded.accountUin == uin) {
                cacheData = loaded
                publishCacheToUi()
            }
        }
    }

    private fun observeUserSession() {
        scope.launch {
            var lastUin: String? = null
            UserSession.profileFlow.collect { profile ->
                val uin = if (UserSession.isLoggedIn) profile.uin else ""
                if (lastUin == null) {
                    lastUin = uin
                    return@collect
                }
                if (uin != lastUin) {
                    lastUin = uin
                    clearAll()
                }
            }
        }
    }

    private fun publishCacheToUi() {
        val data = cacheData
        val interactMap =
            MessageInteractCategory.entries.associateWith { category ->
                data.interactNotices[category.name].orEmpty()
            }
        _stateFlow.update { current ->
            current.copy(
                newSongs = data.newSongs,
                newSongHasMore = data.newSongHasMore,
                officialNotices = data.officialNotices,
                interactNotices = interactMap,
                sessions = data.sessions,
                unreadCount = data.unreadCount,
            )
        }
    }

    private fun persistCache(data: MessageCenterCacheData) {
        cacheData = data
        publishCacheToUi()
        scope.launch {
            JsonCacheFileHelper.write(cacheFile, MessageCenterCacheData.serializer(), data, TAG)
        }
    }

    private fun clearMemory() {
        cacheData = MessageCenterCacheData(accountUin = currentAccountUin())
        _stateFlow.value = MessageCenterUiState()
    }

    fun clearAll() {
        clearMemory()
        scope.launch {
            cacheFile?.let { file ->
                if (file.exists()) {
                    file.delete()
                }
            }
        }
    }

    /**
     * 刷新关注歌手新歌动态：优先展示缓存，后台静默拉取第 1 页并与已缓存列表增量去重合并。
     */
    suspend fun refreshNewSongs(
        apiService: MusicApiService,
        forceRefresh: Boolean = false,
    ) {
        val uin = currentAccountUin()
        if (uin.isBlank()) return
        val now = System.currentTimeMillis()
        if (!forceRefresh && cacheData.newSongs.isNotEmpty() && now - cacheData.newSongFetchTimeMs < REFRESH_COOLDOWN_MS) {
            return
        }

        newSongMutex.withLock {
            _stateFlow.update { it.copy(newSongLoading = true) }
            try {
                val page = apiService.getNewSongFeed(lastId = "")
                val mergedItems =
                    if (forceRefresh || cacheData.newSongs.isEmpty()) {
                        page.items
                    } else {
                        (page.items + cacheData.newSongs).distinctBy { "${it.id}_${it.timeSec}" }
                    }
                val keepOldCursor = !forceRefresh && cacheData.newSongs.isNotEmpty() && cacheData.newSongLastId.isNotBlank()
                persistCache(
                    cacheData.copy(
                        accountUin = uin,
                        newSongs = mergedItems,
                        newSongHasMore = if (keepOldCursor) cacheData.newSongHasMore else page.hasMore,
                        newSongLastId = if (keepOldCursor) cacheData.newSongLastId else page.lastId,
                        newSongFetchTimeMs = System.currentTimeMillis(),
                    ),
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                _stateFlow.update { it.copy(newSongLoading = false) }
            }
        }
    }

    /**
     * 继续加载下一页新歌动态并追加到缓存。
     */
    suspend fun loadMoreNewSongs(apiService: MusicApiService) {
        val uin = currentAccountUin()
        val lastId = cacheData.newSongLastId
        if (uin.isBlank() || !cacheData.newSongHasMore || lastId.isBlank()) return

        newSongMutex.withLock {
            if (!cacheData.newSongHasMore || cacheData.newSongLastId.isBlank()) return
            _stateFlow.update { it.copy(newSongLoadingMore = true) }
            try {
                val next = apiService.getNewSongFeed(lastId = cacheData.newSongLastId)
                val merged = (cacheData.newSongs + next.items).distinctBy { "${it.id}_${it.timeSec}" }
                persistCache(
                    cacheData.copy(
                        accountUin = uin,
                        newSongs = merged,
                        newSongHasMore = next.hasMore,
                        newSongLastId = next.lastId,
                    ),
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                _stateFlow.update { it.copy(newSongLoadingMore = false) }
            }
        }
    }

    /**
     * 刷新官方通知（自动合并官方通知与活动推送）。
     */
    suspend fun refreshOfficialNotices(
        apiService: MusicApiService,
        forceRefresh: Boolean = false,
    ) {
        val uin = currentAccountUin()
        if (uin.isBlank()) return
        val now = System.currentTimeMillis()
        if (!forceRefresh && cacheData.officialNotices.isNotEmpty() && now - cacheData.officialFetchTimeMs < REFRESH_COOLDOWN_MS) {
            return
        }

        officialMutex.withLock {
            _stateFlow.update { it.copy(officialLoading = true) }
            try {
                val merged =
                    coroutineScope {
                        val noticeDeferred = async { apiService.getMessageCenterNotices(tab = OfficialNoticeTab.NOTIFICATION).items }
                        val activityDeferred = async { apiService.getMessageCenterNotices(tab = OfficialNoticeTab.ACTIVITY).items }
                        (noticeDeferred.await() + activityDeferred.await())
                            .distinctBy { Triple(it.title, it.text, it.timeSec) }
                            .sortedByDescending { it.timeSec }
                    }
                persistCache(
                    cacheData.copy(
                        accountUin = uin,
                        officialNotices = merged,
                        officialFetchTimeMs = System.currentTimeMillis(),
                    ),
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                _stateFlow.update { it.copy(officialLoading = false) }
            }
        }
    }

    /**
     * 刷新互动消息（评论 / @我 / 赞 / 收藏）。
     */
    suspend fun refreshInteractNotices(
        apiService: MusicApiService,
        category: MessageInteractCategory,
        forceRefresh: Boolean = false,
    ) {
        val uin = currentAccountUin()
        if (uin.isBlank()) return
        val key = category.name
        val now = System.currentTimeMillis()
        val lastFetch = cacheData.interactFetchTimesMs[key] ?: 0L
        val cachedList = cacheData.interactNotices[key].orEmpty()
        if (!forceRefresh && cachedList.isNotEmpty() && now - lastFetch < REFRESH_COOLDOWN_MS) {
            return
        }

        interactMutex.withLock {
            _stateFlow.update { it.copy(interactLoading = true) }
            try {
                val items =
                    when (category) {
                        MessageInteractCategory.COMMENT -> {
                            apiService
                                .getMessageCenterNotices(tab = OfficialNoticeTab.COMMENT)
                                .items
                                .filterNot { it.showType == 9 && it.text.isBlank() }
                        }

                        MessageInteractCategory.AT_ME -> {
                            apiService.getAtMeNotices().items
                        }

                        MessageInteractCategory.PRAISE -> {
                            apiService.getPraiseNotices().items
                        }

                        MessageInteractCategory.COLLECT -> {
                            apiService.getCollectNotices().items
                        }
                    }
                persistCache(
                    cacheData.copy(
                        accountUin = uin,
                        interactNotices = cacheData.interactNotices + (key to items),
                        interactFetchTimesMs = cacheData.interactFetchTimesMs + (key to System.currentTimeMillis()),
                    ),
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                _stateFlow.update { it.copy(interactLoading = false) }
            }
        }
    }

    /**
     * 刷新私信会话列表与未读总数。
     */
    suspend fun refreshSessions(
        apiService: MusicApiService,
        forceRefresh: Boolean = false,
        silent: Boolean = false,
    ) {
        val uin = currentAccountUin()
        if (uin.isBlank()) return
        val now = System.currentTimeMillis()
        if (!forceRefresh && cacheData.sessions.isNotEmpty() && now - cacheData.sessionsFetchTimeMs < REFRESH_COOLDOWN_MS) {
            return
        }

        sessionsMutex.withLock {
            if (!silent) {
                _stateFlow.update { it.copy(sessionsLoading = true) }
            }
            try {
                val page = apiService.getMessageSessions(size = 30)
                val realSessions = page.sessions.filterNot { it.isVirtualEntry }
                val fetchedAt = System.currentTimeMillis()
                val hasChanged =
                    cacheData.accountUin != uin ||
                        cacheData.unreadCount != page.unreadCount ||
                        cacheData.sessions != realSessions
                if (hasChanged) {
                    persistCache(
                        cacheData.copy(
                            accountUin = uin,
                            sessions = realSessions,
                            unreadCount = page.unreadCount,
                            sessionsFetchTimeMs = fetchedAt,
                        ),
                    )
                } else {
                    cacheData = cacheData.copy(sessionsFetchTimeMs = fetchedAt)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                if (!silent) {
                    _stateFlow.update { it.copy(sessionsLoading = false) }
                }
            }
        }
    }

    /**
     * 一键已读并同步清零缓存未读数。
     */
    suspend fun markAllRead(apiService: MusicApiService): Boolean {
        val ok = apiService.markAllMessagesRead()
        if (ok) {
            val clearedSessions = cacheData.sessions.map { it.copy(unreadCount = 0) }
            persistCache(
                cacheData.copy(
                    sessions = clearedSessions,
                    unreadCount = 0,
                ),
            )
        }
        return ok
    }

    /**
     * 删除私信或官方号会话并同步更新本地缓存。
     */
    suspend fun deleteSession(
        apiService: MusicApiService,
        session: MessageSession,
    ): Boolean {
        val ok = apiService.deleteMessageSession(sessionId = session.sessionId)
        if (ok) {
            sessionsMutex.withLock {
                val updated = cacheData.sessions.filterNot { it.sessionId == session.sessionId }
                val nextUnread = (cacheData.unreadCount - session.unreadCount).coerceAtLeast(0)
                persistCache(
                    cacheData.copy(
                        sessions = updated,
                        unreadCount = nextUnread,
                    ),
                )
            }
        }
        return ok
    }

    /**
     * 删除单条官方通知或活动消息并同步更新本地缓存。
     */
    suspend fun deleteOfficialNotice(
        apiService: MusicApiService,
        item: NoticeMessageItem,
    ): Boolean {
        val ok = apiService.deleteNoticeMessage(id = item.id, serviceType = item.serviceType)
        if (ok) {
            officialMutex.withLock {
                val updated =
                    cacheData.officialNotices.filterNot {
                        it.id == item.id && it.seq == item.seq && it.timeSec == item.timeSec
                    }
                persistCache(cacheData.copy(officialNotices = updated))
            }
        }
        return ok
    }

    /**
     * 删除单条互动评论消息并同步更新本地缓存。
     */
    suspend fun deleteInteractNotice(
        apiService: MusicApiService,
        category: MessageInteractCategory,
        item: NoticeMessageItem,
    ): Boolean {
        val ok = apiService.deleteNoticeMessage(id = item.id, serviceType = item.serviceType)
        if (ok) {
            interactMutex.withLock {
                val key = category.name
                val updated =
                    cacheData.interactNotices[key]
                        .orEmpty()
                        .filterNot { it.id == item.id && it.seq == item.seq && it.timeSec == item.timeSec }
                persistCache(
                    cacheData.copy(
                        interactNotices = cacheData.interactNotices + (key to updated),
                    ),
                )
            }
        }
        return ok
    }
}
