package org.melodist.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.melodist.api.UserSession

object UserSessionManager {
    private const val PREFS_NAME = "melodist_user_session"
    private const val KEY_PROFILE = "user_profile_json"
    private val scope = CoroutineScope(Dispatchers.IO)
    private var isObserving = false

    @Volatile
    private var isExplicitLogout = false

    fun init(context: Context) {
        val appContext = context.applicationContext
        PlaybackCredentialsStore.init(appContext)
        try {
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val jsonStr = prefs.getString(KEY_PROFILE, null)
            if (!jsonStr.isNullOrBlank()) {
                UserSession.fromJson(jsonStr)
            }
        } catch (e: Exception) {
            Log.w("UserSessionManager", "Failed to restore user session", e)
        }

        if (!isObserving) {
            isObserving = true
            val initialUin = if (UserSession.isLoggedIn) UserSession.profile.uin else ""
            scope.launch {
                var lastUin = initialUin
                UserSession.profileFlow.collect { profile ->
                    val currentUin = if (UserSession.isLoggedIn) profile.uin else ""
                    if (currentUin != lastUin) {
                        lastUin = currentUin
                        ListeningStatsManager.clearCache()
                        SongDiaryCacheManager.clear()
                        ArtistAlbumCacheManager.clearCache()
                        RecentPlaybackManager.onAccountChanged(currentUin)
                    }
                    try {
                        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        if (UserSession.isLoggedIn) {
                            isExplicitLogout = false
                            prefs.edit().putString(KEY_PROFILE, UserSession.toJson()).commit()
                        } else if (isExplicitLogout) {
                            prefs.edit().remove(KEY_PROFILE).commit()
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w("UserSessionManager", "Operation failed", e)
                    }
                }
            }
        }
    }

    fun save(context: Context) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val jsonStr = UserSession.toJson()
            prefs.edit().putString(KEY_PROFILE, jsonStr).apply()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("UserSessionManager", "Operation failed", e)
        }
    }

    fun clear(context: Context) {
        isExplicitLogout = true
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().remove(KEY_PROFILE).commit()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("UserSessionManager", "Operation failed", e)
        }
        UserSession.clear()
    }
}
