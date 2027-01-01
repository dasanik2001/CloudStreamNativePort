package com.lagradost.cloudstream4.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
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

@Composable
fun HomeScreen(onOpen: (SearchResponse) -> Unit, onOpenTarget: (DetailsTarget) -> Unit, onGoToExtensions: () -> Unit) {
    val providers = rememberProviders()
    val withHome = providers.filter { it.hasMainPage }
    if (providers.isEmpty()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No extensions installed", style = MaterialTheme.typography.titleLarge)
            Text(
                "Add a repository and install extensions to browse content.",
                modifier = Modifier.padding(8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onGoToExtensions) { Text("Open Extensions") }
        }
        return
    }
    if (withHome.isEmpty()) {
        CenteredMessage("None of your extensions has a home page. Use Search instead.")
        return
    }
    val selected = withHome.firstOrNull { it.name == AppPrefs.homeProvider } ?: withHome.first()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Home", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            ProviderPicker(withHome, selected) { AppPrefs.saveHomeProvider(it.name) }
        }
        ContinueWatchingRow(onOpenTarget)
        HomeRows(selected, onOpen)
    }
}

@Composable
private fun ProviderPicker(providers: List<MainAPI>, selected: MainAPI, onSelect: (MainAPI) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("${selected.name}  ▾") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            providers.forEach { api ->
                DropdownMenuItem(
                    text = { Text("${api.name}  ·  ${api.lang}") },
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
private fun HomeRows(api: MainAPI, onOpen: (SearchResponse) -> Unit) {
    // One entry per mainPage section, filled in as each request finishes.
    val states = remember(api) { mutableStateListOf<RowState>().apply { repeat(api.mainPage.size) { add(RowState.Loading) } } }
    var reload by remember(api) { mutableStateOf(0) }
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
    val allFailed = states.isNotEmpty() && states.all { it is RowState.Failed }
    if (allFailed) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${api.name} home page failed to load", style = MaterialTheme.typography.titleMedium)
            Text((states.first() as RowState.Failed).message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
            Button(onClick = { reload++ }) { Text("Retry") }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (states.any { it is RowState.Loading }) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        states.forEachIndexed { i, state ->
            when (state) {
                is RowState.Loaded -> items(state.lists.filter { it.list.isNotEmpty() }) { list ->
                    PosterRow(list.name, list.list, list.isHorizontalImages, onOpen)
                }
                is RowState.Failed -> item {
                    Text(
                        "${api.mainPage[i].name.ifBlank { "Section" }}: ${state.message}",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                RowState.Loading -> {}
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
    var job: Job? = null

    /** Starts a search in [scope], which should outlive the Search tab so switching tabs doesn't cancel it. */
    internal fun start(providers: List<MainAPI>, q: String, scope: CoroutineScope) {
        job?.cancel()
        val runGeneration = ++generation
        results.clear()
        running = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                coroutineScope {
                    providers.distinctBy { it.name }.map { api ->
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
}

/** Consumes Enter / NumPadEnter preview key events so key release doesn't re-run the search. */
internal fun handleSearchSubmitKey(type: KeyEventType, key: Key, onSubmit: () -> Unit): Boolean {
    if (key != Key.Enter && key != Key.NumPadEnter) return false
    if (type == KeyEventType.KeyDown) onSubmit()
    return true
}

@Composable
fun SearchScreen(onOpen: (SearchResponse) -> Unit, searchScope: CoroutineScope) {
    val providers = rememberProviders()
    var text by rememberSaveable { mutableStateOf(SearchState.query) }

    fun run(query: String = text) {
        val q = query.trim()
        if (q.isEmpty()) return
        text = q
        AppPrefs.addSearch(q)
        SearchState.query = q
        SearchState.start(providers, q, searchScope)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("Search ${providers.size} providers") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { run() }),
                modifier = Modifier.weight(1f).onPreviewKeyEvent {
                    handleSearchSubmitKey(it.type, it.key, ::run)
                },
            )
            Button(onClick = { run() }, modifier = Modifier.padding(start = 8.dp)) { Text("Search") }
        }
        if (SearchState.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        when {
            providers.isEmpty() -> CenteredMessage("Install extensions first (Extensions tab).")
            SearchState.results.isEmpty() && !SearchState.running ->
                if (AppPrefs.searchHistory.isEmpty()) CenteredMessage("Type a title and press Enter.")
                else SearchHistory(onPick = { run(it) })
            else -> {
                // Providers with results first, then empty ones, then failures, like Android's grouped search.
                val sorted = SearchState.results.sortedWith(
                    compareBy({ it.second.isFailure }, { it.second.getOrNull().isNullOrEmpty() })
                )
                LazyColumn(Modifier.fillMaxSize()) {
                    items(sorted.distinctBy { it.first.name }, key = { it.first.name }) { (api, result) ->
                        result.fold(
                            onSuccess = { list ->
                                if (list.isEmpty()) {
                                    Text("${api.name}: no results", modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                } else PosterRow(api.name, list, horizontalImages = false, onOpen = onOpen, subtitle = "${list.size} results")
                            },
                            onFailure = { t ->
                                Text("${api.name}: ${t.short()}", modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Recent searches, shown while no search is on screen; click to search again, like Android. */
@Composable
private fun SearchHistory(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Recent searches", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            androidx.compose.material3.TextButton(onClick = { AppPrefs.clearSearches() }) { Text("Clear all") }
        }
        LazyColumn {
            items(AppPrefs.searchHistory.toList(), key = { it }) { q ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(q) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(q, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                    androidx.compose.material3.TextButton(onClick = { AppPrefs.removeSearch(q) }) { Text("Remove") }
                }
            }
        }
    }
}

/**
 * "Continue watching" above the provider rows, like Android's home: the latest unfinished
 * episode of each title. Clicking opens the title, whose Resume button picks up where you left off.
 */
@Composable
private fun ContinueWatchingRow(onOpen: (DetailsTarget) -> Unit) {
    @Suppress("UNUSED_VARIABLE") val v = com.lagradost.cloudstream4.player.WatchProgress.version // refresh on change
    val items = remember(v) { com.lagradost.cloudstream4.player.WatchProgress.continueWatching() }
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Text("Continue watching", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 6.dp))
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.first }) { (_, e) ->
                val show = e.show!!
                Column(Modifier.width(220.dp).clickable { onOpen(DetailsTarget(show.apiName, show.url, show.name)) }) {
                    androidx.compose.foundation.layout.Box {
                        Poster(show.posterUrl, show.posterHeaders, Modifier.fillMaxWidth().height(124.dp))
                        androidx.compose.material3.TextButton(
                            onClick = { com.lagradost.cloudstream4.player.WatchProgress.dismiss(show) },
                            modifier = Modifier.align(Alignment.TopEnd),
                        ) { Text("✕", color = androidx.compose.ui.graphics.Color.White) }
                    }
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (e.positionMs.toFloat() / e.durationMs).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(e.title ?: show.name, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                    Text("${((e.durationMs - e.positionMs) / 60_000).coerceAtLeast(1)} min left  ·  ${show.apiName}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
