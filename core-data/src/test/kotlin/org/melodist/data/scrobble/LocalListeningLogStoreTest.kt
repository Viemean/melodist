package org.melodist.data.scrobble

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.melodist.model.ScrobbleClientInfo
import org.melodist.model.ScrobbleSourceType
import org.melodist.model.ScrobbleTrackEvent
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

class LocalListeningLogStoreTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `append writes per-year jsonl files and exportAllTo streams chronologically`() {
        val zone = ZoneId.of("GMT+8")
        val store = LocalListeningLogStore(tempDir, zoneId = zone)

        val ts2025 = ZonedDateTime.of(2025, 12, 31, 23, 0, 0, 0, zone).toEpochSecond()
        val ts2026 = ZonedDateTime.of(2026, 1, 2, 10, 0, 0, 0, zone).toEpochSecond()

        val e1 =
            ScrobbleTrackEvent(
                listenedAtEpochSec = ts2025,
                trackName = "Song 2025",
                artistName = "Artist A",
                sourceType = ScrobbleSourceType.QQ_MUSIC,
                client = ScrobbleClientInfo(submissionClient = "Melodist Mobile"),
            )
        val e2 =
            ScrobbleTrackEvent(
                listenedAtEpochSec = ts2026,
                trackName = "Song 2026",
                artistName = "Artist B",
                sourceType = ScrobbleSourceType.WEBDAV,
                client = ScrobbleClientInfo(submissionClient = "Melodist TV"),
            )

        assertTrue(store.append(e1))
        assertTrue(store.append(e2))
        assertTrue(File(tempDir, "listening_history_2025.jsonl").exists())
        assertTrue(File(tempDir, "listening_history_2026.jsonl").exists())
        assertEquals(2, store.countTotalEntries())
        assertEquals("20251231", store.getEarliestRecordDateKey())

        val out = ByteArrayOutputStream()
        val exported = store.exportAllTo(out)
        assertEquals(2, exported)
        val lines = out.toString(Charsets.UTF_8).trim().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("Song 2025"))
        assertTrue(lines[0].contains("\"sourceType\":\"QQ_MUSIC\""))
        assertTrue(lines[0].contains("\"completed\":false"))
        assertTrue(lines[0].contains("\"mediaPlayer\":\"Melodist\""))
        assertTrue(lines[0].contains("\"submissionClient\":\"Melodist Mobile\""))
        assertTrue(lines[1].contains("Song 2026"))

        store.clearAll()
        assertEquals(0, store.countTotalEntries())
    }
}
