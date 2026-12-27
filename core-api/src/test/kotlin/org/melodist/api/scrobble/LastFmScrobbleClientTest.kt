package org.melodist.api.scrobble

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.ScrobbleClientInfo
import org.melodist.model.ScrobbleSourceType
import org.melodist.model.ScrobbleTrackEvent
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicInteger

class LastFmScrobbleClientTest {
    private val sampleCredentials =
        LastFmCredentials(
            apiKey = "test_api_key",
            apiSecret = "test_secret",
            sessionKey = "test_session_key",
        )

    private val sampleEvent =
        ScrobbleTrackEvent(
            listenedAtEpochSec = 1798300000L,
            trackName = "ひとえに壊れて",
            artistName = "花譜",
            releaseName = "寓話",
            durationMs = 228_000L,
            playedMs = 200_000L,
            completed = true,
            sourceType = ScrobbleSourceType.QQ_MUSIC,
            client =
                ScrobbleClientInfo(
                    mediaPlayer = "Melodist",
                    submissionClient = "Melodist Mobile",
                ),
        )

    @Test
    fun `computeApiSig sorts params excludes format and matches MD5 spec`() {
        val params =
            mapOf(
                "method" to "auth.getSession",
                "api_key" to "mykey",
                "token" to "mytoken",
                "format" to "json",
                "callback" to "cb",
            )
        val sig = LastFmScrobbleClient.computeApiSig(params, "mysecret")
        assertEquals(32, sig.length)
        assertEquals(
            LastFmScrobbleClient.computeApiSig(
                mapOf(
                    "token" to "mytoken",
                    "api_key" to "mykey",
                    "method" to "auth.getSession",
                ),
                "mysecret",
            ),
            sig,
        )
    }

    @Test
    fun `extractPrimaryArtist takes first artist and preserves band names with slash`() {
        assertEquals("Neru", LastFmScrobbleClient.extractPrimaryArtist("Neru / 镜音铃 / 镜音连 / z'5"))
        assertEquals("kobasolo", LastFmScrobbleClient.extractPrimaryArtist("kobasolo / 春茶"))
        assertEquals("Artist A", LastFmScrobbleClient.extractPrimaryArtist("Artist A; Artist B"))
        assertEquals("AC/DC", LastFmScrobbleClient.extractPrimaryArtist("AC/DC"))
        assertEquals("花譜", LastFmScrobbleClient.extractPrimaryArtist("花譜"))
    }

    @Test
    fun `buildNowPlayingParams and buildScrobbleParams map expected fields`() {
        val multiArtistEvent = sampleEvent.copy(artistName = "Neru / 镜音铃 / 镜音连")
        val np = LastFmScrobbleClient.buildNowPlayingParams(sampleCredentials, multiArtistEvent)
        assertEquals("track.updateNowPlaying", np["method"])
        assertEquals("test_api_key", np["api_key"])
        assertEquals("test_session_key", np["sk"])
        assertEquals("Neru", np["artist"])
        assertEquals("ひとえに壊れて", np["track"])
        assertEquals("寓話", np["album"])
        assertEquals("228", np["duration"])

        val noAlbumEvent = sampleEvent.copy(releaseName = "", durationMs = 0L)
        val batch = LastFmScrobbleClient.buildScrobbleParams(sampleCredentials, listOf(multiArtistEvent, noAlbumEvent))
        assertEquals("track.scrobble", batch["method"])
        assertEquals("Neru", batch["artist[0]"])
        assertEquals("ひとえに壊れて", batch["track[0]"])
        assertEquals("1798300000", batch["timestamp[0]"])
        assertEquals("寓話", batch["album[0]"])
        assertEquals("228", batch["duration[0]"])
        assertEquals("花譜", batch["artist[1]"])
        assertNull(batch["album[1]"])
        assertNull(batch["duration[1]"])
    }

    @Test
    fun `parseAuthTokenResponse builds authorize url on success`() {
        val ok =
            LastFmScrobbleClient.parseAuthTokenResponse(
                httpCode = 200,
                body = """{"token":"abc123"}""",
                apiKey = "key123",
            )
        assertTrue(ok.success)
        assertEquals("abc123", ok.token)
        assertEquals("https://www.last.fm/api/auth/?api_key=key123&token=abc123", ok.authorizeUrl)

        val invalidKey =
            LastFmScrobbleClient.parseAuthTokenResponse(
                httpCode = 200,
                body = """{"error":10,"message":"Invalid API key"}""",
                apiKey = "bad",
            )
        assertFalse(invalidKey.success)
        assertEquals(LastFmScrobbleClient.ERR_INVALID_API_KEY, invalidKey.errorCode)
    }

    @Test
    fun `parseAuthSessionResponse distinguishes pending auth from success and failure`() {
        val pending =
            LastFmScrobbleClient.parseAuthSessionResponse(
                httpCode = 200,
                body = """{"error":14,"message":"This token has not been authorized"}""",
            )
        assertFalse(pending.success)
        assertTrue(pending.pendingAuth)
        assertEquals(LastFmScrobbleClient.ERR_UNAUTHORIZED_TOKEN, pending.errorCode)

        val ok =
            LastFmScrobbleClient.parseAuthSessionResponse(
                httpCode = 200,
                body = """{"session":{"name":"reginae","key":"sk_999","subscriber":0}}""",
            )
        assertTrue(ok.success)
        assertFalse(ok.pendingAuth)
        assertEquals("reginae", ok.userName)
        assertEquals("sk_999", ok.sessionKey)
    }

    @Test
    fun `parseScrobbleResponse classifies auth rate limit and transient errors`() {
        val ok =
            LastFmScrobbleClient.parseScrobbleResponse(
                httpCode = 200,
                body = """{"scrobbles":{"@attr":{"accepted":1,"ignored":0}}}""",
            )
        assertTrue(ok.success)

        val invalidSession =
            LastFmScrobbleClient.parseScrobbleResponse(
                httpCode = 200,
                body = """{"error":9,"message":"Invalid session key"}""",
            )
        assertFalse(invalidSession.success)
        assertFalse(invalidSession.retryable)
        assertEquals(401, invalidSession.httpCode)

        val rateLimited =
            LastFmScrobbleClient.parseScrobbleResponse(
                httpCode = 200,
                body = """{"error":29,"message":"Rate limit exceeded"}""",
            )
        assertFalse(rateLimited.success)
        assertTrue(rateLimited.retryable)
        assertEquals(429, rateLimited.httpCode)

        val offline =
            LastFmScrobbleClient.parseScrobbleResponse(
                httpCode = 200,
                body = """{"error":11,"message":"Service Offline"}""",
            )
        assertFalse(offline.success)
        assertTrue(offline.retryable)
    }

    @Test
    fun `full auth and scrobble flow matches Lastfm HTTP and signature contract`() {
        val secret = "unit_test_shared_secret"
        val expectedKey = "unit_test_api_key"
        val sessionAttempts = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/2.0/") { exchange ->
            val rawParams =
                if (exchange.requestMethod == "GET") {
                    exchange.requestURI.rawQuery.orEmpty()
                } else {
                    exchange.requestBody.readBytes().toString(Charsets.UTF_8)
                }
            val params = parseFormParams(rawParams)
            val method = params["method"].orEmpty()
            val providedSig = params["api_sig"].orEmpty()
            val paramsWithoutSig = params.filterKeys { it != "api_sig" }
            val expectedSig = LastFmScrobbleClient.computeApiSig(paramsWithoutSig, secret)

            val (status, jsonBody) =
                when {
                    params["format"] != "json" -> {
                        400 to """{"error":6,"message":"Missing format=json"}"""
                    }

                    params["api_key"] != expectedKey -> {
                        403 to """{"error":10,"message":"Invalid API key"}"""
                    }

                    providedSig != expectedSig -> {
                        403 to """{"error":13,"message":"Invalid method signature supplied"}"""
                    }

                    method == "auth.getToken" && exchange.requestMethod == "GET" -> {
                        200 to """{"token":"tok_32_chars_sample"}"""
                    }

                    method == "auth.getSession" && exchange.requestMethod == "GET" -> {
                        if (sessionAttempts.incrementAndGet() == 1) {
                            403 to """{"error":14,"message":"This token has not been authorized"}"""
                        } else {
                            200 to """{"session":{"name":"reginae","key":"sk_live_001","subscriber":0}}"""
                        }
                    }

                    method == "track.updateNowPlaying" && exchange.requestMethod == "POST" -> {
                        assertEquals("sk_live_001", params["sk"])
                        assertEquals("Neru", params["artist"])
                        200 to """{"nowplaying":{"track":{"#text":"${params["track"]}"}}}"""
                    }

                    method == "track.scrobble" && exchange.requestMethod == "POST" -> {
                        assertEquals("sk_live_001", params["sk"])
                        assertEquals("Neru", params["artist[0]"])
                        200 to """{"scrobbles":{"@attr":{"accepted":1,"ignored":0}}}"""
                    }

                    else -> {
                        400 to """{"error":3,"message":"Unsupported method $method (${exchange.requestMethod})"}"""
                    }
                }

            val bytes = jsonBody.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/2.0/"
            val client = LastFmScrobbleClient(apiUrl = baseUrl)
            runBlocking {
                val tokenRes = client.requestAuthToken(expectedKey, secret)
                assertTrue(tokenRes.success)
                assertEquals("tok_32_chars_sample", tokenRes.token)
                assertEquals(
                    "https://www.last.fm/api/auth/?api_key=$expectedKey&token=tok_32_chars_sample",
                    tokenRes.authorizeUrl,
                )

                val pendingRes = client.fetchSession(expectedKey, secret, tokenRes.token)
                assertFalse(pendingRes.success)
                assertTrue(pendingRes.pendingAuth)
                assertEquals(LastFmScrobbleClient.ERR_UNAUTHORIZED_TOKEN, pendingRes.errorCode)

                val sessionRes = client.fetchSession(expectedKey, secret, tokenRes.token)
                assertTrue(sessionRes.success)
                assertEquals("reginae", sessionRes.userName)
                assertEquals("sk_live_001", sessionRes.sessionKey)

                val creds = LastFmCredentials(expectedKey, secret, sessionRes.sessionKey)
                val multiArtistEvent = sampleEvent.copy(artistName = "Neru / 镜音铃")
                assertTrue(client.submitNowPlaying(creds, multiArtistEvent).success)
                assertTrue(client.submitListens(creds, listOf(multiArtistEvent)).success)
            }
        } finally {
            server.stop(0)
        }
    }

    private fun parseFormParams(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw
            .split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8.name())
                val v = URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
                k to v
            }.toMap()
    }
}
