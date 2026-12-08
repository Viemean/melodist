package org.melodist.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.MvFileType

class MusicApiMvTest {
    @Test
    fun parseMvUrlsResponse_filtersValidStreamsAndSelectsWithDowngrade() {
        val sample =
            """
            {
              "code": 0,
              "data": {
                "u00222le4ox": {
                  "mp4": [
                    {"filetype": 10, "code": 0, "format": 264, "fileSize": 1000, "expire": 86400, "freeflow_url": ["https://cdn1.example/360.mp4"], "url": ["https://cdn2.example/360.mp4"]},
                    {"filetype": 30, "code": 0, "format": 264, "fileSize": 3000, "expire": 86400, "freeflow_url": ["https://cdn1.example/720.mp4"], "url": ["https://cdn1.example/720.mp4", "https://cdn2.example/720.mp4"]},
                    {"filetype": 40, "code": 1000, "format": 264, "fileSize": 0, "expire": 86400, "freeflow_url": [], "url": []},
                    {"filetype": 50, "code": 2000, "format": 264, "fileSize": 0, "expire": 86400, "freeflow_url": [], "url": []}
                  ]
                }
              }
            }
            """.trimIndent()

        val result = parseMvUrlsResponse("u00222le4ox", Json.parseToJsonElement(sample).jsonObject)
        assertNotNull(result)
        requireNotNull(result)
        assertTrue(result.requiresAuthForHigherQuality)
        assertEquals(listOf(MvFileType.P720, MvFileType.P360), result.streams.map { it.fileType })
        assertEquals(listOf("https://cdn1.example/720.mp4", "https://cdn2.example/720.mp4"), result.streams.first().urls)

        // 偏好 1080P 时自动降级到 720P
        assertEquals(MvFileType.P720, result.selectStream(MvFileType.P1080)?.fileType)
        // 偏好 720P 精确命中
        assertEquals(MvFileType.P720, result.selectStream(MvFileType.P720)?.fileType)
        // 偏好 480P 自动降级到 360P
        assertEquals(MvFileType.P360, result.selectStream(MvFileType.P480)?.fileType)
    }

    @Test
    fun parseMvDetailResponse_normalizesHttpsAndSingers() {
        val sample =
            """
            {
              "code": 0,
              "data": {
                "u00222le4ox": {
                  "vid": "u00222le4ox",
                  "name": "告白气球",
                  "desc": "MV 简介",
                  "cover_pic": "http://y.gtimg.cn/music/photo_new/sample.jpg",
                  "duration": 215,
                  "playcnt": 80692441,
                  "pubdate": 1477584000,
                  "width": 1920,
                  "height": 1080,
                  "singers": [{"name": "周杰伦"}]
                }
              }
            }
            """.trimIndent()

        val detail = parseMvDetailResponse("u00222le4ox", Json.parseToJsonElement(sample).jsonObject)
        assertNotNull(detail)
        requireNotNull(detail)
        assertEquals("告白气球", detail.title)
        assertEquals("周杰伦", detail.singer)
        assertEquals("https://y.gtimg.cn/music/photo_new/sample.jpg", detail.coverUrl)
        assertEquals(215, detail.durationSeconds)
        assertEquals(1080, detail.height)
    }

    @Test
    fun parseArtistTabMvs_parsesVideoTabItems() {
        val sample =
            """
            {
              "code": 0,
              "data": {
                "HasMore": 1,
                "VideoTab": {
                  "VideoList": [
                    {"mvid": 293791, "vid": "w0026q7f01a", "title": "晴天", "picurl": "http://y.gtimg.cn/sample.jpg", "duration": 317, "playcnt": 120652064, "pubdate": 1059408000}
                  ]
                }
              }
            }
            """.trimIndent()

        val page = parseArtistTabMvs(Json.parseToJsonElement(sample).jsonObject)
        assertTrue(page.hasMore)
        assertEquals(1, page.mvs.size)
        assertEquals("w0026q7f01a", page.mvs.first().vid)
        assertEquals("https://y.gtimg.cn/sample.jpg", page.mvs.first().coverUrl)
        val firstTitle = page.mvs.first().title
        assertFalse(firstTitle.isBlank())
    }

    @Test
    fun extractOfficialMvVid_filtersUgcShortVideoAndKeepsOfficialMv() {
        val official = Json.parseToJsonElement("""{"id": 293791, "vid": "w0026q7f01a", "vt": 0}""").jsonObject
        val ugc = Json.parseToJsonElement("""{"id": 0, "vid": "013eo1WU35d6ju", "vt": 1}""").jsonObject
        val zeroId = Json.parseToJsonElement("""{"id": 0, "vid": "013eo1WU35d6ju", "vt": 0}""").jsonObject

        assertEquals("w0026q7f01a", extractOfficialMvVid(official))
        assertEquals("", extractOfficialMvVid(ugc))
        assertEquals("", extractOfficialMvVid(zeroId))
    }
}
