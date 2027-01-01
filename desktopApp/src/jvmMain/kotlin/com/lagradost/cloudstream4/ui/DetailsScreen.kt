package com.lagradost.cloudstream4.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.compose.LocalPlatformContext
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TorrentLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream4.player.ExternalPlayer
import com.lagradost.cloudstream4.player.WatchProgress

/** What to open: which provider and which page. */
data class DetailsTarget(val apiName: String, val url: String, val name: String)

fun SearchResponse.target() = DetailsTarget(apiName, url, name)

/** A playable item: one episode or the movie itself; [localFile] when it has been downloaded. */
data class Playable(val title: String, val data: String, val localFile: String? = null)

/** The downloaded file for an episode, if its download finished and the file is still there. */
fun downloadedFile(apiName: String, data: String): String? =
    com.lagradost.cloudstream4.downloads.Downloads.get(WatchProgress.key(apiName, data))?.takeIf { it.isPlayable() }?.file

/** Opens the full-window player over the whole app (see DesktopApp). */
data class PlayerRequest(
    val apiName: String,
    val items: List<Playable>,
    val index: Int,
    val show: WatchProgress.ShowInfo? = null,
)

object PlayerHost {
    var request by mutableStateOf<PlayerRequest?>(null)
}

@Composable
fun DetailsScreen(target: DetailsTarget, onBack: () -> Unit, onOpen: (SearchResponse) -> Unit, onGoToDownloads: () -> Unit = {}) {
    val api = remember(target) { Providers.byName(target.apiName) }
    var result by remember(target) { mutableStateOf<Result<LoadResponse?>?>(null) }
    var attempt by remember(target) { mutableStateOf(0) }
    // Without libVLC, fall back to the source dialog that opens an external player.
    var playing by remember(target) { mutableStateOf<Playable?>(null) }
    // (key, title, episode data) whose download sources are being picked.
    var downloading by remember(target) { mutableStateOf<Triple<String, String, String>?>(null) }
    val play: (List<Playable>, Int) -> Unit = { list, i ->
        val loaded = result?.getOrNull()
        val show = WatchProgress.ShowInfo(
            target.apiName, target.url, loaded?.name ?: target.name, loaded?.posterUrl, loaded?.posterHeaders.orEmpty(),
        )
        // Never load libVLC here (the UI thread): while it's still loading, the player screen waits.
        if (com.lagradost.cloudstream4.player.Vlc.state != com.lagradost.cloudstream4.player.Vlc.State.Missing)
            PlayerHost.request = PlayerRequest(target.apiName, list, i, show)
        else playing = list[i]
    }

    LaunchedEffect(target, attempt) {
        result = null
        result = if (api == null) Result.failure(IllegalStateException("Extension for ${target.apiName} is not loaded"))
        else attempt { Providers.load(api, target.url) }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text(target.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val r = result
        when {
            r == null -> CenteredMessage("Loading ${target.name}…", loading = true)
            r.isFailure || r.getOrNull() == null -> Column(
                Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Couldn't load this title", style = MaterialTheme.typography.titleMedium)
                Text(r.exceptionOrNull()?.short() ?: "The provider returned nothing.", color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(8.dp))
                Button(onClick = { attempt++ }) { Text("Retry") }
            }
            else -> LoadedDetails(r.getOrThrow()!!, onPlay = play, onOpen = onOpen, onDownload = { key, title, d ->
                val e = com.lagradost.cloudstream4.downloads.Downloads.get(key)
                // A download in progress or finished is managed in the Downloads tab; pick a source otherwise.
                if (e != null && e.status != com.lagradost.cloudstream4.downloads.DownloadStatus.Failed &&
                    (e.status != com.lagradost.cloudstream4.downloads.DownloadStatus.Done || e.isPlayable())) onGoToDownloads()
                else downloading = Triple(key, title, d)
            })
        }
    }

    val p = playing
    if (p != null && api != null) LinksDialog(api, p, onDismiss = { playing = null })
    val dl = downloading
    val loaded = result?.getOrNull()
    if (dl != null && api != null) com.lagradost.cloudstream4.downloads.DownloadDialog(
        api,
        com.lagradost.cloudstream4.downloads.DownloadShow(target.apiName, target.url, loaded?.name ?: target.name, loaded?.posterUrl, loaded?.posterHeaders.orEmpty()),
        id = dl.first, title = dl.second, data = dl.third, onDismiss = { downloading = null },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoadedDetails(
    data: LoadResponse,
    onPlay: (List<Playable>, Int) -> Unit,
    onOpen: (SearchResponse) -> Unit,
    onDownload: (key: String, title: String, data: String) -> Unit,
) {
    // Episodes grouped the way Android shows them: by dub status (anime), then season.
    val episodeGroups: Map<String, List<Episode>> = remember(data) {
        when (data) {
            is TvSeriesLoadResponse -> mapOf("" to data.episodes)
            is AnimeLoadResponse -> data.episodes.entries
                .sortedBy { if (it.key == DubStatus.Subbed) 0 else 1 }
                .associate { (status, eps) -> (if (status == DubStatus.None) "" else status.name) to eps }
            else -> emptyMap()
        }
    }
    var group by remember(data) { mutableStateOf(episodeGroups.keys.firstOrNull()) }
    val episodes = episodeGroups[group].orEmpty()
    val seasons = remember(episodes) { episodes.mapNotNull { it.season }.distinct().sorted() }
    var season by remember(data, group) { mutableStateOf(seasons.firstOrNull()) }
    val shown = if (season == null) episodes else episodes.filter { it.season == season }
    var confirmSeason by remember(data) { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Poster(data.posterUrl, data.posterHeaders.orEmpty(), Modifier.width(180.dp).height(270.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(data.name, style = MaterialTheme.typography.headlineSmall)
                    val meta = listOfNotNull(
                        data.year?.toString(),
                        data.type.name,
                        data.duration?.let { "$it min" },
                        data.score?.toString(10)?.let { "★ $it" },
                        data.contentRating,
                        data.apiName,
                    )
                    Text(meta.joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    data.tags?.takeIf { it.isNotEmpty() }?.let { tags ->
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            tags.take(12).forEach { AssistChip(onClick = {}, label = { Text(it) }) }
                        }
                    }
                    BookmarkButton(
                        Library.Entry(
                            apiName = data.apiName, url = data.url, name = data.name,
                            posterUrl = data.posterUrl, posterHeaders = data.posterHeaders.orEmpty(),
                            type = data.type.name, year = data.year,
                        ),
                    )
                    data.plot?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    when (data) {
                        is MovieLoadResponse -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MovieButtons(data.apiName, Playable(data.name, data.dataUrl, downloadedFile(data.apiName, data.dataUrl)), onPlay)
                            val key = WatchProgress.key(data.apiName, data.dataUrl)
                            OutlinedButton(onClick = { onDownload(key, data.name, data.dataUrl) }) {
                                Text(com.lagradost.cloudstream4.downloads.downloadLabel(com.lagradost.cloudstream4.downloads.Downloads.get(key))
                                    .let { if (it == "⤓") "⤓  Download" else it })
                            }
                        }
                        is LiveStreamLoadResponse -> Button(onClick = { onPlay(listOf(Playable(data.name, data.dataUrl)), 0) }) { Text("▶  Watch live") }
                        is TorrentLoadResponse -> Text("Torrent sources aren't supported on desktop yet.", color = MaterialTheme.colorScheme.error)
                        else -> {}
                    }
                }
            }
        }
        if (episodeGroups.isNotEmpty()) {
            item {
                Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider()
                    Text("Episodes (${episodes.size})", style = MaterialTheme.typography.titleMedium)
                    if (episodeGroups.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        episodeGroups.keys.forEach { g ->
                            FilterChip(selected = g == group, onClick = { group = g }, label = { Text(g.ifBlank { "All" }) })
                        }
                    }
                    if (seasons.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        seasons.forEach { s -> FilterChip(selected = s == season, onClick = { season = s }, label = { Text("Season $s") }) }
                    }
                    if (shown.isNotEmpty()) OutlinedButton(onClick = { confirmSeason = true }) {
                        Text(if (season != null) "⤓  Download season $season" else "⤓  Download all episodes")
                    }
                }
            }
            val playables = shown.map { ep -> Playable("${data.name} · ${episodeLabel(ep)}", ep.data, downloadedFile(data.apiName, ep.data)) }
            itemsIndexed(shown) { i, ep ->
                val label = episodeLabel(ep)
                val progress = WatchProgress.get(WatchProgress.key(data.apiName, ep.data))
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onPlay(playables, i) },
                ) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ep.posterUrl != null) Poster(ep.posterUrl, emptyMap(), Modifier.width(128.dp).height(72.dp))
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.titleSmall)
                            ep.description?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
                        }
                        val key = WatchProgress.key(data.apiName, ep.data)
                        TextButton(onClick = { onDownload(key, playables[i].title, ep.data) }) {
                            Text(com.lagradost.cloudstream4.downloads.downloadLabel(com.lagradost.cloudstream4.downloads.Downloads.get(key)))
                        }
                        Text("▶", style = MaterialTheme.typography.titleLarge)
                    }
                    if (progress != null && progress.durationMs > 0) LinearProgressIndicator(
                        { (progress.positionMs.toFloat() / progress.durationMs).coerceIn(0f, 1f) }, Modifier.fillMaxWidth(),
                    )
                }
            }
            if (shown.isEmpty()) item { Text("No episodes listed.", modifier = Modifier.padding(8.dp)) }
        }
        data.recommendations?.takeIf { it.isNotEmpty() }?.let { recs ->
            item { Box(Modifier.padding(top = 16.dp)) { PosterRow("Recommended", recs, false, onOpen) } }
        }
    }
    if (confirmSeason) {
        val items = shown.mapIndexed { i, ep ->
            com.lagradost.cloudstream4.downloads.Downloads.SeasonItem(WatchProgress.key(data.apiName, ep.data), "${data.name} · ${episodeLabel(ep)}", ep.data)
        }
        val waiting = items.count { com.lagradost.cloudstream4.downloads.Downloads.get(it.id).let { e ->
            e == null || e.status == com.lagradost.cloudstream4.downloads.DownloadStatus.Failed ||
                (e.status == com.lagradost.cloudstream4.downloads.DownloadStatus.Done && !e.isPlayable()) } }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmSeason = false },
            title = { Text(if (season != null) "Download season $season?" else "Download all episodes?") },
            text = {
                Text(
                    if (waiting == 0) "Every episode here is already downloaded or in the Downloads queue."
                    else "$waiting of ${items.size} episodes will be queued, 2 downloading at a time. Each picks its own " +
                        "source when it starts, at your preferred resolution " +
                        "(${com.lagradost.cloudstream4.player.Resolution.label(com.lagradost.cloudstream4.player.PlayerSettings.preferredResolution)}), " +
                        "and tries another source if one fails. Follow them in the Downloads tab."
                )
            },
            confirmButton = {
                Button(enabled = waiting > 0, onClick = {
                    com.lagradost.cloudstream4.downloads.Downloads.startSeason(
                        data.apiName, data.url, data.name, data.posterUrl, data.posterHeaders.orEmpty(), items,
                    )
                    confirmSeason = false
                }) { Text("Download $waiting") }
            },
            dismissButton = { TextButton(onClick = { confirmSeason = false }) { Text("Cancel") } },
        )
    }
}

private fun episodeLabel(ep: Episode) = buildString {
    ep.season?.let { append("S$it ") }
    ep.episode?.let { append("E$it  ") }
    append(ep.name ?: "Episode ${ep.episode ?: ""}")
}.trim()

@Composable
private fun MovieButtons(apiName: String, item: Playable, onPlay: (List<Playable>, Int) -> Unit) {
    val resume = WatchProgress.resumeAt(WatchProgress.key(apiName, item.data))
    Button(onClick = { onPlay(listOf(item), 0) }) {
        Text(if (resume > 0) "▶  Resume from ${com.lagradost.cloudstream4.player.formatTime(resume)}" else "▶  Play")
    }
}

@Composable
fun Poster(url: String?, headers: Map<String, String>, modifier: Modifier) {
    val context = LocalPlatformContext.current
    val request = remember(url, headers) {
        ImageRequest.Builder(context).data(url)
            .httpHeaders(NetworkHeaders.Builder().apply { headers.forEach { (k, v) -> set(k, v) } }.build())
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(8.dp)),
    )
}

/** Android's "select source" dialog: links arrive one by one, pick one to play. */
@Composable
private fun LinksDialog(api: MainAPI, item: Playable, onDismiss: () -> Unit) {
    val links = remember(item) { mutableStateListOf<ExtractorLink>() }
    val subs = remember(item) { mutableStateListOf<SubtitleFile>() }
    var done by remember(item) { mutableStateOf(false) }
    var error by remember(item) { mutableStateOf<String?>(null) }
    var status by remember(item) { mutableStateOf<String?>(null) }
    val players = ExternalPlayer.available

    LaunchedEffect(item) {
        attempt {
            val lock = Any() // callbacks arrive from several threads at once
            Providers.loadLinks(api, item.data, onSubtitle = { s -> synchronized(lock) { subs.add(s) } }) { l -> synchronized(lock) { links.add(l) } }
        }.onFailure { error = it.short() }
        done = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.width(620.dp).heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!done) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    "${links.size} sources, ${subs.size} subtitles" + if (!done) " — still searching…" else "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (players.isEmpty()) Text(
                    "No video player found. Install VLC, IINA or mpv to play; you can still copy links.",
                    color = MaterialTheme.colorScheme.error,
                )
                error?.let { Text("Provider error: $it", color = MaterialTheme.colorScheme.error) }
                if (done && links.isEmpty()) Text("No playable sources found.")
                status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(links.sortedByDescending { it.quality }) { link ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(link.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                listOfNotNull(
                                    link.source,
                                    link.quality.takeIf { it > 0 }?.let { "${it}p" },
                                    link.type.name,
                                ).joinToString("  ·  "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                players.forEach { p ->
                                    Button(onClick = {
                                        status = ExternalPlayer.play(p, link, item.title, subs).fold(
                                            { "Opened in ${p.kind.label}" }, { "Couldn't start ${p.kind.label}: ${it.short()}" },
                                        )
                                    }) { Text("▶ ${p.kind.label}") }
                                }
                                OutlinedButton(onClick = { ExternalPlayer.copy(link.url); status = "Link copied" }) { Text("Copy link") }
                            }
                            HorizontalDivider(Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
