package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI

/**
 * Hands a stream to a video player installed on this computer. This is the stop-gap until the
 * built-in player (phase 2). mpv and IINA get every header; VLC only gets Referer and User-Agent.
 */
object ExternalPlayer {
    enum class Kind(val label: String) { MPV("mpv"), IINA("IINA"), VLC("VLC") }

    data class Player(val kind: Kind, val path: String)

    private val isMac = System.getProperty("os.name").lowercase().contains("mac")
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")

    /** Players found on this machine, best first. */
    val available: List<Player> by lazy { detect() }

    private fun onPath(name: String): String? =
        System.getenv("PATH").orEmpty().split(File.pathSeparator).asSequence()
            .flatMap { dir -> listOf(File(dir, name), File(dir, "$name.exe")) }
            .firstOrNull { it.canExecute() }?.absolutePath

    private fun firstExisting(vararg paths: String) = paths.firstOrNull { File(it).canExecute() }

    private fun detect(): List<Player> {
        val found = mutableListOf<Player>()
        (onPath("mpv") ?: firstExisting("/opt/homebrew/bin/mpv", "/usr/local/bin/mpv", "/Applications/mpv.app/Contents/MacOS/mpv"))
            ?.let { found += Player(Kind.MPV, it) }
        if (isMac) firstExisting("/Applications/IINA.app/Contents/MacOS/iina-cli")?.let { found += Player(Kind.IINA, it) }
        val vlc = if (isMac) firstExisting("/Applications/VLC.app/Contents/MacOS/VLC")
        else if (isWindows) firstExisting(
            "C:\\Program Files\\VideoLAN\\VLC\\vlc.exe",
            "C:\\Program Files (x86)\\VideoLAN\\VLC\\vlc.exe",
        ) ?: onPath("vlc")
        else onPath("vlc")
        vlc?.let { found += Player(Kind.VLC, it) }
        return found
    }

    private fun headersOf(link: ExtractorLink): Map<String, String> = buildMap {
        putAll(link.headers)
        if (link.referer.isNotBlank() && keys.none { it.equals("referer", true) }) put("Referer", link.referer)
    }

    fun command(player: Player, link: ExtractorLink, title: String, subtitles: List<SubtitleFile>): List<String> {
        val headers = headersOf(link)
        val ua = headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value
        val referer = headers.entries.firstOrNull { it.key.equals("referer", true) }?.value
        // mpv's list option separates entries with commas, so commas inside a value are escaped.
        val headerFields = headers.entries.joinToString(",") { (k, v) -> "$k: ${v.replace(",", "\\,")}" }
        return when (player.kind) {
            Kind.MPV -> buildList {
                add(player.path); add("--force-media-title=$title")
                if (headers.isNotEmpty()) add("--http-header-fields=$headerFields")
                subtitles.forEach { add("--sub-file=${it.url}") }
                add(link.url)
            }
            Kind.IINA -> buildList {
                add(player.path); add(link.url); add("--mpv-force-media-title=$title")
                if (headers.isNotEmpty()) add("--mpv-http-header-fields=$headerFields")
                subtitles.forEach { add("--mpv-sub-file=${it.url}") }
            }
            Kind.VLC -> buildList {
                add(player.path)
                // Reconnect when a host drops the connection on a seek, and buffer more; without
                // these, seeking on many streaming hosts leaves VLC stuck on a black frame.
                add("--http-reconnect"); add("--network-caching=3000")
                if (referer != null) add("--http-referrer=$referer")
                if (ua != null) add("--http-user-agent=$ua")
                add("--meta-title=$title")
                subtitles.firstOrNull()?.let { add("--sub-file=${it.url}") }
                add(link.url)
            }
        }
    }

    fun play(player: Player, link: ExtractorLink, title: String, subtitles: List<SubtitleFile>): Result<Unit> = runCatching {
        ProcessBuilder(command(player, link, title, subtitles))
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        Unit
    }

    fun copy(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    fun openInBrowser(url: String): Result<Unit> = runCatching { Desktop.getDesktop().browse(URI(url)) }
}
