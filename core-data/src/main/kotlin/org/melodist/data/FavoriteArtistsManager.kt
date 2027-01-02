package org.melodist.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.checkArtistFollowStatus
import org.melodist.api.getFollowedArtistList
import org.melodist.api.toggleArtistFollow

object FavoriteArtistsManager {
    private const val TAG = "FavoriteArtistsManager"
    private const val PREFS_NAME = "melodist_favorite_artists"
    private const val KEY_ARTISTS_SET = "favorite_artist_mids"
    private const val KEY_ACCOUNT_UIN = "favorite_artists_uin"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appContext: Context? = null
    private val apiService = MusicApiService.shared

    private val _followedArtistMids = MutableStateFlow<Set<String>>(emptySet())
    val followedArtistMids: StateFlow<Set<String>> = _followedArtistMids.asStateFlow()

    fun init(context: Context) {
        if (appContext != null) return
        val appCtx = context.applicationContext
        appContext = appCtx
        try {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val currentUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
            val savedUin = prefs.getString(KEY_ACCOUNT_UIN, "").orEmpty()
            if (currentUin.isNotBlank() && (savedUin.isBlank() || savedUin == currentUin)) {
                val savedSet = prefs.getStringSet(KEY_ARTISTS_SET, null).orEmpty()
                _followedArtistMids.value = savedSet.toSet()
            } else {
                _followedArtistMids.value = emptySet()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load favorite artists from prefs", e)
            _followedArtistMids.value = emptySet()
        }

        // 监听登录状态变化：登出或切换账号时清空旧账号缓存，已登录时同步云端关注列表
        scope.launch {
            var lastUin: String? = null
            UserSession.profileFlow.collect { profile ->
                val currentUin = if (UserSession.isLoggedIn) profile.uin else ""
                if (lastUin != null && currentUin != lastUin) {
                    _followedArtistMids.value = emptySet()
                    persist(emptySet(), currentUin)
                }
                lastUin = currentUin
                if (currentUin.isNotBlank()) {
                    syncFromCloud()
                }
            }
        }
    }

    fun isFollowed(artistMid: String): Boolean {
        if (artistMid.isBlank()) return false
        return _followedArtistMids.value.contains(artistMid)
    }

    fun syncFromCloud() {
        if (!UserSession.isLoggedIn) return
        val requestUin = UserSession.profile.uin
        if (requestUin.isBlank()) return
        scope.launch {
            try {
                val cloudMids = mutableSetOf<String>()
                var from = 0
                val pageSize = 50
                var hasMore = true
                var pages = 0
                while (hasMore && pages < 200) {
                    pages++
                    val (artists, more) = apiService.getFollowedArtistList(from = from, size = pageSize)
                    if (artists.isEmpty()) break
                    artists.forEach { cloudMids.add(it.mid) }
                    hasMore = more
                    from += artists.size
                }
                if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) return@launch
                val synced = cloudMids.toSet()
                _followedArtistMids.value = synced
                persist(synced, requestUin)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("FavoriteArtistsManager", "Operation failed", e)
            }
        }
    }

    fun checkStatus(artistMid: String) {
        if (!UserSession.isLoggedIn || artistMid.isBlank()) return
        val requestUin = UserSession.profile.uin
        scope.launch {
            try {
                val isFollowedOnline = apiService.checkArtistFollowStatus(artistMid)
                if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) return@launch
                var updatedSnapshot: Set<String>? = null
                _followedArtistMids.update { current ->
                    val next = if (isFollowedOnline) current + artistMid else current - artistMid
                    if (next != current) {
                        updatedSnapshot = next
                        next
                    } else {
                        current
                    }
                }
                updatedSnapshot?.let { persist(it, requestUin) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("FavoriteArtistsManager", "Operation failed", e)
            }
        }
    }

    fun toggleFollow(artistMid: String): Boolean {
        if (artistMid.isBlank()) return false
        val requestUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
        var willFollow = false
        var updatedSnapshot: Set<String> = emptySet()
        _followedArtistMids.update { current ->
            willFollow = !current.contains(artistMid)
            val next = if (willFollow) current + artistMid else current - artistMid
            updatedSnapshot = next
            next
        }
        persist(updatedSnapshot, requestUin)

        fun rollbackIfSameAccount() {
            if (!UserSession.isLoggedIn || UserSession.profile.uin != requestUin) return
            var rolledBack: Set<String> = emptySet()
            _followedArtistMids.update { current ->
                val next = if (willFollow) current - artistMid else current + artistMid
                rolledBack = next
                next
            }
            persist(rolledBack, requestUin)
        }

        // 云端异步同步与失败回退
        scope.launch {
            try {
                val success = apiService.toggleArtistFollow(artistMid, willFollow)
                if (!success) {
                    rollbackIfSameAccount()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to sync singer follow status to cloud", e)
                rollbackIfSameAccount()
            }
        }

        return willFollow
    }

    private fun persist(
        set: Set<String>,
        uin: String = if (UserSession.isLoggedIn) UserSession.profile.uin else "",
    ) {
        appContext?.let { ctx ->
            try {
                val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs
                    .edit()
                    .putStringSet(KEY_ARTISTS_SET, set)
                    .putString(KEY_ACCOUNT_UIN, uin)
                    .apply()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to persist favorite artists to prefs", e)
            }
        }
    }
}
