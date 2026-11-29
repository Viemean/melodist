package org.melodist.core.connect.mcp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class JsonRpcRequest(
    val jsonrpc: String = "2.0",
    val id: JsonElement? = null,
    val method: String,
    val params: JsonElement? = null,
)

@Serializable
data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null,
)

@Serializable
data class McpContent(
    val type: String = "text",
    val text: String,
)

@Serializable
data class McpToolResult(
    val content: List<McpContent>,
    val isError: Boolean = false,
)
