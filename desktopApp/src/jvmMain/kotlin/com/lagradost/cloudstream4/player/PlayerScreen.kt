package com.lagradost.cloudstream4.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.ui.Playable
import com.lagradost.cloudstream4.ui.Providers
import com.lagradost.cloudstream4.ui.short
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** The app window, so the player can go full screen. */
val LocalAppWindowState = compositionLocalOf<WindowState?> { null }

/** Same choices as the Android player's resize button. */
enum class ResizeMode(val label: String) { Fit("Fit"), Fill("Zoom"), Stretch("Stretch") }

private val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private const val SKIP_MS = 10_000L

private enum class Panel { None, Sources, Subtitles, Audio, Speed }

/**
 * Full-window player, modelled on the Android player: auto-picks the best source when links have
 * loaded, with sources, subtitles (+ sync), audio track, speed, resize, skip, next episode,
 * full screen and keyboard shortcuts.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun PlayerScreen(api: MainAPI, items: List<Playable>, startIndex: Int, show: WatchProgress.ShowInfo?, onClose: () -> Unit) {
    var index by remember { mutableIntStateOf(startIndex) }
    val item = items[index]
    val vlc = remember { VlcPlayer() }
    val window = LocalAppWindowState.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    val links = remember(item) { mutableStateListOf<ExtractorLink>() }
    val subs = remember(item) { mutableStateListOf<SubtitleFile>() }
    val triedUrls = remember(item) { mutableStateListOf<String>() }
    var linksDone by remember(item) { mutableStateOf(false) }
    var linksError by remember(item) { mutableStateOf<String?>(null) }
    var current by remember(item) { mutableStateOf<ExtractorLink?>(null) }
    var currentSub by remember(item) { mutableStateOf<SubtitleFile?>(null) }
    var subDelayMs by remember { mutableLongStateOf(0) }
    var rate by remember { mutableFloatStateOf(1f) }
    var volume by remember { mutableIntStateOf(100) }
    var muted by remember { mutableStateOf(false) }
    var resize by remember { mutableStateOf(ResizeMode.Fit) }
    var panel by remember { mutableStateOf(Panel.None) }
    var showControls by remember { mutableStateOf(true) }
    var lastMove by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var toast by remember { mutableStateOf<String?>(null) }
    // Resolution shown in the Sources list: the saved default until changed for this title.
    var sourceFilter by remember(item) { mutableIntStateOf(PlayerSettings.preferredResolution) }
    var seekPreview by remember { mutableStateOf<Float?>(null) }
    val progressKey = WatchProgress.key(api.name, item.data)
    val progress = remember { EpisodeProgressTracker() }

    fun flash(text: String) { toast = text; lastMove = System.currentTimeMillis() }

    fun play(link: ExtractorLink, keepPosition: Boolean) {
        val at = if (keepPosition) vlc.timeMs else WatchProgress.resumeAt(progressKey)
        progress.switchTo(progressKey, item.title, show, vlc.timeMs, vlc.lengthMs)
        current = link
        if (link.url !in triedUrls) triedUrls.add(link.url)
        val headers = StreamProxy.effectiveStreamHeaders(link)
        val dohEnabled = com.lagradost.cloudstream4.network.DnsSettings.provider != com.lagradost.cloudstream4.network.DnsSettings.Provider.None
        val readAhead = PlayerSettings.fastBuffering
        val proxied = if (StreamProxy.shouldProxyStream(link, headers, readAhead, dohEnabled)) {
            StreamProxy.urlFor(link, headers, readAhead = readAhead)
        } else null
        vlc.open(
            url = proxied ?: link.url,
            referer = headers.entries.firstOrNull { it.key.equals("referer", true) }?.value,
            userAgent = headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value,
            startAtMs = at,
            audioTracks = link.audioTracks.map { it.url },
            // Only disable libVLC's prefetch when multi-connection read-ahead is buffering for us.
            isStream = (proxied != null && readAhead) || link.type == ExtractorLinkType.M3U8 || link.type == ExtractorLinkType.DASH,
        )
        vlc.setRate(rate)
        if (at > 0 && !keepPosition) flash("Resumed at ${formatTime(at)}")
    }

    fun selectSubtitle(sub: SubtitleFile?) {
        currentSub = sub
        if (sub == null) { vlc.setSubtitleTrack(-1); return }
        scope.launch {
            val file = com.lagradost.cloudstream4.ui.attempt { downloadSubtitle(sub) }.getOrElse { flash("Subtitle failed: ${it.short()}"); return@launch }
            vlc.setSubtitleFile(file)
            vlc.setSubtitleDelayMs(subDelayMs)
            flash("Subtitles: ${sub.lang}")
        }
    }

    fun nextSource() {
        val sorted = Resolution.sorted(links, PlayerSettings.preferredResolution)
        val i = sorted.indexOf(current)
        sorted.getOrNull(i + 1)?.let { play(it, keepPosition = false); flash("Trying ${it.name}") } ?: flash("No more sources")
    }

    fun toggleFullscreen() {
        window ?: return
        window.placement = if (window.placement == WindowPlacement.Fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen
    }

    fun close() {
        progress.save(vlc.timeMs, vlc.lengthMs)
        if (window?.placement == WindowPlacement.Fullscreen) window.placement = WindowPlacement.Floating
        onClose()
    }

    // Load links for the current item; start with the best one once loading finishes
    // (or after a few seconds if some already arrived), like Android's source picker.
    LaunchedEffect(item) {
        // A downloaded episode plays from its file (and its saved subtitle), without the provider.
        val local = item.localFile?.let(::File)?.takeIf { it.isFile }
        if (local != null) {
            links.add(newExtractorLink("Downloaded", "Downloaded file", local.toURI().toString(), ExtractorLinkType.VIDEO))
            com.lagradost.cloudstream4.downloads.Downloads.get(progressKey)?.subtitleFile?.let(::File)?.takeIf { it.isFile }
                ?.let { subs.add(newSubtitleFile("English", it.toURI().toString())) }
            linksDone = true
            play(links.first(), keepPosition = false)
            return@LaunchedEffect
        }
        val job = launch {
            com.lagradost.cloudstream4.ui.attempt {
                // Extensions report from several threads at once; checking and adding under one lock
                // stops a "ConcurrentModificationException" crash (seen with CineStream on Next).
                val lock = Any()
                Providers.loadLinks(api, item.data, onSubtitle = { s -> synchronized(lock) { if (subs.none { it.url == s.url }) subs.add(s) } }) { l ->
                    synchronized(lock) { if (links.none { it.url == l.url }) links.add(l) } // extensions often list the same file more than once
                }
            }.onFailure { linksError = it.short() }
            linksDone = true
        }
        // Start as soon as a source at the preferred resolution arrives (after a short wait for
        // others), otherwise when loading ends, falling back to the nearest resolution.
        val pref = PlayerSettings.preferredResolution
        fun hasPreferred() = pref == Resolution.ALL || links.any { Resolution.tierOf(it) == pref }
        var waited = 0
        while (current == null && !linksDone && (!hasPreferred() || waited < 3000) && waited < 20_000) { delay(200); waited += 200 }
        if (current == null) Resolution.sorted(links, pref).firstOrNull()?.let { play(it, keepPosition = false) }
        job.join()
        if (current == null) Resolution.sorted(links, pref).firstOrNull()?.let { play(it, keepPosition = false) }
    }
    // Default subtitle: English if the provider has it (Android's default subtitle language).
    LaunchedEffect(item, subs.size, current) {
        if (current != null && currentSub == null) subs.firstOrNull { it.lang.startsWith("en", true) || it.lang.contains("English", true) }
            ?.let { selectSubtitle(it) }
    }
    // Save progress every 5 s, and hide controls after 3 s without mouse movement.
    LaunchedEffect(item) {
        while (true) {
            delay(1000)
            if (vlc.checkSeekStall()) flash("Source stalled after seeking, reconnecting…")
            if (vlc.isPlaying && vlc.timeMs / 1000 % 5 == 0L) progress.save(vlc.timeMs, vlc.lengthMs)
            if (vlc.isPlaying && panel == Panel.None && System.currentTimeMillis() - lastMove > 3000) showControls = false
            if (toast != null && System.currentTimeMillis() - lastMove > 2500) toast = null
        }
    }
    // If a source fails before producing a single video frame, automatically advance to the next
    // untried source. Once playback has started (frame > 0), keep Retry / Try next source manual.
    var retries by remember(current) { mutableIntStateOf(0) }
    LaunchedEffect(vlc.isPlaying, vlc.buffering) { if (vlc.isPlaying && !vlc.buffering) retries = 0 }
    LaunchedEffect(vlc.error, current, links.size) {
        if (vlc.error != null && vlc.frame == 0 && triedUrls.size < 8) {
            val next = StreamProxy.nextUntriedSource(links, PlayerSettings.preferredResolution, triedUrls.toSet())
            if (next != null) {
                flash("Source failed, trying ${next.name.lines().first()}")
                play(next, keepPosition = false)
            }
        }
    }
    LaunchedEffect(vlc.ended) {
        if (vlc.ended) {
            progress.save(vlc.lengthMs, vlc.lengthMs)
            // The old video can end while the next episode's sources are still loading.
            if (progress.currentKey == progressKey && index + 1 < items.size) { index++; flash("Next: ${items[index].title}") }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // Keep the screen awake while a video plays (or buffers mid-play); paused, failed or closed lets it sleep.
    val keepAwake = vlc.isPlaying || (vlc.buffering && current != null && vlc.error == null)
    LaunchedEffect(keepAwake) { KeepAwake.set(keepAwake) }
    DisposableEffect(Unit) { onDispose { KeepAwake.set(false); StreamProxy.closeAll(); progress.save(vlc.timeMs, vlc.lengthMs); vlc.release() } }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus).focusable()
            .onPointerEvent(PointerEventType.Move) { showControls = true; lastMove = System.currentTimeMillis() }
            // Clicking a control would otherwise leave keyboard focus nowhere near the player.
            .onPointerEvent(PointerEventType.Release) { focus.requestFocus() }
            // Preview: the player sees shortcuts before the focused control does, so Space toggles
            // playback instead of pressing the last-clicked button, and arrows seek instead of
            // moving a slider.
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                showControls = true; lastMove = System.currentTimeMillis()
                when (e.key) {
                    Key.Spacebar, Key.K -> { vlc.togglePause(); true }
                    Key.DirectionLeft, Key.J -> { vlc.seekBy(-SKIP_MS); flash("-10 s"); true }
                    Key.DirectionRight, Key.L -> { vlc.seekBy(SKIP_MS); flash("+10 s"); true }
                    Key.DirectionUp -> { volume = (volume + 10).coerceAtMost(200); vlc.setVolume(volume); flash("Volume $volume%"); true }
                    Key.DirectionDown -> { volume = (volume - 10).coerceAtLeast(0); vlc.setVolume(volume); flash("Volume $volume%"); true }
                    Key.M -> { muted = !muted; vlc.setMute(muted); flash(if (muted) "Muted" else "Unmuted"); true }
                    Key.F -> { toggleFullscreen(); true }
                    Key.N -> { if (index + 1 < items.size) index++; true }
                    Key.Z -> { subDelayMs -= 100; vlc.setSubtitleDelayMs(subDelayMs); flash("Subtitle delay ${subDelayMs} ms"); true }
                    Key.X -> { subDelayMs += 100; vlc.setSubtitleDelayMs(subDelayMs); flash("Subtitle delay ${subDelayMs} ms"); true }
                    Key.R -> { resize = ResizeMode.entries[(resize.ordinal + 1) % ResizeMode.entries.size]; flash(resize.label); true }
                    Key.Escape -> {
                        when {
                            panel != Panel.None -> panel = Panel.None
                            window?.placement == WindowPlacement.Fullscreen -> window.placement = WindowPlacement.Floating
                            else -> close()
                        }
                        true
                    }
                    else -> false
                }
            },
    ) {
        VideoSurface(vlc, resize, Modifier.fillMaxSize().clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
        ) { if (panel != Panel.None) panel = Panel.None else vlc.togglePause(); focus.requestFocus() })

        // Centre status: loading links, buffering, errors.
        val status = when {
            current == null && !linksDone -> "Loading sources… (${links.size} found)"
            current == null && links.isEmpty() -> linksError?.let { "No sources: $it" } ?: "No playable sources found"
            vlc.buffering && retries > 0 -> "Reconnecting to this source…"
            vlc.error != null -> vlc.error
            else -> null
        }
        if (status != null || (vlc.buffering && current != null)) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (vlc.error == null && !(linksDone && links.isEmpty())) CircularProgressIndicator()
                status?.let { Text(it, color = Color.White) }
                if (vlc.error != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { nextSource() }) { Text("Try next source") }
                    Button(onClick = { retries++; vlc.retry() }) { Text("Retry") }
                }
            }
        }
        toast?.let {
            Text(it, color = Color.White, modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp)
                .background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
        }

        AnimatedVisibility(showControls || !vlc.isPlaying, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                // Top bar
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopStart).background(Color(0x99000000)).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CtrlButton("‹ Back") { close() }
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(item.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        current?.let {
                            Text("${it.name}${if (it.quality > 0) "  ·  ${it.quality}p" else ""}  ·  ${vlc.videoWidth}×${vlc.videoHeight}",
                                color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                // Bottom controls
                Column(Modifier.fillMaxWidth().align(Alignment.BottomStart).background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val len = vlc.lengthMs.coerceAtLeast(1)
                        Text(formatTime(seekPreview?.let { (it * len).toLong() } ?: vlc.timeMs), color = Color.White, fontSize = 13.sp)
                        Slider(
                            value = seekPreview ?: (vlc.timeMs.toFloat() / len).coerceIn(0f, 1f),
                            onValueChange = { seekPreview = it },
                            onValueChangeFinished = { seekPreview?.let { vlc.seekTo((it * len).toLong()) }; seekPreview = null },
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                            colors = SliderDefaults.colors(inactiveTrackColor = Color(0x55FFFFFF)),
                        )
                        Text(formatTime(vlc.lengthMs), color = Color.White, fontSize = 13.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        CtrlButton("⟲ 10") { vlc.seekBy(-SKIP_MS) }
                        CtrlButton(if (vlc.isPlaying) "❚❚" else "▶", big = true) { vlc.togglePause() }
                        CtrlButton("10 ⟳") { vlc.seekBy(SKIP_MS) }
                        if (index + 1 < items.size) CtrlButton("Next ⏭") { index++ }
                        Spacer(Modifier.width(12.dp))
                        CtrlButton(if (muted || volume == 0) "🔇" else "🔊") { muted = !muted; vlc.setMute(muted) }
                        Slider(
                            value = volume / 200f, onValueChange = { volume = (it * 200).toInt(); vlc.setVolume(volume); if (muted) { muted = false; vlc.setMute(false) } },
                            modifier = Modifier.width(110.dp), colors = SliderDefaults.colors(inactiveTrackColor = Color(0x55FFFFFF)),
                        )
                        Spacer(Modifier.weight(1f))
                        CtrlButton("Sources (${links.size})") { panel = if (panel == Panel.Sources) Panel.None else Panel.Sources }
                        CtrlButton("Subtitles") { panel = if (panel == Panel.Subtitles) Panel.None else Panel.Subtitles }
                        CtrlButton("Audio") { panel = if (panel == Panel.Audio) Panel.None else Panel.Audio }
                        CtrlButton("${formatRate(rate)}x") { panel = if (panel == Panel.Speed) Panel.None else Panel.Speed }
                        CtrlButton(resize.label) { resize = ResizeMode.entries[(resize.ordinal + 1) % ResizeMode.entries.size] }
                        CtrlButton(if (window?.placement == WindowPlacement.Fullscreen) "Exit full screen" else "Full screen") { toggleFullscreen() }
                    }
                }
                // Side panel
                if (panel != Panel.None) {
                    Column(
                        Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).width(360.dp).heightIn(max = 520.dp)
                            .background(Color(0xEE1C1B1F), RoundedCornerShape(12.dp)).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        when (panel) {
                            Panel.Sources -> SourcesPanel(links, current, linksDone, item.title, subs, sourceFilter, { sourceFilter = it }) {
                                play(it, keepPosition = true); panel = Panel.None
                            }
                            Panel.Subtitles -> SubtitlesPanel(
                                vlc, subs, currentSub, subDelayMs,
                                onSelect = { selectSubtitle(it); panel = Panel.None },
                                onEmbedded = { id -> currentSub = null; vlc.setSubtitleTrack(id); panel = Panel.None },
                                onDelay = { subDelayMs = it; vlc.setSubtitleDelayMs(it) },
                                onLoadFile = { f -> currentSub = null; vlc.setSubtitleFile(f); vlc.setSubtitleDelayMs(subDelayMs); panel = Panel.None },
                            )
                            Panel.Audio -> AudioPanel(vlc) { vlc.setAudioTrack(it); panel = Panel.None }
                            Panel.Speed -> {
                                PanelTitle("Playback speed")
                                SPEEDS.forEach { s -> PanelItem("${formatRate(s)}x", selected = s == rate) { rate = s; vlc.setRate(s); panel = Panel.None } }
                            }
                            Panel.None -> {}
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoSurface(vlc: VlcPlayer, resize: ResizeMode, modifier: Modifier) {
    val sampling = remember { SamplingMode.LINEAR }
    Canvas(modifier) {
        @Suppress("UNUSED_VARIABLE") val tick = vlc.frame // redraw on every new frame
        vlc.withFrame { bmp ->
            val w = bmp.width.toFloat(); val h = bmp.height.toFloat()
            if (w <= 0 || h <= 0) return@withFrame
            val (dst, src) = fitRects(Size(w, h), size, resize)
            val image = Image.makeFromBitmap(bmp)
            drawIntoCanvas { c ->
                c.nativeCanvas.drawImageRect(image, src, dst, sampling, null, true)
            }
            image.close()
        }
    }
}

/** Destination and source rectangles for each resize mode. */
private fun fitRects(video: Size, box: Size, mode: ResizeMode): Pair<Rect, Rect> {
    val full = Rect.makeWH(video.width, video.height)
    return when (mode) {
        ResizeMode.Stretch -> Rect.makeWH(box.width, box.height) to full
        ResizeMode.Fit -> {
            val s = minOf(box.width / video.width, box.height / video.height)
            val w = video.width * s; val h = video.height * s
            Rect.makeXYWH((box.width - w) / 2, (box.height - h) / 2, w, h) to full
        }
        ResizeMode.Fill -> {
            val s = maxOf(box.width / video.width, box.height / video.height)
            val w = box.width / s; val h = box.height / s
            Rect.makeWH(box.width, box.height) to Rect.makeXYWH((video.width - w) / 2, (video.height - h) / 2, w, h)
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SourcesPanel(
    links: List<ExtractorLink>, current: ExtractorLink?, done: Boolean, title: String, subs: List<SubtitleFile>,
    filter: Int, onFilter: (Int) -> Unit,
    onPick: (ExtractorLink) -> Unit,
) {
    PanelTitle("Sources" + if (!done) " (loading…)" else "")
    val counts = links.groupingBy { Resolution.tierOf(it) }.eachCount()
    // Chips for the resolutions that have sources, plus the selected one and All.
    val tiers = (Resolution.TIERS + Resolution.AUTO).filter { (counts[it] ?: 0) > 0 || it == filter }
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        (tiers + Resolution.ALL).forEach { t ->
            val n = if (t == Resolution.ALL) links.size else counts[t] ?: 0
            androidx.compose.material3.FilterChip(
                selected = t == filter, onClick = { onFilter(t) },
                label = { Text("${Resolution.label(t)} ($n)") },
            )
        }
    }
    if (filter != PlayerSettings.preferredResolution) {
        TextButton(onClick = { PlayerSettings.savePreferredResolution(filter) }) { Text("Make ${Resolution.label(filter)} the default") }
    }
    val shown = if (filter == Resolution.ALL) Resolution.sorted(links, PlayerSettings.preferredResolution)
    else links.filter { Resolution.tierOf(it) == filter }.sortedByDescending { it.quality }
    if (shown.isEmpty()) {
        Text(
            if (done) "No ${Resolution.label(filter)} sources for this title. Pick another resolution above."
            else "No ${Resolution.label(filter)} sources yet…",
            color = Color.Gray,
        )
    }
    LazyColumn {
        items(shown, key = { it.url }) { link ->
            Column(Modifier.fillMaxWidth().clickable { onPick(link) }.padding(vertical = 6.dp)) {
                Text((if (link == current) "● " else "") + link.name, color = if (link == current) MaterialTheme.colorScheme.primary else Color.White,
                    style = MaterialTheme.typography.bodyMedium)
                Text(listOfNotNull(link.source, Resolution.label(Resolution.tierOf(link)), link.type.name).joinToString("  ·  "),
                    color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                Row {
                    ExternalPlayer.available.forEach { p ->
                        TextButton(onClick = { ExternalPlayer.play(p, link, title, subs) }) { Text("Open in ${p.kind.label}") }
                    }
                    TextButton(onClick = { ExternalPlayer.copy(link.url) }) { Text("Copy link") }
                }
                HorizontalDivider(color = Color(0x33FFFFFF))
            }
        }
    }
}

@Composable
private fun SubtitlesPanel(
    vlc: VlcPlayer, subs: List<SubtitleFile>, current: SubtitleFile?, delayMs: Long,
    onSelect: (SubtitleFile?) -> Unit, onEmbedded: (Int) -> Unit, onDelay: (Long) -> Unit, onLoadFile: (File) -> Unit,
) {
    PanelTitle("Subtitles")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Sync", color = Color.White, modifier = Modifier.weight(1f))
        TextButton(onClick = { onDelay(delayMs - 100) }) { Text("−0.1 s") }
        Text("${"%.1f".format(delayMs / 1000.0)} s", color = Color.White)
        TextButton(onClick = { onDelay(delayMs + 100) }) { Text("+0.1 s") }
        TextButton(onClick = { onDelay(0) }) { Text("Reset") }
    }
    Text("Shortcut: Z / X to shift by 0.1 s", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(color = Color(0x33FFFFFF))
    LazyColumn {
        item { PanelItem("Off", selected = current == null && vlc.subtitleTrack() <= 0) { onSelect(null) } }
        items(subs) { s -> PanelItem(s.lang, selected = s == current) { onSelect(s) } }
        val version = vlc.tracksVersion
        val embedded = vlc.subtitleTracks().filter { it.id() >= 0 }
        if (embedded.isNotEmpty() && version >= 0) {
            item { Text("In the video", color = Color.Gray, modifier = Modifier.padding(top = 8.dp)) }
            items(embedded) { t -> PanelItem(t.description(), selected = current == null && vlc.subtitleTrack() == t.id()) { onEmbedded(t.id()) } }
        }
        item {
            TextButton(onClick = {
                val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Load subtitle file", java.awt.FileDialog.LOAD)
                dialog.isVisible = true
                dialog.file?.let { onLoadFile(File(dialog.directory, it)) }
            }) { Text("Load from file…") }
        }
    }
}

@Composable
private fun AudioPanel(vlc: VlcPlayer, onPick: (Int) -> Unit) {
    PanelTitle("Audio track")
    val version = vlc.tracksVersion
    val tracks = remember(version) { vlc.audioTracks().filter { it.id() >= 0 } }
    if (tracks.isEmpty()) Text("Only one audio track.", color = Color.Gray)
    tracks.forEach { t -> PanelItem(t.description(), selected = vlc.audioTrack() == t.id()) { onPick(t.id()) } }
}

@Composable
private fun PanelTitle(text: String) = Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium)

@Composable
private fun PanelItem(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        (if (selected) "● " else "   ") + text,
        color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
    )
}

@Composable
private fun CtrlButton(text: String, big: Boolean = false, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(text, color = Color.White, fontSize = if (big) 20.sp else 14.sp) }
}

private fun formatRate(r: Float) = if (r % 1f == 0f) "%.0f".format(r) else "%s".format(r)

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private val subtitleHttp: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
    .connectTimeout(Duration.ofSeconds(15)).build()

/** libVLC can't send custom headers for subtitle URLs, so download them (with headers) first. */
private suspend fun downloadSubtitle(sub: SubtitleFile): File = withContext(Dispatchers.IO) {
    // A downloaded subtitle is already on disk.
    if (sub.url.startsWith("file:")) return@withContext File(URI.create(sub.url))
    val req = HttpRequest.newBuilder(URI.create(sub.url)).timeout(Duration.ofSeconds(30)).GET().apply {
        sub.headers?.forEach { (k, v) -> runCatching { header(k, v) } }
    }.build()
    val body = subtitleHttp.send(req, HttpResponse.BodyHandlers.ofByteArray())
    if (body.statusCode() !in 200..299) throw IllegalStateException("HTTP ${body.statusCode()}")
    val ext = sub.url.substringAfterLast('.', "srt").substringBefore('?').take(4).lowercase()
        .takeIf { it in setOf("srt", "vtt", "ass", "ssa", "sub") } ?: guessSubtitleExt(body.body())
    File.createTempFile("cs-sub-", ".$ext").apply { deleteOnExit(); writeBytes(body.body()) }
}

private fun guessSubtitleExt(bytes: ByteArray): String {
    val head = String(bytes, 0, minOf(bytes.size, 200)).trimStart('\uFEFF').trimStart()
    return when {
        head.startsWith("WEBVTT") -> "vtt"
        head.startsWith("[Script Info]") -> "ass"
        else -> "srt"
    }
}

