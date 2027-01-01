package com.lagradost.cloudstream4.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.newSearchResponseList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchStateTest {
    private fun resetState() {
        SearchState.job?.cancel()
        SearchState.job = null
        SearchState.generation++
        SearchState.results.clear()
        SearchState.running = false
        SearchState.query = ""
    }

    @BeforeTest fun before() = resetState()
    @AfterTest fun after() = resetState()

    private fun provider(name: String, search: suspend (String) -> List<SearchResponse>?) =
        object : MainAPI() {
            override suspend fun search(query: String, page: Int): SearchResponseList? =
                search(query)?.let { newSearchResponseList(it, false) }
        }.apply { this.name = name }

    @Test
    fun cancellingTheScopeClearsRunning() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val slow = object : MainAPI() {
            override suspend fun search(query: String, page: Int): SearchResponseList? = awaitCancellation()
        }.apply { name = "Slow" }

        SearchState.start(listOf(slow), "query", scope)
        assertTrue(SearchState.running)

        scope.cancel()
        SearchState.job?.join()
        assertFalse(SearchState.running)
    }

    @Test
    fun replacingASearchKeepsRunningUntilTheNewSearchFinishes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val first = provider("First") { firstGate.await(); emptyList() }
        val second = provider("Second") { secondGate.await(); emptyList() }

        SearchState.start(listOf(first), "one", scope)
        val firstJob = SearchState.job!!
        assertTrue(SearchState.running)

        SearchState.start(listOf(second), "two", scope)
        firstJob.join() // the replaced search's finally must not clear the new search's spinner
        assertTrue(SearchState.running)

        secondGate.complete(Unit)
        withTimeout(5_000) { SearchState.job!!.join() }
        assertFalse(SearchState.running)
        assertEquals(listOf("Second"), SearchState.results.map { it.first.name })
    }

    @Test
    fun enterKeySubmitsOnlyOnKeyDownAndSupportsNumPadEnter() {
        var submissions = 0
        assertTrue(handleSearchSubmitKey(KeyEventType.KeyDown, Key.Enter) { submissions++ })
        assertTrue(handleSearchSubmitKey(KeyEventType.KeyUp, Key.Enter) { submissions++ })
        assertEquals(1, submissions)

        assertTrue(handleSearchSubmitKey(KeyEventType.KeyDown, Key.NumPadEnter) { submissions++ })
        assertTrue(handleSearchSubmitKey(KeyEventType.KeyUp, Key.NumPadEnter) { submissions++ })
        assertEquals(2, submissions)

        assertFalse(handleSearchSubmitKey(KeyEventType.KeyDown, Key.A) { submissions++ })
        assertEquals(2, submissions)
    }
}
