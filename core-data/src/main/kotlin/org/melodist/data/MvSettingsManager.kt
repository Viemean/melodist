package org.melodist.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.melodist.model.MvFileType

/**
 * MV 播放分辨率偏好持久化管理器。
 * 未手动选择过时：已登录默认 1080P，未登录默认 720P。
 */
object MvSettingsManager {
    private const val PREF_NAME = "melodist_mv_settings"
    private const val KEY_PREFERRED_FILE_TYPE = "preferred_file_type"
    private const val UNSET_FILE_TYPE = -1

    private var prefs: SharedPreferences? = null
    private val _savedFileType = MutableStateFlow(UNSET_FILE_TYPE)
    val savedFileType: StateFlow<Int> = _savedFileType.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            _savedFileType.value = prefs?.getInt(KEY_PREFERRED_FILE_TYPE, UNSET_FILE_TYPE) ?: UNSET_FILE_TYPE
        }
    }

    fun getEffectivePreferredFileType(isLoggedIn: Boolean): Int {
        val saved = _savedFileType.value
        if (saved > 0) return saved
        return if (isLoggedIn) MvFileType.P1080 else MvFileType.P720
    }

    @Synchronized
    fun setPreferredFileType(fileType: Int) {
        if (fileType <= 0) return
        _savedFileType.value = fileType
        prefs?.edit()?.putInt(KEY_PREFERRED_FILE_TYPE, fileType)?.apply()
    }
}
