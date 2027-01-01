package org.melodist.mobile.connect.dlna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.Song

class DlnaCastManagerTest {
    private fun song(
        mid: String,
        mediaMid: String = "",
        localFilePath: String? = null,
    ) = Song(
        songMid = mid,
        name = mid,
        singer = "artist",
        mediaMid = mediaMid,
        localFilePath = localFilePath,
    )

    @Test
    fun `isUnresolvableDlnaPlaceholder flags bare dlna songs only`() {
        assertTrue(DlnaCastManager.isUnresolvableDlnaPlaceholder(song("dlna_fff2166ef640")))
        assertFalse(DlnaCastManager.isUnresolvableDlnaPlaceholder(song("dlna_fff2166ef640", mediaMid = "http://192.168.1.2/a.mp3")))
        assertFalse(DlnaCastManager.isUnresolvableDlnaPlaceholder(song("dlna_fff2166ef640", localFilePath = "/tmp/a.mp3")))
        assertFalse(DlnaCastManager.isUnresolvableDlnaPlaceholder(song("001abc")))
    }

    @Test
    fun `buildSwitchCandidates skips dlna placeholder and prioritizes preferred song`() {
        val placeholder = song("dlna_fff2166ef640")
        val current = song("song_cur")
        val next = song("song_next")
        val shuffled = song("song_shuffled")
        val playlist = listOf(placeholder, current, next, shuffled)

        val candidates =
            DlnaCastManager.buildSwitchCandidates(
                playlist = playlist,
                currentMid = current.songMid,
                preferredSong = shuffled,
                isNext = true,
            )

        assertEquals(listOf("song_shuffled", "song_next"), candidates.map { it.songMid })
    }

    @Test
    fun `buildSwitchCandidates skips placeholder at index zero when current song missing`() {
        val placeholder = song("dlna_fff2166ef640")
        val s1 = song("song_1")
        val s2 = song("song_2")

        val nextCandidates =
            DlnaCastManager.buildSwitchCandidates(
                playlist = listOf(placeholder, s1, s2),
                currentMid = "other_song",
                preferredSong = null,
                isNext = true,
            )
        val prevCandidates =
            DlnaCastManager.buildSwitchCandidates(
                playlist = listOf(placeholder, s1, s2),
                currentMid = "other_song",
                preferredSong = null,
                isNext = false,
            )

        assertEquals(listOf("song_1", "song_2"), nextCandidates.map { it.songMid })
        assertEquals(listOf("song_2", "song_1"), prevCandidates.map { it.songMid })
    }

    @Test
    fun `buildSwitchCandidates returns empty when queue only holds placeholders`() {
        val candidates =
            DlnaCastManager.buildSwitchCandidates(
                playlist = listOf(song("dlna_1"), song("dlna_2")),
                currentMid = "song_cur",
                preferredSong = song("dlna_1"),
                isNext = true,
            )

        assertTrue(candidates.isEmpty())
    }
}
