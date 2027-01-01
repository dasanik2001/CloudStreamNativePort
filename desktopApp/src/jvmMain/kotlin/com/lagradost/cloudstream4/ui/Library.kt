package com.lagradost.cloudstream4.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream4.compose.VERTICAL_ASPECT_RATIO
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

enum class LibrarySort(val label: String) {
    Recent("Recently updated"),
    Title("Title A–Z"),
    Year("Year (newest)"),
}

/** Pure filter + sort for the Library tab. */
internal fun filterAndSortLibrary(
    entries: List<Library.Entry>,
    status: WatchStatus?,
    query: String,
    sort: LibrarySort,
): List<Library.Entry> {
    val q = query.trim()
    val filtered = entries.filter { e ->
        (status == null || e.status == status) &&
            (q.isEmpty() || e.name.contains(q, ignoreCase = true) || e.apiName.contains(q, ignoreCase = true))
    }
    return when (sort) {
        LibrarySort.Recent -> filtered.sortedByDescending { it.updated }
        LibrarySort.Title -> filtered.sortedBy { it.name.lowercase() }
        LibrarySort.Year -> filtered.sortedWith(compareByDescending<Library.Entry> { it.year ?: Int.MIN_VALUE }.thenBy { it.name.lowercase() })
    }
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
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.handCursor()) {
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

/** Library tab: bookmarks grouped by status, with instant search and sorting. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(onOpen: (DetailsTarget) -> Unit) {
    var filter by remember { mutableStateOf<WatchStatus?>(null) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(LibrarySort.Recent) }
    var sortOpen by remember { mutableStateOf(false) }
    val counts = Library.entries.groupingBy { it.status }.eachCount()

    Column(Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Filter library…") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        trailingIcon = if (query.isNotEmpty()) {
                            { TextButton(onClick = { query = "" }, modifier = Modifier.handCursor()) { Text("✕") } }
                        } else null,
                        modifier = Modifier.width(260.dp),
                    )
                    Box {
                        OutlinedButton(onClick = { sortOpen = true }, modifier = Modifier.handCursor()) {
                            Text("Sort: ${sort.label}  ▾")
                        }
                        DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                            LibrarySort.entries.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text((if (s == sort) "✓ " else "") + s.label) },
                                    onClick = { sort = s; sortOpen = false },
                                )
                            }
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = filter == null,
                        onClick = { filter = null },
                        label = { Text("All (${Library.entries.size})") },
                        modifier = Modifier.handCursor(),
                    )
                    WatchStatus.entries.forEach { s ->
                        FilterChip(
                            selected = filter == s,
                            onClick = { filter = s },
                            label = { Text("${s.label} (${counts[s] ?: 0})") },
                            modifier = Modifier.handCursor(),
                        )
                    }
                }
            }
        }
        HorizontalDivider()

        val shown = filterAndSortLibrary(Library.entries.toList(), filter, query, sort)
        if (shown.isEmpty()) {
            CenteredMessage(
                title = if (Library.entries.isEmpty()) "Your library is empty" else "No matching titles",
                text = when {
                    Library.entries.isEmpty() -> "Open any movie, series, or anime and click \"Add to library\"."
                    query.isNotBlank() -> "No bookmarked titles match \"$query\"."
                    else -> "No titles marked ${filter?.label}."
                },
            )
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = DESKTOP_VERTICAL_CARD_MIN),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(shown, key = { "${it.apiName}|${it.url}" }) { e ->
                LibraryCard(e, showStatus = filter == null, onClick = { onOpen(e.target()) })
            }
        }
    }
}

@Composable
private fun LibraryCard(e: Library.Entry, showStatus: Boolean, onClick: () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val borderColor by animateColorAsState(if (hovered) MaterialTheme.colorScheme.primary else Color.Transparent, label = "libHover")

    Column(
        Modifier
            .fillMaxWidth()
            .hoverable(hover)
            .handCursor()
            .clip(RoundedCornerShape(12.dp))
            .border(2.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            Poster(e.posterUrl, e.posterHeaders, Modifier.fillMaxWidth().aspectRatio(VERTICAL_ASPECT_RATIO))
            if (showStatus) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xB8000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(e.status.label, color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(
            listOfNotNull(e.year?.toString(), e.apiName).joinToString("  ·  "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
