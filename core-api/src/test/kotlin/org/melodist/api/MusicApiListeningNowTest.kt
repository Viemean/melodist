package org.melodist.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MusicApiListeningNowTest {
    @Test
    fun `parses listening now detail response cleanly`() {
        val raw =
            """
            {
              "req_detail": {
                "code": 0,
                "data": {
                  "cnt": 53,
                  "hasMore": 1,
                  "minListenTime": 1800,
                  "infos": [
                    {
                      "user": {
                        "eUin": "ENC_USER_01",
                        "name": "测试听众A",
                        "avatar": "http://example.com/a.jpg"
                      },
                      "listenTime": "在听"
                    },
                    {
                      "user": {
                        "eUin": "ENC_USER_02",
                        "name": "测试听众B",
                        "avatar": "//example.com/b.jpg"
                      },
                      "listenTime": "34分钟"
                    }
                  ]
                }
              }
            }
            """.trimIndent()

        val page = parseListeningNowDetailResponse(raw)
        assertNotNull(page)
        assertEquals(53, page!!.totalCount)
        assertTrue(page.hasMore)
        assertEquals(1800L, page.nextMinListenTime)
        assertEquals("ENC_USER_02", page.lastEncUin)
        assertEquals(2, page.users.size)
        assertEquals("https://example.com/a.jpg", page.users[0].avatarUrl)
        assertEquals("https://example.com/b.jpg", page.users[1].avatarUrl)
        assertEquals("34分钟", page.users[1].listenTimeText)
    }

    @Test
    fun `returns null when listening detail fails`() {
        val raw = """{"req_detail":{"code":1000,"data":{}}}"""
        assertNull(parseListeningNowDetailResponse(raw))
    }

    @Test
    fun `parses bullets filters blank entries and sorts newest first`() {
        val raw =
            """
            {
              "req_bullet": {
                "code": 0,
                "data": {
                  "bullets": [
                    {
                      "bulletID": "b1",
                      "content": "较早消息",
                      "timeST": 1000,
                      "type": 0,
                      "user": { "eUin": "ENC_OTHER", "name": "听众甲", "avatar": "" }
                    },
                    {
                      "bulletID": "b2",
                      "content": "   ",
                      "timeST": 1500,
                      "type": 2,
                      "user": { "eUin": "ENC_OTHER", "name": "听众乙", "avatar": "" }
                    },
                    {
                      "bulletID": "b3",
                      "content": "最新消息",
                      "timeST": 2000,
                      "type": 0,
                      "user": { "eUin": "ENC_SELF", "name": "我自己", "avatar": "https://example.com/me.jpg" }
                    }
                  ]
                }
              }
            }
            """.trimIndent()

        val bullets = parseListeningBulletsResponse(raw, selfEncUin = "ENC_SELF")
        assertEquals(2, bullets.size)
        assertEquals("b3", bullets[0].bulletId)
        assertTrue(bullets[0].isSelf)
        assertEquals("b1", bullets[1].bulletId)
        assertFalse(bullets[1].isSelf)
    }
}
