package org.melodist.connect.mcp

import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal data class DispatchOutcome(
    val response: String?,
    val isInitialize: Boolean = false,
    val isError: Boolean = false,
)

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

    suspend fun dispatch(requestStr: String): String? = dispatchDetailed(requestStr).response

    internal suspend fun dispatchDetailed(requestStr: String): DispatchOutcome {
        val rawJson =
            try {
                json.parseToJsonElement(requestStr)
            } catch (e: Exception) {
                safeLogW("Failed to parse JSON syntax", e)
                val err = JsonRpcError(code = -32700, message = "Parse error: ${e.message}")
                return DispatchOutcome(formatErrorResponse(null, err), isError = true)
            }

        val jsonObj =
            try {
                rawJson.jsonObject
            } catch (_: Exception) {
                val err = JsonRpcError(code = -32600, message = "Invalid Request: root must be a JSON object")
                return DispatchOutcome(formatErrorResponse(null, err), isError = true)
            }

        val id = jsonObj["id"]
        val methodPrimitive = jsonObj["method"] as? JsonPrimitive
        if (methodPrimitive == null || !methodPrimitive.isString || methodPrimitive.content.isBlank()) {
            val err = JsonRpcError(code = -32600, message = "Invalid Request: 'method' string is required")
            return DispatchOutcome(formatErrorResponse(id, err), isError = true)
        }

        val request =
            try {
                json.decodeFromJsonElement<JsonRpcRequest>(jsonObj)
            } catch (e: Exception) {
                val err = JsonRpcError(code = -32600, message = "Invalid Request: ${e.message}")
                return DispatchOutcome(formatErrorResponse(id, err), isError = true)
            }

        val isNotification = id == null || request.method.startsWith("notifications/")

        return when (request.method) {
            "initialize" -> {
                val requestedVersion =
                    (request.params as? JsonObject)
                        ?.get("protocolVersion")
                        ?.let { (it as? JsonPrimitive)?.contentOrNull }
                val negotiatedVersion =
                    if (requestedVersion in SUPPORTED_PROTOCOL_VERSIONS) {
                        requestedVersion!!
                    } else {
                        LATEST_PROTOCOL_VERSION
                    }
                val result =
                    buildJsonObject {
                        put("protocolVersion", negotiatedVersion)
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
                                put("version", "1.1.0")
                            },
                        )
                    }
                DispatchOutcome(
                    response = formatSuccessResponse(id, result),
                    isInitialize = true,
                )
            }

            "notifications/initialized", "notifications/cancelled" -> {
                DispatchOutcome(response = null)
            }

            "ping" -> {
                DispatchOutcome(response = formatSuccessResponse(id, buildJsonObject {}))
            }

            "tools/list" -> {
                val tools = McpToolSchemas.buildToolsList()
                val result =
                    buildJsonObject {
                        put("tools", tools)
                    }
                DispatchOutcome(response = formatSuccessResponse(id, result))
            }

            "tools/call" -> {
                val params = request.params as? JsonObject
                if (params == null) {
                    val err = JsonRpcError(code = -32602, message = "Invalid params: 'params' must be a JSON object")
                    return DispatchOutcome(formatErrorResponse(id, err), isError = true)
                }

                val toolName = (params["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val rawArgs = params["arguments"]
                val arguments =
                    when (rawArgs) {
                        null, JsonNull -> {
                            buildJsonObject {}
                        }

                        is JsonObject -> {
                            rawArgs
                        }

                        else -> {
                            val err = JsonRpcError(code = -32602, message = "Invalid params: 'arguments' must be a JSON object")
                            return DispatchOutcome(formatErrorResponse(id, err), isError = true)
                        }
                    }

                if (toolName.isBlank()) {
                    val err = JsonRpcError(code = -32602, message = "Invalid params: 'name' is required in tools/call")
                    DispatchOutcome(formatErrorResponse(id, err), isError = true)
                } else if (!McpToolSchemas.KNOWN_TOOLS.contains(toolName)) {
                    val err = JsonRpcError(code = -32601, message = "Tool not found: $toolName")
                    DispatchOutcome(formatErrorResponse(id, err), isError = true)
                } else {
                    val toolResult = toolHandlers.execute(toolName, arguments)
                    val resultJson = json.encodeToJsonElement(McpToolResult.serializer(), toolResult)
                    DispatchOutcome(response = formatSuccessResponse(id, resultJson))
                }
            }

            else -> {
                if (isNotification) {
                    DispatchOutcome(response = null)
                } else {
                    val err = JsonRpcError(code = -32601, message = "Method not found: ${request.method}")
                    DispatchOutcome(formatErrorResponse(id, err), isError = true)
                }
            }
        }
    }

    private fun safeLogW(
        message: String,
        tr: Throwable? = null,
    ) {
        try {
            if (tr != null) Log.w(TAG, message, tr) else Log.w(TAG, message)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "McpDispatcher"
        private const val LATEST_PROTOCOL_VERSION = "2025-03-26"
        private val SUPPORTED_PROTOCOL_VERSIONS = setOf("2024-11-05", "2025-03-26")
    }
}
