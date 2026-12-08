package org.melodist.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 歌手歌曲版本屏蔽偏好持久化管理器（跨歌手生效，展示时按当前歌手可用版本求交集）。
 */
object ArtistVersionFilterPrefs {
    private const val PREF_NAME = "melodist_artist_version_filter"
    private const val KEY_EXCLUDED_VERSION_IDS = "excluded_version_ids"

    private var prefs: SharedPreferences? = null
    private val _excludedVersionIds = MutableStateFlow<Set<Int>>(emptySet())
    val excludedVersionIds: StateFlow<Set<Int>> = _excludedVersionIds.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            _excludedVersionIds.value = readFromPrefs()
        }
    }

    fun getExcludedVersionIds(): Set<Int> = _excludedVersionIds.value

    @Synchronized
    fun updateForAvailableVersions(
        availableVersionIds: Set<Int>,
        selectedExcludedIds: Set<Int>,
    ) {
        val current = _excludedVersionIds.value
        val next = (current - availableVersionIds) + (selectedExcludedIds intersect availableVersionIds)
        if (next == current) return
        _excludedVersionIds.value = next
        saveToPrefs(next)
    }

    private fun readFromPrefs(): Set<Int> {
        val raw = prefs?.getStringSet(KEY_EXCLUDED_VERSION_IDS, null) ?: return emptySet()
        return raw.mapNotNull { it.toIntOrNull() }.toSet()
    }

    private fun saveToPrefs(ids: Set<Int>) {
        prefs
            ?.edit()
            ?.putStringSet(KEY_EXCLUDED_VERSION_IDS, ids.map { it.toString() }.toSet())
            ?.apply()
    }
}
