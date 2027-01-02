package org.melodist.playback

import org.melodist.api.PlaybackCredentialsManager
import org.melodist.model.Song
import org.melodist.playback.policy.PlaybackPolicyCoordinator

/**
 * 封装 VIP 试听权限校验、二次点击确认与试听状态提示。
 */
internal class PlaybackTrialGuard(
    private val policyCoordinator: PlaybackPolicyCoordinator,
    private val currentSongProvider: () -> Song?,
    private val notifyUser: (String) -> Unit,
) {
    private var pendingTrialSongMid: String? = null
    private var pendingTrialTime: Long = 0L
    private var lastNotifiedTrialSongMid: String? = null

    fun isVipPlaybackRestricted(): Boolean {
        val tier = PlaybackCredentialsManager.getEffectiveVipTier()
        return if (ListenTogetherManager.isInRoom) {
            !tier.isFormalVip || !ListenTogetherManager.isBothVip.value
        } else {
            !tier.canPlayVipFull
        }
    }

    fun reset() {
        pendingTrialSongMid = null
        pendingTrialTime = 0L
        lastNotifiedTrialSongMid = null
    }

    fun clearLastNotified() {
        lastNotifiedTrialSongMid = null
    }

    fun checkTrialClick(song: Song): Boolean {
        val now = System.currentTimeMillis()
        return if (pendingTrialSongMid == song.songMid && (now - pendingTrialTime) < TRIAL_CONFIRM_WINDOW_MS) {
            pendingTrialSongMid = null
            pendingTrialTime = 0L
            true
        } else {
            pendingTrialSongMid = song.songMid
            pendingTrialTime = now
            val hint =
                if (ListenTogetherManager.isInRoom) {
                    "VIP 歌曲需双方开通会员，再次点击可试听"
                } else {
                    "VIP 歌曲需开通会员，再次点击可试听"
                }
            notifyUser(hint)
            false
        }
    }

    fun checkAndNotifyTrial(song: Song?) {
        val target = song ?: currentSongProvider() ?: return
        if (policyCoordinator.isTrialActive(target) && lastNotifiedTrialSongMid != target.songMid) {
            lastNotifiedTrialSongMid = target.songMid
            val hint =
                if (ListenTogetherManager.isInRoom) {
                    val isSelfVip = PlaybackCredentialsManager.getEffectiveVipTier().isFormalVip
                    if (isSelfVip) {
                        "对方不是 VIP，正在播放试听片段"
                    } else {
                        "您不是 VIP，正在播放试听片段"
                    }
                } else {
                    "正在播放试听片段"
                }
            notifyUser(hint)
        }
    }

    private companion object {
        private const val TRIAL_CONFIRM_WINDOW_MS = 3000L
    }
}
