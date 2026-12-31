package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.WebDavItem
import org.melodist.model.WebDavServer
import org.melodist.model.WebDavSongCache
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.net.URI
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.xml.parsers.DocumentBuilderFactory

class WebDavService {
    companion object {
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private const val MAX_SCAN_DEPTH = 32
        private const val MAX_SCAN_DIRECTORIES = 5000
        private val clientCache = ConcurrentHashMap<String, OkHttpClient>()

        internal fun decodeUriPath(raw: String): String {
            if (!raw.contains('%')) return raw
            val out = ByteArrayOutputStream(raw.length)
            var i = 0
            while (i < raw.length) {
                if (raw[i] == '%' && i + 2 < raw.length) {
                    val hi = Character.digit(raw[i + 1], 16)
                    val lo = Character.digit(raw[i + 2], 16)
                    if (hi >= 0 && lo >= 0) {
                        out.write((hi shl 4) or lo)
                        i += 3
                        continue
                    }
                }
                val start = i
                i++
                while (i < raw.length && raw[i] != '%') {
                    i++
                }
                out.write(raw.substring(start, i).toByteArray(Charsets.UTF_8))
            }
            return out.toString(Charsets.UTF_8.name())
        }

        internal fun configureSecureDocumentBuilderFactory(factory: DocumentBuilderFactory): DocumentBuilderFactory =
            factory.apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                try {
                    isXIncludeAware = false
                } catch (_: UnsupportedOperationException) {
                    // Android 内置解析器未实现 setXIncludeAware
                }
                val features =
                    listOf(
                        "http://apache.org/xml/features/disallow-doctype-decl" to true,
                        "http://xml.org/sax/features/external-general-entities" to false,
                        "http://xml.org/sax/features/external-parameter-entities" to false,
                        "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
                    )
                for ((feature, value) in features) {
                    try {
                        setFeature(feature, value)
                    } catch (_: Exception) {
                        // 忽略解析器不支持的 Xerces 特性
                    }
                }
            }

        private fun createSecureDocumentBuilderFactory(): DocumentBuilderFactory = configureSecureDocumentBuilderFactory(DocumentBuilderFactory.newInstance())

        private fun getClient(server: WebDavServer): OkHttpClient {
            return clientCache.computeIfAbsent(server.id) {
                val builder =
                    OkHttpClient
                        .Builder()
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(30, TimeUnit.SECONDS)
                        .writeTimeout(30, TimeUnit.SECONDS)

                if (server.trustSelfSigned) {
                    val trustAllCerts =
                        arrayOf<TrustManager>(
                            object : X509TrustManager {
                                override fun checkClientTrusted(
                                    chain: Array<out X509Certificate>?,
                                    authType: String?,
                                ) {}

                                override fun checkServerTrusted(
                                    chain: Array<out X509Certificate>?,
                                    authType: String?,
                                ) {}

                                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                            },
                        )

                    val sslContext = SSLContext.getInstance("TLS")
                    sslContext.init(null, trustAllCerts, SecureRandom())
                    builder.sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as X509TrustManager)
                    builder.hostnameVerifier { _, _ -> true }
                }

                if (server.username.isNotBlank() || server.password.isNotBlank()) {
                    val originUri =
                        try {
                            buildFullUri(server, "/")
                        } catch (_: Exception) {
                            null
                        }
                    val originPort =
                        if (originUri != null && originUri.port != -1) {
                            originUri.port
                        } else if (originUri?.scheme.equals("https", ignoreCase = true)) {
                            443
                        } else {
                            80
                        }
                    builder.authenticator { _, response ->
                        if (response.request.header("Authorization") != null) {
                            return@authenticator null // 拦截重复认证尝试
                        }
                        val reqUrl = response.request.url
                        if (originUri != null &&
                            (!reqUrl.host.equals(originUri.host, ignoreCase = true) || reqUrl.port != originPort)
                        ) {
                            return@authenticator null // 禁止向第三方重定向域泄露 WebDAV 凭据
                        }
                        val credential = Credentials.basic(server.username, server.password)
                        response.request
                            .newBuilder()
                            .header("Authorization", credential)
                            .build()
                    }
                }

                builder.build()
            }
        }

        /**
         * 清除指定 WebDAV 服务器 ID 的客户端缓存实例。
         *
         * @param serverId 服务器配置唯一标识
         */
        fun invalidateClient(serverId: String) {
            val removed = clientCache.remove(serverId) ?: return
            removed.connectionPool.evictAll()
            removed.dispatcher.executorService.shutdown()
        }

        private const val MAX_RANGE_FETCH_BYTES = 4L * 1024L * 1024L

        internal fun isSameOrigin(
            sourceUrl: String,
            targetUrl: String,
        ): Boolean =
            try {
                val src = URI(sourceUrl)
                val dst = URI(targetUrl)
                val srcScheme = src.scheme?.lowercase().orEmpty()
                val dstScheme = dst.scheme?.lowercase().orEmpty()
                val srcPort =
                    when {
                        src.port != -1 -> src.port
                        srcScheme == "https" -> 443
                        else -> 80
                    }
                val dstPort =
                    when {
                        dst.port != -1 -> dst.port
                        dstScheme == "https" -> 443
                        else -> 80
                    }
                srcScheme.isNotEmpty() &&
                    srcScheme == dstScheme &&
                    src.host.equals(dst.host, ignoreCase = true) &&
                    srcPort == dstPort
            } catch (_: Exception) {
                false
            }

        /**
         * 健壮构建 WebDAV 完整 URI，精确消除前后冗余斜线与子路径重叠
         */
        fun buildFullUri(
            server: WebDavServer,
            relativeHref: String,
        ): URI {
            var serverRaw = server.url.trim()
            if (!serverRaw.startsWith("http://", ignoreCase = true) &&
                !serverRaw.startsWith("https://", ignoreCase = true)
            ) {
                serverRaw = "http://$serverRaw"
            }
            val serverUri = URI(serverRaw.trimEnd('/') + "/")

            if (relativeHref.isBlank() || relativeHref == "/") {
                return serverUri
            }

            // 完整 URL 直接使用
            if (relativeHref.startsWith("http://", ignoreCase = true) ||
                relativeHref.startsWith("https://", ignoreCase = true)
            ) {
                try {
                    val abs = URI(relativeHref)
                    if (abs.scheme.equals("http", ignoreCase = true) || abs.scheme.equals("https", ignoreCase = true)) {
                        return abs
                    }
                } catch (e: Exception) {
                    ApiLogger.w("WebDavService", "Failed to parse relativeHref as absolute URI: $relativeHref", e)
                }
            }

            // 路径拼接
            val decoded = decodeUriPath(relativeHref)
            val path = if (decoded.startsWith('/')) decoded else "/$decoded"

            val serverBasePath = decodeUriPath(serverUri.rawPath ?: "").trimEnd('/')

            if (serverBasePath.isNotBlank() && serverBasePath != "/") {
                if (path.equals(serverBasePath, ignoreCase = true) ||
                    path.startsWith("$serverBasePath/", ignoreCase = true)
                ) {
                    val hostPort = if (serverUri.port != -1) "${serverUri.host}:${serverUri.port}" else serverUri.host
                    val hostBaseStr = "${serverUri.scheme}://$hostPort"
                    val segments = path.split('/').filter { it.isNotBlank() }
                    val escapedPath = "/" + segments.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                    val finalPath = if (path.endsWith('/')) "$escapedPath/" else escapedPath
                    return URI(hostBaseStr + finalPath)
                }
            }

            val relSegments = path.split('/').filter { it.isNotBlank() }
            val relEscaped = relSegments.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            val finalRelPath = if (path.endsWith('/')) "$relEscaped/" else relEscaped
            return serverUri.resolve(finalRelPath)
        }

        /**
         * 判定文件名是否属于应过滤的隐藏文件、系统目录或回收站。
         *
         * @param name 文件或目录名称
         * @return 属于忽略条目返回 true，正常文件返回 false
         */
        fun isIgnoredEntry(name: String): Boolean {
            val clean = name.trim()
            if (clean.isBlank()) return true
            return clean.startsWith('.') ||
                clean.startsWith('@') ||
                clean.startsWith('#') ||
                clean.equals("lost+found", ignoreCase = true) ||
                clean.equals("\$RECYCLE.BIN", ignoreCase = true) ||
                clean.equals("System Volume Information", ignoreCase = true)
        }

        /**
         * 从文件名推断歌曲名与歌手
         */
        fun inferTitleArtist(fileName: String): Pair<String, String> {
            val nameWithoutExt = fileName.substringBeforeLast('.')
            // 常见格式: "歌手 - 歌名"
            if (nameWithoutExt.contains(" - ")) {
                val parts = nameWithoutExt.split(" - ", limit = 2)
                val artist = parts[0].trim()
                val title = parts[1].trim()
                if (artist.isNotBlank() && title.isNotBlank()) {
                    return Pair(title, artist)
                }
            }
            // 格式: "序号. 歌名"
            val strippedIndex = nameWithoutExt.replaceFirst(Regex("""^\d{1,3}[\s._\-]+"""), "").trim()
            return Pair(strippedIndex.ifBlank { nameWithoutExt }, "WebDAV 音频")
        }

        /**
         * 从音频二进制流切片中解析内嵌歌词（支持 Vorbis Comment 与 ID3v2 USLT）。
         *
         * @param bytes 音频文件前导或局部二进制数据
         * @return 提取出的歌词纯文本，未解析到返回 null
         */
        fun extractEmbeddedLyricsFromBytes(bytes: ByteArray): String? {
            if (bytes.size < 64) return null
            return AudioMetadataParser.parse(bytes).lyrics
        }
    }

    /**
     * 测试 WebDAV 连通性
     */
    suspend fun testConnection(server: WebDavServer): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            try {
                val client = getClient(server)
                val uri = buildFullUri(server, server.rootPath.ifBlank { "/" })

                val requestBuilder =
                    Request
                        .Builder()
                        .url(uri.toURL())
                        .method("PROPFIND", null)
                        .header("Depth", "0")
                        .header("User-Agent", "MelodistTV/1.0 WebDAV Client")

                if (server.username.isNotBlank() || server.password.isNotBlank()) {
                    requestBuilder.header("Authorization", Credentials.basic(server.username, server.password))
                }

                client.newCall(requestBuilder.build()).execute().use { response ->
                    when (response.code) {
                        200, 207 -> Pair(true, "连接成功，WebDAV 访问正常")
                        401 -> Pair(false, "认证失败：用户名或密码错误 (401)")
                        403 -> Pair(false, "访问受限：无权限访问该路径 (403)")
                        404 -> Pair(false, "路径不存在：请检查根路径配置 (404)")
                        else -> Pair(false, "HTTP 状态码: ${response.code}")
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Pair(false, "连接异常: ${e.message ?: "网络超时"}")
            }
        }

    /**
     * 遍历指定目录并解析子目录与音频文件列表
     */
    suspend fun listDirectory(
        server: WebDavServer,
        relativeHref: String,
    ): List<WebDavItem> =
        withContext(Dispatchers.IO) {
            val items = mutableListOf<WebDavItem>()
            try {
                val client = getClient(server)
                val uri = buildFullUri(server, relativeHref)

                val propfindXml =
                    """
                    <?xml version="1.0" encoding="utf-8" ?>
                    <D:propfind xmlns:D="DAV:">
                      <D:prop>
                        <D:displayname/>
                        <D:resourcetype/>
                        <D:getcontentlength/>
                        <D:getlastmodified/>
                      </D:prop>
                    </D:propfind>
                    """.trimIndent()

                val requestBuilder =
                    Request
                        .Builder()
                        .url(uri.toURL())
                        .method("PROPFIND", propfindXml.toRequestBody(XML_MEDIA_TYPE))
                        .header("Depth", "1")
                        .header("User-Agent", "MelodistTV/1.0 WebDAV Client")

                if (server.username.isNotBlank() || server.password.isNotBlank()) {
                    requestBuilder.header("Authorization", Credentials.basic(server.username, server.password))
                }

                val responseBody =
                    client.newCall(requestBuilder.build()).execute().use { resp ->
                        if (resp.code != 200 && resp.code != 207) {
                            return@withContext emptyList()
                        }
                        resp.body.string()
                    }

                if (responseBody.isBlank()) return@withContext emptyList()

                val factory = createSecureDocumentBuilderFactory()
                val builder = factory.newDocumentBuilder()
                val doc = builder.parse(InputSource(StringReader(responseBody)))

                val responseNodes = doc.getElementsByTagNameNS("*", "response")
                val reqPath = decodeUriPath(uri.rawPath ?: "").trimEnd('/')

                val dateFormat = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)

                for (i in 0 until responseNodes.length) {
                    val respElem = responseNodes.item(i) as? Element ?: continue
                    val hrefNode = respElem.getElementsByTagNameNS("*", "href").item(0) ?: continue
                    val rawHref = hrefNode.textContent?.trim().orEmpty()
                    if (rawHref.isBlank()) continue

                    val itemUri =
                        try {
                            val abs = URI(rawHref)
                            if (abs.isAbsolute) abs else uri.resolve(abs)
                        } catch (_: Exception) {
                            try {
                                buildFullUri(server, rawHref)
                            } catch (e: Exception) {
                                ApiLogger.w("WebDavService", "Skipping malformed WebDAV href: $rawHref", e)
                                continue
                            }
                        }

                    val itemPath = decodeUriPath(itemUri.rawPath ?: "").trimEnd('/')

                    // 排除请求目录本身
                    if (itemPath.equals(reqPath, ignoreCase = true)) {
                        continue
                    }

                    var isDir = false
                    val resTypeNode = respElem.getElementsByTagNameNS("*", "resourcetype").item(0) as? Element
                    if (resTypeNode != null && resTypeNode.getElementsByTagNameNS("*", "collection").length > 0) {
                        isDir = true
                    }

                    var displayName =
                        respElem
                            .getElementsByTagNameNS("*", "displayname")
                            .item(0)
                            ?.textContent
                            ?.trim()
                    if (displayName.isNullOrBlank()) {
                        displayName = itemPath.substringAfterLast('/')
                    }
                    if (displayName.isBlank()) {
                        displayName = itemPath
                    }

                    // 过滤隐藏文件与文件夹（如 .DS_Store, @eaDir, #recycle 等）
                    if (isIgnoredEntry(displayName)) {
                        continue
                    }

                    val lenStr =
                        respElem
                            .getElementsByTagNameNS("*", "getcontentlength")
                            .item(0)
                            ?.textContent
                            ?.trim()
                    val len = lenStr?.toLongOrNull() ?: 0L

                    val modStr =
                        respElem
                            .getElementsByTagNameNS("*", "getlastmodified")
                            .item(0)
                            ?.textContent
                            ?.trim()
                    val modDate =
                        try {
                            if (!modStr.isNullOrBlank()) dateFormat.parse(modStr)?.time else null
                        } catch (_: Exception) {
                            null
                        }

                    val storeHref = decodeUriPath(itemUri.rawPath ?: "")
                    val finalHref = if (isDir && !storeHref.endsWith('/')) "$storeHref/" else storeHref

                    if (isDir) {
                        items.add(
                            WebDavItem(
                                name = displayName,
                                href = finalHref,
                                isDirectory = true,
                                contentLength = len,
                                lastModified = modDate,
                            ),
                        )
                    } else {
                        if (org.melodist.model.AudioFileFilter
                                .isAudioFile(displayName)
                        ) {
                            items.add(
                                WebDavItem(
                                    name = displayName,
                                    href = finalHref,
                                    isDirectory = false,
                                    contentLength = len,
                                    lastModified = modDate,
                                ),
                            )
                        }
                    }
                }

                // 文件夹优先，同级文件名升序排序
                items.sortWith(compareBy<WebDavItem> { !it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("WebDavService", "listDirectory failed for relativeHref: $relativeHref", e)
            }
            items
        }

    /**
     * 递归扫描指定目录树提取所有音频条目（排除所有隐藏文件与隐藏文件夹）
     */
    suspend fun scanFolderRecursive(
        server: WebDavServer,
        folderHref: String,
        onProgress: ((String) -> Unit)? = null,
    ): List<WebDavSongCache> =
        withContext(Dispatchers.IO) {
            val discoveredSongs = mutableListOf<WebDavSongCache>()
            val visited = HashSet<String>()
            val queue = ArrayDeque<Pair<String, Int>>()
            val startKey = decodeUriPath(folderHref).trimEnd('/').lowercase(Locale.ROOT)
            visited.add(startKey)
            queue.add(folderHref to 0)
            var scannedDirs = 0

            onProgress?.invoke("正在深度检索 WebDAV 目录树...")

            while (queue.isNotEmpty() && scannedDirs < MAX_SCAN_DIRECTORIES) {
                val (current, depth) = queue.removeFirst()
                scannedDirs++
                val list = listDirectory(server, current)

                for (item in list) {
                    if (isIgnoredEntry(item.name)) continue

                    if (item.isDirectory) {
                        if (depth < MAX_SCAN_DEPTH) {
                            val dirKey = decodeUriPath(item.href).trimEnd('/').lowercase(Locale.ROOT)
                            if (visited.add(dirKey)) {
                                queue.add(item.href to depth + 1)
                            }
                        }
                    } else {
                        val (title, artist) = inferTitleArtist(item.name)
                        discoveredSongs.add(
                            WebDavSongCache(
                                serverId = server.id,
                                href = item.href,
                                title = title,
                                artist = artist,
                                album = "WebDAV 专辑",
                                fileSize = item.contentLength,
                                lastModified = item.lastModified,
                            ),
                        )
                    }
                }
                onProgress?.invoke("已发现 ${discoveredSongs.size} 首音频...")
            }

            discoveredSongs
        }

    private suspend inline fun <T> Call.executeWithCancellation(block: (Response) -> T): T {
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { cancel() }
        return try {
            execute().use(block)
        } finally {
            handle?.dispose()
        }
    }

    /**
     * 读取远程音频文件头部 Range 字节（默认前 256KB）用于提取内嵌元数据
     */
    suspend fun fetchRangeBytes(
        server: WebDavServer,
        relativeHref: String,
        start: Long = 0L,
        end: Long = 262143L,
    ): ByteArray? =
        withContext(Dispatchers.IO) {
            try {
                val (resolvedUrl, authHeader) = resolvePlaybackUrl(server, relativeHref)
                val client = getClient(server)

                val requestBuilder =
                    Request
                        .Builder()
                        .url(resolvedUrl)
                        .header("Range", "bytes=$start-$end")
                        .header("User-Agent", "MelodistTV/1.0 WebDAV Client")

                if (!authHeader.isNullOrBlank()) {
                    requestBuilder.header("Authorization", authHeader)
                }

                val maxBytes = (end - start + 1L).coerceIn(1L, MAX_RANGE_FETCH_BYTES).toInt()
                val call = client.newCall(requestBuilder.build())
                call.executeWithCancellation { resp ->
                    if (!resp.isSuccessful && resp.code != 206) {
                        return@executeWithCancellation null
                    }
                    if (resp.code == 200 && start > 0L) {
                        call.cancel()
                        return@executeWithCancellation null
                    }
                    val stream = resp.body.byteStream()
                    val buffer = ByteArray(minOf(maxBytes, 64 * 1024))
                    val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 256 * 1024))
                    var remaining = maxBytes
                    while (remaining > 0) {
                        val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        remaining -= read
                    }
                    if (resp.code == 200 && remaining == 0) {
                        call.cancel()
                    }
                    out.toByteArray()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
        }

    /**
     * 探测并获取同目录下同名 .lrc 歌词文件
     */
    suspend fun fetchRemoteLrc(
        server: WebDavServer,
        audioHref: String,
    ): String? =
        withContext(Dispatchers.IO) {
            try {
                val lrcHref = audioHref.substringBeforeLast('.') + ".lrc"
                val client = getClient(server)
                val uri = buildFullUri(server, lrcHref)

                val requestBuilder =
                    Request
                        .Builder()
                        .url(uri.toURL())
                        .header("User-Agent", "MelodistTV/1.0 WebDAV Client")

                if (server.username.isNotBlank() || server.password.isNotBlank()) {
                    requestBuilder.header("Authorization", Credentials.basic(server.username, server.password))
                }

                client.newCall(requestBuilder.build()).executeWithCancellation { resp ->
                    if (resp.isSuccessful && resp.code == 200) {
                        resp.body.string().takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
        }

    /**
     * 嗅探目录中常见的封面图片文件（cover.jpg, folder.jpg 等）
     */
    suspend fun fetchRemoteCover(
        server: WebDavServer,
        folderHref: String,
    ): ByteArray? =
        withContext(Dispatchers.IO) {
            val candidates = listOf("cover.jpg", "cover.png", "folder.jpg", "front.jpg", "Cover.jpg", "Folder.jpg")
            val cleanFolder = if (folderHref.endsWith('/')) folderHref else "$folderHref/"
            val client = getClient(server)

            for (candidate in candidates) {
                try {
                    val coverHref = cleanFolder + candidate
                    val uri = buildFullUri(server, coverHref)
                    val requestBuilder =
                        Request
                            .Builder()
                            .url(uri.toURL())
                            .header("User-Agent", "MelodistTV/1.0 WebDAV Client")

                    if (server.username.isNotBlank() || server.password.isNotBlank()) {
                        requestBuilder.header("Authorization", Credentials.basic(server.username, server.password))
                    }

                    val candidateBytes =
                        client.newCall(requestBuilder.build()).executeWithCancellation { resp ->
                            if (resp.isSuccessful && resp.code == 200) {
                                val bytes = resp.body.bytes()
                                if (bytes.size > 1024) {
                                    bytes
                                } else {
                                    null
                                }
                            } else {
                                null
                            }
                        }
                    if (candidateBytes != null) {
                        return@withContext candidateBytes
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ApiLogger.w("WebDavService", "Failed to probe candidate image", e)
                }
            }
            null
        }

    /**
     * 解析音频播放直链。
     * 若 WebDAV 服务重定向至第三方对象存储，提取重定向目标 URL 并移除 Authorization 头。
     */
    suspend fun resolvePlaybackUrl(
        server: WebDavServer,
        relativeHref: String,
    ): Pair<String, String?> =
        withContext(Dispatchers.IO) {
            val originalUri = buildFullUri(server, relativeHref).toString()
            val authHeader =
                if (server.username.isNotBlank() || server.password.isNotBlank()) {
                    Credentials.basic(server.username, server.password)
                } else {
                    null
                }

            try {
                val baseClient = getClient(server)
                val noRedirectClient =
                    baseClient
                        .newBuilder()
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .build()

                val reqBuilder =
                    Request
                        .Builder()
                        .url(originalUri)
                        .head()
                        .header("User-Agent", "MelodistTV/1.0 WebDAV Client")

                if (!authHeader.isNullOrBlank()) {
                    reqBuilder.header("Authorization", authHeader)
                }

                noRedirectClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val location = resp.header("Location")
                        if (!location.isNullOrBlank()) {
                            val absoluteLocation =
                                try {
                                    val locUri = URI(location)
                                    if (locUri.isAbsolute) location else URI(originalUri).resolve(location).toString()
                                } catch (_: Exception) {
                                    location
                                }
                            val redirectedAuth = if (isSameOrigin(originalUri, absoluteLocation)) authHeader else null
                            return@withContext Pair(absoluteLocation, redirectedAuth)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("WebDavService", "Failed to resolve redirect location: $originalUri", e)
            }

            Pair(originalUri, authHeader)
        }
}
