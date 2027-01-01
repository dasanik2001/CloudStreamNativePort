package com.lagradost.cloudstream4.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import com.lagradost.cloudstream4.plugins.DesktopRepositoryManager
import com.lagradost.cloudstream4.rememberAppSettings
import com.lagradost.cloudstream4.viewmodels.AddRepositoryDialog
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction
import com.lagradost.cloudstream4.viewmodels.ExtensionsViewModel2
import com.lagradost.cloudstream4.viewmodels.Plugin
import com.lagradost.cloudstream4.viewmodels.PluginStatus
import com.lagradost.cloudstream4.viewmodels.Repository
import com.lagradost.cloudstream4.viewmodels.RepositoryStatus

/** The official repository the Android app suggests on first run. */
const val OFFICIAL_REPO = "https://raw.githubusercontent.com/recloudstream/extensions/master/repo.json"

private enum class PluginTabFilter(val label: String) { All("All"), Installed("Installed"), Available("Available") }

@Composable
fun ExtensionsScreen() {
    val settings = rememberAppSettings()
    val vm = viewModel { ExtensionsViewModel2(settings, DesktopRepositoryManager) }
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.onAction(ExtensionsAction.Init) }

    val repos = state.repositories.sorted.mapNotNull { state.repositories.data[it] }
    val selectedRepo = state.pluginFilter.repository
    val allPlugins = state.plugins.sorted.filter { it in state.plugins.filtered }.mapNotNull { state.plugins.data[it] }
    var tabFilter by remember { mutableStateOf(PluginTabFilter.All) }
    val installedCount = allPlugins.count { it.downloadLocation != null }
    val plugins = when (tabFilter) {
        PluginTabFilter.All -> allPlugins
        PluginTabFilter.Installed -> allPlugins.filter { it.downloadLocation != null }
        PluginTabFilter.Available -> allPlugins.filter { it.downloadLocation == null }
    }

    Row(Modifier.fillMaxSize()) {
        // Left: repositories sidebar
        Column(Modifier.width(300.dp).fillMaxHeight().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Repositories", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                StatusPill("${repos.size}")
            }
            Button(
                onClick = { vm.onAction(ExtensionsAction.SetRepositoryDialog(AddRepositoryDialog())) },
                modifier = Modifier.fillMaxWidth().handCursor(),
            ) {
                Text("+ Add repository")
            }
            if (repos.isEmpty()) {
                Text("No repositories yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(
                    onClick = { vm.onAction(ExtensionsAction.DownloadRepositoryWithDialog(OFFICIAL_REPO)) },
                    modifier = Modifier.fillMaxWidth().handCursor(),
                ) {
                    Text("Add official repository")
                }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    RepoCard(
                        "All repositories", null, selectedRepo == null, RepositoryStatus.Success,
                        "${state.plugins.state.downloadedAndEnabled} installed",
                    ) {
                        vm.onAction(ExtensionsAction.SelectRepository(null))
                    }
                }
                items(repos, key = { it.uuid }) { repo ->
                    val derived = state.plugins.state.repositories[repo.uuid]
                    RepoCard(
                        repo.info.name, repo, selectedRepo == repo.uuid, repo.status,
                        derived?.let { "${it.downloadedAndEnabled} of ${it.total} installed" },
                        onDelete = { vm.onAction(ExtensionsAction.DeleteRepository(repo.uuid)) },
                        onReload = { vm.onAction(ExtensionsAction.ReloadRepository(repo.uuid)) },
                    ) { vm.onAction(ExtensionsAction.SelectRepository(repo.uuid)) }
                }
            }
        }
        VerticalDivider()
        // Right: responsive multi-column extensions grid
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Extensions", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { vm.onAction(ExtensionsAction.UpdateAllPlugins) }, modifier = Modifier.handCursor()) {
                        Text("↻ Update all")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    var query by remember { mutableStateOf(state.pluginFilter.query.query) }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it; vm.onAction(ExtensionsAction.Search(it)) },
                        placeholder = { Text("Filter ${allPlugins.size} extensions…") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        trailingIcon = if (query.isNotEmpty()) {
                            { TextButton(onClick = { query = ""; vm.onAction(ExtensionsAction.Search("")) }, modifier = Modifier.handCursor()) { Text("✕") } }
                        } else null,
                        modifier = Modifier.weight(1f),
                    )
                    PluginTabFilter.entries.forEach { f ->
                        val count = when (f) {
                            PluginTabFilter.All -> allPlugins.size
                            PluginTabFilter.Installed -> installedCount
                            PluginTabFilter.Available -> allPlugins.size - installedCount
                        }
                        FilterChip(
                            selected = tabFilter == f,
                            onClick = { tabFilter = f },
                            label = { Text("${f.label} ($count)") },
                            modifier = Modifier.handCursor(),
                        )
                    }
                }
                state.updateAllPluginsDialog?.let { d ->
                    if (d.progress < d.total) {
                        LinearProgressIndicator({ d.progress.toFloat() / d.total.coerceAtLeast(1) }, Modifier.fillMaxWidth())
                    }
                    Text("Updated ${d.downloaded}, failed ${d.failed} of ${d.total}", style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider()

            if (plugins.isEmpty()) {
                CenteredMessage(
                    title = if (repos.isEmpty()) "No extensions yet" else "No matching extensions",
                    text = if (repos.isEmpty()) "Add a repository on the left to browse and install extensions."
                    else "Try clearing your filter or selecting another repository.",
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 380.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(plugins, key = { it.uuid }) { plugin ->
                        PluginCard(
                            plugin,
                            onInstall = { vm.onAction(ExtensionsAction.DownloadPlugin(plugin.uuid)) },
                            onDelete = { vm.onAction(ExtensionsAction.DeletePlugin(plugin.uuid)) },
                        )
                    }
                }
            }
        }
    }

    state.addDialog?.let { dialog -> AddRepoDialog(dialog, vm) }
}

@Composable
private fun RepoCard(
    title: String,
    repo: Repository?,
    selected: Boolean,
    status: RepositoryStatus,
    detail: String?,
    onDelete: (() -> Unit)? = null,
    onReload: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().handCursor().clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = if (selected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status is RepositoryStatus.Loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            }
            repo?.info?.url?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (status is RepositoryStatus.Failure) Text("Failed: ${status.cause.short()}", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
            if (onDelete != null || onReload != null) Row {
                onReload?.let { TextButton(onClick = it, modifier = Modifier.handCursor()) { Text("Reload") } }
                onDelete?.let { TextButton(onClick = it, modifier = Modifier.handCursor()) { Text("Remove", color = MaterialTheme.colorScheme.error) } }
            }
        }
    }
}

private val statusText = mapOf(0 to "Down", 2 to "Slow", 3 to "Beta")

@Composable
private fun PluginCard(plugin: Plugin, onInstall: () -> Unit, onDelete: () -> Unit) {
    val changes by DesktopPlugins.changes.collectAsState()
    val installed = plugin.downloadLocation != null
    val loaded = remember(changes, plugin.downloadLocation) { plugin.downloadLocation?.let(DesktopPlugins::isLoaded) == true }
    val loadError = remember(changes, plugin.downloadLocation) { plugin.downloadLocation?.let { DesktopPlugins.failures[it] } }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Poster(plugin.info.iconUrl, emptyMap(), Modifier.size(44.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(plugin.info.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (loaded) StatusPill("Active", containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
                    statusText[plugin.info.status]?.let { StatusPill(it) }
                }
                val meta = listOfNotNull(
                    "v${plugin.info.version}",
                    plugin.info.language,
                    plugin.info.tvTypes.takeIf { it.isNotEmpty() }?.joinToString { it.name },
                    plugin.info.authors.takeIf { it.isNotEmpty() }?.joinToString(),
                )
                Text(meta.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                plugin.info.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                when (val s = plugin.status) {
                    is PluginStatus.Downloading -> LinearProgressIndicator(
                        { s.total?.let { t -> s.progress.toFloat() / t.coerceAtLeast(1) } ?: 0f }, Modifier.fillMaxWidth().padding(top = 4.dp))
                    is PluginStatus.Failed -> Text(s.cause.short(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    PluginStatus.Idle -> if (loadError != null) {
                        Text("Can't run on desktop: $loadError", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (installed) {
                    if (plugin.source != null) OutlinedButton(onClick = onInstall, modifier = Modifier.handCursor()) { Text("Update") }
                    TextButton(onClick = onDelete, modifier = Modifier.handCursor()) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                } else if (plugin.status !is PluginStatus.Downloading) {
                    Button(onClick = onInstall, modifier = Modifier.handCursor()) { Text("Install") }
                }
            }
        }
    }
}

@Composable
private fun AddRepoDialog(dialog: AddRepositoryDialog, vm: ExtensionsViewModel2) {
    var url by remember { mutableStateOf(dialog.url) }
    AlertDialog(
        onDismissRequest = { vm.onAction(ExtensionsAction.SetRepositoryDialog(null)) },
        title = { Text("Add repository") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Paste a repository URL, a cloudstreamrepo:// link or a shortcode.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, modifier = Modifier.width(480.dp),
                    enabled = !dialog.loading)
                if (dialog.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                dialog.error?.let { Text(it.short(), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = url.isNotBlank() && !dialog.loading, onClick = { vm.onAction(ExtensionsAction.DownloadRepositoryWithDialog(url)) }, modifier = Modifier.handCursor()) {
                Text("Add")
            }
        },
        dismissButton = { TextButton(onClick = { vm.onAction(ExtensionsAction.SetRepositoryDialog(null)) }, modifier = Modifier.handCursor()) { Text("Cancel") } },
    )
}
