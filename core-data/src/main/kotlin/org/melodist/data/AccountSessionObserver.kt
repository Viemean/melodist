package org.melodist.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.melodist.api.UserSession

/**
 * 监听登录账号的初始化与切换事件。
 */
internal object AccountSessionObserver {
    /**
     * 在给定 [scope] 中启动登录账号监听：
     * - 首个状态若已登录，触发 [onInitialLoggedIn]；
     * - 后续账号发生变化（切号或登出）时触发 [onAccountChanged]。
     */
    fun observeAccountChanges(
        scope: CoroutineScope,
        onInitialLoggedIn: suspend (uin: String) -> Unit,
        onAccountChanged: suspend (newUin: String) -> Unit,
    ): Job =
        scope.launch {
            var lastUin: String? = null
            UserSession.profileFlow.collect { profile ->
                val currentUin = if (UserSession.isLoggedIn) profile.uin else ""
                if (lastUin == null) {
                    lastUin = currentUin
                    if (currentUin.isNotBlank()) {
                        onInitialLoggedIn(currentUin)
                    }
                    return@collect
                }
                if (currentUin != lastUin) {
                    lastUin = currentUin
                    onAccountChanged(currentUin)
                }
            }
        }
}
