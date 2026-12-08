package org.melodist.api

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.melodist.model.CommentPage
import org.melodist.model.SongComment

class MusicApiCommentTest {
    @Test
    fun `parseCommentElement correctly extracts fields from standard comment json`() {
        val rawJson =
            """
            {
              "avatarurl": "https://thirdwx.qlogo.cn/avatar123",
              "commentid": "cmt_1001",
              "nick": "测试听友",
              "praisenum": 999,
              "rootcommentcontent": "这首歌的前奏太绝了！",
              "time": 1700000000
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseCommentElement(element, isHot = true)

        assertNotNull(comment)
        assertEquals("cmt_1001", comment?.commentId)
        assertEquals("测试听友", comment?.nick)
        assertEquals("https://thirdwx.qlogo.cn/avatar123", comment?.avatarUrl)
        assertEquals("这首歌的前奏太绝了！", comment?.content)
        assertEquals(999, comment?.praiseNum)
        assertEquals(1700000000L, comment?.timeSec)
        assertTrue(comment?.isHot == true)
    }

    @Test
    fun `parseCommentElement falls back to alternative fields and handles empty nickname`() {
        val rawJson =
            """
            {
              "rootcommentid": "root_2002",
              "rootcommentnick": "@另外一个听众",
              "commentcontent": "深夜循环中",
              "time": 1710000000
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseCommentElement(element, isHot = false)

        assertNotNull(comment)
        assertEquals("root_2002", comment?.commentId)
        assertEquals("另外一个听众", comment?.nick)
        assertEquals("深夜循环中", comment?.content)
        assertEquals(0, comment?.praiseNum)
        assertFalse(comment?.isHot == true)
    }

    @Test
    fun `parseCommentElement returns null when comment content is blank`() {
        val rawJson =
            """
            {
              "commentid": "cmt_empty",
              "nick": "路人甲",
              "rootcommentcontent": "   "
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseCommentElement(element, isHot = false)
        assertNull(comment)
    }

    @Test
    fun `commentPage model holds totalCount and separates hot and normal comments`() {
        val hotComment =
            SongComment(
                commentId = "h1",
                nick = "热评用户",
                content = "高赞好评",
                isHot = true,
            )
        val normalComment =
            SongComment(
                commentId = "n1",
                nick = "普通用户",
                content = "刚刚听完",
                isHot = false,
            )

        val page =
            CommentPage(
                totalCount = 1000,
                hotComments = listOf(hotComment),
                comments = listOf(normalComment),
                hasMore = true,
            )

        assertEquals(1000, page.totalCount)
        assertEquals(1, page.hotComments.size)
        assertEquals(1, page.comments.size)
        assertTrue(page.hasMore)
        assertTrue(page.hotComments.first().isHot)
        assertFalse(page.comments.first().isHot)
    }

    @Test
    fun `parseModernCommentElement correctly extracts picture, size and location`() {
        val rawJson =
            """
            {
              "Avatar": "https://thirdwx.qlogo.cn/avatar_pic",
              "CmId": "mod_cmt_9001",
              "SeqNo": "1683661934034981888",
              "Nick": "☘️みどりお",
              "Content": "谁还记得他只是一个16岁的少女？",
              "PubTime": 1712822400,
              "PraiseNum": 520,
              "Pic": "https://music-file.y.qq.com/comment/u/test/5f805198.jpeg",
              "PicSize": "900x1440",
              "Location": "广东"
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseModernCommentElement(element, isHot = true)

        assertNotNull(comment)
        assertEquals("mod_cmt_9001", comment?.commentId)
        assertEquals("1683661934034981888", comment?.seqNo)
        assertEquals("☘️みどりお", comment?.nick)
        assertEquals("https://thirdwx.qlogo.cn/avatar_pic", comment?.avatarUrl)
        assertEquals("谁还记得他只是一个16岁的少女？", comment?.content)
        assertEquals(1712822400L, comment?.timeSec)
        assertEquals(520, comment?.praiseNum)
        assertTrue(comment?.isHot == true)
        assertEquals("https://music-file.y.qq.com/comment/u/test/5f805198.jpeg", comment?.picUrl)
        assertEquals("900x1440", comment?.picSize)
        assertEquals("广东", comment?.location)
    }

    @Test
    fun `parseModernCommentElement falls back to SeqNo when CmId is blank`() {
        val rawJson =
            """
            {
              "SeqNo": "1777999888111",
              "Nick": "匿名听友",
              "Content": "好听"
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseModernCommentElement(element, isHot = false)

        assertNotNull(comment)
        assertEquals("1777999888111", comment?.commentId)
        assertEquals("1777999888111", comment?.seqNo)
    }

    @Test
    fun `decodeHtmlEntities unescapes common HTML entities correctly`() {
        val raw = "&quot;Hello&quot;&nbsp;&amp;&nbsp;&lt;World&gt;&#13;Line2"
        val decoded = decodeHtmlEntities(raw)
        assertEquals("\"Hello\" & <World>\nLine2", decoded)
    }

    @Test
    fun `parseModernCommentElement correctly parses IsSelf field`() {
        val rawJson =
            """
            {
              "CmId": "my_cmt_01",
              "Nick": "我",
              "Content": "自己发布的评论",
              "IsSelf": 1
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseModernCommentElement(element, isHot = false)

        assertNotNull(comment)
        assertTrue(comment?.isSelf == true)
    }

    @Test
    fun `parseCommentElement correctly parses enable_delete as isSelf`() {
        val rawJson =
            """
            {
              "commentid": "legacy_my_cmt",
              "nick": "测试用户",
              "rootcommentcontent": "旧版自己的评论",
              "enable_delete": 1
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseCommentElement(element, isHot = false)

        assertNotNull(comment)
        assertTrue(comment?.isSelf == true)
    }

    @Test
    fun `parseModernCommentElement correctly parses ReplyCnt`() {
        val rawJson =
            """
            {
              "CmId": "cmt_with_replies",
              "Nick": "幻冬",
              "Content": "怎么没翻译啊",
              "ReplyCnt": 5
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseModernCommentElement(element, isHot = false)

        assertNotNull(comment)
        assertEquals(5, comment?.replyCnt)
    }

    @Test
    fun `parseCommentElement correctly parses middlecommentcontent as replyCnt`() {
        val rawJson =
            """
            {
              "commentid": "legacy_cmt_with_replies",
              "nick": "旧版听友",
              "rootcommentcontent": "旧版楼中楼",
              "middlecommentcontent": [
                {"subcommentid": "sub_1", "subcommentcontent": "回复1"},
                {"subcommentid": "sub_2", "subcommentcontent": "回复2"}
              ]
            }
            """.trimIndent()
        val element = Json.parseToJsonElement(rawJson)
        val comment = parseCommentElement(element, isHot = false)

        assertNotNull(comment)
        assertEquals(2, comment?.replyCnt)
    }

    @Test
    fun `buildGetCmCountPayload builds song and album requests with optional count_ver`() {
        val songPayload =
            buildGetCmCountPayload(
                bizType = 1,
                bizId = 97773L,
                cachedInfo = CommentCountInfo(count = 411001, countVer = "ver_123", countView = "40w+"),
            )
        assertTrue(songPayload.contains("\"module\":\"music.globalComment.CommentCountSrv\""))
        assertTrue(songPayload.contains("\"method\":\"GetCmCount\""))
        assertTrue(songPayload.contains("\"biz_id\":\"97773\""))
        assertTrue(songPayload.contains("\"biz_type\":1"))
        assertTrue(songPayload.contains("\"biz_sub_type\":2"))
        assertTrue(songPayload.contains("\"count\":411001"))
        assertTrue(songPayload.contains("\"count_ver\":\"ver_123\""))

        val albumPayload = buildGetCmCountPayload(bizType = 2, bizId = 8220L)
        assertTrue(albumPayload.contains("\"biz_id\":\"8220\""))
        assertTrue(albumPayload.contains("\"biz_type\":2"))
        assertFalse(albumPayload.contains("biz_sub_type"))
        assertFalse(albumPayload.contains("count_ver"))
    }

    @Test
    fun `parseCmCountResponse extracts count, countVer and countView`() {
        val rawJson =
            """
            {
              "code": 0,
              "req": {
                "code": 0,
                "data": {
                  "response": {
                    "biz_type": 1,
                    "biz_id": "97773",
                    "biz_sub_type": 2,
                    "count": 411001,
                    "count_ver": "1796758486352833564",
                    "count_view": "40w+",
                    "icon_list": null
                  },
                  "cmTabType": 0
                }
              }
            }
            """.trimIndent()
        val info = parseCmCountResponse(rawJson)
        assertNotNull(info)
        assertEquals(411001, info?.count)
        assertEquals("1796758486352833564", info?.countVer)
        assertEquals("40w+", info?.countView)
    }

    @Test
    fun `parseCmCountResponse returns null on non-zero code or null response`() {
        val errJson = """{"code":0,"req":{"code":1000,"data":{"response":null}}}"""
        assertNull(parseCmCountResponse(errJson))
    }
}
