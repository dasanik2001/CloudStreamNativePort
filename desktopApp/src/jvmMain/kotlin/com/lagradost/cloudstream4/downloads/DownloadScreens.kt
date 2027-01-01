package com.lagradost.cloudstream4.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream4.player.PlayerSettings
import com.lagradost.cloudstream4.player.Resolution
import com.lagradost.cloudstream4.ui.Poster
import com.lagradost.cloudstream4.ui.Providers
import com.lagradost.cloudstream4.ui.attempt
import com.lagradost.cloudstream4.ui.short
import java.io.File

/**
 * How season downloads find sources: every link the provider gives for an episode, plus an
 * English subtitle if one is offered. Called once at startup.
 */
fun installSourceFinder() {
    Downloads.sourceFinder = { apiName, data ->
        val api = Providers.byName(apiName) ?: throw java.io.IOException("$apiName isn't installed")
        val links = mutableListOf<ExtractorLink>()
        val subs = mutableListOf<SubtitleFile>()
        val lock = Any() // callbacks arrive from several threads at once
        runCatching {
            Providers.loadLinks(api, data, onSubtitle = { s -> synchronized(lock) { subs.add(s) } }) { l -> synchronized(lock) { links.add(l) } }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; if (links.isEmpty()) throw it }
        synchronized(lock) {
            links.distinctBy { it.url } to subs.firstOrNull { it.lang.startsWith("en", true) || it.lang.contains("English", true) }
        }
    }
}

/** What a download belongs to: the show (or movie) and its page. */
data class DownloadShow(
    val apiName: String,
    val url: String,
    val name: String,
    val posterUrl: String?,
    val posterHeaders: Map<String, String>,
)

/**
 * Android's "download" source picker: links arrive one by one; pick one to download. Sources at
 * your preferred resolution come first. An English subtitle, if offered, is saved next to the video.
 */
@Composable
fun DownloadDialog(api: MainAPI, show: DownloadShow, id: String, title: String, data: String, onDismiss: () -> Unit) {
    val links = remember(data) { mutableStateListOf<ExtractorLink>() }
    val subs = remember(data) { mutableStateListOf<SubtitleFile>() }
    var done by remember(data) { mutableStateOf(false) }
    var error by remember(data) { mutableStateOf<String?>(null) }

    LaunchedEffect(data) {
        attempt {
            val lock = Any() // callbacks arrive from several threads at once
            Providers.loadLinks(api, data, onSubtitle = { s -> synchronized(lock) { if (subs.none { it.url == s.url }) subs.add(s) } }) { l ->
                synchronized(lock) { if (links.none { it.url == l.url }) links.add(l) }
            }
        }.onFailure { error = it.short() }
        done = true
    }

    val usable = Resolution.sorted(links.filter(Downloads::supports), PlayerSettings.preferredResolution)
    val unsupported = links.size - usable.size
    val subtitle = subs.firstOrNull { it.lang.startsWith("en", true) || it.lang.contains("English", true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download: $title", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.width(620.dp).heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!done) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    buildString {
                        append("${usable.size} downloadable sources")
                        if (unsupported > 0) append(" ($unsupported more can only be streamed)")
                        if (subtitle != null) append(" · English subtitle included")
                        if (!done) append(" — still searching…")
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text("Provider error: $it", color = MaterialTheme.colorScheme.error) }
                if (done && usable.isEmpty()) Text("None of the sources can be downloaded.")
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(usable, key = { it.url }) { link ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(link.name.lines().first(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(link.source, Resolution.label(Resolution.tierOf(link)), if (link.type.name == "M3U8") "HLS" else "File")
                                        .joinToString("  ·  "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(onClick = {
                                Downloads.start(id, show.apiName, show.url, show.name, title, data, show.posterUrl, show.posterHeaders, link, subtitle)
                                onDismiss()
                            }) { Text("⤓ Download") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Short state for an episode row or movie page: "⤓", "45%", "✓ Downloaded", "Paused". */
fun downloadLabel(e: DownloadEntry?): String = when (e?.status) {
    null -> "⤓"
    DownloadStatus.Done -> if (File(e.file).isFile) "✓ Downloaded" else "⤓"
    DownloadStatus.Downloading -> e.fraction()?.let { "${(it * 100).toInt()}%" } ?: "Starting…"
    DownloadStatus.Queued -> "Queued"
    DownloadStatus.Paused -> "Paused"
    DownloadStatus.Failed -> "Failed"
}

/** The Downloads tab, like Android's: progress, pause/resume, play, show the file, delete. */
@Composable
fun DownloadsScreen(onPlay: (DownloadEntry) -> Unit) {
    var confirmDelete by remember { mutableStateOf<DownloadEntry?>(null) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Downloads", style = MaterialTheme.typography.headlineSmall)
                Text("Saved in ${Downloads.folder.absolutePath}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { Downloads.folder.mkdirs(); reveal(Downloads.folder, openFolder = true) }) { Text("Open folder") }
        }
        if (Downloads.entries.isEmpty()) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No downloads yet. Use ⤓ on an episode or \"Download\" on a movie.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Downloads.entries.toList(), key = { it.id }) { e -> DownloadRow(e, onPlay, onDelete = { confirmDelete = e }) }
        }
    }
    confirmDelete?.let { e ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete download?") },
            text = { Text("${e.title}\n\nThe file is removed from ${File(e.file).parent}.") },
            confirmButton = { Button(onClick = { Downloads.delete(e.id); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DownloadRow(e: DownloadEntry, onPlay: (DownloadEntry) -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Poster(e.posterUrl, e.posterHeaders, Modifier.width(64.dp).height(96.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(e.apiName, e.linkName.take(40), Resolution.label(Resolution.tierOf(e.quality))).joinToString("  ·  "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(statusLine(e), style = MaterialTheme.typography.bodySmall,
                    color = if (e.status == DownloadStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (e.status != DownloadStatus.Done) {
                    val f = e.fraction()
                    if (f != null) LinearProgressIndicator({ f }, Modifier.fillMaxWidth())
                    else if (e.status == DownloadStatus.Downloading) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) {
                when (e.status) {
                    DownloadStatus.Done -> {
                        Button(onClick = { onPlay(e) }, enabled = e.isPlayable()) { Text("▶ Play") }
                        TextButton(onClick = { reveal(File(e.file)) }) { Text("Show file") }
                    }
                    DownloadStatus.Downloading, DownloadStatus.Queued ->
                        OutlinedButton(onClick = { Downloads.pause(e.id) }) { Text("Pause") }
                    DownloadStatus.Paused, DownloadStatus.Failed ->
                        Button(onClick = { Downloads.resume(e.id) }) { Text(if (e.status == DownloadStatus.Failed) "Retry" else "Resume") }
                }
                TextButton(onClick = onDelete) { Text("Delete") }
            }
        }
    }
}

private fun statusLine(e: DownloadEntry): String {
    val size = if (e.bytesTotal > 0) "${mb(e.bytesDone)} of ${mb(e.bytesTotal)}" else mb(e.bytesDone)
    val parts = if (e.isHls && e.segmentsTotal > 0) "part ${e.segmentsDone} of ${e.segmentsTotal}, $size" else size
    return when (e.status) {
        DownloadStatus.Done -> "Downloaded · ${mb(File(e.file).takeIf { it.isFile }?.length() ?: e.bytesDone)}" +
            if (!File(e.file).isFile) " · file missing" else ""
        DownloadStatus.Downloading -> "Downloading · $parts" + (Downloads.speeds[e.id]?.let { " · ${mb(it)}/s" } ?: "")
        DownloadStatus.Queued -> "Waiting: 2 downloads run at a time"
        DownloadStatus.Paused -> "Paused · $parts"
        DownloadStatus.Failed -> "Failed: ${e.error ?: "unknown error"}"
    }
}

private fun mb(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.2f GB".format(bytes / (1L shl 30).toDouble())
    else -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
}

/** Shows a file in Finder / Explorer (or opens a folder). */
fun reveal(file: File, openFolder: Boolean = false) {
    runCatching {
        val os = System.getProperty("os.name").lowercase()
        when {
            openFolder -> java.awt.Desktop.getDesktop().open(file)
            os.contains("mac") -> ProcessBuilder("open", "-R", file.absolutePath).start()
            os.contains("win") -> ProcessBuilder("explorer.exe", "/select,", file.absolutePath).start()
            else -> java.awt.Desktop.getDesktop().open(file.parentFile)
        }
    }
}
