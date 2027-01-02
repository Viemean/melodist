package org.melodist.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AudioQualityFormatterTest {
    @Test
    fun `formatDurationPaddedMs formats zero, minutes and hours`() {
        assertEquals("00:00", AudioQualityFormatter.formatDurationPaddedMs(0L))
        assertEquals("00:00", AudioQualityFormatter.formatDurationPaddedMs(-5000L))
        assertEquals("03:09", AudioQualityFormatter.formatDurationPaddedMs(189_000L))
        assertEquals("1:05:02", AudioQualityFormatter.formatDurationPaddedMs(3_902_000L))
    }

    @Test
    fun `formatChineseCount formats plain, ten-thousands and hundred-millions`() {
        assertEquals("0", AudioQualityFormatter.formatChineseCount(-3L))
        assertEquals("9999", AudioQualityFormatter.formatChineseCount(9_999L))
        assertEquals("1.2万", AudioQualityFormatter.formatChineseCount(12_345L))
        assertEquals("2.5亿", AudioQualityFormatter.formatChineseCount(250_000_000L))
    }

    @Test
    fun `formatDateTime returns formatted date`() {
        val text = AudioQualityFormatter.formatDateTime(1_704_067_200_000L, "yyyy-MM-dd")
        assertEquals(10, text.length)
    }
}
