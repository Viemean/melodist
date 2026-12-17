package org.melodist.connect.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

interface McpPlaybackHandler {
    suspend fun play(
        target: String,
        id: String,
    ): Result<String>

    suspend fun addToQueue(
        songIdOrQuery: String,
        position: String = "next",
    ): Result<String>

    suspend fun setFavorite(
        songMid: String,
        favorite: Boolean,
    ): Result<String>

    suspend fun controlPlayback(
        action: String,
        mode: String? = null,
        positionSeconds: Int? = null,
        index: Int? = null,
    ): Result<String>

    suspend fun getPlaybackStatus(): Result<JsonObject>

    suspend fun getPlaybackQueue(
        offset: Int = 0,
        limit: Int = 50,
    ): Result<JsonObject>

    suspend fun getPlaybackHistory(
        type: String = "song",
        limit: Int = 20,
    ): Result<JsonArray>
}
