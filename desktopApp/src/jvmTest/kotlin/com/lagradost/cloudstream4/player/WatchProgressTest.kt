package com.lagradost.cloudstream4.player

import com.fasterxml.jackson.module.kotlin.readValue
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchProgressTest {
    private val show = WatchProgress.ShowInfo("CineStream", "https://x/panchayat", "Panchayat", "https://img/p.jpg")
    private fun e(pos: Long, updated: Long, title: String? = null, s: WatchProgress.ShowInfo? = show) =
        WatchProgress.Entry(pos, 2_000_000, updated, title, s)

    @Test
    fun oldFilesWithoutTitlesStillLoad() {
        val old = """{"CineStream|ep1":{"positionMs":60000,"durationMs":2000000,"updated":1}}"""
        val read: Map<String, WatchProgress.Entry> = WatchProgress.mapper.readValue(old)
        assertEquals(60_000, read["CineStream|ep1"]!!.positionMs)
        assertEquals(null, read["CineStream|ep1"]!!.show) // not on the row, but resume still works
    }

    @Test
    fun rowShowsLatestUnfinishedEpisodePerTitle() {
        val other = show.copy(url = "https://x/other", name = "Other")
        val picked = WatchProgress.pickContinue(
            mapOf(
                "ep4" to e(600_000, 10, "S3 E4"),                // older episode of the same show
                "ep5" to e(300_000, 20, "S3 E5"),                // latest of Panchayat: shown
                "o1" to e(1_990_000, 30, "Finished", other),     // nearly finished: not shown
                "n1" to e(500_000, 40, "No show info", null),    // from before this version: not shown
                "m1" to e(10_000, 50, "Barely started", other),  // under 30 s: not shown
            ),
        )
        assertEquals(listOf("ep5"), picked.map { it.first })
    }

    @Test
    fun finishingTheLatestEpisodeTakesTheTitleOff() {
        val picked = WatchProgress.pickContinue(mapOf("ep4" to e(600_000, 10), "ep5" to e(2_000_000, 20)))
        assertEquals(emptyList(), picked) // most recent is done, so the older half-watched one doesn't come back
    }
}
