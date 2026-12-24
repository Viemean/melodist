package org.melodist.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.Song
import org.melodist.model.WebDavServer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class CoreDataRegressionTest {
    @Test
    fun `JsonCacheFileHelper writeTextAtomically recreates missing parent dir and survives concurrent writes`() {
        val root = File(System.getProperty("java.io.tmpdir"), "melodist_atomic_${System.currentTimeMillis()}")
        val nestedFile = File(root, "playlist_cache/100_200.json")
        try {
            val executor = Executors.newFixedThreadPool(4)
            val latch = CountDownLatch(16)
            for (i in 0 until 16) {
                executor.submit {
                    try {
                        JsonCacheFileHelper.writeTextAtomically(nestedFile, """{"index":$i}""", "Test")
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
            executor.shutdown()

            assertTrue(nestedFile.exists())
            val text = nestedFile.readText()
            assertTrue(text.startsWith("""{"index":""") && text.endsWith("}"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `WebDavManager extractSafeExtension ignores directory dots and query params`() {
        assertEquals("flac", WebDavManager.extractSafeExtension("/music/v1.0/track", "flac"))
        assertEquals("mp3", WebDavManager.extractSafeExtension("/music/song.MP3?token=abc#frag", "flac"))
        assertEquals("m4a", WebDavManager.extractSafeExtension("/a.b/c.m4a", "flac"))
        assertEquals("flac", WebDavManager.extractSafeExtension("/music/bad.ext_too_long_name", "flac"))
    }

    @Test
    fun `WebDavManager resolveServerForSong prefers server encoded in songMid over active server`() {
        val serverA = WebDavServer(id = "srvA", name = "Server A", url = "https://a.example.com")
        val serverB = WebDavServer(id = "srvB", name = "Server B", url = "https://b.example.com")
        WebDavManager.saveServer(serverA)
        WebDavManager.saveServer(serverB)
        WebDavManager.setActiveServer("srvB")
        try {
            val songFromA = Song(songMid = "webdav_srvA_12345", name = "Track A", mediaMid = "/a.flac")
            val resolved = WebDavManager.resolveServerForSong(songFromA)
            assertEquals("srvA", resolved?.id)
        } finally {
            WebDavManager.removeServer("srvA")
            WebDavManager.removeServer("srvB")
        }
    }

    @Test
    fun `UserMusicPreferenceManager clear resets cached preference`() {
        UserMusicPreferenceManager.clear()
        assertNull(UserMusicPreferenceManager.preferenceFlow.value)
    }

    @Test
    fun `LocalSongCache toSongFast maps cover paths without disk stat calls`() {
        val cache =
            LocalSongCache(
                id = "abc123",
                path = "/nonexistent/dir/song.flac",
                title = "Fast Song",
                artist = "Artist",
                album = "Album",
                durationSeconds = 210,
                coverPath = "/cache/local_covers/cover_abc123.webp",
                rawCoverPath = "/cache/local_covers/cover_raw_abc123.jpg",
            )
        val song = cache.toSongFast()
        assertEquals("local_abc123", song.songMid)
        assertEquals("file:///cache/local_covers/cover_abc123.webp", song.coverUrl)
        assertEquals("file:///cache/local_covers/cover_raw_abc123.jpg", song.rawCoverUrl)
    }
}
