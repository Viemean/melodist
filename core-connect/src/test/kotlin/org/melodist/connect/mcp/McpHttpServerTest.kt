package org.melodist.connect.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket

class McpHttpServerTest {
    private var currentToken = "secret-token-1"
    private lateinit var server: McpHttpServer
    private var port: Int = -1

    private val stubPlaybackHandler =
        object : McpPlaybackHandler {
            override suspend fun play(
                target: String,
                id: String,
            ): Result<String> = Result.success("ok")

            override suspend fun addToQueue(
                songIdOrQuery: String,
                position: String,
            ): Result<String> = Result.success("ok")

            override suspend fun setFavorite(
                songMid: String,
                favorite: Boolean,
            ): Result<String> = Result.success("ok")

            override suspend fun controlPlayback(
                action: String,
                mode: String?,
                positionSeconds: Int?,
                index: Int?,
            ): Result<String> = Result.success("ok")

            override suspend fun getPlaybackStatus(): Result<JsonObject> = Result.success(buildJsonObject { put("isPlaying", false) })

            override suspend fun getPlaybackQueue(
                offset: Int,
                limit: Int,
            ): Result<JsonObject> = Result.success(buildJsonObject { put("queueTotal", 0) })

            override suspend fun getPlaybackHistory(
                type: String,
                limit: Int,
            ): Result<JsonArray> = Result.success(buildJsonArray {})
        }

    @BeforeEach
    fun setUp() {
        currentToken = "secret-token-1"
        val dispatcher =
            McpJsonRpcDispatcher(
                playbackHandler = stubPlaybackHandler,
                isDeleteAllowedProvider = { false },
            )
        server =
            McpHttpServer(
                dispatcher = dispatcher,
                authTokenProvider = { currentToken },
                preferredPort = 18920,
            )
        port = server.start()
        assertTrue(port > 0)
    }

    @AfterEach
    fun tearDown() {
        server.stop()
    }

    private data class RawHttpResponse(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun sendRawRequest(rawHttp: String): RawHttpResponse {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5000
            socket.getOutputStream().write(rawHttp.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val statusLine = reader.readLine() ?: error("Empty HTTP response")
            val statusCode = statusLine.split(" ")[1].toInt()
            val headers = mutableMapOf<String, String>()
            var line = reader.readLine()
            while (!line.isNullOrEmpty()) {
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                line = reader.readLine()
            }
            val body = reader.readText()
            return RawHttpResponse(statusCode, headers, body)
        }
    }

    @Test
    fun `streamable http supports initialize, session reuse, token rotation invalidation, and delete`() {
        val initBody = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"""
        val unauthResp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Content-Length: ${initBody.toByteArray().size}\r\n\r\n" +
                    initBody,
            )
        assertEquals(401, unauthResp.statusCode)

        val initResp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Content-Length: ${initBody.toByteArray().size}\r\n\r\n" +
                    initBody,
            )
        assertEquals(200, initResp.statusCode)
        val sessionId = initResp.headers["mcp-session-id"]
        assertNotNull(sessionId)
        val initJson = Json.parseToJsonElement(initResp.body).jsonObject
        assertEquals(
            "2025-03-26",
            initJson["result"]
                ?.jsonObject
                ?.get("protocolVersion")
                ?.jsonPrimitive
                ?.content,
        )

        val pingBody = """{"jsonrpc":"2.0","id":2,"method":"ping"}"""
        val pingResp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Mcp-Session-Id: $sessionId\r\n" +
                    "Content-Length: ${pingBody.toByteArray().size}\r\n\r\n" +
                    pingBody,
            )
        assertEquals(200, pingResp.statusCode)

        // Rotate token and invalidate sessions: old session must fail with 404 even with new token
        currentToken = "secret-token-2"
        server.invalidateSessions()
        val staleResp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Mcp-Session-Id: $sessionId\r\n" +
                    "Content-Length: ${pingBody.toByteArray().size}\r\n\r\n" +
                    pingBody,
            )
        assertEquals(404, staleResp.statusCode)

        val deleteResp =
            sendRawRequest(
                "DELETE /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Mcp-Session-Id: $sessionId\r\n\r\n",
            )
        assertEquals(204, deleteResp.statusCode)
    }

    @Test
    fun `streamable http decodes chunked transfer encoding`() {
        val part1 = """{"jsonrpc":"2.0","id":9,"""
        val part2 = """"method":"ping"}"""
        val chunkedPayload =
            "${part1.toByteArray().size.toString(16)}\r\n$part1\r\n" +
                "${part2.toByteArray().size.toString(16)}\r\n$part2\r\n" +
                "0\r\n\r\n"

        val resp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Transfer-Encoding: chunked\r\n\r\n" +
                    chunkedPayload,
            )
        assertEquals(200, resp.statusCode)
        val json = Json.parseToJsonElement(resp.body).jsonObject
        assertEquals(9, json["id"]?.jsonPrimitive?.content?.toInt())
    }

    @Test
    fun `chunked transfer encoding rejects integer overflow chunk size with 413`() {
        val chunkedPayload = "1\r\na\r\n7fffffff\r\n"
        val resp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Transfer-Encoding: chunked\r\n\r\n" +
                    chunkedPayload,
            )
        assertEquals(413, resp.statusCode)
    }

    @Test
    fun `sse endpoint does not leak token and post message returns 202 with sse delivery`() {
        Socket("127.0.0.1", port).use { sseSocket ->
            sseSocket.soTimeout = 5000
            sseSocket.getOutputStream().write(
                (
                    "GET /sse HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Authorization: Bearer $currentToken\r\n\r\n"
                ).toByteArray(Charsets.UTF_8),
            )
            sseSocket.getOutputStream().flush()

            val reader = BufferedReader(InputStreamReader(sseSocket.getInputStream(), Charsets.UTF_8))
            val statusLine = reader.readLine()
            assertTrue(statusLine.startsWith("HTTP/1.1 200"))
            while (!reader.readLine().isNullOrEmpty()) {
                // skip headers
            }

            val eventLine = reader.readLine()
            val dataLine = reader.readLine()
            reader.readLine() // blank line
            assertEquals("event: endpoint", eventLine)
            assertTrue(dataLine.startsWith("data: /message?sessionId="))
            assertFalse(dataLine.contains("token="))

            val endpointPath = dataLine.removePrefix("data: ").trim()
            val pingBody = """{"jsonrpc":"2.0","id":7,"method":"ping"}"""
            val postResp =
                sendRawRequest(
                    "POST $endpointPath HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Content-Length: ${pingBody.toByteArray().size}\r\n\r\n" +
                        pingBody,
                )
            assertEquals(202, postResp.statusCode)

            val msgEvent = reader.readLine()
            val msgData = reader.readLine()
            assertEquals("event: message", msgEvent)
            assertTrue(msgData.contains("\"id\":7"))

            // After token rotation, posting to old session without new token fails with 401
            currentToken = "rotated-token"
            server.invalidateSessions()
            val afterRotateResp =
                sendRawRequest(
                    "POST $endpointPath HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Content-Length: ${pingBody.toByteArray().size}\r\n\r\n" +
                        pingBody,
                )
            assertEquals(401, afterRotateResp.statusCode)
        }
    }

    @Test
    fun `streamable http evicts oldest sessions beyond capacity limit`() {
        val initBody = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"""
        val issuedIds = mutableListOf<String>()
        repeat(McpHttpServer.MAX_STREAMABLE_SESSIONS + 16) {
            val resp =
                sendRawRequest(
                    "POST /mcp HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Authorization: Bearer $currentToken\r\n" +
                        "Content-Length: ${initBody.toByteArray().size}\r\n\r\n" +
                        initBody,
                )
            assertEquals(200, resp.statusCode)
            issuedIds.add(requireNotNull(resp.headers["mcp-session-id"]))
        }

        assertTrue(server.activeStreamableSessionCount() <= McpHttpServer.MAX_STREAMABLE_SESSIONS)

        val pingBody = """{"jsonrpc":"2.0","id":2,"method":"ping"}"""
        val oldestResp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Mcp-Session-Id: ${issuedIds.first()}\r\n" +
                    "Content-Length: ${pingBody.toByteArray().size}\r\n\r\n" +
                    pingBody,
            )
        assertEquals(404, oldestResp.statusCode)

        val newestResp =
            sendRawRequest(
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $currentToken\r\n" +
                    "Mcp-Session-Id: ${issuedIds.last()}\r\n" +
                    "Content-Length: ${pingBody.toByteArray().size}\r\n\r\n" +
                    pingBody,
            )
        assertEquals(200, newestResp.statusCode)
    }
}
