package org.melodist.data.diag

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class DiagnosticLogFrameworkTest {
    @BeforeEach
    fun setUp() {
        DiagnosticLogHub.clear()
        DiagnosticLogHub.configureAppMetadata(emptyMap())
    }

    @Test
    fun `ring buffer enforces event and stall capacity limits`() {
        repeat(DiagnosticLogHub.MAX_EVENTS + 45) { i ->
            DiagnosticLogHub.record(
                category = "PLAYBACK",
                event = "EVT_$i",
                detail = "idx=$i",
                timestampMs = 1_700_000_000_000L + i,
                elapsedMs = i.toLong(),
            )
        }
        val events = DiagnosticLogHub.snapshotEvents()
        assertEquals(DiagnosticLogHub.MAX_EVENTS, events.size)
        assertEquals("EVT_45", events.first().event)
        assertEquals("EVT_${DiagnosticLogHub.MAX_EVENTS + 44}", events.last().event)

        repeat(DiagnosticLogHub.MAX_STALLS + 7) { i ->
            DiagnosticLogHub.recordStall(
                stallDurationMs = 300L + i,
                stackFrames = listOf("org.melodist.Test.frame$i(Test.kt:$i)"),
                timestampMs = 1_700_000_000_000L + i,
            )
        }
        val stalls = DiagnosticLogHub.snapshotStalls()
        assertEquals(DiagnosticLogHub.MAX_STALLS, stalls.size)
        assertEquals(307L, stalls.first().stallDurationMs)
        assertEquals(300L + DiagnosticLogHub.MAX_STALLS + 6, stalls.last().stallDurationMs)
    }

    @Test
    fun `track ref only keeps songMid for online and extension for local or webdav`() {
        assertEquals("001IGe9H11UXeG", DiagnosticSanitizer.summarizeTrackRef("001IGe9H11UXeG"))
        assertEquals(
            "local:.flac",
            DiagnosticSanitizer.summarizeTrackRef(
                songMid = "local_12345",
                isLocal = true,
                localFilePath = "/storage/emulated/0/Music/SecretSong.FLAC",
            ),
        )
        assertEquals(
            "webdav:.mp3",
            DiagnosticSanitizer.summarizeTrackRef(
                songMid = "webdav_999",
                isWebDav = true,
                localFilePath = "/private/album/track.mp3?token=abc",
            ),
        )
        assertEquals("none", DiagnosticSanitizer.summarizeTrackRef(null))
    }

    @Test
    fun `sanitizer strips query credentials headers and local paths`() {
        val raw =
            "url=https://stream.qqmusic.qq.com/M500.mp3?vkey=SECRET123&uin=10086&guid=999; " +
                "Cookie: qm_keyst=SUPERSECRET; Authorization: Bearer eyJhbGciOiJIUzI1NiJ9; " +
                "standalone=Bearer token_xyz_123; " +
                "file:///data/user/0/org.melodist.mobile/cache/cover.jpg; " +
                "/storage/emulated/0/Download/private.flac"
        val cleaned = DiagnosticSanitizer.sanitize(raw)

        assertFalse(cleaned.contains("SECRET123"))
        assertFalse(cleaned.contains("10086"))
        assertFalse(cleaned.contains("SUPERSECRET"))
        assertFalse(cleaned.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(cleaned.contains("token_xyz_123"))
        assertFalse(cleaned.contains("private.flac"))
        assertFalse(cleaned.contains("cover.jpg"))
        assertTrue(cleaned.contains("https://stream.qqmusic.qq.com/M500.mp3?<redacted>"))
        assertTrue(cleaned.contains("Authorization=<redacted>"))
        assertTrue(cleaned.contains("Bearer <redacted>"))
    }

    @Test
    fun `buildFileName includes app name version and timestamp`() {
        val fileName =
            DiagnosticReportExporter.buildFileName(
                appName = "Melodist",
                versionName = "2.0.8",
                nowMs = 1_767_104_172_000L,
            )
        assertTrue(fileName.startsWith("Melodist-v2.0.8-"))
        assertTrue(fileName.endsWith(".txt"))
        assertFalse(fileName.contains(" "))
    }

    @Test
    fun `formatReport renders all sections and redacts sensitive fields`() {
        DiagnosticLogHub.configureAppMetadata(
            mapOf(
                "appName" to "Melodist Mobile",
                "versionName" to "2.0.8",
            ),
        )
        DiagnosticLogHub.registerSnapshotProvider("PlaybackSnapshot") {
            mapOf(
                "track" to "001IGe9H11UXeG",
                "currentTier" to "SQ",
            )
        }
        DiagnosticLogHub.recordStall(
            stallDurationMs = 640L,
            stackFrames = listOf("org.melodist.playback.PlaybackManager.playSong(PlaybackManager.kt:1250)"),
            timestampMs = 1_767_104_172_000L,
        )
        DiagnosticLogHub.record(
            category = "AUDIO",
            event = "AUDIO_UNDERRUN",
            detail = "url=https://a.example/x.flac?vkey=TOPSECRET bufMs=120",
            timestampMs = 1_767_104_172_500L,
        )

        val report = DiagnosticReportExporter.formatReport(context = null, nowMs = 1_767_104_173_000L)
        assertTrue(report.contains("[Environment]"))
        assertTrue(report.contains("versionName=2.0.8"))
        assertTrue(report.contains("[PlaybackSnapshot]"))
        assertTrue(report.contains("track=001IGe9H11UXeG"))
        assertTrue(report.contains("[MainThreadStalls] count=1"))
        assertTrue(report.contains("stallMs=640"))
        assertTrue(report.contains("[RecentEvents] count=1"))
        assertTrue(report.contains("AUDIO_UNDERRUN"))
        assertFalse(report.contains("TOPSECRET"))
    }
}
