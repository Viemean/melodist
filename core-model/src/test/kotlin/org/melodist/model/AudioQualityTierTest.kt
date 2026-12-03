package org.melodist.model

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class AudioQualityTierTest {
    @ParameterizedTest
    @CsvSource(
        "Master, HiRes, true",
        "Master, SQ, true",
        "Master, HQ, true",
        "Master, Standard, true",
        "HiRes, SQ, true",
        "HiRes, HQ, true",
        "HiRes, Standard, true",
        "SQ, HQ, true",
        "SQ, Standard, true",
        "HQ, Standard, true",
    )
    fun `stereo track higher quality should prune lower quality`(
        current: AudioQualityTier,
        other: AudioQualityTier,
        expected: Boolean,
    ) {
        assertEquals(expected, AudioQualityTier.shouldPrune(current, other))
    }

    @ParameterizedTest
    @CsvSource(
        "Standard, Standard, false",
        "Standard, HQ, false",
        "Standard, SQ, false",
        "Standard, HiRes, false",
        "Standard, Master, false",
        "HQ, HQ, false",
        "HQ, SQ, false",
        "SQ, SQ, false",
        "SQ, HiRes, false",
        "HiRes, HiRes, false",
        "HiRes, Master, false",
        "Master, Master, false",
    )
    fun `stereo track lower or equal quality should not prune`(
        current: AudioQualityTier,
        other: AudioQualityTier,
        expected: Boolean,
    ) {
        assertEquals(expected, AudioQualityTier.shouldPrune(current, other))
    }

    @ParameterizedTest
    @CsvSource(
        "Atmos, Premium, true",
        "Dolby, Premium, true",
    )
    fun `spatial track higher quality should prune lower quality`(
        current: AudioQualityTier,
        other: AudioQualityTier,
        expected: Boolean,
    ) {
        assertEquals(expected, AudioQualityTier.shouldPrune(current, other))
    }

    @ParameterizedTest
    @CsvSource(
        "Premium, Premium, false",
        "Premium, Atmos, false",
        "Premium, Dolby, false",
        "Atmos, Atmos, false",
        "Atmos, Dolby, false",
        "Dolby, Dolby, false",
    )
    fun `spatial track lower or equal quality should not prune`(
        current: AudioQualityTier,
        other: AudioQualityTier,
        expected: Boolean,
    ) {
        assertEquals(expected, AudioQualityTier.shouldPrune(current, other))
    }

    @ParameterizedTest
    @CsvSource(
        "Master, Atmos, false",
        "Master, Dolby, false",
        "HiRes, Premium, false",
        "SQ, Atmos, false",
        "Atmos, Master, false",
        "Atmos, HiRes, false",
        "Dolby, SQ, false",
        "Premium, Standard, false",
    )
    fun `cross track should never prune`(
        current: AudioQualityTier,
        other: AudioQualityTier,
        expected: Boolean,
    ) {
        assertEquals(expected, AudioQualityTier.shouldPrune(current, other))
    }

    @Test
    fun `fromTierName successfully maps legacy and alias names`() {
        assertEquals(AudioQualityTier.Atmos, AudioQualityTier.fromTierName("Atmos71"))
        assertEquals(AudioQualityTier.Atmos, AudioQualityTier.fromTierName("Atmos51"))
        assertEquals(AudioQualityTier.Atmos, AudioQualityTier.fromTierName("5.1"))
        assertEquals(AudioQualityTier.Atmos, AudioQualityTier.fromTierName("7.1"))
        assertEquals(AudioQualityTier.Atmos, AudioQualityTier.fromTierName("atmos"))
        assertEquals(AudioQualityTier.Dolby, AudioQualityTier.fromTierName("dolby"))
        assertEquals(AudioQualityTier.HiRes, AudioQualityTier.fromTierName("hi-res"))
        assertEquals(AudioQualityTier.HiRes, AudioQualityTier.fromTierName("hires"))
        assertEquals(AudioQualityTier.Master, AudioQualityTier.fromTierName("master"))
        assertEquals(AudioQualityTier.Premium, AudioQualityTier.fromTierName("premium"))
        assertEquals(AudioQualityTier.SQ, AudioQualityTier.fromTierName("sq"))
        assertEquals(AudioQualityTier.HQ, AudioQualityTier.fromTierName("hq"))
        assertEquals(AudioQualityTier.Standard, AudioQualityTier.fromTierName("standard"))
        assertNull(AudioQualityTier.fromTierName(null))
        assertNull(AudioQualityTier.fromTierName(""))
        assertNull(AudioQualityTier.fromTierName("unknown_tier"))
    }

    @Test
    fun `isSpatialEncoded matches only multichannel and spatial coding tiers`() {
        assertTrue(AudioQualityTier.Dolby.isSpatialEncoded)
        assertTrue(AudioQualityTier.DtsX.isSpatialEncoded)
        assertTrue(AudioQualityTier.Atmos.isSpatialEncoded)
        assertFalse(AudioQualityTier.Premium.isSpatialEncoded)
        assertFalse(AudioQualityTier.Master.isSpatialEncoded)
        assertFalse(AudioQualityTier.HiRes.isSpatialEncoded)
        assertFalse(AudioQualityTier.SQ.isSpatialEncoded)
        assertFalse(AudioQualityTier.HQ.isSpatialEncoded)
        assertFalse(AudioQualityTier.Standard.isSpatialEncoded)
    }
}
