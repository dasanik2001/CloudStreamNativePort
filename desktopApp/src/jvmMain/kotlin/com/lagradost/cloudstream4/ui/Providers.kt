package com.lagradost.cloudstream4.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/** Calls into extensions, always off the UI thread and with a timeout (like upstream's ImmutableAPIRepository). */
object Providers {
    private val timeout = 60.seconds

    /** Providers from loaded extensions, in load order. */
    fun all(): List<MainAPI> = APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }

    fun byName(name: String): MainAPI? = all().firstOrNull { it.name == name }

    private suspend fun <T> call(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { timed(timeout) { block() } }

    suspend fun search(api: MainAPI, query: String): List<SearchResponse> =
        call { api.search(query, 1)?.items.orEmpty() }

    suspend fun mainPage(api: MainAPI, page: MainPageData): HomePageResponse? =
        call { api.getMainPage(1, MainPageRequest(page.name, page.data, page.horizontalImages)) }

    suspend fun load(api: MainAPI, url: String): LoadResponse? = call { api.load(url) }

    /** Streams links as they arrive; returns whether the provider reported success. */
    suspend fun loadLinks(
        api: MainAPI,
        data: String,
        onSubtitle: (SubtitleFile) -> Unit,
        onLink: (ExtractorLink) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        timed(120.seconds) { api.loadLinks(data, false, onSubtitle, onLink) }
    }

    /**
     * withTimeout's timeout is a CancellationException, which [attempt] rethrows; report it as
     * an ordinary error so a slow provider shows "timed out" instead of vanishing.
     */
    private suspend fun <T> timed(limit: kotlin.time.Duration, block: suspend () -> T): T =
        try { withTimeout(limit) { block() } }
        catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw java.util.concurrent.TimeoutException("timed out after ${limit.inWholeSeconds} s")
        }
}

/**
 * Like runCatching, but lets coroutine cancellation through. When a search or page load is
 * replaced by a newer one, the old one is cancelled; it must stop, not report "was cancelled"
 * as a provider failure.
 */
inline fun <T> attempt(block: () -> T): Result<T> =
    try { Result.success(block()) }
    catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
    catch (t: Throwable) { Result.failure(t) }

/** Recomposes whenever an extension is loaded or unloaded. */
@Composable
fun rememberProviders(): List<MainAPI> {
    val version by DesktopPlugins.changes.collectAsState()
    return remember(version) { Providers.all() }
}
