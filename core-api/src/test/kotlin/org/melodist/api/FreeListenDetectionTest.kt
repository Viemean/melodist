package org.melodist.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FreeListenDetectionTest {
    @Test
    fun `detects shake free listen from probe action switch bit 1`() {
        val json =
            """
            {
              "freeMode": { "code": 0, "data": { "startTs": 0, "endTs": 0, "expire": 0 } },
              "freeProbe1": { "data": { "track_info": { "pay": { "pay_play": 1 }, "action": { "switch": 16897283 } } } },
              "freeProbe2": { "data": { "track_info": { "pay": { "pay_play": 1 }, "action": { "switch": 16897795 } } } }
            }
            """.trimIndent()
        val (active, expireAt) = parseFreeListenStatus(Json.parseToJsonElement(json).jsonObject, nowSec = 1_700_000_000L)
        assertTrue(active)
        assertEquals("", expireAt)
    }

    @Test
    fun `returns false for normal non-vip when bit 1 is 0 and freeMode expired`() {
        val json =
            """
            {
              "freeMode": { "code": 0, "data": { "startTs": 0, "endTs": 0, "expire": 0 } },
              "freeProbe1": { "data": { "track_info": { "pay": { "pay_play": 1 }, "action": { "switch": 16897281 } } } },
              "freeProbe2": { "data": { "track_info": { "pay": { "pay_play": 1 }, "action": { "switch": 16897281 } } } }
            }
            """.trimIndent()
        val (active, expireAt) = parseFreeListenStatus(Json.parseToJsonElement(json).jsonObject, nowSec = 1_700_000_000L)
        assertFalse(active)
        assertEquals("", expireAt)
    }

    @Test
    fun `detects active freeMode with formatted expiration time`() {
        val nowSec = 1_700_000_000L
        val endTs = nowSec + 600L
        val json =
            """
            {
              "freeMode": { "code": 0, "data": { "startTs": $nowSec, "endTs": $endTs, "expire": 600 } }
            }
            """.trimIndent()
        val (active, expireAt) = parseFreeListenStatus(Json.parseToJsonElement(json).jsonObject, nowSec = nowSec)
        assertTrue(active)
        assertTrue(expireAt.isNotBlank())
    }

    @Test
    fun `free listen user profile resolves to FREE_LISTEN tier`() {
        val profile = UserProfile(uin = "12345", isVip = false, hasFreeListen = true)
        assertEquals(PlaybackVipTier.FREE_LISTEN, profile.vipTier)
        assertTrue(profile.vipTier.canPlayVipFull)
        assertFalse(profile.vipTier.isFormalVip)
    }

    @Test
    fun `formats free listen remaining duration cleanly`() {
        val baseMs =
            java.time.LocalDateTime
                .of(2027, 1, 2, 22, 0, 0)
                .atZone(java.time.ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        assertEquals("生效中", formatFreeListenRemaining("", nowMs = baseMs))
        assertEquals("已到期", formatFreeListenRemaining("2027-01-02 22:00:00", nowMs = baseMs))
        assertEquals("剩余 45 秒", formatFreeListenRemaining("2027-01-02 22:00:45", nowMs = baseMs))
        assertEquals("剩余 29 分 38 秒", formatFreeListenRemaining("2027-01-02 22:29:38", nowMs = baseMs))
        assertEquals("剩余 2 小时 15 分钟", formatFreeListenRemaining("2027-01-03 00:15:00", nowMs = baseMs))
        assertEquals("剩余 1 天 4 小时", formatFreeListenRemaining("2027-01-04 02:14:27", nowMs = baseMs))
        assertEquals("剩余 30 分 0 秒", formatFreeListenRemaining("2027-01-02 22:30", nowMs = baseMs))
    }
}
