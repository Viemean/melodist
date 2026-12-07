package org.melodist.api

import org.melodist.model.AudioQualityTier

object QualityTierFilter {
    val EAC3_JOC_DOLBY_PREFIXES: List<String> = listOf("D007", "D003", "D006", "D002", "D005", "D001")
    val AC4_ONLY_DOLBY_PREFIXES: List<String> = listOf("D101", "D009", "D008", "D004")
    val AC4_FIRST_DOLBY_PREFIXES: List<String> = AC4_ONLY_DOLBY_PREFIXES + EAC3_JOC_DOLBY_PREFIXES

    @Volatile
    var isTierSupported: (AudioQualityTier) -> Boolean = { true }

    @Volatile
    var dolbyPrefixOrder: () -> List<String> = { EAC3_JOC_DOLBY_PREFIXES }
}
