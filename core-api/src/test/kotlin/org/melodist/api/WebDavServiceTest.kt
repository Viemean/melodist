package org.melodist.api

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.melodist.model.WebDavServer
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import kotlin.concurrent.thread

class WebDavServiceTest {
    @Test
    fun testBuildFullUriStandard() {
        val server = WebDavServer(url = "http://192.168.1.100:5005/dav", rootPath = "/dav")
        val uri = WebDavService.buildFullUri(server, "/dav/Music/test.flac")
        assertEquals("http://192.168.1.100:5005/dav/Music/test.flac", uri.toString())
    }

    @Test
    fun testBuildFullUriRelative() {
        val server = WebDavServer(url = "http://192.168.1.100:5005/dav/", rootPath = "/dav")
        val uri = WebDavService.buildFullUri(server, "Music/test.flac")
        assertEquals("http://192.168.1.100:5005/dav/Music/test.flac", uri.toString())
    }

    @Test
    fun testInferTitleArtistHyphen() {
        val (title, artist) = WebDavService.inferTitleArtist("周杰伦 - 晴天.flac")
        assertEquals("晴天", title)
        assertEquals("周杰伦", artist)
    }

    @Test
    fun testInferTitleArtistNumbered() {
        val (title, artist) = WebDavService.inferTitleArtist("01. 七里香.mp3")
        assertEquals("七里香", title)
        assertEquals("WebDAV 音频", artist)
    }

    @Test
    fun testBuildFullUriPreservesPlusSignAndSpace() {
        val server = WebDavServer(url = "http://192.168.1.100:5005/dav", rootPath = "/dav")
        val uri = WebDavService.buildFullUri(server, "/dav/Music/A+B Track.flac")
        assertEquals("http://192.168.1.100:5005/dav/Music/A%2BB%20Track.flac", uri.toString())
        assertEquals("/dav/Music/A+B Track.flac", WebDavService.decodeUriPath(uri.rawPath))
    }

    @Test
    fun testConfigureSecureDocumentBuilderFactoryToleratesUnsupportedXInclude() {
        val stubFactory =
            object : DocumentBuilderFactory() {
                override fun newDocumentBuilder(): DocumentBuilder = throw UnsupportedOperationException()

                override fun setAttribute(
                    name: String?,
                    value: Any?,
                ) = Unit

                override fun getAttribute(name: String?): Any? = null

                override fun setFeature(
                    name: String?,
                    value: Boolean,
                ): Unit = throw ParserConfigurationException("unsupported")

                override fun getFeature(name: String?): Boolean = false
            }

        val configured = WebDavService.configureSecureDocumentBuilderFactory(stubFactory)
        assertTrue(configured.isNamespaceAware)
        assertFalse(configured.isExpandEntityReferences)
    }

    @Test
    fun testFetchRangeBytesCapsResponseWhenServerIgnoresRangeWithHttp200() =
        runBlocking {
            val bodySize = 4 * 1024 * 1024
            ServerSocket(0).use { ss ->
                val port = ss.localPort
                val serverThread =
                    thread(isDaemon = true) {
                        try {
                            repeat(2) {
                                ss.accept().use { sock ->
                                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                                    val reqLine = reader.readLine().orEmpty()
                                    var line = reader.readLine()
                                    while (!line.isNullOrEmpty()) {
                                        line = reader.readLine()
                                    }
                                    val out = sock.getOutputStream()
                                    out.write(
                                        (
                                            "HTTP/1.1 200 OK\r\n" +
                                                "Content-Type: audio/flac\r\n" +
                                                "Content-Length: $bodySize\r\n" +
                                                "Connection: close\r\n\r\n"
                                        ).toByteArray(),
                                    )
                                    if (!reqLine.startsWith("HEAD ")) {
                                        val chunk = ByteArray(64 * 1024) { 0x41 }
                                        var sent = 0
                                        while (sent < bodySize) {
                                            out.write(chunk)
                                            sent += chunk.size
                                        }
                                    }
                                    out.flush()
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }

                val service = WebDavService()
                val server =
                    WebDavServer(
                        id = "test_no_range",
                        url = "http://127.0.0.1:$port/dav",
                        rootPath = "/dav",
                    )
                val bytes = service.fetchRangeBytes(server, "/dav/big.flac", start = 0L, end = 262143L)
                serverThread.join(3000)

                assertNotNull(bytes)
                assertTrue(
                    bytes!!.size <= 262144,
                    "Expected capped range bytes <= 262144, but read ${bytes.size} bytes (OOM risk)",
                )
            }
        }

    @Test
    fun testResolvePlaybackUrlPreservesAuthOnSameOriginRedirect() =
        runBlocking {
            ServerSocket(0).use { ss ->
                val port = ss.localPort
                val serverThread =
                    thread(isDaemon = true) {
                        try {
                            ss.accept().use { sock ->
                                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                                var line = reader.readLine()
                                while (!line.isNullOrEmpty()) {
                                    line = reader.readLine()
                                }
                                val out = sock.getOutputStream()
                                out.write(
                                    (
                                        "HTTP/1.1 302 Found\r\n" +
                                            "Location: http://127.0.0.1:$port/dav/real.flac\r\n" +
                                            "Content-Length: 0\r\n" +
                                            "Connection: close\r\n\r\n"
                                    ).toByteArray(),
                                )
                                out.flush()
                            }
                        } catch (_: Exception) {
                        }
                    }

                val service = WebDavService()
                val server =
                    WebDavServer(
                        id = "test_same_origin_redir",
                        url = "http://127.0.0.1:$port/dav",
                        username = "alice",
                        password = "secret",
                        rootPath = "/dav",
                    )
                val (resolvedUrl, authHeader) = service.resolvePlaybackUrl(server, "/dav/alias.flac")
                serverThread.join(3000)

                assertEquals("http://127.0.0.1:$port/dav/real.flac", resolvedUrl)
                assertNotNull(authHeader, "Same-origin redirect should preserve Basic Authorization header")
                assertTrue(authHeader!!.startsWith("Basic "))
            }
        }
}
