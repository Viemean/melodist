package org.melodist.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

class SongDetailAndLocalMatchTest {
    @Test
    fun parseSongCreditsResponse_extractsCoreCreditsAndBasicInfo() {
        val sampleJson =
            """
            {
              "req_0": {
                "code": 0,
                "data": {
                  "basic": {
                    "genre": {"content": "POP流行"},
                    "language": {"content": "国语"},
                    "company_name": {"content": "杰威尔音乐有限公司"}
                  },
                  "team": {
                    "word_author": [{"mid": "003EMVxj1F1Rqg", "name": "方文山", "id": 1261654, "title": "作词"}],
                    "music_author": [{"mid": "0025NhlN2yWrP4", "name": "周杰伦", "id": 4558, "title": "作曲"}],
                    "arranger": [],
                    "producer": [{"mid": "001tV0bq07K1e4", "name": "钟兴民", "id": 43380, "title": "制作人"}]
                  }
                }
              }
            }
            """.trimIndent()

        val credits = parseSongCreditsResponse(sampleJson)
        assertNotNull(credits)
        assertEquals(listOf("方文山"), credits!!.lyricists.map { it.name })
        assertEquals(listOf("周杰伦"), credits.composers.map { it.name })
        assertTrue(credits.arrangers.isEmpty())
        assertEquals(listOf("钟兴民"), credits.producers.map { it.name })
        assertEquals("POP流行", credits.genre)
        assertEquals("国语", credits.language)
        assertEquals("杰威尔音乐有限公司", credits.companyName)
        assertEquals(5, credits.displayRows().size)
    }

    @Test
    fun parseFavoriteCategoryResponse_parsesNonEmptyTabsAndFolders() {
        val sampleJson =
            """
            {
              "req_0": {
                "code": 0,
                "data": {
                  "t_Genre": {
                    "title": "流派",
                    "list": [
                      {
                        "id": 10,
                        "title": "流行",
                        "category_key": "genre_pop",
                        "list": [{"song_id": 101}, {"song_id": 102}, {"song_id": 101}]
                      },
                      {
                        "id": 11,
                        "title": "空分类",
                        "category_key": "genre_empty",
                        "list": []
                      }
                    ]
                  },
                  "t_Period": {
                    "title": "年代",
                    "list": [
                      {
                        "id": 20,
                        "title": "00年代",
                        "category_key": "period_00s",
                        "list": [{"song_id": 101}]
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()

        val result = parseFavoriteCategoryResponse(sampleJson)
        assertEquals(2, result.tabs.size)
        assertEquals("流派", result.tabs[0].title)
        assertEquals(1, result.tabs[0].folders.size)
        assertEquals(listOf(101L, 102L), result.tabs[0].folders[0].songIds)
        assertEquals("年代", result.tabs[1].title)
        assertEquals("00年代", result.tabs[1].folders[0].title)
    }

    @Test
    fun localMatch_buildsBase64XmlAndDecodesZlibResponse() {
        val xml =
            buildLocalMatchRequestXml(
                listOf(
                    LocalMatchQuery(
                        keyId = 1,
                        title = "青花瓷",
                        artist = "周杰伦",
                        album = "我很忙",
                        durationSeconds = 239,
                        fileName = "周杰伦 - 青花瓷.flac",
                    ),
                ),
            )
        assertTrue(xml.contains("<cid>205361338</cid>"))
        assertTrue(xml.contains("<duration>239</duration>"))
        assertTrue(xml.contains("<keyid>1</keyid>"))

        val jsonPayload =
            """
            {
              "code": 0,
              "message": "success",
              "data": [
                {
                  "keyid": 1,
                  "result": 0,
                  "songinfo": {
                    "id": 410316,
                    "mid": "002qU5aY3Qu24y",
                    "name": "青花瓷",
                    "interval": 239,
                    "singer": [{"id": 4558, "mid": "0025NhlN2yWrP4", "name": "周杰伦"}],
                    "album": {"id": 33021, "mid": "002eFUFm2XYZ7z", "name": "我很忙"},
                    "file": {"media_mid": "0015zR8B3gjJLl"},
                    "mv": {"vid": "l00131om505"}
                  }
                }
              ]
            }
            """.trimIndent()

        val compressed =
            ByteArrayOutputStream().use { out ->
                out.write(ByteArray(5))
                DeflaterOutputStream(out).use { def ->
                    def.write(jsonPayload.toByteArray(Charsets.UTF_8))
                }
                out.toByteArray()
            }

        val decoded = decodeLocalMatchResponseBytes(compressed)
        val parsed = parseLocalMatchResponse(decoded)
        val song = parsed[1]
        assertNotNull(song)
        assertEquals("002qU5aY3Qu24y", song!!.songMid)
        assertEquals("青花瓷", song.name)
        assertEquals("周杰伦", song.singer)
        assertEquals("我很忙", song.album)
        assertEquals("002eFUFm2XYZ7z", song.albumMid)
        assertEquals("l00131om505", song.mvVid)
    }

    @Test
    fun parseSongLabelIdsResponse_extractsRuleIdsAndPreservesEmptyLists() {
        val sampleJson =
            """
            {
              "req_0": {
                "code": 0,
                "data": {
                  "retCode": 0,
                  "msg": "success",
                  "resultData": [
                    { "mediaId": 718477, "totalNum": 1, "ruleIdList": [75] },
                    { "mediaId": 200380820, "totalNum": 1, "ruleIdList": [19] },
                    { "mediaId": 97773, "totalNum": 0, "ruleIdList": [] }
                  ]
                }
              }
            }
            """.trimIndent()

        val parsed = parseSongLabelIdsResponse(sampleJson)
        assertEquals(listOf(75), parsed[718477L])
        assertEquals(listOf(19), parsed[200380820L])
        assertEquals(emptyList<Int>(), parsed[97773L])
    }
}
