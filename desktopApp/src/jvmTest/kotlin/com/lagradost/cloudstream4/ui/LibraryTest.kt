package com.lagradost.cloudstream4.ui

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryTest {
    @Test
    fun entriesRoundTripThroughJson() {
        val mapper = jacksonObjectMapper()
        val saved = listOf(
            Library.Entry("CineStream", "https://x/1", "Panchayat", "https://img/p.jpg", mapOf("Referer" to "https://x"), "TvSeries", 2020, WatchStatus.Watching, 5),
            Library.Entry("YouTube", "https://y/2", "Apollo 11"),
        )
        val read: List<Library.Entry> = mapper.readValue(mapper.writeValueAsString(saved))
        assertEquals(saved, read)
        assertEquals(WatchStatus.PlanToWatch, read[1].status) // default for a new bookmark
    }
}
