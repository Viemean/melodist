package org.melodist.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MusicApiSearchTest {
    @Test
    fun `parseMobileSongSearchData extracts qc, lyric snippet, grp versions and nextpage`() {
        val raw =
            """
            {
              "meta": { "nextpage": 2, "sum": 100 },
              "body": {
                "qc": [
                  { "type": 1, "word": "<em>周杰伦</em> 晴天" }
                ],
                "item_song": [
                  {
                    "id": 97773,
                    "mid": "0039MnYb0qxYhV",
                    "title": "晴天",
                    "singer": [{ "id": 4558, "mid": "0025NhlN2yWrP4", "name": "周杰伦" }],
                    "album": { "id": 8220, "mid": "000MkMni19ClKG", "name": "叶惠美" },
                    "interval": 269,
                    "lyric": "<em>故事的小黄花</em>\n从出生那年就飘着",
                    "grp": [
                      {
                        "id": 97774,
                        "mid": "0039MnYb0qxYhV_live",
                        "title": "晴天 (Live)",
                        "singer": [{ "id": 4558, "mid": "0025NhlN2yWrP4", "name": "周杰伦" }],
                        "album": { "id": 8221, "mid": "000MkMni19ClKH", "name": "演唱会" },
                        "interval": 280
                      }
                    ]
                  }
                ]
              }
            }
            """.trimIndent()
        val data = Json.parseToJsonElement(raw).jsonObject
        val result = parseMobileSongSearchData(data, pageSize = 30)

        assertEquals("周杰伦 晴天", result.correctedQuery)
        assertTrue(result.hasMore)
        assertEquals(1, result.items.size)
        val first = result.items.first()
        assertEquals("0039MnYb0qxYhV", first.song.songMid)
        assertEquals("故事的小黄花\n从出生那年就飘着", first.matchedLyric)
        assertEquals(1, first.otherVersions.size)
        assertEquals("晴天 (Live)", first.otherVersions.first().name)
    }

    @Test
    fun `parseMobileSongSearchData marks hasMore false when nextpage is -1`() {
        val raw =
            """
            {
              "meta": { "nextpage": -1, "sum": 1 },
              "body": {
                "qc": [],
                "item_song": [
                  {
                    "id": 1001,
                    "mid": "mock_mid_1",
                    "title": "Mock Song",
                    "singer": [{ "id": 1, "mid": "s1", "name": "Artist" }],
                    "album": { "id": 2, "mid": "a1", "name": "Album" },
                    "interval": 200
                  }
                ]
              }
            }
            """.trimIndent()
        val data = Json.parseToJsonElement(raw).jsonObject
        val result = parseMobileSongSearchData(data, pageSize = 30)

        assertFalse(result.hasMore)
        assertEquals("", result.correctedQuery)
        assertEquals(1, result.items.size)
    }
}
