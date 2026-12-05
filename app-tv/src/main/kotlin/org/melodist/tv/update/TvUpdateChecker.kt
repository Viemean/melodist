package org.melodist.tv.update

import org.melodist.tv.BuildConfig
import org.melodist.data.update.UpdateChecker as CoreUpdateChecker
import org.melodist.data.update.UpdateResult as CoreUpdateResult

typealias UpdateResult = CoreUpdateResult

object TvUpdateChecker {
    const val REPO_WEB_URL = CoreUpdateChecker.REPO_WEB_URL

    private val targetKeyword: String
        get() = if (BuildConfig.FLAVOR == "qqtv") "qqtv" else "tv"

    suspend fun checkUpdate(): UpdateResult =
        CoreUpdateChecker.checkUpdate(
            currentVersion = BuildConfig.VERSION_NAME,
            targetKeyword = targetKeyword,
        )

    suspend fun checkUpdateDaily(
        context: android.content.Context,
        force: Boolean = false,
    ): UpdateResult? =
        CoreUpdateChecker.checkUpdateDaily(
            context = context,
            currentVersion = BuildConfig.VERSION_NAME,
            targetKeyword = targetKeyword,
            force = force,
        )

    fun isNewerVersion(
        remoteTag: String,
        localVersion: String,
    ): Boolean = CoreUpdateChecker.isNewerVersion(remoteTag, localVersion)
}
