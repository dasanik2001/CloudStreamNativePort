package com.lagradost.cloudstream4.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.player.ExternalPlayer
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import com.lagradost.cloudstream4.plugins.DesktopRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Tab(val label: String, val icon: String) {
    Home("Home", "⌂"),
    Search("Search", "⌕"),
    Library("Library", "☆"),
    Downloads("Downloads", "⤓"),
    Extensions("Extensions", "⧉"),
    Settings("Settings", "⚙"),
}

/** Loads installed extensions once per app run. */
object Startup {
    var loading by mutableStateOf(true)
    private var started = false

    suspend fun run() {
        if (started) return
        started = true
        withContext(Dispatchers.IO) {
            DesktopRuntime.init()
            DesktopPlugins.loadAllInstalled()
        }
        loading = false
    }
}

@Composable
fun DesktopApp() {
    var tab by remember { mutableStateOf(Tab.Home) }
    // Details pages stack on top of the current tab, like Android's result fragment.
    val stack = remember { mutableStateListOf<DetailsTarget>() }
    // Outlives individual tabs, so a search keeps running while the player or another tab is open.
    val searchScope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        com.lagradost.cloudstream4.player.Vlc.warmUp()
        com.lagradost.cloudstream4.downloads.installSourceFinder()
        Startup.run()
    }

    val open: (com.lagradost.cloudstream3.SearchResponse) -> Unit = { stack.add(it.target()) }

    PlayerHost.request?.let { req ->
        val api = Providers.byName(req.apiName)
        val vlc = com.lagradost.cloudstream4.player.Vlc.state
        if (api != null && vlc == com.lagradost.cloudstream4.player.Vlc.State.Loading) {
            PreparingPlayer(onCancel = { PlayerHost.request = null })
            return
        }
        if (api != null && vlc == com.lagradost.cloudstream4.player.Vlc.State.Ready) {
            androidx.compose.runtime.key(req) {
                com.lagradost.cloudstream4.player.PlayerScreen(api, req.items, req.index, req.show, onClose = { PlayerHost.request = null })
            }
            return
        }
        PlayerHost.request = null
    }

    Row(Modifier.fillMaxSize()) {
        NavigationRail {
            Tab.entries.forEach { t ->
                NavigationRailItem(
                    selected = tab == t && stack.isEmpty(),
                    onClick = { tab = t; stack.clear() },
                    icon = { Text(t.icon, style = MaterialTheme.typography.titleLarge) },
                    label = { Text(t.label) },
                )
            }
        }
        VerticalDivider()
        Box(Modifier.weight(1f).fillMaxSize()) {
            val top = stack.lastOrNull()
            when {
                top != null -> DetailsScreen(top, onBack = { stack.removeAt(stack.lastIndex) }, onOpen = open,
                    onGoToDownloads = { stack.clear(); tab = Tab.Downloads })
                Startup.loading && tab != Tab.Extensions && tab != Tab.Settings && tab != Tab.Downloads -> CenteredMessage("Loading extensions…", loading = true)
                else -> when (tab) {
                    Tab.Home -> HomeScreen(open, onOpenTarget = { stack.add(it) }, onGoToExtensions = { tab = Tab.Extensions })
                    Tab.Search -> SearchScreen(open, searchScope)
                    Tab.Library -> LibraryScreen(onOpen = { stack.add(it) })
                    Tab.Downloads -> com.lagradost.cloudstream4.downloads.DownloadsScreen(onPlay = { e ->
                        PlayerHost.request = PlayerRequest(
                            e.apiName, listOf(Playable(e.title, e.data, e.file)), 0,
                            com.lagradost.cloudstream4.player.WatchProgress.ShowInfo(e.apiName, e.showUrl, e.showName, e.posterUrl, e.posterHeaders),
                        )
                    })
                    Tab.Extensions -> ExtensionsScreen()
                    Tab.Settings -> SettingsScreen()
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Text("Video players found", style = MaterialTheme.typography.titleMedium)
        if (ExternalPlayer.available.isEmpty()) Text("None. Install VLC, IINA or mpv to play videos.", color = MaterialTheme.colorScheme.error)
        ExternalPlayer.available.forEach { Text("• ${it.kind.label}: ${it.path}", style = MaterialTheme.typography.bodySmall) }
        Text("In-app player", style = MaterialTheme.typography.titleMedium)
        Text(
            if (com.lagradost.cloudstream4.player.Vlc.state == com.lagradost.cloudstream4.player.Vlc.State.Loading) "Loading libVLC…"
            else if (com.lagradost.cloudstream4.player.Vlc.state == com.lagradost.cloudstream4.player.Vlc.State.Ready) "libVLC loaded from ${com.lagradost.cloudstream4.player.Vlc.libVlcPath}: videos play inside the app."
            else "libVLC not found. Install VLC to play inside the app; until then videos open in an external player.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Preferred resolution", style = MaterialTheme.typography.titleMedium)
        Text("The player starts with this resolution and its Sources list shows only these, unless you pick another.",
            style = MaterialTheme.typography.bodySmall)
        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val res = com.lagradost.cloudstream4.player.Resolution
            (listOf(2160, 1440, 1080, 720, 480, 360) + res.ALL).forEach { t ->
                androidx.compose.material3.FilterChip(
                    selected = com.lagradost.cloudstream4.player.PlayerSettings.preferredResolution == t,
                    onClick = { com.lagradost.cloudstream4.player.PlayerSettings.savePreferredResolution(t) },
                    label = { Text(res.label(t)) },
                )
            }
        }
        Text("Buffering", style = MaterialTheme.typography.titleMedium)
        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            androidx.compose.material3.Switch(
                checked = com.lagradost.cloudstream4.player.PlayerSettings.fastBuffering,
                onCheckedChange = { com.lagradost.cloudstream4.player.PlayerSettings.saveFastBuffering(it) },
            )
            Text("  Read ahead over ${com.lagradost.cloudstream4.player.StreamProxy.CONNECTIONS} connections at once, for less buffering. " +
                "Off by default; try it on a source that buffers, and turn it off if it plays slower.", style = MaterialTheme.typography.bodySmall)
        }
        Text("Player shortcuts: Space play/pause · ←/→ 10 s · ↑/↓ volume · M mute · F full screen · Z/X subtitle sync · R resize · N next · Esc back",
            style = MaterialTheme.typography.bodySmall)
        Text("Data folder", style = MaterialTheme.typography.titleMedium)
        Text(DesktopPlugins.root.toString(), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { runCatching { java.awt.Desktop.getDesktop().open(DesktopPlugins.root.toFile().also { it.mkdirs() }) } }) {
            Text("Open data folder")
        }
        if (WindowsShortcuts.supported) {
            var hasDesktop by remember { mutableStateOf(WindowsShortcuts.hasDesktopShortcut()) }
            var hasStartMenu by remember { mutableStateOf(WindowsShortcuts.hasStartMenuShortcut()) }
            var shortcutStatus by remember { mutableStateOf<String?>(null) }
            Text("Shortcuts", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val r = if (hasDesktop) WindowsShortcuts.removeDesktopShortcut() else WindowsShortcuts.addDesktopShortcut()
                    hasDesktop = WindowsShortcuts.hasDesktopShortcut()
                    shortcutStatus = r.fold(
                        { if (hasDesktop) "Desktop shortcut added." else "Desktop shortcut removed." },
                        { "Couldn't update Desktop shortcut: ${it.short()}" },
                    )
                }) {
                    Text(if (hasDesktop) "Remove Desktop shortcut" else "Add Desktop shortcut")
                }
                OutlinedButton(onClick = {
                    val r = if (hasStartMenu) WindowsShortcuts.removeStartMenuShortcut() else WindowsShortcuts.addStartMenuShortcut()
                    hasStartMenu = WindowsShortcuts.hasStartMenuShortcut()
                    shortcutStatus = r.fold(
                        { if (hasStartMenu) "Added to Start Menu (Windows Search)." else "Removed from Start Menu." },
                        { "Couldn't update Start Menu shortcut: ${it.short()}" },
                    )
                }) {
                    Text(if (hasStartMenu) "Remove from Start Menu" else "Add to Start Menu")
                }
            }
            shortcutStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Text("Loaded providers: ${Providers.all().size}", style = MaterialTheme.typography.bodyMedium)
        Text(
            "CloudStream desktop port (GPL-3.0). Based on recloudstream/cloudstream.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Shown if an episode is clicked before libVLC has finished loading in the background. */
@Composable
private fun PreparingPlayer(onCancel: () -> Unit) {
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            androidx.compose.material3.CircularProgressIndicator()
            Text("Preparing the video player…", color = androidx.compose.ui.graphics.Color.White)
            androidx.compose.material3.TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}
