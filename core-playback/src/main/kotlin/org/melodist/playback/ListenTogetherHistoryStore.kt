package org.melodist.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.melodist.api.ApiLogger
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.deleteListenTogetherHistory
import org.melodist.api.getListenTogetherHistory
import org.melodist.model.ListenTogetherHistoryRecord

/**
 * 一起听历史房间记录内存缓存，负责多账号隔离、TTL 刷新与乐观删除回滚。
 */
internal class ListenTogetherHistoryStore(
    private val apiService: MusicApiService,
) {
    private val _historyRecords = MutableStateFlow<List<ListenTogetherHistoryRecord>>(emptyList())
    val historyRecords: StateFlow<List<ListenTogetherHistoryRecord>> = _historyRecords.asStateFlow()

    @Volatile
    private var historyCacheAccountKey: String = ""

    @Volatile
    private var historyCachedAtMs: Long = 0L

    @Volatile
    private var hasLoadedHistoryOnce: Boolean = false

    fun hasHistoryCache(): Boolean {
        ensureHistoryCacheAccount()
        return hasLoadedHistoryOnce
    }

    suspend fun getHistory(
        reqNum: Int = 50,
        forceRefresh: Boolean = false,
    ): List<ListenTogetherHistoryRecord> {
        val accountKey = ensureHistoryCacheAccount()
        val now = System.currentTimeMillis()
        if (!forceRefresh && hasLoadedHistoryOnce && historyCachedAtMs > 0L && (now - historyCachedAtMs) < HISTORY_CACHE_TTL_MS) {
            return _historyRecords.value
        }
        val fetched = apiService.getListenTogetherHistory(reqNum)
        if (currentHistoryAccountKey() == accountKey) {
            _historyRecords.value = fetched
            historyCachedAtMs = System.currentTimeMillis()
            hasLoadedHistoryOnce = true
        }
        return _historyRecords.value
    }

    suspend fun deleteHistoryItems(dataIds: List<String>): Int {
        val targetIds = dataIds.filter { it.isNotBlank() }.distinct()
        if (targetIds.isEmpty()) return 0
        ensureHistoryCacheAccount()
        val snapshot = _historyRecords.value
        val targetSet = targetIds.toSet()
        _historyRecords.value = snapshot.filterNot { it.dataId in targetSet }

        val deletedIds = mutableSetOf<String>()
        for (id in targetIds) {
            if (apiService.deleteListenTogetherHistory(id)) {
                deletedIds.add(id)
            }
        }
        if (deletedIds.size < targetIds.size) {
            val failedSet = targetSet - deletedIds
            _historyRecords.value = snapshot.filterNot { it.dataId in deletedIds }
            ApiLogger.w("ListenTogetherManager", "deleteHistoryItems partial/failed: failedCount=${failedSet.size}")
        }
        return deletedIds.size
    }

    fun invalidateFreshness() {
        historyCachedAtMs = 0L
    }

    fun clear() {
        historyCacheAccountKey = ""
        _historyRecords.value = emptyList()
        historyCachedAtMs = 0L
        hasLoadedHistoryOnce = false
    }

    private fun currentHistoryAccountKey(): String {
        val profile = UserSession.profileFlow.value
        return profile.uin.ifBlank { profile.encryptedUin }
    }

    private fun ensureHistoryCacheAccount(): String {
        val key = currentHistoryAccountKey()
        if (key != historyCacheAccountKey) {
            historyCacheAccountKey = key
            _historyRecords.value = emptyList()
            historyCachedAtMs = 0L
            hasLoadedHistoryOnce = false
        }
        return key
    }

    private companion object {
        private const val HISTORY_CACHE_TTL_MS = 5 * 60 * 1000L
    }
}
