package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlin.test.Test
import kotlin.test.assertEquals

class ResolutionTest {
    @Suppress("DEPRECATION")
    private fun link(q: Int) = ExtractorLink("s", "n$q", "https://x/$q", "", q, type = ExtractorLinkType.VIDEO)

    @Test
    fun tiers() {
        assertEquals(1080, Resolution.tierOf(link(1080)))
        assertEquals(2160, Resolution.tierOf(link(2160)))
        assertEquals(720, Resolution.tierOf(link(700)))   // nearest standard tier
        assertEquals(Resolution.AUTO, Resolution.tierOf(link(0)))    // HLS "Auto"
        assertEquals(Resolution.AUTO, Resolution.tierOf(link(400)))  // Qualities.Unknown
    }

    @Test
    fun preferredFirstThenLowerThenHigherThenUnknown() {
        val links = listOf(2160, 400, 720, 1080, 480, 0, 1440).map(::link)
        assertEquals(listOf(1080, 720, 480, 1440, 2160, 400, 0), Resolution.sorted(links, 1080).map { it.quality })
    }

    @Test
    fun allMeansBestFirst() {
        val links = listOf(720, 400, 2160, 1080).map(::link)
        assertEquals(listOf(2160, 1080, 720, 400), Resolution.sorted(links, Resolution.ALL).map { it.quality })
    }
}
