package org.melodist.mobile.hyper

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.mobile.lyricisland.LyricIslandSnapshot

class HyperFocusV3PayloadBuilderTest {
    @Test
    fun `buildParamJson produces valid Focus V3 structure`() {
        val snapshot =
            LyricIslandSnapshot(
                songMid = "mid_123",
                songName = "Test Song",
                singer = "Test Artist",
                coverUrl = "",
                displayLyric = "Current lyric line",
                fullLyric = "Current lyric line\nTranslated line",
                progressPercent = 42,
                progressBucket = 8,
                isPlaying = true,
            )

        val raw =
            HyperFocusV3PayloadBuilder.buildParamJson(
                snapshot = snapshot,
                packageName = "org.melodist.mobile",
                hasIslandArtwork = false,
            )
        val root = Json.parseToJsonElement(raw).jsonObject
        val paramV2 = root["param_v2"]!!.jsonObject

        assertEquals("lyric_display", paramV2["business"]!!.jsonPrimitive.content)
        assertEquals(1, paramV2["protocol"]!!.jsonPrimitive.int)
        assertTrue(paramV2["updatable"]!!.jsonPrimitive.boolean)
        assertEquals(42, paramV2["progressInfo"]!!.jsonObject["progress"]!!.jsonPrimitive.int)
        assertEquals(
            "Current lyric line\nTranslated line",
            paramV2["chatInfo"]!!.jsonObject["title"]!!.jsonPrimitive.content,
        )
        assertTrue(paramV2["param_island"]!!.jsonObject.containsKey("bigIslandArea"))
        assertTrue(paramV2["param_island"]!!.jsonObject.containsKey("smallIslandArea"))
    }
}
