package org.melodist.api.scrobble

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.ScrobbleClientInfo
import org.melodist.model.ScrobbleSourceType
import org.melodist.model.ScrobbleTrackEvent

class ListenBrainzScrobbleClientTest {
    private val sampleEvent =
        ScrobbleTrackEvent(
            listenedAtEpochSec = 1798300000L,
            trackName = "風の名前",
            artistName = "MIMI / ヰ世界情緒",
            releaseName = "風の名前",
            durationMs = 210_000L,
            playedMs = 195_000L,
            completed = true,
            sourceType = ScrobbleSourceType.QQ_MUSIC,
            client =
                ScrobbleClientInfo(
                    mediaPlayer = "Melodist",
                    submissionClient = "Melodist Mobile",
                ),
        )

    @Test
    fun `buildNowPlayingPayload omits listened_at and non-standard fields`() {
        val raw = ListenBrainzScrobbleClient.buildNowPlayingPayload(sampleEvent)
        val root = Json.parseToJsonElement(raw).jsonObject
        assertEquals("playing_now", root["listen_type"]?.jsonPrimitive?.content)

        val item = root["payload"]!!.jsonArray.first().jsonObject
        assertNull(item["listened_at"])
        val meta = item["track_metadata"]!!.jsonObject
        assertEquals("MIMI / ヰ世界情緒", meta["artist_name"]?.jsonPrimitive?.content)
        assertEquals("風の名前", meta["track_name"]?.jsonPrimitive?.content)
        assertEquals("風の名前", meta["release_name"]?.jsonPrimitive?.content)

        val info = meta["additional_info"]!!.jsonObject
        assertEquals("Melodist", info["media_player"]?.jsonPrimitive?.content)
        assertEquals("Melodist Mobile", info["submission_client"]?.jsonPrimitive?.content)
        assertEquals("y.qq.com", info["music_service"]?.jsonPrimitive?.content)
        assertNull(info["music_service_name"])
        assertEquals(210_000L, info["duration_ms"]?.jsonPrimitive?.longOrNull)
        assertNull(info["duration_played"])
        assertNull(info["origin_url"])
    }

    @Test
    fun `buildListensPayload uses single for 1 item and import for multiple items`() {
        val singleRoot = Json.parseToJsonElement(ListenBrainzScrobbleClient.buildListensPayload(listOf(sampleEvent))).jsonObject
        assertEquals("single", singleRoot["listen_type"]?.jsonPrimitive?.content)
        val singleItem = singleRoot["payload"]!!.jsonArray.first().jsonObject
        assertEquals(1798300000L, singleItem["listened_at"]?.jsonPrimitive?.longOrNull)
        val info = singleItem["track_metadata"]!!.jsonObject["additional_info"]!!.jsonObject
        assertEquals("y.qq.com", info["music_service"]?.jsonPrimitive?.content)
        assertNull(info["duration_played"])
        assertNull(info["audio_quality"])
        assertNull(info["media_player_version"])

        val localEvent = sampleEvent.copy(sourceType = ScrobbleSourceType.LOCAL)
        val localRoot = Json.parseToJsonElement(ListenBrainzScrobbleClient.buildListensPayload(listOf(localEvent))).jsonObject
        val localInfo =
            localRoot["payload"]!!
                .jsonArray
                .first()
                .jsonObject["track_metadata"]!!
                .jsonObject["additional_info"]!!
                .jsonObject
        assertNull(localInfo["music_service"])
        assertNull(localInfo["music_service_name"])

        val batchRoot =
            Json
                .parseToJsonElement(
                    ListenBrainzScrobbleClient.buildListensPayload(
                        listOf(sampleEvent, sampleEvent.copy(listenedAtEpochSec = 1798300300L)),
                    ),
                ).jsonObject
        assertEquals("import", batchRoot["listen_type"]?.jsonPrimitive?.content)
        assertEquals(2, batchRoot["payload"]!!.jsonArray.size)
    }

    @Test
    fun `buildUserAgent follows MetaBrainz format`() {
        assertEquals(
            "Melodist/2.0.5 ( https://github.com/Viemean/melodist )",
            ListenBrainzScrobbleClient.buildUserAgent("2.0.5"),
        )
        assertEquals(
            "Melodist/0.0.0 ( https://github.com/Viemean/melodist )",
            ListenBrainzScrobbleClient.buildUserAgent("  "),
        )
    }

    @Test
    fun `parseValidateTokenResponse handles valid and invalid responses`() {
        val ok =
            ListenBrainzScrobbleClient.parseValidateTokenResponse(
                httpCode = 200,
                body = """{"code":200,"message":"Token valid.","user_name":"yuzuki","valid":true}""",
            )
        assertTrue(ok.valid)
        assertEquals("yuzuki", ok.userName)

        val fail =
            ListenBrainzScrobbleClient.parseValidateTokenResponse(
                httpCode = 200,
                body = """{"code":200,"message":"Token invalid.","valid":false}""",
            )
        assertFalse(fail.valid)
        assertEquals("", fail.userName)
    }
}
