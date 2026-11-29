package org.melodist.core.connect.mcp

import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class McpJsonRpcDispatcher(
    playbackHandler: McpPlaybackHandler,
    isDeleteAllowedProvider: () -> Boolean,
    getCurrentPlayingMid: () -> String? = { null },
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
        }

    private val toolHandlers =
        McpToolHandlers(
            playbackHandler = playbackHandler,
            isDeleteAllowedProvider = isDeleteAllowedProvider,
            getCurrentPlayingMid = getCurrentPlayingMid,
            json = json,
        )

    private fun formatSuccessResponse(
        id: JsonElement?,
        result: JsonElement,
    ): String =
        json.encodeToString(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id ?: JsonNull)
                put("result", result)
            },
        )

    private fun formatErrorResponse(
        id: JsonElement?,
        error: JsonRpcError,
    ): String =
        json.encodeToString(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id ?: JsonNull)
                put("error", json.encodeToJsonElement(JsonRpcError.serializer(), error))
            },
        )

    suspend fun dispatch(requestStr: String): String? {
        val rawJson =
            try {
                json.parseToJsonElement(requestStr)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse JSON syntax", e)
                val err = JsonRpcError(code = -32700, message = "Parse error: ${e.message}")
                return formatErrorResponse(null, err)
            }

        val jsonObj =
            try {
                rawJson.jsonObject
            } catch (_: Exception) {
                val err = JsonRpcError(code = -32600, message = "Invalid Request: root must be a JSON object")
                return formatErrorResponse(null, err)
            }

        val id = jsonObj["id"]
        val methodPrimitive = jsonObj["method"] as? JsonPrimitive
        if (methodPrimitive == null || !methodPrimitive.isString || methodPrimitive.content.isBlank()) {
            val err = JsonRpcError(code = -32600, message = "Invalid Request: 'method' string is required")
            return formatErrorResponse(id, err)
        }

        val request =
            try {
                json.decodeFromJsonElement<JsonRpcRequest>(jsonObj)
            } catch (e: Exception) {
                val err = JsonRpcError(code = -32600, message = "Invalid Request: ${e.message}")
                return formatErrorResponse(id, err)
            }

        val isNotification = id == null || request.method.startsWith("notifications/")

        return when (request.method) {
            "initialize" -> {
                val result =
                    buildJsonObject {
                        put("protocolVersion", "2024-11-05")
                        put(
                            "capabilities",
                            buildJsonObject {
                                put("tools", buildJsonObject {})
                            },
                        )
                        put(
                            "serverInfo",
                            buildJsonObject {
                                put("name", "Melodist MCP Server")
                                put("version", "1.0.0")
                            },
                        )
                    }
                formatSuccessResponse(id, result)
            }

            "notifications/initialized", "notifications/cancelled" -> {
                null
            }

            "ping" -> {
                formatSuccessResponse(id, buildJsonObject {})
            }

            "tools/list" -> {
                val tools = McpToolSchemas.buildToolsList()
                val result =
                    buildJsonObject {
                        put("tools", tools)
                    }
                formatSuccessResponse(id, result)
            }

            "tools/call" -> {
                val params = request.params?.jsonObject
                val toolName =
                    params
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val arguments = params?.get("arguments")?.jsonObject ?: buildJsonObject {}

                if (toolName.isBlank()) {
                    val err = JsonRpcError(code = -32602, message = "Invalid params: 'name' is required in tools/call")
                    formatErrorResponse(id, err)
                } else if (!McpToolSchemas.KNOWN_TOOLS.contains(toolName)) {
                    val err = JsonRpcError(code = -32601, message = "Tool not found: $toolName")
                    formatErrorResponse(id, err)
                } else {
                    val toolResult = toolHandlers.execute(toolName, arguments)
                    val resultJson = json.encodeToJsonElement(McpToolResult.serializer(), toolResult)
                    formatSuccessResponse(id, resultJson)
                }
            }

            else -> {
                if (isNotification) {
                    null
                } else {
                    val err = JsonRpcError(code = -32601, message = "Method not found: ${request.method}")
                    formatErrorResponse(id, err)
                }
            }
        }
    }

    companion object {
        private const val TAG = "McpDispatcher"
    }
}
