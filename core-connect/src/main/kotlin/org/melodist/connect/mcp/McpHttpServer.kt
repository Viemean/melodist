package org.melodist.connect.mcp

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.melodist.connect.util.NetworkUtils
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class McpHttpServer(
    private val dispatcher: McpJsonRpcDispatcher,
    private val authTokenProvider: () -> String,
    private val preferredPort: Int = 8090,
) {
    private data class SseSession(
        val output: OutputStream,
        val authTokenSnapshot: String,
    )

    private data class StreamableSession(
        val authTokenSnapshot: String,
        @Volatile var lastAccessedMs: Long,
    )

    private sealed interface BodyReadResult {
        data class Ok(
            val body: String,
        ) : BodyReadResult

        data class Error(
            val statusCode: Int,
            val statusText: String,
            val message: String,
        ) : BodyReadResult
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val activeSseSessions = ConcurrentHashMap<String, SseSession>()
    private val streamableSessions = ConcurrentHashMap<String, StreamableSession>()
    private val clientSockets = ConcurrentHashMap.newKeySet<Socket>()

    var actualPort: Int = preferredPort
        private set

    val serverUrl: String
        get() {
            val ip = NetworkUtils.getLocalIpv4Address() ?: "127.0.0.1"
            return "http://$ip:$actualPort"
        }

    fun isRunning(): Boolean = serverSocket != null && serverSocket?.isClosed == false

    @Synchronized
    fun start(): Int {
        if (isRunning()) return actualPort

        val targetPort = findAvailablePort(preferredPort)
        try {
            val ss = ServerSocket(targetPort)
            serverSocket = ss
            actualPort = targetPort
            safeLogI("McpHttpServer started on $serverUrl")

            acceptJob =
                scope.launch {
                    while (isActive) {
                        val client =
                            try {
                                ss.accept()
                            } catch (e: Exception) {
                                if (e is CancellationException || ss.isClosed) break
                                safeLogW("Accept error", e)
                                break
                            }
                        scope.launch {
                            handleClient(client)
                        }
                    }
                }
            return actualPort
        } catch (e: Exception) {
            safeLogE("Failed to start McpHttpServer on port $targetPort", e)
            stop()
            return -1
        }
    }

    @Synchronized
    fun invalidateSessions() {
        activeSseSessions.values.forEach { session ->
            try {
                session.output.close()
            } catch (_: Exception) {
            }
        }
        activeSseSessions.clear()
        streamableSessions.clear()
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null

        invalidateSessions()

        clientSockets.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        clientSockets.clear()

        safeLogI("McpHttpServer stopped")
    }

    private suspend fun handleClient(socket: Socket) {
        clientSockets.add(socket)
        try {
            socket.use { s ->
                try {
                    s.soTimeout = 15000
                    val rawInput = BufferedInputStream(s.getInputStream())
                    val output = s.getOutputStream()

                    val requestLine =
                        try {
                            readHttpLine(rawInput) ?: return
                        } catch (e: HttpLineTooLongException) {
                            writeResponse(output, 400, "Bad Request", "text/plain", "Bad Request: ${e.message}\n")
                            return
                        }
                    val parts = requestLine.split(" ")
                    if (parts.size < 2) return

                    val method = parts[0].uppercase()
                    val fullPath = parts[1]

                    val headers = mutableMapOf<String, String>()
                    var headerLine =
                        try {
                            readHttpLine(rawInput)
                        } catch (e: HttpLineTooLongException) {
                            writeResponse(
                                output,
                                431,
                                "Request Header Fields Too Large",
                                "text/plain",
                                "Header Too Large: ${e.message}\n",
                            )
                            return
                        }
                    var headerCount = 0
                    while (!headerLine.isNullOrBlank()) {
                        headerCount++
                        if (headerCount > 100) {
                            writeResponse(
                                output,
                                431,
                                "Request Header Fields Too Large",
                                "text/plain",
                                "Too Many Headers\n",
                            )
                            return
                        }
                        val colon = headerLine.indexOf(':')
                        if (colon > 0) {
                            val key = headerLine.substring(0, colon).trim().lowercase()
                            val value = headerLine.substring(colon + 1).trim()
                            headers[key] = value
                        }
                        headerLine =
                            try {
                                readHttpLine(rawInput)
                            } catch (e: HttpLineTooLongException) {
                                writeResponse(
                                    output,
                                    431,
                                    "Request Header Fields Too Large",
                                    "text/plain",
                                    "Header Too Large: ${e.message}\n",
                                )
                                return
                            }
                    }

                    if (method == "OPTIONS") {
                        writeCorsPreflight(output)
                        return
                    }

                    val uriParts = fullPath.split("?", limit = 2)
                    val path = uriParts[0]
                    val queryParams = if (uriParts.size > 1) parseQueryString(uriParts[1]) else emptyMap()

                    val sessionId = queryParams["sessionId"]
                    val isKnownEndpoint = path == "/mcp" || path == "/sse" || path == "/message" || path == "/ping"

                    val isAuthorized =
                        if (path == "/message" && !sessionId.isNullOrBlank()) {
                            isSseSessionAuthorized(sessionId) || validateAuthToken(headers, queryParams)
                        } else {
                            validateAuthToken(headers, queryParams)
                        }

                    if (!isAuthorized) {
                        writeResponse(output, 401, "Unauthorized", "text/plain", "Unauthorized: Invalid or missing token\n")
                        return
                    }

                    when {
                        method == "POST" && path == "/mcp" -> {
                            when (val bodyResult = readRequestBody(rawInput, headers)) {
                                is BodyReadResult.Error -> {
                                    writeResponse(output, bodyResult.statusCode, bodyResult.statusText, "text/plain", "${bodyResult.message}\n")
                                }

                                is BodyReadResult.Ok -> {
                                    handleStreamablePost(output, headers, bodyResult.body)
                                }
                            }
                        }

                        method == "DELETE" && path == "/mcp" -> {
                            val mcpSessionId = headers["mcp-session-id"]?.trim()
                            if (!mcpSessionId.isNullOrBlank()) {
                                streamableSessions.remove(mcpSessionId)
                            }
                            writeResponse(output, 204, "No Content", "text/plain", "")
                        }

                        method == "GET" && path == "/sse" -> {
                            handleSseConnection(s, output)
                        }

                        method == "POST" && path == "/message" -> {
                            when (val bodyResult = readRequestBody(rawInput, headers)) {
                                is BodyReadResult.Error -> {
                                    writeResponse(output, bodyResult.statusCode, bodyResult.statusText, "text/plain", "${bodyResult.message}\n")
                                }

                                is BodyReadResult.Ok -> {
                                    handleSsePostMessage(output, sessionId, bodyResult.body)
                                }
                            }
                        }

                        method == "GET" && path == "/ping" -> {
                            writeResponse(output, 200, "OK", "application/json", "{\"status\":\"ok\"}")
                        }

                        isKnownEndpoint -> {
                            val allow =
                                when (path) {
                                    "/mcp" -> "POST, DELETE, OPTIONS"
                                    "/sse", "/ping" -> "GET, OPTIONS"
                                    else -> "POST, OPTIONS"
                                }
                            writeResponse(
                                output,
                                405,
                                "Method Not Allowed",
                                "text/plain",
                                "Method $method not allowed for $path\n",
                                extraHeaders = "Allow: $allow\r\n",
                            )
                        }

                        else -> {
                            writeResponse(output, 404, "Not Found", "text/plain", "Endpoint not found: $path\n")
                        }
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        safeLogW("Error handling client connection", e)
                    }
                }
            }
        } finally {
            clientSockets.remove(socket)
        }
    }

    private suspend fun handleStreamablePost(
        output: OutputStream,
        headers: Map<String, String>,
        body: String,
    ) {
        val currentToken = authTokenProvider().trim()
        val incomingSessionId = headers["mcp-session-id"]?.trim()
        val nowMs = System.currentTimeMillis()

        if (!incomingSessionId.isNullOrBlank()) {
            val saved = streamableSessions[incomingSessionId]
            if (saved == null ||
                saved.authTokenSnapshot != currentToken ||
                nowMs - saved.lastAccessedMs > STREAMABLE_SESSION_TTL_MS
            ) {
                streamableSessions.remove(incomingSessionId)
                writeResponse(output, 404, "Not Found", "text/plain", "MCP session not found or expired\n")
                return
            }
            saved.lastAccessedMs = nowMs
        }

        val outcome = dispatcher.dispatchDetailed(body)
        val activeSessionId =
            when {
                outcome.isInitialize && !outcome.isError -> {
                    val newId = UUID.randomUUID().toString()
                    putStreamableSession(newId, currentToken, nowMs)
                    newId
                }

                !incomingSessionId.isNullOrBlank() -> {
                    incomingSessionId
                }

                else -> {
                    null
                }
            }

        val sessionHeader =
            if (!activeSessionId.isNullOrBlank()) {
                "Mcp-Session-Id: $activeSessionId\r\n"
            } else {
                ""
            }

        val response = outcome.response
        if (response != null) {
            writeResponse(output, 200, "OK", "application/json", response, extraHeaders = sessionHeader)
        } else {
            writeResponse(output, 202, "Accepted", "text/plain", "", extraHeaders = sessionHeader)
        }
    }

    private suspend fun handleSseConnection(
        socket: Socket,
        output: OutputStream,
    ) {
        socket.soTimeout = 0
        val sessionId = UUID.randomUUID().toString()
        val tokenSnapshot = authTokenProvider().trim()
        activeSseSessions[sessionId] = SseSession(output = output, authTokenSnapshot = tokenSnapshot)

        val sseHeader =
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/event-stream; charset=utf-8\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: keep-alive\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("\r\n")
            }
        synchronized(output) {
            output.write(sseHeader.toByteArray(Charsets.UTF_8))
            output.flush()

            val endpointEvent = "event: endpoint\r\ndata: /message?sessionId=$sessionId\r\n\r\n"
            output.write(endpointEvent.toByteArray(Charsets.UTF_8))
            output.flush()
        }

        try {
            while (socket.isConnected && !socket.isClosed && activeSseSessions.containsKey(sessionId)) {
                delay(15000L)
                if (!activeSseSessions.containsKey(sessionId)) break
                synchronized(output) {
                    output.write(": ping\r\n\r\n".toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            }
        } catch (_: Exception) {
        } finally {
            activeSseSessions.remove(sessionId)
        }
    }

    private suspend fun handleSsePostMessage(
        output: OutputStream,
        sessionId: String?,
        body: String,
    ) {
        if (sessionId.isNullOrBlank()) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Missing required query parameter: sessionId\n")
            return
        }
        val session = activeSseSessions[sessionId]
        if (session == null) {
            writeResponse(output, 404, "Not Found", "text/plain", "SSE session not found: $sessionId\n")
            return
        }

        val response = dispatcher.dispatch(body)
        if (response != null) {
            try {
                val sseData =
                    buildString {
                        append("event: message\r\n")
                        response.lines().forEach { line ->
                            append("data: ").append(line.trimEnd('\r')).append("\r\n")
                        }
                        append("\r\n")
                    }
                synchronized(session.output) {
                    session.output.write(sseData.toByteArray(Charsets.UTF_8))
                    session.output.flush()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                activeSseSessions.remove(sessionId)
                safeLogW("Failed to push message to SSE stream for sessionId=$sessionId", e)
                writeResponse(output, 410, "Gone", "text/plain", "SSE session disconnected\n")
                return
            }
        }
        writeResponse(output, 202, "Accepted", "text/plain", "Accepted\n")
    }

    private fun isSseSessionAuthorized(sessionId: String): Boolean {
        val session = activeSseSessions[sessionId] ?: return false
        val currentToken = authTokenProvider().trim()
        return session.authTokenSnapshot == currentToken
    }

    private fun validateAuthToken(
        headers: Map<String, String>,
        queryParams: Map<String, String>,
    ): Boolean {
        val expected = authTokenProvider().trim()
        if (expected.isBlank()) return true

        val queryToken = queryParams["token"]?.trim()
        if (queryToken == expected) return true

        val authHeader = headers["authorization"]?.trim()
        if (authHeader != null && authHeader.startsWith("Bearer ", ignoreCase = true)) {
            val bearerToken = authHeader.substring(7).trim()
            if (bearerToken == expected) return true
        }

        return false
    }

    private fun readRequestBody(
        rawInput: InputStream,
        headers: Map<String, String>,
    ): BodyReadResult {
        val transferEncoding = headers["transfer-encoding"]?.lowercase().orEmpty()
        if (transferEncoding.contains("chunked")) {
            return readChunkedBody(rawInput)
        }

        val contentLengthHeader = headers["content-length"] ?: return BodyReadResult.Ok("")
        val contentLength =
            contentLengthHeader.toIntOrNull()
                ?: return BodyReadResult.Error(400, "Bad Request", "Invalid Content-Length: $contentLengthHeader")
        if (contentLength < 0) {
            return BodyReadResult.Error(400, "Bad Request", "Negative Content-Length: $contentLength")
        }
        if (contentLength > MAX_BODY_BYTES) {
            return BodyReadResult.Error(413, "Payload Too Large", "Payload exceeds 2MB limit")
        }
        if (contentLength == 0) return BodyReadResult.Ok("")

        val buffer = ByteArray(contentLength)
        var totalRead = 0
        while (totalRead < contentLength) {
            val read = rawInput.read(buffer, totalRead, contentLength - totalRead)
            if (read < 0) break
            totalRead += read
        }
        return BodyReadResult.Ok(String(buffer, 0, totalRead, Charsets.UTF_8))
    }

    private fun readChunkedBody(rawInput: InputStream): BodyReadResult {
        val baos = ByteArrayOutputStream()
        var totalBytes = 0L
        while (true) {
            val sizeLine =
                readHttpLine(rawInput)
                    ?: return BodyReadResult.Error(400, "Bad Request", "Unexpected EOF while reading chunk size")
            val chunkSizeStr = sizeLine.substringBefore(';').trim()
            val chunkSize =
                chunkSizeStr.toLongOrNull(16)
                    ?: return BodyReadResult.Error(400, "Bad Request", "Invalid chunk size: $chunkSizeStr")
            if (chunkSize < 0L) {
                return BodyReadResult.Error(400, "Bad Request", "Negative chunk size: $chunkSize")
            }
            if (chunkSize == 0L) {
                var trailerCount = 0
                var trailer = readHttpLine(rawInput)
                while (!trailer.isNullOrEmpty()) {
                    trailerCount++
                    if (trailerCount > MAX_HEADER_COUNT) {
                        return BodyReadResult.Error(431, "Request Header Fields Too Large", "Too Many Trailer Headers")
                    }
                    trailer = readHttpLine(rawInput)
                }
                break
            }
            val remainingAllowed = MAX_BODY_BYTES.toLong() - totalBytes
            if (chunkSize > remainingAllowed) {
                return BodyReadResult.Error(413, "Payload Too Large", "Payload exceeds 2MB limit")
            }
            val chunkSizeInt = chunkSize.toInt()
            val chunk = ByteArray(chunkSizeInt)
            var totalRead = 0
            while (totalRead < chunkSizeInt) {
                val read = rawInput.read(chunk, totalRead, chunkSizeInt - totalRead)
                if (read < 0) {
                    return BodyReadResult.Error(400, "Bad Request", "Unexpected EOF inside chunk data")
                }
                totalRead += read
            }
            baos.write(chunk, 0, totalRead)
            totalBytes += totalRead.toLong()
            readHttpLine(rawInput)
        }
        return BodyReadResult.Ok(baos.toString(Charsets.UTF_8.name()))
    }

    private fun writeCorsPreflight(output: OutputStream) {
        val res =
            buildString {
                append("HTTP/1.1 204 No Content\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n")
                append("Access-Control-Allow-Headers: Content-Type, Authorization, Mcp-Session-Id, Accept\r\n")
                append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
        output.write(res.toByteArray(Charsets.UTF_8))
        output.flush()
    }

    private fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: String,
        extraHeaders: String = "",
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val res =
            buildString {
                append("HTTP/1.1 $statusCode $statusText\r\n")
                if (statusCode != 204) {
                    append("Content-Type: $contentType; charset=utf-8\r\n")
                    append("Content-Length: ${bytes.size}\r\n")
                }
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
                if (extraHeaders.isNotBlank()) {
                    append(extraHeaders)
                }
                append("Connection: close\r\n")
                append("\r\n")
            }
        output.write(res.toByteArray(Charsets.UTF_8))
        if (statusCode != 204 && bytes.isNotEmpty()) {
            output.write(bytes)
        }
        output.flush()
    }

    private fun parseQueryString(query: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val pairs = query.split("&")
        for (pair in pairs) {
            val idx = pair.indexOf("=")
            if (idx > 0) {
                val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                result[key] = value
            }
        }
        return result
    }

    private fun readHttpLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                if (baos.size() == 0) return null
                break
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
            if (baos.size() > 32768) {
                throw HttpLineTooLongException("HTTP line length exceeded maximum limit of 32KB")
            }
        }
        return String(baos.toByteArray(), Charsets.UTF_8)
    }

    private class HttpLineTooLongException(
        message: String,
    ) : IOException(message)

    private fun findAvailablePort(startPort: Int): Int {
        for (port in startPort until (startPort + 10)) {
            try {
                ServerSocket(port).use {
                    return port
                }
            } catch (_: Exception) {
            }
        }
        return startPort
    }

    private fun safeLogI(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: Throwable) {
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

    private fun safeLogE(
        message: String,
        tr: Throwable? = null,
    ) {
        try {
            if (tr != null) Log.e(TAG, message, tr) else Log.e(TAG, message)
        } catch (_: Throwable) {
        }
    }

    private fun putStreamableSession(
        sessionId: String,
        token: String,
        nowMs: Long,
    ) {
        streamableSessions.entries.removeIf { nowMs - it.value.lastAccessedMs > STREAMABLE_SESSION_TTL_MS }
        while (streamableSessions.size >= MAX_STREAMABLE_SESSIONS) {
            val oldestKey =
                streamableSessions.entries
                    .minByOrNull { it.value.lastAccessedMs }
                    ?.key ?: break
            streamableSessions.remove(oldestKey)
        }
        streamableSessions[sessionId] = StreamableSession(authTokenSnapshot = token, lastAccessedMs = nowMs)
    }

    internal fun activeStreamableSessionCount(): Int = streamableSessions.size

    companion object {
        private const val TAG = "McpHttpServer"
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024
        private const val MAX_HEADER_COUNT = 100
        internal const val MAX_STREAMABLE_SESSIONS = 64
        private const val STREAMABLE_SESSION_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
