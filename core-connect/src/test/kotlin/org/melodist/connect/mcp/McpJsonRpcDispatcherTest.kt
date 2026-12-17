package org.melodist.connect.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class McpJsonRpcDispatcherTest {
    private var deleteAllowed = true
    private var lastFavoriteCall: Pair<String, Boolean>? = null
    private var lastQueueCall: Pair<String, String>? = null
    private var lastControlCall: Quadruple<String, String?, Int?, Int?>? = null

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )

    private lateinit var dispatcher: McpJsonRpcDispatcher
    private val fakePlaybackHandler =
        object : McpPlaybackHandler {
            override suspend fun play(
                target: String,
                id: String,
            ): Result<String> = Result.success("Playing $target $id")

            override suspend fun addToQueue(
                songIdOrQuery: String,
                position: String,
            ): Result<String> {
                lastQueueCall = songIdOrQuery to position
                return Result.success("Queued $songIdOrQuery at $position")
            }

            override suspend fun setFavorite(
                songMid: String,
                favorite: Boolean,
            ): Result<String> {
                lastFavoriteCall = songMid to favorite
                return Result.success("Favorite $songMid = $favorite")
            }

            override suspend fun controlPlayback(
                action: String,
                mode: String?,
                positionSeconds: Int?,
                index: Int?,
            ): Result<String> {
                lastControlCall = Quadruple(action, mode, positionSeconds, index)
                return Result.success("Controlled $action")
            }

            override suspend fun getPlaybackStatus(): Result<JsonObject> =
                Result.success(
                    buildJsonObject {
                        put("isPlaying", true)
                        put("positionMs", 12345)
                        put("durationMs", 240000)
                        put("loopMode", "ListRepeat")
                        put("loopModeLabel", "列表循环")
                        put("queueTotal", 5)
                        put("currentIndex", 0)
                    },
                )

            override suspend fun getPlaybackQueue(
                offset: Int,
                limit: Int,
            ): Result<JsonObject> =
                Result.success(
                    buildJsonObject {
                        put("queueTotal", 5)
                        put("currentIndex", 0)
                        put("offset", offset)
                        put("limit", limit)
                        put(
                            "queue",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("index", 0)
                                        put("songMid", "004Z8Ihr0JIu5s")
                                        put("title", "Test Song")
                                    },
                                )
                            },
                        )
                    },
                )

            override suspend fun getPlaybackHistory(
                type: String,
                limit: Int,
            ): Result<JsonArray> = Result.success(buildJsonArray {})
        }

    @BeforeEach
    fun setUp() {
        deleteAllowed = true
        lastFavoriteCall = null
        lastQueueCall = null
        lastControlCall = null
        dispatcher =
            McpJsonRpcDispatcher(
                playbackHandler = fakePlaybackHandler,
                isDeleteAllowedProvider = { deleteAllowed },
                getCurrentPlayingMid = { "004Z8Ihr0JIu5s" },
            )
    }

    @Test
    fun `initialize negotiates supported protocol version`() =
        runBlocking {
            val req =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 1,
                    "method": "initialize",
                    "params": { "protocolVersion": "2025-03-26" }
                }
                """.trimIndent()
            val resp = Json.parseToJsonElement(dispatcher.dispatch(req)!!).jsonObject
            assertEquals(
                "2025-03-26",
                resp["result"]
                    ?.jsonObject
                    ?.get("protocolVersion")
                    ?.jsonPrimitive
                    ?.content,
            )

            val legacyReq =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 2,
                    "method": "initialize",
                    "params": { "protocolVersion": "2024-11-05" }
                }
                """.trimIndent()
            val legacyResp = Json.parseToJsonElement(dispatcher.dispatch(legacyReq)!!).jsonObject
            assertEquals(
                "2024-11-05",
                legacyResp["result"]
                    ?.jsonObject
                    ?.get("protocolVersion")
                    ?.jsonPrimitive
                    ?.content,
            )
        }

    @Test
    fun `notifications return null response`() =
        runBlocking {
            val req = """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
            assertNull(dispatcher.dispatch(req))
        }

    @Test
    fun `tools call conforms to standard MCP text content schema`() =
        runBlocking {
            val req =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 1,
                    "method": "tools/call",
                    "params": {
                        "name": "get_playback_status",
                        "arguments": {}
                    }
                }
                """.trimIndent()

            val respStr = dispatcher.dispatch(req)
            assertNotNull(respStr)

            val resp = Json.parseToJsonElement(respStr!!).jsonObject
            val result = resp["result"]?.jsonObject
            assertNotNull(result)

            val content = result!!["content"]?.jsonArray
            assertNotNull(content)
            assertTrue(content!!.isNotEmpty())

            val firstItem = content[0].jsonObject
            assertEquals("text", firstItem["type"]?.jsonPrimitive?.content)
            assertNotNull(firstItem["text"]?.jsonPrimitive?.content)
            assertEquals(false, result["isError"]?.jsonPrimitive?.booleanOrNull)
        }

    @Test
    fun `tools list exposes complete catalog of 14 tools`() =
        runBlocking {
            val req =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 2,
                    "method": "tools/list"
                }
                """.trimIndent()

            val respStr = dispatcher.dispatch(req)
            assertNotNull(respStr)

            val resp = Json.parseToJsonElement(respStr!!).jsonObject
            val tools = resp["result"]?.jsonObject?.get("tools")?.jsonArray
            assertNotNull(tools)
            assertEquals(14, tools!!.size)
            val toolNames = tools.map { it.jsonObject["name"]?.jsonPrimitive?.content }.toSet()
            assertEquals(McpToolSchemas.KNOWN_TOOLS, toolNames)
        }

    @Test
    fun `tools call rejects non-object params or arguments with -32602`() =
        runBlocking {
            val badParams = """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":"invalid"}"""
            val resp1 = Json.parseToJsonElement(dispatcher.dispatch(badParams)!!).jsonObject
            assertEquals(
                -32602,
                resp1["error"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull,
            )

            val badArgs = """{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"play","arguments":["bad"]}}"""
            val resp2 = Json.parseToJsonElement(dispatcher.dispatch(badArgs)!!).jsonObject
            assertEquals(
                -32602,
                resp2["error"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull,
            )
        }

    @Test
    fun `set_favorite enforces delete permission gate and delegates to playback handler`() =
        runBlocking {
            deleteAllowed = false
            val unfavoriteReq =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 20,
                    "method": "tools/call",
                    "params": {
                        "name": "set_favorite",
                        "arguments": { "favorite": false }
                    }
                }
                """.trimIndent()
            val deniedResp = Json.parseToJsonElement(dispatcher.dispatch(unfavoriteReq)!!).jsonObject
            assertEquals(
                true,
                deniedResp["result"]
                    ?.jsonObject
                    ?.get("isError")
                    ?.jsonPrimitive
                    ?.booleanOrNull,
            )
            assertNull(lastFavoriteCall)

            deleteAllowed = true
            val allowedResp = Json.parseToJsonElement(dispatcher.dispatch(unfavoriteReq)!!).jsonObject
            assertEquals(
                false,
                allowedResp["result"]
                    ?.jsonObject
                    ?.get("isError")
                    ?.jsonPrimitive
                    ?.booleanOrNull,
            )
            assertEquals("004Z8Ihr0JIu5s" to false, lastFavoriteCall)
        }

    @Test
    fun `play validates required id for album and singer`() =
        runBlocking {
            val albumReq =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 21,
                    "method": "tools/call",
                    "params": {
                        "name": "play",
                        "arguments": { "target": "album" }
                    }
                }
                """.trimIndent()
            val albumResp = Json.parseToJsonElement(dispatcher.dispatch(albumReq)!!).jsonObject
            assertEquals(
                true,
                albumResp["result"]
                    ?.jsonObject
                    ?.get("isError")
                    ?.jsonPrimitive
                    ?.booleanOrNull,
            )

            val singerReq =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 22,
                    "method": "tools/call",
                    "params": {
                        "name": "play",
                        "arguments": { "target": "singer", "id": "  " }
                    }
                }
                """.trimIndent()
            val singerResp = Json.parseToJsonElement(dispatcher.dispatch(singerReq)!!).jsonObject
            assertEquals(
                true,
                singerResp["result"]
                    ?.jsonObject
                    ?.get("isError")
                    ?.jsonPrimitive
                    ?.booleanOrNull,
            )
        }

    @Test
    fun `add_to_queue and control_playback seek and play_index forward parameters`() =
        runBlocking {
            val queueReq =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 30,
                    "method": "tools/call",
                    "params": {
                        "name": "add_to_queue",
                        "arguments": { "id": "00123456", "position": "end" }
                    }
                }
                """.trimIndent()
            val queueResp = Json.parseToJsonElement(dispatcher.dispatch(queueReq)!!).jsonObject
            assertEquals(
                false,
                queueResp["result"]
                    ?.jsonObject
                    ?.get("isError")
                    ?.jsonPrimitive
                    ?.booleanOrNull,
            )
            assertEquals("00123456" to "end", lastQueueCall)

            val seekReq =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 31,
                    "method": "tools/call",
                    "params": {
                        "name": "control_playback",
                        "arguments": { "action": "seek", "positionSeconds": 95 }
                    }
                }
                """.trimIndent()
            val seekResp = Json.parseToJsonElement(dispatcher.dispatch(seekReq)!!).jsonObject
            assertEquals(
                false,
                seekResp["result"]
                    ?.jsonObject
                    ?.get("isError")
                    ?.jsonPrimitive
                    ?.booleanOrNull,
            )
            assertEquals(Quadruple("seek", null, 95, null), lastControlCall)

            val indexReq =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 32,
                    "method": "tools/call",
                    "params": {
                        "name": "control_playback",
                        "arguments": { "action": "play_index", "index": 3 }
                    }
                }
                """.trimIndent()
            val indexResp = Json.parseToJsonElement(dispatcher.dispatch(indexReq)!!).jsonObject
            assertEquals(
                false,
                indexResp["result"]
                    ?.jsonObject
                    ?.get("isError")
                    ?.jsonPrimitive
                    ?.booleanOrNull,
            )
            assertEquals(Quadruple("play_index", null, null, 3), lastControlCall)
        }

    @Test
    fun `get_playback_queue tool returns queue slice`() =
        runBlocking {
            val req =
                """
                {
                    "jsonrpc": "2.0",
                    "id": 3,
                    "method": "tools/call",
                    "params": {
                        "name": "get_playback_queue",
                        "arguments": {
                            "offset": 0,
                            "limit": 10
                        }
                    }
                }
                """.trimIndent()

            val respStr = dispatcher.dispatch(req)
            assertNotNull(respStr)

            val resp = Json.parseToJsonElement(respStr!!).jsonObject
            val result = resp["result"]?.jsonObject
            assertNotNull(result)
            assertEquals(false, result!!["isError"]?.jsonPrimitive?.booleanOrNull)

            val content = result["content"]?.jsonArray
            assertNotNull(content)
            val text = content!![0].jsonObject["text"]?.jsonPrimitive?.content
            assertNotNull(text)
            val queueData = Json.parseToJsonElement(text!!).jsonObject
            assertEquals(5, queueData["queueTotal"]?.jsonPrimitive?.intOrNull)
            assertEquals(0, queueData["currentIndex"]?.jsonPrimitive?.intOrNull)
            assertNotNull(queueData["queue"]?.jsonArray)
        }
}
