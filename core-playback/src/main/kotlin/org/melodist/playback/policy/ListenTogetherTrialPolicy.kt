package org.melodist.playback.policy

import org.melodist.model.AudioQualityTier
import org.melodist.model.Song

/**
 * VIP 试听流策略。
 * 当单人非 VIP 或一起听房间存在非 VIP 成员且播放 VIP 在线歌曲时，强制拉取试听流、使用标准音质、跳过探针并禁止切换音质。
 */
class ListenTogetherTrialPolicy(
    private val isVipRestrictedProvider: () -> Boolean,
) : PlaybackStreamPolicy {
    override val name: String = "VipTrial"

    override val priority: Int = 100

    override fun isActive(song: Song?): Boolean {
        if (song == null) return false
        val isLocalOrWebDav =
            song.songMid.startsWith("webdav_") ||
                song.songMid.startsWith("local_") ||
                !song.localFilePath.isNullOrBlank()
        if (isLocalOrWebDav) return false
        return isVipRestrictedProvider() && song.isVip
    }

    override fun resolveDurationMs(song: Song): Long? = null

    override fun resolveInitialTier(
        song: Song,
        preferredTier: AudioQualityTier,
    ): AudioQualityTier = AudioQualityTier.Standard

    override fun isQualityProbeAllowed(song: Song): Boolean = false

    override fun shouldBypassCache(song: Song): Boolean = true

    override fun isForceTrial(song: Song): Boolean = true

    override fun shouldBypassPrefetch(song: Song): Boolean = true

    override fun evaluateSwitchTierInterception(
        song: Song,
        targetTier: AudioQualityTier,
    ): String = "试听音乐不支持切换音质哦"

    override fun resolveTierBadgeText(
        song: Song,
        currentTier: AudioQualityTier,
    ): String = "试听"
}
