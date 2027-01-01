package com.lagradost.cloudstream4.player

import kotlin.test.Test
import kotlin.test.assertEquals

class EpisodeProgressTrackerTest {
    private data class Saved(val key: String, val positionMs: Long, val durationMs: Long, val title: String?, val show: WatchProgress.ShowInfo?)
    private val show = WatchProgress.ShowInfo("CineStream", "https://x/show", "Show", "https://img/p.jpg")
    private val saved = mutableListOf<Saved>()
    private val tracker = EpisodeProgressTracker { key, pos, dur, title, s -> saved += Saved(key, pos, dur, title, s) }

    @Test
    fun savesGoToTheEpisodeCurrentlyInThePlayer() {
        tracker.save(1_000, 600_000) // nothing opened yet
        tracker.switchTo("ep1", "Show · E1", show, 0, 0)
        tracker.save(60_000, 600_000)
        tracker.switchTo("ep2", "Show · E2", show, 65_000, 600_000)
        tracker.save(2_000, 500_000)

        assertEquals(
            listOf(
                Saved("ep1", 60_000, 600_000, "Show · E1", show),
                Saved("ep1", 65_000, 600_000, "Show · E1", show),
                Saved("ep2", 2_000, 500_000, "Show · E2", show),
            ),
            saved,
        )
    }

    @Test
    fun nextEpisodeKeepsSavingToOldEpisodeUntilNewStreamOpens() {
        tracker.switchTo("ep1", "Show · E1", show, 0, 0)
        // Next was pressed: item changed, but libVLC is still playing episode 1 while links load.
        tracker.save(70_000, 600_000)
        assertEquals("ep1", tracker.currentKey)
        tracker.save(75_000, 600_000)

        // The new episode's stream opens; old progress is saved first, then saves move to ep2.
        tracker.switchTo("ep2", "Show · E2", show, 76_000, 600_000)
        tracker.save(3_000, 450_000)

        assertEquals(listOf("ep1", "ep1", "ep1", "ep2"), saved.map { it.key })
        assertEquals(listOf(70_000L, 75_000L, 76_000L, 3_000L), saved.map { it.positionMs })
    }

    @Test
    fun sameEpisodeSourceSwitchDoesNotSaveTwice() {
        tracker.switchTo("ep1", "Show · E1", show, 0, 0)
        tracker.save(30_000, 600_000)
        tracker.switchTo("ep1", "Show · E1", show, 31_000, 600_000) // keepPosition source change
        tracker.save(32_000, 600_000)

        assertEquals(listOf(30_000L, 32_000L), saved.map { it.positionMs })
    }

    @Test
    fun missingDurationIsIgnored() {
        tracker.switchTo("ep1", "Show · E1", show, 0, 0)
        tracker.save(30_000, 0)
        tracker.switchTo("ep2", "Show · E2", show, 30_000, 0)

        assertEquals(emptyList(), saved)
        assertEquals("ep2", tracker.currentKey)
    }
}
