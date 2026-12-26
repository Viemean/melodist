package org.melodist.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScrobbleModelsTest {
    @Test
    fun `isQualifiedScrobble enforces 30s min track length and 50pct or 4min threshold`() {
        // Track shorter than 30s is never qualified
        assertFalse(ScrobbleTrackEvent.isQualifiedScrobble(durationMs = 25_000L, playedMs = 25_000L))
        // Normal 3m track requires >= 90s
        assertFalse(ScrobbleTrackEvent.isQualifiedScrobble(durationMs = 180_000L, playedMs = 89_000L))
        assertTrue(ScrobbleTrackEvent.isQualifiedScrobble(durationMs = 180_000L, playedMs = 90_000L))
        // Long 10m track caps threshold at 4m (240s)
        assertFalse(ScrobbleTrackEvent.isQualifiedScrobble(durationMs = 600_000L, playedMs = 239_000L))
        assertTrue(ScrobbleTrackEvent.isQualifiedScrobble(durationMs = 600_000L, playedMs = 240_000L))
        // Unknown duration requires >= 30s
        assertFalse(ScrobbleTrackEvent.isQualifiedScrobble(durationMs = 0L, playedMs = 29_000L))
        assertTrue(ScrobbleTrackEvent.isQualifiedScrobble(durationMs = 0L, playedMs = 30_000L))
    }

    @Test
    fun `fromSong strips sensitive fields and classifies QQ Music, Local, and WebDAV sources`() {
        val client = ScrobbleClientInfo(mediaPlayer = "Melodist", submissionClient = "Melodist Mobile")

        val qqSong =
            Song(
                songId = 123456L,
                songMid = "0043HPZc1wApIn",
                name = "  シリウスの心臓  ",
                singer = "ヰ世界情緒",
                singerList = listOf(Artist(id = 10925120L, name = "ヰ世界情緒")),
                album = " 創生 ",
                durationSeconds = 240,
                currentTier = AudioQualityTier.SQ,
            )
        val qqEvent =
            ScrobbleTrackEvent.fromSong(
                song = qqSong,
                playedMs = 220_000L,
                listenedAtEpochSec = 1798300000L,
                client = client,
            )
        assertNotNull(qqEvent)
        assertEquals("シリウスの心臓", qqEvent!!.trackName)
        assertEquals("ヰ世界情緒", qqEvent.artistName)
        assertEquals("創生", qqEvent.releaseName)
        assertEquals(ScrobbleSourceType.QQ_MUSIC, qqEvent.sourceType)
        assertTrue(qqEvent.completed)

        val localSong =
            Song(
                songMid = "local_abc",
                name = "Local Track",
                singer = "Local Artist",
                localFilePath = "/storage/emulated/0/Music/secret.flac",
                durationSeconds = 200,
            )
        val localEvent =
            ScrobbleTrackEvent.fromSong(
                song = localSong,
                playedMs = 110_000L,
                listenedAtEpochSec = 1798300100L,
                client = client,
            )
        assertNotNull(localEvent)
        assertEquals(ScrobbleSourceType.LOCAL, localEvent!!.sourceType)
        assertFalse(localEvent.completed)

        val webDavSong =
            Song(
                songMid = "webdav_xyz",
                name = "NAS Track",
                singer = "NAS Artist",
                durationSeconds = 180,
            )
        val webDavEvent =
            ScrobbleTrackEvent.fromSong(
                song = webDavSong,
                playedMs = 180_000L,
                listenedAtEpochSec = 1798300200L,
                client = client,
            )
        assertNotNull(webDavEvent)
        assertEquals(ScrobbleSourceType.WEBDAV, webDavEvent!!.sourceType)
    }

    @Test
    fun `sanitizeTrackName strips QQ Music translation and media brackets while preserving versions`() {
        assertEquals(
            "ひとえに壊れて",
            ScrobbleTrackEvent.sanitizeTrackName("ひとえに壊れて (单纯崩坏)", ScrobbleSourceType.QQ_MUSIC),
        )
        assertEquals(
            "KAKUMEI",
            ScrobbleTrackEvent.sanitizeTrackName("KAKUMEI（革命）", ScrobbleSourceType.QQ_MUSIC),
        )
        assertEquals(
            "紅蓮華",
            ScrobbleTrackEvent.sanitizeTrackName("紅蓮華 (《鬼灭之刃》TV动画片头曲)", ScrobbleSourceType.QQ_MUSIC),
        )
        assertEquals(
            "恋愛サーキュレーション",
            ScrobbleTrackEvent.sanitizeTrackName(
                "恋愛サーキュレーション (恋爱循环) (《化物语》TV动画片头曲)",
                ScrobbleSourceType.QQ_MUSIC,
            ),
        )
        assertEquals(
            "夜に駆ける (Piano Ver.)",
            ScrobbleTrackEvent.sanitizeTrackName("夜に駆ける (Piano Ver.)", ScrobbleSourceType.QQ_MUSIC),
        )
        assertEquals(
            "ひとえに壊れて (Live)",
            ScrobbleTrackEvent.sanitizeTrackName("ひとえに壊れて (Live)", ScrobbleSourceType.QQ_MUSIC),
        )
        assertEquals(
            "ひとえに壊れて (中文版)",
            ScrobbleTrackEvent.sanitizeTrackName("ひとえに壊れて (中文版)", ScrobbleSourceType.QQ_MUSIC),
        )
        assertEquals(
            "晴天 (现场版)",
            ScrobbleTrackEvent.sanitizeTrackName("晴天 (现场版)", ScrobbleSourceType.QQ_MUSIC),
        )
        assertEquals(
            "ひとえに壊れて (单纯崩坏)",
            ScrobbleTrackEvent.sanitizeTrackName("ひとえに壊れて (单纯崩坏)", ScrobbleSourceType.LOCAL),
        )
    }
}
