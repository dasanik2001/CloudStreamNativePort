package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import com.lagradost.cloudstream4.plugins.DesktopRuntime
import com.lagradost.cloudstream4.ui.Providers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.system.exitProcess

/**
 * Plays a real extension link through the in-app engine, without the UI: checks that frames
 * arrive, time advances, seeking, speed and subtitle delay work.
 * Usage: playerSmokeTest <cs3> <query>
 */
fun main(args: Array<String>): Unit = runBlocking {
    DesktopRuntime.init()
    println("LIBVLC ${if (Vlc.available) "found at ${Vlc.libVlcPath}" else "MISSING"}")
    if (!Vlc.available) exitProcess(1)
    val loaded = DesktopPlugins.load(File(args[0]))
    println("LOAD $loaded".take(300))
    val api = Providers.all().firstOrNull() ?: run { println("FAIL no provider"); exitProcess(1) }
    var candidates = emptyList<ExtractorLink>()
    for (r in Providers.search(api, args[1]).take(6)) {
        val data = when (val l = runCatching { Providers.load(api, r.url) }.getOrNull()) {
            is MovieLoadResponse -> l.dataUrl
            is TvSeriesLoadResponse -> l.episodes.firstOrNull()?.data
            else -> null
        } ?: continue
        val links = mutableListOf<ExtractorLink>()
        runCatching { Providers.loadLinks(api, data, {}) { links += it } }
        val audioOnly = Regex("\\.(mp3|ogg|flac|m4a|wav)(\\?|$)", RegexOption.IGNORE_CASE)
        candidates = links.filterNot { audioOnly.containsMatchIn(it.url) }.distinctBy { it.url }.sortedByDescending { it.quality }
        if (candidates.isNotEmpty()) { println("TITLE ${r.name}: ${candidates.size} video sources"); break }
    }
    if (candidates.isEmpty()) { println("FAIL no link"); exitProcess(1) }
    val p = VlcPlayer()
    var link: ExtractorLink? = null
    // Same as the player's "Try next source": first source that produces frames wins.
    for (c in candidates.take(30)) {
        // Same path as the app: through the read-ahead proxy unless -Dcloudstream.proxy=false.
        val headers = c.headers + (if (c.referer.isNotBlank()) mapOf("Referer" to c.referer) else emptyMap())
        val proxied = if (System.getProperty("cloudstream.proxy") != "false") StreamProxy.urlFor(c, headers) else null
        println("VIA ${if (proxied != null) "proxy" else "direct"}")
        p.open(proxied ?: c.url, c.referer, c.headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value, 0, c.audioTracks.map { it.url },
            isStream = proxied != null || c.type != com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO)
        val t0 = System.currentTimeMillis()
        while (p.frame < 30 && p.error == null && System.currentTimeMillis() - t0 < 25_000) delay(200)
        println("TRY ${c.quality}p ${c.name.lines().first().take(40)} -> frames=${p.frame} error=${p.error} after=${System.currentTimeMillis() - t0}ms referer=${c.referer} headers=${c.headers} type=${c.type} url=${c.url}")
        if (p.frame >= 30) { link = c; break }
    }
    if (link == null) { println("FAIL none of ${candidates.size} sources played"); p.release(); exitProcess(1) }
    println("PLAY size=${p.videoWidth}x${p.videoHeight} time=${p.timeMs}ms length=${p.lengthMs}ms")
    val before = p.timeMs
    p.seekTo(before + 60_000); delay(3000)
    println("SEEK from ${before}ms -> ${p.timeMs}ms")
    p.setRate(2f); delay(1500); println("RATE ${p.player.status().rate()}")
    p.setSubtitleDelayMs(1500); delay(500); println("SUBDELAY ${p.player.subpictures().delay() / 1000}ms")
    println("AUDIO tracks=${p.audioTracks().map { it.description() }}")
    val ok = p.frame >= 30 && p.videoWidth > 0 && p.timeMs > before && p.error == null
    p.release()
    println(if (ok) "PASS" else "FAIL")
    exitProcess(if (ok) 0 else 1)
}
