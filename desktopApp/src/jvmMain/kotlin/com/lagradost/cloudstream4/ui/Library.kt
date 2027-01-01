package com.lagradost.cloudstream4.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Bookmark statuses, the same five as Android's library. */
enum class WatchStatus(val label: String) {
    Watching("Watching"),
    PlanToWatch("Plan to watch"),
    OnHold("On hold"),
    Dropped("Dropped"),
    Completed("Completed"),
}

/** Bookmarked titles, saved in library.json next to the extensions. */
object Library {
    data class Entry(
        val apiName: String,
        val url: String,
        val name: String,
        val posterUrl: String? = null,
        val posterHeaders: Map<String, String> = emptyMap(),
        val type: String? = null,
        val year: Int? = null,
        val status: WatchStatus = WatchStatus.PlanToWatch,
        val updated: Long = System.currentTimeMillis(),
    ) {
        fun target() = DetailsTarget(apiName, url, name)
    }

    // Tolerates fields from newer versions, so an older app doesn't drop the whole library.
    private val mapper = jacksonObjectMapper()
        .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    private val file = DesktopPlugins.root.resolve("library.json")

    /** Most recently changed first. */
    val entries = mutableStateListOf<Entry>().apply {
        runCatching { addAll(mapper.readValue<List<Entry>>(file.toFile()).sortedByDescending { it.updated }) }
    }

    fun statusOf(apiName: String, url: String): WatchStatus? =
        entries.firstOrNull { it.apiName == apiName && it.url == url }?.status

    fun set(entry: Entry) {
        entries.removeAll { it.apiName == entry.apiName && it.url == entry.url }
        entries.add(0, entry.copy(updated = System.currentTimeMillis()))
        flush()
    }

    fun remove(apiName: String, url: String) {
        entries.removeAll { it.apiName == apiName && it.url == url }
        flush()
    }

    @Synchronized
    private fun flush() {
        runCatching {
            Files.createDirectories(file.parent)
            val tmp = file.resolveSibling("library.json.tmp")
            mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), entries.toList())
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}

/** "Add to library" on a title's page; shows the status once bookmarked. */
@Composable
fun BookmarkButton(entry: Library.Entry) {
    var open by remember { mutableStateOf(false) }
    val status = Library.statusOf(entry.apiName, entry.url)
    Column {
        OutlinedButton(onClick = { open = true }) {
            Text(if (status == null) "＋  Add to library" else "✓  ${status.label}  ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            WatchStatus.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text((if (s == status) "✓ " else "") + s.label) },
                    onClick = { Library.set(entry.copy(status = s)); open = false },
                )
            }
            if (status != null) {
                DropdownMenuItem(text = { Text("Remove from library") }, onClick = { Library.remove(entry.apiName, entry.url); open = false })
            }
        }
    }
}

/** Library tab: bookmarks grouped by status, like Android's library page. */
@Composable
fun LibraryScreen(onOpen: (DetailsTarget) -> Unit) {
    var filter by remember { mutableStateOf<WatchStatus?>(WatchStatus.Watching) }
    val counts = Library.entries.groupingBy { it.status }.eachCount()
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Library", style = MaterialTheme.typography.headlineSmall)
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text("All (${Library.entries.size})") })
            WatchStatus.entries.forEach { s ->
                FilterChip(selected = filter == s, onClick = { filter = s }, label = { Text("${s.label} (${counts[s] ?: 0})") })
            }
        }
        val shown = Library.entries.filter { filter == null || it.status == filter }
        if (shown.isEmpty()) {
            CenteredMessage(
                if (Library.entries.isEmpty()) "Nothing here yet. Open a title and use \"Add to library\"."
                else "No titles marked ${filter?.label}.",
            )
            return@Column
        }
        LazyVerticalGrid(GridCells.Adaptive(150.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shown, key = { "${it.apiName}|${it.url}" }) { e ->
                Column(Modifier.width(150.dp).clickable { onOpen(e.target()) }) {
                    Poster(e.posterUrl, e.posterHeaders, Modifier.fillMaxWidth().height(225.dp))
                    Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    Text(listOfNotNull(e.year?.toString(), e.apiName).joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
