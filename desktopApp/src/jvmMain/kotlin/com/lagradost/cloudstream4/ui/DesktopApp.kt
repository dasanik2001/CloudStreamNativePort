package com.lagradost.cloudstream4.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.downloads.DownloadStatus
import com.lagradost.cloudstream4.downloads.Downloads
import com.lagradost.cloudstream4.player.ExternalPlayer
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import com.lagradost.cloudstream4.plugins.DesktopRuntime
import com.lagradost.cloudstream4.rememberAppSettings
import com.lagradost.cloudstream4.theme.perfToColor
import com.mihon.presentation.settings.collectAsState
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

internal sealed class AppShortcut {
    data class SelectTab(val tab: Tab) : AppShortcut()
    data object NavigateBack : AppShortcut()
}

/** Global desktop keyboard navigation: Ctrl/Cmd+K for Search, Ctrl/Cmd+1..6 for tabs, Alt+Left/Esc for Back. */
internal fun resolveAppShortcut(
    type: KeyEventType,
    key: Key,
    modPressed: Boolean,
    altPressed: Boolean,
    hasDetailsOpen: Boolean,
): AppShortcut? {
    if (type != KeyEventType.KeyDown) return null
    if (modPressed) {
        return when (key) {
            Key.K -> AppShortcut.SelectTab(Tab.Search)
            Key.One -> AppShortcut.SelectTab(Tab.Home)
            Key.Two -> AppShortcut.SelectTab(Tab.Search)
            Key.Three -> AppShortcut.SelectTab(Tab.Library)
            Key.Four -> AppShortcut.SelectTab(Tab.Downloads)
            Key.Five -> AppShortcut.SelectTab(Tab.Extensions)
            Key.Six -> AppShortcut.SelectTab(Tab.Settings)
            else -> null
        }
    }
    if (hasDetailsOpen && (key == Key.Escape || (altPressed && key == Key.DirectionLeft))) {
        return AppShortcut.NavigateBack
    }
    return null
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

    val activeDownloads = Downloads.entries.count {
        it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued
    }

    Row(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            val action = resolveAppShortcut(
                type = e.type,
                key = e.key,
                modPressed = e.isCtrlPressed || e.isMetaPressed,
                altPressed = e.isAltPressed,
                hasDetailsOpen = stack.isNotEmpty(),
            ) ?: return@onPreviewKeyEvent false
            when (action) {
                is AppShortcut.SelectTab -> { tab = action.tab; stack.clear() }
                AppShortcut.NavigateBack -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            }
            true
        },
    ) {
        NavigationRail(
            header = {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.padding(top = 8.dp, bottom = 6.dp).size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            "CS",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            },
        ) {
            Tab.entries.forEach { t ->
                NavigationRailItem(
                    selected = tab == t && stack.isEmpty(),
                    onClick = { tab = t; stack.clear() },
                    modifier = Modifier.handCursor(),
                    icon = {
                        if (t == Tab.Downloads && activeDownloads > 0) {
                            BadgedBox(badge = { Badge { Text("$activeDownloads") } }) {
                                Text(t.icon, style = MaterialTheme.typography.titleLarge)
                            }
                        } else {
                            Text(t.icon, style = MaterialTheme.typography.titleLarge)
                        }
                    },
                    label = { Text(t.label) },
                )
            }
            Spacer(Modifier.weight(1f))
            if (Startup.loading || com.lagradost.cloudstream4.player.Vlc.state == com.lagradost.cloudstream4.player.Vlc.State.Loading) {
                Column(
                    Modifier.padding(bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        if (Startup.loading) "Plugins" else "Player",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        VerticalDivider()
        Box(Modifier.weight(1f).fillMaxSize()) {
            val top = stack.lastOrNull()
            when {
                top != null -> DetailsScreen(
                    top,
                    onBack = { stack.removeAt(stack.lastIndex) },
                    onOpen = open,
                    onGoToDownloads = { stack.clear(); tab = Tab.Downloads },
                )
                // Library, Downloads, Extensions, and Settings don't need extensions loaded first.
                Startup.loading && (tab == Tab.Home || tab == Tab.Search) -> StartupSkeletonScreen()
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

/** Full-window skeleton grid shown on Home/Search while extensions finish loading at startup. */
@Composable
private fun StartupSkeletonScreen() {
    Column(Modifier.fillMaxSize()) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = DESKTOP_VERTICAL_CARD_MIN),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Loading installed extensions…", style = MaterialTheme.typography.titleMedium)
                }
            }
            items(18) { SkeletonPosterTile() }
        }
    }
}

private val THEME_MODES = listOf(
    "System" to "System",
    "Black" to "Dark",
    "Amoled" to "AMOLED",
    "Light" to "Light",
    "Dracula" to "Dracula",
    "Lavender" to "Lavender",
    "SilentBlue" to "Silent Blue",
)

private val ACCENT_COLORS = listOf(
    "Normal" to "Indigo",
    "Blue" to "Blue",
    "CoolBlue" to "Cyan",
    "Purple" to "Purple",
    "Lavender" to "Lavender",
    "Pink" to "Pink",
    "Red" to "Red",
    "Orange" to "Orange",
    "Green" to "Teal",
    "GreenApple" to "Green",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen() {
    val appSettings = rememberAppSettings()
    val currentTheme by appSettings.ui.theme.collectAsState()
    val currentColor by appSettings.ui.primaryColor.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = 920.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

            // Appearance & Layout
            SettingsSectionCard("Appearance & Layout") {
                Text("Default browse layout", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Grid fills the whole application window across multiple columns; Rows uses horizontal carousels per section.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LayoutModeToggle(AppPrefs.browseLayout, AppPrefs::saveBrowseLayout)

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    THEME_MODES.forEach { (key, label) ->
                        FilterChip(
                            selected = currentTheme == key || (key == "Black" && currentTheme == "AmoledLight"),
                            onClick = { appSettings.ui.theme.set(key) },
                            label = { Text(label) },
                            modifier = Modifier.handCursor(),
                        )
                    }
                }

                Text("Accent color", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ACCENT_COLORS.forEach { (key, label) ->
                        val swatch = perfToColor(key).color
                        val selected = currentColor == key
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .border(if (selected) 2.dp else 0.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(999.dp))
                                .clickable { appSettings.ui.primaryColor.set(key) }
                                .handCursor(),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(Modifier.size(14.dp).clip(CircleShape).background(swatch))
                                Text(label, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // Playback & Player
            SettingsSectionCard("Playback & Player") {
                Text("Preferred resolution", style = MaterialTheme.typography.titleSmall)
                Text(
                    "The player starts with this resolution and its Sources list filters to it by default.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val res = com.lagradost.cloudstream4.player.Resolution
                    (listOf(2160, 1440, 1080, 720, 480, 360) + res.ALL).forEach { t ->
                        FilterChip(
                            selected = com.lagradost.cloudstream4.player.PlayerSettings.preferredResolution == t,
                            onClick = { com.lagradost.cloudstream4.player.PlayerSettings.savePreferredResolution(t) },
                            label = { Text(res.label(t)) },
                            modifier = Modifier.handCursor(),
                        )
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Switch(
                        checked = com.lagradost.cloudstream4.player.PlayerSettings.fastBuffering,
                        onCheckedChange = { com.lagradost.cloudstream4.player.PlayerSettings.saveFastBuffering(it) },
                        modifier = Modifier.handCursor(),
                    )
                    Column(Modifier.weight(1f)) {
                        Text("Multi-connection read-ahead", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Read ahead over ${com.lagradost.cloudstream4.player.StreamProxy.CONNECTIONS} connections at once. Off by default; try it on sources that buffer.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("In-app player", style = MaterialTheme.typography.titleSmall)
                Text(
                    when (com.lagradost.cloudstream4.player.Vlc.state) {
                        com.lagradost.cloudstream4.player.Vlc.State.Loading -> "Loading libVLC…"
                        com.lagradost.cloudstream4.player.Vlc.State.Ready -> "libVLC loaded from ${com.lagradost.cloudstream4.player.Vlc.libVlcPath}: videos play inside the app."
                        com.lagradost.cloudstream4.player.Vlc.State.Missing -> "libVLC not found. Install VLC to play inside the app; until then videos open in an external player."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("External video players", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                if (ExternalPlayer.available.isEmpty()) {
                    Text("None detected. Install VLC, IINA or mpv to use external playback.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                } else {
                    ExternalPlayer.available.forEach { Text("• ${it.kind.label}: ${it.path}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }

            // Network
            SettingsSectionCard("Network") {
                Text("DNS over HTTPS", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Looks up site addresses through this provider instead of your ISP, which gets past ISP blocks (errors like \"close_notify during handshake\").",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.lagradost.cloudstream4.network.DnsSettings.Provider.entries.forEach { p ->
                        FilterChip(
                            selected = com.lagradost.cloudstream4.network.DnsSettings.provider == p,
                            onClick = { com.lagradost.cloudstream4.network.DnsSettings.choose(p) },
                            label = { Text(p.label) },
                            modifier = Modifier.handCursor(),
                        )
                    }
                }
            }

            // Keyboard Shortcuts
            SettingsSectionCard("Keyboard Shortcuts") {
                Text("Navigation", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Ctrl+K  Search", "Ctrl+1..6  Switch tabs", "Alt+← / Esc  Back").forEach { StatusPill(it) }
                }
                Text("Player", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "Space / K  Play/Pause", "← / →  ±10 s", "↑ / ↓  Volume",
                        "M  Mute", "F  Full screen", "Z / X  Sub sync",
                        "R  Resize", "N  Next episode", "Esc  Back",
                    ).forEach { StatusPill(it) }
                }
            }

            // Storage & About
            SettingsSectionCard("Storage & About") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Data folder", style = MaterialTheme.typography.titleSmall)
                        Text(DesktopPlugins.root.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(
                        onClick = { runCatching { java.awt.Desktop.getDesktop().open(DesktopPlugins.root.toFile().also { it.mkdirs() }) } },
                        modifier = Modifier.handCursor(),
                    ) { Text("Open data folder") }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Loaded providers:", style = MaterialTheme.typography.bodyMedium)
                    StatusPill("${Providers.all().size}")
                }
                Text(
                    "CloudStream desktop port (GPL-3.0). Based on recloudstream/cloudstream.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

/** Shown if an episode is clicked before libVLC has finished loading in the background. */
@Composable
private fun PreparingPlayer(onCancel: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text("Preparing the video player…", color = Color.White)
            TextButton(onClick = onCancel, modifier = Modifier.handCursor()) { Text("Cancel") }
        }
    }
}
