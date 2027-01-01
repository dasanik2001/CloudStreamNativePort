package com.lagradost.cloudstream4.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Uses a full-window grid whenever Grid mode is selected or only one category is loaded. */
internal fun shouldRenderHomeAsGrid(layout: BrowseLayout, loadedListCount: Int): Boolean =
    layout == BrowseLayout.Grid || loadedListCount <= 1

/** Uses a full-window grid when Grid mode is selected, a single provider is filtered, or only one matched. */
internal fun shouldRenderSearchAsGrid(layout: BrowseLayout, selectedProvider: String?, providersWithResults: Int): Boolean =
    layout == BrowseLayout.Grid || selectedProvider != null || providersWithResults <= 1

internal data class SearchSummary(
    val withResults: List<Pair<MainAPI, List<SearchResponse>>>,
    val emptyProviders: List<MainAPI>,
    val failedProviders: List<Pair<MainAPI, Throwable>>,
) {
    val totalItems: Int get() = withResults.sumOf { it.second.size }
}

internal fun summarizeSearchResults(results: List<Pair<MainAPI, Result<List<SearchResponse>>>>): SearchSummary {
    val deduped = results.distinctBy { it.first.name }
    val withResults = mutableListOf<Pair<MainAPI, List<SearchResponse>>>()
    val empty = mutableListOf<MainAPI>()
    val failed = mutableListOf<Pair<MainAPI, Throwable>>()
    for ((api, r) in deduped) {
        r.fold(
            onSuccess = { list -> if (list.isEmpty()) empty += api else withResults += api to list },
            onFailure = { err -> failed += api to err },
        )
    }
    return SearchSummary(withResults, empty, failed)
}

@Composable
fun HomeScreen(onOpen: (SearchResponse) -> Unit, onOpenTarget: (DetailsTarget) -> Unit, onGoToExtensions: () -> Unit) {
    val providers = rememberProviders()
    val withHome = providers.filter { it.hasMainPage }
    if (providers.isEmpty()) {
        CenteredMessage(
            title = "No extensions installed",
            text = "Add a repository and install extensions to browse movies, shows, and anime.",
            actionLabel = "Open Extensions",
            onAction = onGoToExtensions,
        )
        return
    }
    if (withHome.isEmpty()) {
        CenteredMessage(
            title = "No home feeds available",
            text = "None of your installed extensions provides a home page. Use Search to find titles.",
        )
        return
    }
    val selected = withHome.firstOrNull { it.name == AppPrefs.homeProvider } ?: withHome.first()
    var reload by remember(selected) { mutableIntStateOf(0) }
    var expandedSection by remember(selected) { mutableStateOf<HomePageList?>(null) }

    Column(Modifier.fillMaxSize()) {
        // Top bar
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val expanded = expandedSection
                if (expanded != null) {
                    TextButton(onClick = { expandedSection = null }, modifier = Modifier.handCursor()) { Text("‹ Back") }
                    Text(
                        expanded.name,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    StatusPill("${expanded.list.size} titles")
                } else {
                    Text(
                        "Home",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    LayoutModeToggle(AppPrefs.browseLayout, AppPrefs::saveBrowseLayout)
                    OutlinedButton(onClick = { reload++ }, modifier = Modifier.handCursor()) { Text("↻ Refresh") }
                    ProviderPicker(withHome, selected) { AppPrefs.saveHomeProvider(it.name) }
                }
            }
        }
        HorizontalDivider()

        val expanded = expandedSection
        if (expanded != null) {
            val minWidth = if (expanded.isHorizontalImages) DESKTOP_HORIZONTAL_CARD_MIN else DESKTOP_VERTICAL_CARD_MIN
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = minWidth),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(expanded.list, key = { idx, item -> "$idx|${item.apiName}|${item.url}" }) { _, item ->
                    DesktopPosterCard(item, expanded.isHorizontalImages, onOpen)
                }
            }
        } else {
            HomeFeed(selected, reload, onRetry = { reload++ }, onOpen = onOpen, onOpenTarget = onOpenTarget, onSeeAll = { expandedSection = it })
        }
    }
}

@Composable
private fun ProviderPicker(providers: List<MainAPI>, selected: MainAPI, onSelect: (MainAPI) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.handCursor()) {
            Text("${selected.name}  ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            providers.forEach { api ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (api.name == selected.name) "✓ ${api.name}" else api.name, fontWeight = if (api.name == selected.name) FontWeight.SemiBold else FontWeight.Normal)
                            if (api.lang.isNotBlank()) StatusPill(api.lang)
                        }
                    },
                    onClick = { open = false; onSelect(api) },
                )
            }
        }
    }
}

private sealed class RowState {
    data object Loading : RowState()
    data class Loaded(val lists: List<HomePageList>) : RowState()
    data class Failed(val message: String) : RowState()
}

@Composable
private fun HomeFeed(
    api: MainAPI,
    reload: Int,
    onRetry: () -> Unit,
    onOpen: (SearchResponse) -> Unit,
    onOpenTarget: (DetailsTarget) -> Unit,
    onSeeAll: (HomePageList) -> Unit,
) {
    val states = remember(api) { mutableStateListOf<RowState>().apply { repeat(api.mainPage.size) { add(RowState.Loading) } } }
    LaunchedEffect(api, reload) {
        api.mainPage.forEachIndexed { i, page ->
            states[i] = RowState.Loading
            launch {
                states[i] = attempt { Providers.mainPage(api, page) }.fold(
                    onSuccess = { r -> RowState.Loaded(r?.items.orEmpty()) },
                    onFailure = { t -> RowState.Failed(t.short()) },
                )
            }
        }
    }

    val loadingCount = states.count { it is RowState.Loading }
    val allFailed = states.isNotEmpty() && states.all { it is RowState.Failed }
    val loadedLists = states.filterIsInstance<RowState.Loaded>().flatMap { it.lists }.filter { it.list.isNotEmpty() }

    if (allFailed) {
        CenteredMessage(
            title = "${api.name} home page failed to load",
            text = (states.first() as RowState.Failed).message,
            actionLabel = "Retry",
            onAction = onRetry,
        )
        return
    }

    val useGrid = shouldRenderHomeAsGrid(AppPrefs.browseLayout, loadedLists.size)
    // Choose adaptive grid card width matching the loaded content's orientation.
    val mostlyHorizontal = loadedLists.isNotEmpty() && loadedLists.all { it.isHorizontalImages }
    val gridMinWidth = if (mostlyHorizontal) DESKTOP_HORIZONTAL_CARD_MIN else DESKTOP_VERTICAL_CARD_MIN

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = gridMinWidth),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (loadingCount > 0) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        "Loading ${api.name} (${states.size - loadingCount} of ${states.size} sections)…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Continue watching scrolls smoothly with the rest of the Home feed.
        item(span = { GridItemSpan(maxLineSpan) }) {
            ContinueWatchingRow(onOpenTarget)
        }

        // While nothing has arrived yet, fill the whole window with pulsing poster skeletons.
        if (loadedLists.isEmpty() && loadingCount > 0) {
            items(18) {
                SkeletonPosterTile()
            }
        }

        states.forEachIndexed { sectionIndex, state ->
            when (state) {
                is RowState.Loaded -> {
                    val nonEmpty = state.lists.filter { it.list.isNotEmpty() }
                    nonEmpty.forEachIndexed { listIndex, list ->
                        if (useGrid) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "hdr-$sectionIndex-$listIndex-${list.name}") {
                                SectionHeader(
                                    title = list.name.ifBlank { api.mainPage.getOrNull(sectionIndex)?.name.orEmpty().ifBlank { api.name } },
                                    count = list.list.size,
                                    onSeeAll = if (loadedLists.size > 1) ({ onSeeAll(list) }) else null,
                                )
                            }
                            itemsIndexed(
                                items = list.list,
                                key = { idx, item -> "grid-$sectionIndex-$listIndex-$idx|${item.apiName}|${item.url}" },
                            ) { _, item ->
                                DesktopPosterCard(item, list.isHorizontalImages, onOpen)
                            }
                        } else {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "row-$sectionIndex-$listIndex-${list.name}") {
                                PosterRow(
                                    title = list.name.ifBlank { api.mainPage.getOrNull(sectionIndex)?.name.orEmpty().ifBlank { api.name } },
                                    items = list.list,
                                    horizontalImages = list.isHorizontalImages,
                                    onOpen = onOpen,
                                    onSeeAll = { onSeeAll(list) },
                                    horizontalPadding = 0.dp,
                                )
                            }
                        }
                    }
                }
                is RowState.Failed -> item(span = { GridItemSpan(maxLineSpan) }, key = "fail-$sectionIndex") {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "${api.mainPage.getOrNull(sectionIndex)?.name.orEmpty().ifBlank { "Section" }}: ${state.message}",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onRetry, modifier = Modifier.handCursor()) { Text("Retry") }
                        }
                    }
                }
                RowState.Loading -> {}
            }
        }

        if (loadingCount == 0 && loadedLists.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                CenteredMessage(
                    title = "No titles returned",
                    text = "${api.name} returned an empty home page.",
                    actionLabel = "Refresh",
                    onAction = onRetry,
                )
            }
        }
    }
}

/** Search state survives switching tabs, like the Android search fragment. */
object SearchState {
    var query by mutableStateOf("")
    val results = mutableStateListOf<Pair<MainAPI, Result<List<SearchResponse>>>>()
    /** Bumped on each search, so results from a replaced search are dropped. */
    var generation = 0
    var running by mutableStateOf(false)
    var totalProviders by mutableIntStateOf(0)
    var job: Job? = null

    /** Starts a search in [scope], which should outlive the Search tab so switching tabs doesn't cancel it. */
    internal fun start(providers: List<MainAPI>, q: String, scope: CoroutineScope) {
        job?.cancel()
        val runGeneration = ++generation
        val uniqueProviders = providers.distinctBy { it.name }
        results.clear()
        totalProviders = uniqueProviders.size
        running = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                coroutineScope {
                    uniqueProviders.map { api ->
                        async {
                            val r = attempt { Providers.search(api, q) }
                            // Only the latest search writes; a replaced one has nothing left to say.
                            if (runGeneration == generation) results.add(api to r)
                        }
                    }.awaitAll()
                }
            } finally {
                // A cancelled search must not leave the progress bar running forever.
                if (runGeneration == generation) running = false
            }
        }
    }

    fun clear() {
        job?.cancel()
        generation++
        query = ""
        results.clear()
        running = false
        totalProviders = 0
    }
}

/** Consumes Enter / NumPadEnter preview key events so key release doesn't re-run the search. */
internal fun handleSearchSubmitKey(type: KeyEventType, key: Key, onSubmit: () -> Unit): Boolean {
    if (key != Key.Enter && key != Key.NumPadEnter) return false
    if (type == KeyEventType.KeyDown) onSubmit()
    return true
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(onOpen: (SearchResponse) -> Unit, searchScope: CoroutineScope) {
    val providers = rememberProviders()
    var text by rememberSaveable { mutableStateOf(SearchState.query) }
    var selectedProvider by remember(SearchState.query) { mutableStateOf<String?>(null) }

    fun run(query: String = text) {
        val q = query.trim()
        if (q.isEmpty()) return
        text = q
        selectedProvider = null
        AppPrefs.addSearch(q)
        SearchState.query = q
        SearchState.start(providers, q, searchScope)
    }

    val summary = remember(SearchState.results.size, SearchState.running) {
        summarizeSearchResults(SearchState.results.toList())
    }

    Column(Modifier.fillMaxSize()) {
        // Search header bar
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        placeholder = { Text("Search across ${providers.size} providers…") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        trailingIcon = if (text.isNotEmpty()) {
                            {
                                TextButton(
                                    onClick = { text = ""; SearchState.clear(); selectedProvider = null },
                                    modifier = Modifier.handCursor(),
                                ) { Text("✕") }
                            }
                        } else null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { run() }),
                        modifier = Modifier.weight(1f).onPreviewKeyEvent {
                            handleSearchSubmitKey(it.type, it.key, ::run)
                        },
                    )
                    Button(
                        onClick = { run() },
                        enabled = text.isNotBlank() && providers.isNotEmpty(),
                        modifier = Modifier.height(52.dp).handCursor(),
                    ) { Text("Search") }
                    LayoutModeToggle(AppPrefs.browseLayout, AppPrefs::saveBrowseLayout)
                }

                // Status & provider filter chips
                if (SearchState.running || SearchState.results.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val done = SearchState.results.size
                        val total = SearchState.totalProviders.coerceAtLeast(done)
                        Text(
                            if (SearchState.running) "Searching $done of $total providers · ${summary.totalItems} results so far"
                            else "${summary.totalItems} results across ${summary.withResults.size} of $total providers",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (summary.withResults.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(
                            selected = selectedProvider == null,
                            onClick = { selectedProvider = null },
                            label = { Text("All (${summary.totalItems})") },
                            modifier = Modifier.handCursor(),
                        )
                        summary.withResults.forEach { (api, list) ->
                            FilterChip(
                                selected = selectedProvider == api.name,
                                onClick = { selectedProvider = if (selectedProvider == api.name) null else api.name },
                                label = { Text("${api.name} (${list.size})") },
                                modifier = Modifier.handCursor(),
                            )
                        }
                    }
                }
            }
        }
        if (SearchState.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        HorizontalDivider()

        when {
            providers.isEmpty() -> CenteredMessage(
                title = "No extensions loaded",
                text = "Install extensions from the Extensions tab before searching.",
            )
            SearchState.results.isEmpty() && !SearchState.running ->
                if (AppPrefs.searchHistory.isEmpty()) CenteredMessage(
                    title = "Search everything at once",
                    text = "Type a movie, series, or anime title above and press Enter.",
                )
                else SearchHistory(onPick = { run(it) })
            else -> {
                val visibleProviders = summary.withResults.filter { selectedProvider == null || it.first.name == selectedProvider }
                val useGrid = shouldRenderSearchAsGrid(AppPrefs.browseLayout, selectedProvider, visibleProviders.size)

                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = DESKTOP_VERTICAL_CARD_MIN),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (visibleProviders.isEmpty() && SearchState.running) {
                        items(18) { SkeletonPosterTile() }
                    }

                    visibleProviders.forEach { (api, list) ->
                        if (useGrid) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "shdr-${api.name}") {
                                SectionHeader(
                                    title = api.name,
                                    count = list.size,
                                    onSeeAll = if (selectedProvider == null && summary.withResults.size > 1) ({ selectedProvider = api.name }) else null,
                                )
                            }
                            itemsIndexed(list, key = { idx, item -> "sgrid-${api.name}-$idx|${item.url}" }) { _, item ->
                                DesktopPosterCard(item, horizontalImages = false, onOpen = onOpen)
                            }
                        } else {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "srow-${api.name}") {
                                PosterRow(
                                    title = api.name,
                                    items = list,
                                    horizontalImages = false,
                                    onOpen = onOpen,
                                    onSeeAll = { selectedProvider = api.name },
                                    horizontalPadding = 0.dp,
                                )
                            }
                        }
                    }

                    if (!SearchState.running && visibleProviders.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            CenteredMessage(
                                title = "No matches for \"${SearchState.query}\"",
                                text = "Try a shorter title or install more extensions.",
                            )
                        }
                    }

                    // Compact summary of empty/failed providers at the bottom (only when viewing All).
                    if (selectedProvider == null && (summary.emptyProviders.isNotEmpty() || summary.failedProviders.isNotEmpty())) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "search-footer") {
                            Column(
                                Modifier.fillMaxWidth().padding(top = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                HorizontalDivider()
                                if (summary.emptyProviders.isNotEmpty()) {
                                    Text(
                                        "No results: ${summary.emptyProviders.joinToString(", ") { it.name }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                summary.failedProviders.forEach { (api, err) ->
                                    Text(
                                        "${api.name}: ${err.short()}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Recent searches as compact clickable chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchHistory(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Recent searches", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { AppPrefs.clearSearches() }, modifier = Modifier.handCursor()) { Text("Clear all") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppPrefs.searchHistory.toList().forEach { q ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable { onPick(q) }.handCursor(),
                ) {
                    Row(
                        Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(q, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "✕",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { AppPrefs.removeSearch(q) }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * "Continue watching" at the top of the Home feed: the latest unfinished episode of each title.
 * Clicking opens the title, whose Resume button picks up where you left off.
 */
@Composable
private fun ContinueWatchingRow(onOpen: (DetailsTarget) -> Unit) {
    @Suppress("UNUSED_VARIABLE") val v = com.lagradost.cloudstream4.player.WatchProgress.version
    val items = remember(v) { com.lagradost.cloudstream4.player.WatchProgress.continueWatching() }
    if (items.isEmpty()) return
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        SectionHeader(
            title = "Continue watching",
            count = items.size,
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalIconButton(
                        onClick = { scope.launch { listState.animateScrollBy(-520f) } },
                        enabled = listState.canScrollBackward,
                        modifier = Modifier.size(30.dp).handCursor(),
                        shape = CircleShape,
                    ) { Text("‹", style = MaterialTheme.typography.titleMedium) }
                    FilledTonalIconButton(
                        onClick = { scope.launch { listState.animateScrollBy(520f) } },
                        enabled = listState.canScrollForward,
                        modifier = Modifier.size(30.dp).handCursor(),
                        shape = CircleShape,
                    ) { Text("›", style = MaterialTheme.typography.titleMedium) }
                }
            },
        )
        LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.first }) { (_, e) ->
                val show = e.show!!
                val hover = remember { MutableInteractionSource() }
                val hovered by hover.collectIsHoveredAsState()
                val border by animateColorAsState(if (hovered) MaterialTheme.colorScheme.primary else Color.Transparent, label = "cwHover")

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier
                        .width(248.dp)
                        .hoverable(hover)
                        .handCursor()
                        .clip(RoundedCornerShape(12.dp))
                        .border(2.dp, border, RoundedCornerShape(12.dp))
                        .clickable { onOpen(DetailsTarget(show.apiName, show.url, show.name)) },
                ) {
                    Column {
                        Box {
                            Poster(show.posterUrl, show.posterHeaders, Modifier.fillMaxWidth().height(136.dp))
                            Surface(
                                color = Color(0xAA000000),
                                shape = CircleShape,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(28.dp)
                                    .clickable { com.lagradost.cloudstream4.player.WatchProgress.dismiss(show) },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("✕", color = Color.White, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        LinearProgressIndicator(
                            progress = { (e.positionMs.toFloat() / e.durationMs).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                        )
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                e.title ?: show.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "${((e.durationMs - e.positionMs) / 60_000).coerceAtLeast(1)} min left  ·  ${show.apiName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
