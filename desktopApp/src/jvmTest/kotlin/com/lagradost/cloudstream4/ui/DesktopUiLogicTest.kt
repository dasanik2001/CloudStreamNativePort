package com.lagradost.cloudstream4.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream4.downloads.DownloadEntry
import com.lagradost.cloudstream4.downloads.DownloadFilter
import com.lagradost.cloudstream4.downloads.DownloadStatus
import com.lagradost.cloudstream4.downloads.filterDownloads
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopUiLogicTest {
    @Test
    fun browseLayoutDefaultsToGridAndParsesCaseInsensitively() {
        assertEquals(BrowseLayout.Grid, AppPrefs.parseBrowseLayout(null))
        assertEquals(BrowseLayout.Grid, AppPrefs.parseBrowseLayout("unknown"))
        assertEquals(BrowseLayout.Rows, AppPrefs.parseBrowseLayout("rows"))
        assertEquals(BrowseLayout.Grid, AppPrefs.parseBrowseLayout("GRID"))
    }

    @Test
    fun singleSectionOrSingleProviderAlwaysUsesFullWindowGrid() {
        assertTrue(shouldRenderHomeAsGrid(BrowseLayout.Grid, loadedListCount = 5))
        assertTrue(shouldRenderHomeAsGrid(BrowseLayout.Rows, loadedListCount = 1))
        assertFalse(shouldRenderHomeAsGrid(BrowseLayout.Rows, loadedListCount = 3))

        assertTrue(shouldRenderSearchAsGrid(BrowseLayout.Grid, selectedProvider = null, providersWithResults = 4))
        assertTrue(shouldRenderSearchAsGrid(BrowseLayout.Rows, selectedProvider = "One", providersWithResults = 4))
        assertTrue(shouldRenderSearchAsGrid(BrowseLayout.Rows, selectedProvider = null, providersWithResults = 1))
        assertFalse(shouldRenderSearchAsGrid(BrowseLayout.Rows, selectedProvider = null, providersWithResults = 3))
    }

    @Test
    fun summarizeSearchResultsPartitionsAndDeduplicates() {
        val a = object : MainAPI() {}.apply { name = "Alpha" }
        val b = object : MainAPI() {}.apply { name = "Beta" }
        val c = object : MainAPI() {}.apply { name = "Gamma" }
        val item = a.newMovieSearchResponse("Test Movie", "https://a/1", TvType.Movie)

        val summary = summarizeSearchResults(
            listOf(
                a to Result.success(listOf(item)),
                a to Result.success(emptyList()), // duplicate provider ignored
                b to Result.success(emptyList()),
                c to Result.failure(IllegalStateException("timeout")),
            ),
        )
        assertEquals(1, summary.withResults.size)
        assertEquals(1, summary.totalItems)
        assertEquals(listOf("Beta"), summary.emptyProviders.map { it.name })
        assertEquals(listOf("Gamma"), summary.failedProviders.map { it.first.name })
    }

    @Test
    fun filterAndSortLibrarySupportsQueryStatusAndSortModes() {
        val entries = listOf(
            Library.Entry("Alpha", "u1", "Zebra Movie", year = 2020, status = WatchStatus.Watching, updated = 100),
            Library.Entry("Beta", "u2", "Alpha Show", year = 2024, status = WatchStatus.Completed, updated = 300),
            Library.Entry("Alpha", "u3", "Middle Film", year = 2022, status = WatchStatus.Watching, updated = 200),
        )

        assertEquals(
            listOf("Middle Film", "Zebra Movie"),
            filterAndSortLibrary(entries, WatchStatus.Watching, "", LibrarySort.Recent).map { it.name },
        )
        assertEquals(
            listOf("Alpha Show", "Middle Film", "Zebra Movie"),
            filterAndSortLibrary(entries, null, "", LibrarySort.Title).map { it.name },
        )
        assertEquals(
            listOf("Alpha Show", "Middle Film", "Zebra Movie"),
            filterAndSortLibrary(entries, null, "", LibrarySort.Year).map { it.name },
        )
        assertEquals(
            listOf("Alpha Show"),
            filterAndSortLibrary(entries, null, "beta", LibrarySort.Recent).map { it.name },
        )
    }

    @Test
    fun filterAndSortEpisodesFiltersByNumberNameAndOrder() {
        val api = object : MainAPI() {}.apply { name = "Alpha" }
        val eps = listOf(
            api.newEpisode("https://x/e1") { name = "Pilot"; season = 1; episode = 1 },
            api.newEpisode("https://x/e2") { name = "The Journey"; season = 1; episode = 2 },
            api.newEpisode("https://x/e3") { name = "Finale"; season = 1; episode = 3; description = "Epic battle" },
        )

        assertEquals(listOf("Finale", "The Journey", "Pilot"), filterAndSortEpisodes(eps, "", descending = true).map { it.name })
        assertEquals(listOf("The Journey"), filterAndSortEpisodes(eps, "journey", descending = false).map { it.name })
        assertEquals(listOf("Finale"), filterAndSortEpisodes(eps, "epic", descending = false).map { it.name })
        assertEquals(listOf("Pilot"), filterAndSortEpisodes(eps, "1", descending = false).map { it.name })
    }

    @Test
    fun filterDownloadsPartitionsByCategory() {
        fun entry(id: String, status: DownloadStatus) = DownloadEntry(
            id = id, apiName = "Test", showUrl = "u", showName = "Show", title = id, data = id,
            linkName = "src", url = "https://x/$id", isHls = false, file = "/tmp/$id.mp4", status = status,
        )
        val entries = listOf(
            entry("d1", DownloadStatus.Downloading),
            entry("d2", DownloadStatus.Queued),
            entry("d3", DownloadStatus.Paused),
            entry("d4", DownloadStatus.Done),
            entry("d5", DownloadStatus.Failed),
        )
        assertEquals(5, filterDownloads(entries, DownloadFilter.All).size)
        assertEquals(listOf("d1", "d2", "d3"), filterDownloads(entries, DownloadFilter.Active).map { it.id })
        assertEquals(listOf("d4"), filterDownloads(entries, DownloadFilter.Completed).map { it.id })
        assertEquals(listOf("d5"), filterDownloads(entries, DownloadFilter.Failed).map { it.id })
    }

    @Test
    fun resolveAppShortcutHandlesTabsSearchAndBack() {
        assertEquals(
            AppShortcut.SelectTab(Tab.Search),
            resolveAppShortcut(KeyEventType.KeyDown, Key.K, modPressed = true, altPressed = false, hasDetailsOpen = false),
        )
        assertEquals(
            AppShortcut.SelectTab(Tab.Settings),
            resolveAppShortcut(KeyEventType.KeyDown, Key.Six, modPressed = true, altPressed = false, hasDetailsOpen = false),
        )
        assertEquals(
            AppShortcut.NavigateBack,
            resolveAppShortcut(KeyEventType.KeyDown, Key.Escape, modPressed = false, altPressed = false, hasDetailsOpen = true),
        )
        assertEquals(
            AppShortcut.NavigateBack,
            resolveAppShortcut(KeyEventType.KeyDown, Key.DirectionLeft, modPressed = false, altPressed = true, hasDetailsOpen = true),
        )
        assertNull(resolveAppShortcut(KeyEventType.KeyDown, Key.Escape, modPressed = false, altPressed = false, hasDetailsOpen = false))
        assertNull(resolveAppShortcut(KeyEventType.KeyUp, Key.K, modPressed = true, altPressed = false, hasDetailsOpen = false))
    }
}
