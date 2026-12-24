package org.melodist.mobile.connect

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path

class LocalAudioStreamServerSecurityTest {
    @Test
    fun `session token validation rejects missing or wrong tokens`() {
        val server = LocalAudioStreamServer(port = 0)
        assertFalse(server.isValidToken(null))
        assertFalse(server.isValidToken(""))
        assertFalse(server.isValidToken("wrong-token"))
        assertTrue(server.isValidToken(server.sessionToken))
    }

    @Test
    fun `local audio and cover allowlists reject unregistered or non-media files`(
        @TempDir tempDir: Path,
    ) {
        val server = LocalAudioStreamServer(port = 0)
        val audioFile = File(tempDir.toFile(), "track.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val coverFile = File(tempDir.toFile(), "cover.webp").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val secretFile = File(tempDir.toFile(), "cookies.db").apply { writeText("secret") }

        assertNull(server.isAuthorizedAudioFile(audioFile.absolutePath))
        assertNull(server.isAuthorizedCoverFile(coverFile.absolutePath))

        server.registerAllowedAudioPath(audioFile.absolutePath)
        server.registerAllowedCoverPath(coverFile.absolutePath)
        server.registerAllowedAudioPath(secretFile.absolutePath)

        assertNotNull(server.isAuthorizedAudioFile(audioFile.absolutePath))
        assertNotNull(server.isAuthorizedCoverFile(coverFile.absolutePath))
        assertNull(server.isAuthorizedAudioFile(secretFile.absolutePath))
        assertNull(server.isAuthorizedCoverFile(audioFile.absolutePath))
    }

    @Test
    fun `proxy url validation blocks loopback private link-local and allows fakeip vpn`() {
        val server = LocalAudioStreamServer(port = 0)
        assertFalse(server.isProxyUrlAllowed("http://127.0.0.1:8090/mcp"))
        assertFalse(server.isProxyUrlAllowed("http://127.0.0.2:8090/mcp"))
        assertFalse(server.isProxyUrlAllowed("http://[::1]:8090/mcp"))
        assertFalse(server.isProxyUrlAllowed("http://192.168.1.1/admin"))
        assertFalse(server.isProxyUrlAllowed("http://10.0.0.1/internal"))
        assertFalse(server.isProxyUrlAllowed("http://169.254.169.254/latest/meta-data/"))
        assertFalse(server.isProxyUrlAllowed("file:///etc/passwd"))
        assertTrue(server.isProxyUrlAllowed("https://1.1.1.1/audio.mp3"))
        assertTrue(server.isProxyUrlAllowed("https://198.18.0.12/audio.mp3"))
        assertTrue(server.isProxyUrlAllowed("http://198.19.255.10:8080/stream.flac"))
    }

    @Test
    fun `webdav redirect validation allows lan and public targets and strips cross-host auth`() {
        val server = LocalAudioStreamServer(port = 0)
        assertTrue(server.isWebDavRedirectAllowed("http://192.168.1.20:5244/d/music.flac"))
        assertTrue(server.isWebDavRedirectAllowed("https://1.1.1.1/signed/music.flac"))
        assertFalse(server.isWebDavRedirectAllowed("http://127.0.0.1:8090/mcp"))
        assertFalse(server.isWebDavRedirectAllowed("http://169.254.169.254/latest/meta-data/"))

        assertTrue(
            server.shouldForwardWebDavAuth(
                "http://192.168.1.20:5244/dav/a.flac",
                "http://192.168.1.20:5244/dav/b.flac",
            ),
        )
        assertFalse(
            server.shouldForwardWebDavAuth(
                "http://192.168.1.20:5244/dav/a.flac",
                "https://cdn.example.com/signed/a.flac",
            ),
        )
        assertFalse(
            server.shouldForwardWebDavAuth(
                "https://nas.example.com/dav/a.flac",
                "http://nas.example.com/dav/a.flac",
            ),
        )
    }

    @Test
    fun `zero byte file returns 200 for full get and 416 for range request`(
        @TempDir tempDir: Path,
    ) {
        val server = LocalAudioStreamServer(port = 0)
        val emptyFile = File(tempDir.toFile(), "empty.mp3").apply { createNewFile() }

        val fullOut = ByteArrayOutputStream()
        server.serveFileWithRange(emptyFile, rangeHeader = null, output = fullOut, isHead = false)
        val fullResp = fullOut.toString(Charsets.UTF_8.name())
        assertTrue(fullResp.startsWith("HTTP/1.1 200 OK"))
        assertTrue(fullResp.contains("Content-Length: 0"))

        val rangeOut = ByteArrayOutputStream()
        server.serveFileWithRange(emptyFile, rangeHeader = "bytes=0-10", output = rangeOut, isHead = false)
        val rangeResp = rangeOut.toString(Charsets.UTF_8.name())
        assertTrue(rangeResp.startsWith("HTTP/1.1 416 Range Not Satisfiable"))
    }
}
