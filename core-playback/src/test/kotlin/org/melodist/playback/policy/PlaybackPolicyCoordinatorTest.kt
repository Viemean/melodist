package org.melodist.playback.policy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.api.PlaybackVipTier
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song

class PlaybackPolicyCoordinatorTest {
    private fun createSong(
        mid: String,
        isVip: Boolean,
        durationSeconds: Int = 180,
        localFilePath: String? = null,
    ): Song =
        Song(
            songId = mid.hashCode().toLong(),
            songMid = mid,
            name = mid,
            singer = "Singer",
            album = "Album",
            isVip = isVip,
            durationSeconds = durationSeconds,
            localFilePath = localFilePath,
        )

    @Test
    fun `test ListenTogetherTrialPolicy behavior when active and inactive`() {
        var isVipRestricted = false
        val policy =
            ListenTogetherTrialPolicy(
                isVipRestrictedProvider = { isVipRestricted },
            )

        val vipSong = createSong("vip_track", isVip = true, durationSeconds = 240)
        val freeSong = createSong("free_track", isVip = false, durationSeconds = 180)
        val localSong = createSong("local_track", isVip = true, localFilePath = "/tmp/a.flac")

        // 场景 1：有 VIP 权限时，不激活
        assertFalse(policy.isActive(vipSong))

        // 场景 2：权限受限时，播放免费或本地歌曲不激活
        isVipRestricted = true
        assertFalse(policy.isActive(freeSong))
        assertFalse(policy.isActive(localSong))

        // 场景 3：权限受限时，播放 VIP 在线歌曲，策略激活且不硬截断试听时长
        assertTrue(policy.isActive(vipSong))
        assertNull(policy.resolveDurationMs(vipSong))
        assertEquals(AudioQualityTier.Standard, policy.resolveInitialTier(vipSong, AudioQualityTier.Master))
        assertFalse(policy.isQualityProbeAllowed(vipSong))
        assertTrue(policy.shouldBypassCache(vipSong))
        assertTrue(policy.isForceTrial(vipSong))
        assertTrue(policy.shouldBypassPrefetch(vipSong))
        assertEquals("试听音乐不支持切换音质哦", policy.evaluateSwitchTierInterception(vipSong, AudioQualityTier.HQ))
        assertEquals("试听", policy.resolveTierBadgeText(vipSong, AudioQualityTier.Standard))
    }

    @Test
    fun `test PlaybackPolicyCoordinator unifies single non-VIP and ListenTogether trial`() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val roomFlow = MutableStateFlow<String?>(null)
        val bothVipFlow = MutableStateFlow(true)
        val vipTierFlow = MutableStateFlow(PlaybackVipTier.GREEN)
        val currentSongFlow = MutableStateFlow<Song?>(null)

        val policy =
            ListenTogetherTrialPolicy(
                isVipRestrictedProvider = {
                    if (roomFlow.value != null) {
                        !vipTierFlow.value.isFormalVip || !bothVipFlow.value
                    } else {
                        !vipTierFlow.value.canPlayVipFull
                    }
                },
            )

        val coordinator =
            PlaybackPolicyCoordinator(
                scope = scope,
                currentRoomFlow = roomFlow,
                isBothVipFlow = bothVipFlow,
                effectiveVipTierFlow = vipTierFlow,
                currentSongFlow = currentSongFlow,
                policies = listOf(policy),
            )

        val normalSong = createSong("normal_track", isVip = false, durationSeconds = 200)
        val vipSong = createSong("vip_track", isVip = true, durationSeconds = 300)

        assertEquals(200_000L, coordinator.resolveDurationMs(normalSong))
        assertNull(coordinator.resolvePolicyDurationMs(normalSong))
        assertNull(coordinator.resolveInitialTier(normalSong, AudioQualityTier.HiRes))
        assertTrue(coordinator.isQualityProbeAllowed(normalSong))
        assertFalse(coordinator.shouldBypassCache(normalSong))
        assertFalse(coordinator.isForceTrial(normalSong))
        assertFalse(coordinator.shouldBypassPrefetch(normalSong))
        assertNull(coordinator.evaluateSwitchTierInterception(normalSong, AudioQualityTier.SQ))
        assertEquals("母带", coordinator.resolveTierBadgeText(normalSong, AudioQualityTier.Master))
        assertFalse(coordinator.isTrialActive(normalSong))
        assertFalse(coordinator.isListenTogetherTrialActive.value)

        // 场景 1：单人非 VIP 播放 VIP 歌曲
        vipTierFlow.value = PlaybackVipTier.NONE
        currentSongFlow.value = vipSong
        assertTrue(coordinator.isTrialActive(vipSong))
        assertTrue(coordinator.isListenTogetherTrialActive.value)
        assertNull(coordinator.resolvePolicyDurationMs(vipSong))
        assertTrue(coordinator.isForceTrial(vipSong))
        assertEquals("试听", coordinator.resolveTierBadgeText(vipSong, AudioQualityTier.Standard))

        // 场景 1.5：单人免费听（摇一摇 / 免费模式）播放 VIP 歌曲，不受试听限制
        vipTierFlow.value = PlaybackVipTier.FREE_LISTEN
        assertFalse(coordinator.isTrialActive(vipSong))
        assertFalse(coordinator.isListenTogetherTrialActive.value)
        assertFalse(coordinator.isForceTrial(vipSong))

        // 场景 2：单人 VIP 播放 VIP 歌曲
        vipTierFlow.value = PlaybackVipTier.GREEN
        assertFalse(coordinator.isTrialActive(vipSong))
        assertFalse(coordinator.isListenTogetherTrialActive.value)

        // 场景 2.5：一起听房间内仅免费听权益，仍受试听限制
        roomFlow.value = "room_1"
        bothVipFlow.value = true
        vipTierFlow.value = PlaybackVipTier.FREE_LISTEN
        assertTrue(coordinator.isTrialActive(vipSong))
        assertTrue(coordinator.isListenTogetherTrialActive.value)

        // 场景 3：一起听非双 VIP 播放 VIP 歌曲（即使自己为 VIP）
        vipTierFlow.value = PlaybackVipTier.GREEN
        bothVipFlow.value = false
        assertTrue(coordinator.isTrialActive(vipSong))
        assertTrue(coordinator.isListenTogetherTrialActive.value)
        assertNull(coordinator.resolvePolicyDurationMs(vipSong))
        assertEquals(AudioQualityTier.Standard, coordinator.resolveInitialTier(vipSong, AudioQualityTier.Master))
        assertFalse(coordinator.isQualityProbeAllowed(vipSong))
        assertTrue(coordinator.shouldBypassCache(vipSong))
        assertTrue(coordinator.isForceTrial(vipSong))
        assertTrue(coordinator.shouldBypassPrefetch(vipSong))
        assertEquals("试听音乐不支持切换音质哦", coordinator.evaluateSwitchTierInterception(vipSong, AudioQualityTier.SQ))
        assertEquals("试听", coordinator.resolveTierBadgeText(vipSong, AudioQualityTier.Standard))
    }
}
