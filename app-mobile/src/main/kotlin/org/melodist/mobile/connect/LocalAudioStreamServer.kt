package org.melodist.mobile.connect

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.melodist.connect.util.NetworkUtils
import org.melodist.data.WebDavManager
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections

class LocalAudioStreamServer(
    private val port: Int = 8766,
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var serverSocket: ServerSocket? = null
    internal val sessionToken: String = generateSessionToken()

    private val allowedAudioPaths: MutableMap<String, Boolean> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Boolean>(MAX_ALLOWED_PATH_CACHE, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > MAX_ALLOWED_PATH_CACHE
            },
        )

    private val allowedCoverPaths: MutableMap<String, Boolean> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Boolean>(MAX_ALLOWED_PATH_CACHE, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > MAX_ALLOWED_PATH_CACHE
            },
        )

    private val okHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()

    val serverUrl: String
        get() {
            val ip = NetworkUtils.getLocalIpv4Address() ?: "127.0.0.1"
            return "http://$ip:$port"
        }

    fun start() {
        if (serverSocket != null) return
        scope.launch {
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                while (isActive) {
                    val client =
                        try {
                            ss.accept()
                        } catch (_: Exception) {
                            break
                        }
                    scope.launch {
                        handleClient(client)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("LocalAudioStreamServer", "Failed to start or run local audio stream server on port $port", e)
            }
        }
    }

    fun stop() {
        try {
            serverSocket?.close()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("LocalAudioStreamServer", "Operation failed", e)
        }
        serverSocket = null
    }

    fun buildLocalAudioStreamUrl(filePath: String): String {
        registerAllowedAudioPath(filePath)
        val encoded = Uri.encode(filePath)
        return "$serverUrl/stream/local?path=$encoded&token=$sessionToken"
    }

    fun buildLocalCoverUrl(coverPath: String): String {
        val cleanPath = if (coverPath.startsWith("file://")) coverPath.removePrefix("file://") else coverPath
        registerAllowedCoverPath(cleanPath)
        val encoded = Uri.encode(cleanPath)
        return "$serverUrl/cover/local?path=$encoded&token=$sessionToken"
    }

    fun buildWebDavStreamUrl(
        serverId: String,
        href: String,
    ): String {
        val encServer = Uri.encode(serverId)
        val encHref = Uri.encode(href)
        return "$serverUrl/stream/webdav?server=$encServer&href=$encHref&token=$sessionToken"
    }

    fun buildProxyStreamUrl(targetUrl: String): String {
        val encoded = Uri.encode(targetUrl)
        return "$serverUrl/stream/proxy?url=$encoded&token=$sessionToken"
    }

    internal fun registerAllowedAudioPath(filePath: String) {
        canonicalizeExistingFile(filePath)?.let { canonical ->
            allowedAudioPaths[canonical] = true
        }
    }

    internal fun registerAllowedCoverPath(coverPath: String) {
        canonicalizeExistingFile(coverPath)?.let { canonical ->
            allowedCoverPaths[canonical] = true
        }
    }

    internal fun isAuthorizedAudioFile(filePath: String): File? {
        val canonical = canonicalizeExistingFile(filePath) ?: return null
        if (isPathRestricted(canonical)) return null
        if (allowedAudioPaths[canonical] != true) return null
        val file = File(canonical)
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        if (file.extension.lowercase() !in ALLOWED_AUDIO_EXTENSIONS) return null
        return file
    }

    internal fun isAuthorizedCoverFile(filePath: String): File? {
        val canonical = canonicalizeExistingFile(filePath) ?: return null
        if (isPathRestricted(canonical)) return null
        if (allowedCoverPaths[canonical] != true) return null
        val file = File(canonical)
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        if (file.extension.lowercase() !in ALLOWED_COVER_EXTENSIONS) return null
        return file
    }

    internal fun isValidToken(candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            sessionToken.toByteArray(Charsets.UTF_8),
        )
    }

    private fun canonicalizeExistingFile(path: String): String? {
        if (path.isBlank()) return null
        return try {
            File(path).canonicalPath
        } catch (_: IOException) {
            null
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream())
                val output = BufferedOutputStream(s.getOutputStream())

                val requestLine =
                    try {
                        readLine(input) ?: return
                    } catch (_: HttpLineTooLongException) {
                        sendError(output, 400, "Bad Request")
                        return
                    }
                val parts = requestLine.split(" ")
                val method = parts.getOrNull(0)?.uppercase() ?: ""
                if (parts.size < 2 || (method != "GET" && method != "HEAD")) {
                    sendNotFound(output)
                    return
                }
                val isHead = method == "HEAD"

                val fullPath = parts[1]
                val headers =
                    try {
                        parseHeaders(input)
                    } catch (_: HttpHeaderLimitException) {
                        sendError(output, 431, "Request Header Fields Too Large")
                        return
                    }
                val tokenParam = extractQueryParam(fullPath, "token")?.let { Uri.decode(it) }
                if (!isValidToken(tokenParam)) {
                    sendError(output, 403, "Forbidden")
                    return
                }
                val rangeHeader = headers["range"]

                when {
                    fullPath.startsWith("/stream/local") -> {
                        val pathParam = extractQueryParam(fullPath, "path")
                        if (pathParam.isNullOrBlank()) {
                            sendNotFound(output)
                            return
                        }
                        val decodedPath = Uri.decode(pathParam)
                        val file =
                            isAuthorizedAudioFile(decodedPath) ?: run {
                                sendNotFound(output)
                                return
                            }
                        serveFileWithRange(file, rangeHeader, output, isHead)
                    }

                    fullPath.startsWith("/cover/local") -> {
                        val pathParam = extractQueryParam(fullPath, "path")
                        if (pathParam.isNullOrBlank()) {
                            sendNotFound(output)
                            return
                        }
                        val decodedPath = Uri.decode(pathParam)
                        val file =
                            isAuthorizedCoverFile(decodedPath) ?: run {
                                sendNotFound(output)
                                return
                            }
                        serveCoverImage(file, output, isHead)
                    }

                    fullPath.startsWith("/stream/webdav") -> {
                        val serverParam = extractQueryParam(fullPath, "server")
                        val hrefParam = extractQueryParam(fullPath, "href")
                        if (serverParam.isNullOrBlank() || hrefParam.isNullOrBlank()) {
                            sendNotFound(output)
                            return
                        }
                        val decodedServer = Uri.decode(serverParam)
                        val decodedHref = Uri.decode(hrefParam)
                        serveWebDavStream(decodedServer, decodedHref, rangeHeader, output, isHead)
                    }

                    fullPath.startsWith("/stream/proxy") -> {
                        val urlParam = extractQueryParam(fullPath, "url")
                        if (urlParam.isNullOrBlank()) {
                            sendNotFound(output)
                            return
                        }
                        val decodedUrl = Uri.decode(urlParam)
                        if (!isProxyUrlAllowed(decodedUrl)) {
                            sendError(output, 403, "Forbidden")
                            return
                        }
                        serveHttpProxy(decodedUrl, rangeHeader, output, isHead)
                    }

                    else -> {
                        sendNotFound(output)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LocalAudioStreamServer", "Failed to serve client request", e)
            }
        }
    }

    internal fun serveFileWithRange(
        file: File,
        rangeHeader: String?,
        output: OutputStream,
        isHead: Boolean = false,
    ) {
        val fileLength = file.length()
        val byteRangeHeader = rangeHeader?.takeIf { it.startsWith("bytes=") }
        val isPartial = byteRangeHeader != null
        val ext = file.extension.lowercase()
        val mimeType =
            when (ext) {
                "flac" -> "audio/flac"
                "wav" -> "audio/wav"
                "ogg", "oga" -> "audio/ogg"
                "m4a", "aac", "mp4" -> "audio/mp4"
                "opus" -> "audio/opus"
                "mp3" -> "audio/mpeg"
                else -> "audio/mpeg"
            }

        if (fileLength == 0L) {
            if (isPartial) {
                val res = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */0\r\nConnection: close\r\n\r\n"
                output.write(res.toByteArray())
                output.flush()
            } else {
                val res =
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: $mimeType\r\n" +
                        "Content-Length: 0\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Connection: close\r\n\r\n"
                output.write(res.toByteArray())
                output.flush()
            }
            return
        }

        var start = 0L
        var end = fileLength - 1

        if (byteRangeHeader != null) {
            val rangeVal = byteRangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            if (rangeVal.startsWith("-")) {
                val suffix = rangeVal.removePrefix("-").toLongOrNull() ?: 0L
                start = (fileLength - suffix).coerceAtLeast(0L)
                end = fileLength - 1
            } else {
                val parts = rangeVal.split("-", limit = 2)
                start = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: 0L
                val endPart = parts.getOrNull(1)?.trim()?.toLongOrNull()
                end = (endPart ?: (fileLength - 1)).coerceAtMost(fileLength - 1)
            }
        }

        if (start > end || start >= fileLength || start < 0L) {
            val res = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$fileLength\r\nConnection: close\r\n\r\n"
            output.write(res.toByteArray())
            output.flush()
            return
        }

        val contentLength = end - start + 1

        val headerBuilder = StringBuilder()
        if (isPartial) {
            headerBuilder.append("HTTP/1.1 206 Partial Content\r\n")
            headerBuilder.append("Content-Range: bytes $start-$end/$fileLength\r\n")
        } else {
            headerBuilder.append("HTTP/1.1 200 OK\r\n")
        }
        headerBuilder.append("Content-Type: $mimeType\r\n")
        headerBuilder.append("Content-Length: $contentLength\r\n")
        headerBuilder.append("Accept-Ranges: bytes\r\n")
        headerBuilder.append("Connection: close\r\n\r\n")

        output.write(headerBuilder.toString().toByteArray())
        if (isHead) {
            output.flush()
            return
        }

        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buffer = ByteArray(64 * 1024)
            var remaining = contentLength
            while (remaining > 0) {
                val toRead = remaining.coerceAtMost(buffer.size.toLong()).toInt()
                val read = raf.read(buffer, 0, toRead)
                if (read == -1) break
                output.write(buffer, 0, read)
                remaining -= read
            }
        }
        output.flush()
    }

    private fun serveCoverImage(
        file: File,
        output: OutputStream,
        isHead: Boolean = false,
    ) {
        val ext = file.extension.lowercase()
        val mimeType =
            when (ext) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            }
        val fileLength = file.length()
        val header =
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: $mimeType\r\n" +
                "Content-Length: $fileLength\r\n" +
                "Connection: close\r\n\r\n"
        output.write(header.toByteArray())
        if (isHead) {
            output.flush()
            return
        }
        FileInputStream(file).use { fis ->
            val buf = ByteArray(32 * 1024)
            var bytes: Int
            while (fis.read(buf).also { bytes = it } != -1) {
                output.write(buf, 0, bytes)
            }
        }
        output.flush()
    }

    private suspend fun serveWebDavStream(
        serverId: String,
        href: String,
        rangeHeader: String?,
        output: OutputStream,
        isHead: Boolean = false,
    ) {
        val servers = WebDavManager.getServers()
        val server =
            servers.find { it.id == serverId }
                ?: WebDavManager.getActiveServer()
                ?: servers.firstOrNull()
                ?: run {
                    sendNotFound(output)
                    return
                }
        val (streamUrl, authHeader) = WebDavManager.resolvePlaybackUrl(server, href)
        var currentUrl = streamUrl
        var currentAuth = authHeader
        var redirects = 0
        while (true) {
            val reqBuilder = Request.Builder().url(currentUrl)
            if (isHead) {
                reqBuilder.head()
            }
            if (!currentAuth.isNullOrBlank()) {
                reqBuilder.header("Authorization", currentAuth)
            }
            if (!rangeHeader.isNullOrBlank()) {
                reqBuilder.header("Range", rangeHeader)
            }

            val resp = okHttpClient.newCall(reqBuilder.build()).execute()
            val location = resp.header("Location")
            if (resp.code in REDIRECT_CODES && !location.isNullOrBlank() && redirects < MAX_PROXY_REDIRECTS) {
                val resolvedUrl =
                    resp.request.url
                        .resolve(location)
                        ?.toString()
                resp.close()
                if (resolvedUrl.isNullOrBlank() || !isWebDavRedirectAllowed(resolvedUrl)) {
                    sendError(output, 403, "Forbidden")
                    return
                }
                if (!shouldForwardWebDavAuth(currentUrl, resolvedUrl)) {
                    currentAuth = null
                }
                currentUrl = resolvedUrl
                redirects++
                continue
            }

            resp.use { r ->
                val status = r.code
                val body = r.body
                if (!isHead && body == null) {
                    sendNotFound(output)
                    return
                }
                val headerBuilder = StringBuilder("HTTP/1.1 $status ${r.message}\r\n")
                headerBuilder.append("Content-Type: ${r.header("Content-Type", "audio/mpeg")}\r\n")
                r.header("Content-Length")?.let { headerBuilder.append("Content-Length: $it\r\n") }
                r.header("Content-Range")?.let { headerBuilder.append("Content-Range: $it\r\n") }
                headerBuilder.append("Accept-Ranges: bytes\r\n")
                headerBuilder.append("Connection: close\r\n\r\n")

                output.write(headerBuilder.toString().toByteArray())
                if (isHead) {
                    output.flush()
                    return
                }
                body?.byteStream()?.use { ins ->
                    pipeStream(ins, output)
                }
            }
            return
        }
    }

    private fun serveHttpProxy(
        targetUrl: String,
        rangeHeader: String?,
        output: OutputStream,
        isHead: Boolean = false,
    ) {
        var currentUrl = targetUrl
        var redirects = 0
        while (true) {
            val reqBuilder = Request.Builder().url(currentUrl)
            if (isHead) {
                reqBuilder.head()
            }
            if (!rangeHeader.isNullOrBlank()) {
                reqBuilder.header("Range", rangeHeader)
            }
            val resp = okHttpClient.newCall(reqBuilder.build()).execute()
            val location = resp.header("Location")
            if (resp.code in REDIRECT_CODES && !location.isNullOrBlank() && redirects < MAX_PROXY_REDIRECTS) {
                val resolvedUrl =
                    resp.request.url
                        .resolve(location)
                        ?.toString()
                resp.close()
                if (resolvedUrl.isNullOrBlank() || !isProxyUrlAllowed(resolvedUrl)) {
                    sendError(output, 403, "Forbidden")
                    return
                }
                currentUrl = resolvedUrl
                redirects++
                continue
            }

            resp.use { r ->
                val headerBuilder = StringBuilder("HTTP/1.1 ${r.code} ${r.message}\r\n")
                headerBuilder.append("Content-Type: ${r.header("Content-Type", "audio/mpeg")}\r\n")
                r.header("Content-Length")?.let { headerBuilder.append("Content-Length: $it\r\n") }
                r.header("Content-Range")?.let { headerBuilder.append("Content-Range: $it\r\n") }
                headerBuilder.append("Accept-Ranges: bytes\r\n")
                headerBuilder.append("Connection: close\r\n\r\n")

                output.write(headerBuilder.toString().toByteArray())
                if (isHead) {
                    output.flush()
                    return
                }
                r.body?.byteStream()?.use { ins ->
                    pipeStream(ins, output)
                }
            }
            return
        }
    }

    private fun pipeStream(
        input: InputStream,
        output: OutputStream,
    ) {
        val buf = ByteArray(32 * 1024)
        var bytes: Int
        while (input.read(buf).also { bytes = it } != -1) {
            output.write(buf, 0, bytes)
        }
        output.flush()
    }

    private fun sendNotFound(output: OutputStream) {
        sendError(output, 404, "Not Found")
    }

    private fun sendError(
        output: OutputStream,
        code: Int,
        reason: String,
    ) {
        val res = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        output.write(res.toByteArray())
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var c: Int
        while (input.read().also { c = it } != -1) {
            if (c == '\r'.code) {
                val next = input.read()
                if (next == '\n'.code) break
                sb.append(c.toChar())
                if (next != -1) sb.append(next.toChar())
            } else if (c == '\n'.code) {
                break
            } else {
                sb.append(c.toChar())
            }
            if (sb.length > MAX_HTTP_LINE_BYTES) {
                throw HttpLineTooLongException("HTTP line exceeded $MAX_HTTP_LINE_BYTES bytes")
            }
        }
        return if (sb.isEmpty() && c == -1) null else sb.toString()
    }

    private fun parseHeaders(input: InputStream): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        var count = 0
        while (true) {
            val line =
                try {
                    readLine(input) ?: break
                } catch (e: HttpLineTooLongException) {
                    throw HttpHeaderLimitException(e.message ?: "Header line too long", e)
                }
            if (line.isBlank()) break
            count++
            if (count > MAX_HEADER_COUNT) {
                throw HttpHeaderLimitException("Too many headers")
            }
            val colon = line.indexOf(':')
            if (colon != -1) {
                val key = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
        }
        return headers
    }

    private fun isPathRestricted(path: String): Boolean {
        if (path.contains("..")) return true
        val normalized = path.replace('\\', '/')
        return normalized.contains("/shared_prefs/") ||
            normalized.contains("/databases/") ||
            normalized.contains("/app_webview") ||
            normalized.startsWith("/proc/") ||
            normalized.startsWith("/sys/")
    }

    internal fun isProxyUrlAllowed(url: String): Boolean {
        val uri =
            try {
                URI(url)
            } catch (_: Exception) {
                return false
            }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host =
            uri.host
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0") return false
        val addresses =
            try {
                InetAddress.getAllByName(host)
            } catch (_: Exception) {
                return false
            }
        if (addresses.isEmpty()) return false
        return addresses.all { isPublicRoutableAddress(it) }
    }

    internal fun isWebDavRedirectAllowed(url: String): Boolean {
        val uri =
            try {
                URI(url)
            } catch (_: Exception) {
                return false
            }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host =
            uri.host
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0") return false
        val addresses =
            try {
                InetAddress.getAllByName(host)
            } catch (_: Exception) {
                return false
            }
        if (addresses.isEmpty()) return false
        return addresses.all { addr ->
            !addr.isLoopbackAddress &&
                !addr.isLinkLocalAddress &&
                !addr.isAnyLocalAddress &&
                !addr.isMulticastAddress
        }
    }

    internal fun shouldForwardWebDavAuth(
        fromUrl: String,
        toUrl: String,
    ): Boolean {
        val fromUri = runCatching { URI(fromUrl) }.getOrNull() ?: return false
        val toUri = runCatching { URI(toUrl) }.getOrNull() ?: return false
        val fromHost = fromUri.host?.lowercase() ?: return false
        val toHost = toUri.host?.lowercase() ?: return false
        if (fromHost != toHost) return false
        val fromScheme = fromUri.scheme?.lowercase() ?: return false
        val toScheme = toUri.scheme?.lowercase() ?: return false
        if (fromScheme == "https" && toScheme != "https") return false
        val fromPort = effectivePort(fromUri.port, fromScheme)
        val toPort = effectivePort(toUri.port, toScheme)
        return fromPort == toPort
    }

    private fun effectivePort(
        port: Int,
        scheme: String,
    ): Int =
        when {
            port > 0 -> port
            scheme == "https" -> 443
            else -> 80
        }

    private fun isPublicRoutableAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress ||
            addr.isSiteLocalAddress ||
            addr.isLinkLocalAddress ||
            addr.isAnyLocalAddress ||
            addr.isMulticastAddress
        ) {
            return false
        }
        if (addr is Inet4Address) {
            val b = addr.address
            val first = b[0].toInt() and 0xFF
            val second = b[1].toInt() and 0xFF
            // Block 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 240.0.0.0/4 (reserved); allow 198.18.0.0/15 for VPN FakeIP
            if (first == 0) return false
            if (first == 100 && second in 64..127) return false
            if (first >= 240) return false
        } else if (addr is Inet6Address) {
            val b = addr.address
            val first = b[0].toInt() and 0xFF
            // Block IPv6 Unique Local Address (fc00::/7)
            if ((first and 0xFE) == 0xFC) return false
        }
        return true
    }

    private class HttpLineTooLongException(
        message: String,
    ) : IOException(message)

    private class HttpHeaderLimitException(
        message: String,
        cause: Throwable? = null,
    ) : IOException(message, cause)

    companion object {
        private const val SOCKET_TIMEOUT_MS = 15_000
        private const val MAX_HTTP_LINE_BYTES = 16 * 1024
        private const val MAX_HEADER_COUNT = 64
        private const val MAX_ALLOWED_PATH_CACHE = 2048
        private const val MAX_PROXY_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_AUDIO_EXTENSIONS =
            setOf("mp3", "flac", "wav", "ogg", "oga", "m4a", "aac", "mp4", "opus", "dsf", "dff", "wma", "ape", "alac", "aiff", "aif")
        private val ALLOWED_COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp")

        private fun generateSessionToken(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }

    private fun extractQueryParam(
        url: String,
        key: String,
    ): String? {
        val query = url.substringAfter('?', "")
        if (query.isBlank()) return null
        return query
            .split("&")
            .mapNotNull {
                val keyPart = it.substringBefore('=')
                val valPart = it.substringAfter('=', "")
                if (keyPart == key && it.contains('=')) valPart else null
            }.firstOrNull()
    }
}
