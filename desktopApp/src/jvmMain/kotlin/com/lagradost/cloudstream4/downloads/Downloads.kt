package com.lagradost.cloudstream4.downloads

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.M3u8Helper2
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

enum class DownloadStatus { Queued, Downloading, Paused, Done, Failed }

/** One downloaded (or downloading) episode or movie, saved in downloads.json. */
data class DownloadEntry(
    /** Same as the watch-progress key, so a download shares its episode's resume position. */
    val id: String,
    val apiName: String,
    val showUrl: String,
    val showName: String,
    /** What was downloaded, e.g. "Panchayat · S3 E6 Chingaari". */
    val title: String,
    /** The provider's data for this episode, to open it in the player. */
    val data: String,
    val posterUrl: String? = null,
    val posterHeaders: Map<String, String> = emptyMap(),
    val linkName: String,
    val url: String,
    val isHls: Boolean,
    val headers: Map<String, String> = emptyMap(),
    val quality: Int = 0,
    val file: String,
    val subtitleUrl: String? = null,
    val subtitleHeaders: Map<String, String> = emptyMap(),
    val subtitleFile: String? = null,
    val status: DownloadStatus = DownloadStatus.Queued,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    /** HLS only: segments written to the file, in order; resuming continues from here. */
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    val error: String? = null,
    val added: Long = System.currentTimeMillis(),
    /**
     * Queued as part of a season: the source is picked when the download starts (links expire),
     * at the preferred resolution, moving on to the next source if one fails.
     */
    val autoSource: Boolean = false,
    /** Sources an automatic download already tried and gave up on. */
    val triedUrls: List<String> = emptyList(),
) {
    /** An automatic download whose source hasn't been picked yet. */
    fun needsSource() = url.isBlank()

    fun isPlayable() = status == DownloadStatus.Done && File(file).isFile

    /** 0..1, or null while the size isn't known yet. */
    fun fraction(): Float? = when {
        status == DownloadStatus.Done -> 1f
        isHls && segmentsTotal > 0 -> segmentsDone.toFloat() / segmentsTotal
        bytesTotal > 0 -> (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
        else -> null
    }
}

/**
 * Downloads, modelled on the Android app's VideoDownloadManager: direct video files resume with
 * HTTP Range requests, HLS streams are fetched segment by segment (3 at a time, written in order,
 * decrypted by the library's M3u8Helper2) into one .ts file. DASH and torrents aren't supported,
 * as on Android. Lost connections are reopened automatically, which is why a download can finish
 * where streaming the same source keeps stalling.
 */
object Downloads {
    /** Where files go: ~/Downloads/CloudStream/<show>/<episode>.mp4 */
    val folder: File = System.getProperty("cloudstream.downloads.dir")?.let(::File)
        ?: File(System.getProperty("user.home"), "Downloads${File.separator}CloudStream")

    /** Newest first. Observable by the UI. */
    val entries = mutableStateListOf<DownloadEntry>()

    /** Current speed in bytes per second, by entry id. */
    val speeds = mutableStateMapOf<String, Long>()

    private const val MAX_ACTIVE = 2
    private const val HLS_CONNECTIONS = 3
    private const val AUTO_TRIES = 3

    /** Android rejects smaller "videos" too: they're error pages, not files. */
    private const val MIN_VIDEO_BYTES = 10L shl 20

    private val mapper = jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    private val store = System.getProperty("cloudstream.downloads.store")?.let { java.nio.file.Path.of(it) }
        ?: DesktopPlugins.root.resolve("downloads.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    /** Cancelled jobs still unwinding (closing open file streams); resumed jobs wait for them first. */
    private val stopping = ConcurrentHashMap<String, List<Job>>()
    private val lock = Any()
    private var lastFlush = 0L

    init {
        runCatching {
            val saved = mapper.readValue<List<DownloadEntry>>(store.toFile())
            // A download that was running when the app quit waits for Resume.
            entries.addAll(saved.map {
                if (it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued) it.copy(status = DownloadStatus.Paused) else it
            }.sortedByDescending { it.added })
        }
    }

    fun get(id: String): DownloadEntry? = synchronized(lock) { entries.firstOrNull { it.id == id } }

    fun supports(link: ExtractorLink) = link.type == ExtractorLinkType.VIDEO || link.type == ExtractorLinkType.M3U8

    /** Starts downloading [link] for an episode, replacing an earlier download of the same episode. */
    fun start(
        id: String, apiName: String, showUrl: String, showName: String, title: String, data: String,
        posterUrl: String?, posterHeaders: Map<String, String>, link: ExtractorLink, subtitle: SubtitleFile?,
    ) {
        require(supports(link)) { "${link.type} sources can't be downloaded" }
        get(id)?.let { delete(it.id) }
        val entry = DownloadEntry(
            id = id, apiName = apiName, showUrl = showUrl, showName = showName, title = title, data = data,
            posterUrl = posterUrl, posterHeaders = posterHeaders, linkName = "", url = "", isHls = false, file = "",
        ).withSource(link, subtitle)
        synchronized(lock) { entries.add(0, entry) }
        flush(force = true)
        pump()
    }

    /** One episode of a season download: see [DownloadEntry.autoSource]. */
    data class SeasonItem(val id: String, val title: String, val data: String)

    /**
     * Queues every episode in [items] that isn't downloaded or downloading yet; [MAX_ACTIVE] run at
     * once, in episode order. Returns how many were queued.
     */
    fun startSeason(
        apiName: String, showUrl: String, showName: String, posterUrl: String?, posterHeaders: Map<String, String>,
        items: List<SeasonItem>,
    ): Int {
        val now = System.currentTimeMillis()
        val added = items.filter { item ->
            val e = get(item.id)
            e == null || e.status == DownloadStatus.Failed || (e.status == DownloadStatus.Done && !e.isPlayable())
        }
        added.forEachIndexed { i, item ->
            get(item.id)?.let { delete(it.id) }
            val entry = DownloadEntry(
                id = item.id, apiName = apiName, showUrl = showUrl, showName = showName, title = item.title, data = item.data,
                posterUrl = posterUrl, posterHeaders = posterHeaders, linkName = "Source picked when it starts",
                url = "", isHls = false, file = "", autoSource = true,
                added = now + i, // keeps episode order: the queue runs oldest first
            )
            synchronized(lock) { entries.add(0, entry) }
        }
        flush(force = true)
        pump()
        return added.size
    }

    /** This entry pointed at [link]: file name, headers and subtitle filled in. */
    private fun DownloadEntry.withSource(link: ExtractorLink, subtitle: SubtitleFile?): DownloadEntry {
        val isHls = link.type == ExtractorLinkType.M3U8
        val dir = File(folder, safeName(showName))
        val base = if (title == showName) safeName(title) else safeName(title.removePrefix("$showName · "))
        val ext = if (isHls) "ts" else videoExtension(link.url)
        val headers = buildMap {
            putAll(link.headers)
            if (link.referer.isNotBlank() && keys.none { it.equals("referer", true) }) put("Referer", link.referer)
            if (keys.none { it.equals("user-agent", true) }) put("User-Agent", USER_AGENT)
        }
        return copy(
            linkName = link.name.lines().first(), url = link.url, isHls = isHls, headers = headers, quality = link.quality,
            file = uniqueFile(dir, base, ext).absolutePath,
            subtitleUrl = subtitle?.url, subtitleHeaders = subtitle?.headers.orEmpty(),
            bytesDone = 0, bytesTotal = 0, segmentsDone = 0, segmentsTotal = 0,
        )
    }

    /**
     * Finds sources for an automatic download. Set by the app (it needs the loaded extensions);
     * returns the links and an English subtitle, if any.
     */
    @Volatile
    var sourceFinder: (suspend (apiName: String, data: String) -> Pair<List<ExtractorLink>, SubtitleFile?>)? = null

    /** Picks the best untried source for [id] at the preferred resolution; false when none is left. */
    private suspend fun pickSource(id: String): Boolean {
        val e = get(id) ?: return false
        val finder = sourceFinder ?: throw IOException("extensions aren't loaded yet")
        update(id, force = true) { it.copy(linkName = "Finding a source…") }
        val (links, subtitle) = finder(e.apiName, e.data)
        val best = com.lagradost.cloudstream4.player.Resolution.sorted(
            links.filter { supports(it) && it.url !in e.triedUrls },
            com.lagradost.cloudstream4.player.PlayerSettings.preferredResolution,
        ).firstOrNull() ?: return false
        update(id, force = true) { it.withSource(best, subtitle) }
        return true
    }

    fun pause(id: String) {
        update(id, force = true) { if (it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued) it.copy(status = DownloadStatus.Paused) else it }
        cancelJob(id)
        speeds.remove(id)
        pump()
    }

    fun resume(id: String) {
        update(id, force = true) {
            when {
                it.status == DownloadStatus.Failed && it.autoSource -> it.copy(status = DownloadStatus.Queued, error = null, url = "", triedUrls = emptyList())
                it.status == DownloadStatus.Paused || it.status == DownloadStatus.Failed -> it.copy(status = DownloadStatus.Queued, error = null)
                else -> it
            }
        }
        pump()
    }

    /** Stops the download and deletes its files. */
    fun delete(id: String) {
        val stopped = cancelJob(id)
        val e = synchronized(lock) { entries.firstOrNull { it.id == id }?.also { entries.remove(it) } } ?: return
        speeds.remove(id)
        deleteFiles(e)
        // On Windows, deleting an open file fails while the cancelled job is still closing its
        // stream; wait for unwinding jobs and retry cleanup if no new entry reused the path.
        val pending = (stopping[id].orEmpty() + listOfNotNull(stopped)).distinct()
        if (pending.isNotEmpty()) {
            scope.launch {
                pending.forEach { runCatching { it.join() } }
                deleteFiles(e)
            }
        }
        flush(force = true)
        pump()
    }

    private fun cancelJob(id: String): Job? {
        val job = jobs.remove(id) ?: return null
        stopping.merge(id, listOf(job)) { old, add -> old + add }
        job.invokeOnCompletion {
            stopping.compute(id) { _, list -> list?.filterNot { it === job }?.takeIf { it.isNotEmpty() } }
        }
        job.cancel()
        return job
    }

    private fun deleteFiles(e: DownloadEntry) {
        if (e.file.isBlank()) return // a season episode that never picked a source
        val fileOwned = synchronized(lock) { entries.any { it.file == e.file } }
        if (!fileOwned) File(e.file).delete()
        e.subtitleFile?.let { sub ->
            val subOwned = synchronized(lock) { entries.any { it.subtitleFile == sub } }
            if (!subOwned) File(sub).delete()
        }
        File(e.file).parentFile?.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
    }

    @Synchronized
    private fun pump() {
        val queued = synchronized(lock) { entries.filter { it.status == DownloadStatus.Queued }.reversed() } // oldest first
        for (e in queued) {
            if (jobs.size >= MAX_ACTIVE) break
            if (jobs.containsKey(e.id)) continue
            update(e.id, force = true) { it.copy(status = DownloadStatus.Downloading) }
            val previous = stopping[e.id].orEmpty()
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    previous.forEach { it.join() }
                    coroutineContext.ensureActive()
                    val current = get(e.id) ?: return@launch
                    if (current.status != DownloadStatus.Downloading) return@launch
                    if (current.autoSource) downloadAuto(current.id) else {
                        downloadSubtitle(current)
                        if (current.isHls) downloadHls(current.id) else downloadFile(current.id)
                    }
                    update(current.id, force = true) {
                        if (it.status == DownloadStatus.Downloading) it.copy(status = DownloadStatus.Done, error = null) else it
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    // Paused or deleted while a request was failing: nothing to report.
                    if (get(e.id)?.status == DownloadStatus.Downloading) {
                        update(e.id, force = true) { it.copy(status = DownloadStatus.Failed, error = t.message ?: t.javaClass.simpleName) }
                    }
                } finally {
                    // Only untrack if this job wasn't already replaced by a resumed/restarted one.
                    if (jobs.remove(e.id, job)) speeds.remove(e.id)
                    pump()
                }
            }
            jobs[e.id] = job
            job.start()
        }
    }

    /**
     * An automatic download: picks a source if it has none, downloads it, and on failure moves on
     * to the next best source, up to [AUTO_TRIES] sources. A partly downloaded source is resumed.
     */
    private suspend fun downloadAuto(id: String) {
        var last: Throwable? = null
        repeat(AUTO_TRIES) {
            val e = get(id) ?: return
            if (e.needsSource() && !pickSource(id)) throw IOException(last?.message?.let { "no other source worked (last: $it)" } ?: "no downloadable source found")
            val current = get(id) ?: return
            try {
                downloadSubtitle(current)
                if (current.isHls) downloadHls(id) else downloadFile(id)
                return
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                last = t
                File(current.file).delete()
                update(id, force = true) { it.copy(url = "", triedUrls = it.triedUrls + it.url, linkName = "Trying another source…") }
            }
        }
        throw IOException("${AUTO_TRIES} sources failed (last: ${last?.message})")
    }

    private suspend fun downloadSubtitle(e: DownloadEntry) {
        val url = e.subtitleUrl ?: return
        if (e.subtitleFile != null && File(e.subtitleFile).isFile) return
        runCatching {
            val bytes = app.get(url, headers = e.subtitleHeaders).body.bytes()
            val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase().takeIf { it in setOf("srt", "vtt", "ass", "ssa") }
                ?: if (String(bytes, 0, minOf(bytes.size, 20)).trimStart('\uFEFF').startsWith("WEBVTT")) "vtt" else "srt"
            val f = File(e.file.substringBeforeLast('.') + ".$ext")
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
            update(e.id, force = true) { it.copy(subtitleFile = f.absolutePath) }
        } // a missing subtitle shouldn't stop the video
    }

    /** A direct file: one connection, resumed with Range after every drop (up to 10 times in a row). */
    private suspend fun downloadFile(id: String) {
        val e = get(id) ?: return
        val client = app.baseClient.newBuilder().readTimeout(60, TimeUnit.SECONDS).connectTimeout(30, TimeUnit.SECONDS).build()
        val f = File(e.file).apply { parentFile?.mkdirs() }
        var failures = 0
        while (true) {
            coroutineContext.ensureActive()
            val have = if (f.isFile) f.length() else 0L
            val req = Request.Builder().url(e.url).apply {
                e.headers.forEach { (k, v) -> runCatching { header(k, v) } }
                if (have > 0) header("Range", "bytes=$have-")
            }.build()
            val call = client.newCall(req)
            val cancelHook = coroutineContext[Job]?.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { resp ->
                    if (resp.code == 416 && have > 0) return // already complete
                    if (!resp.isSuccessful) throw IOException("The source answered HTTP ${resp.code}")
                    val body = resp.body
                    if (body.contentType()?.type == "text") throw IOException("The source sent a web page, not a video. Try another source.")
                    val append = have > 0 && resp.code == 206
                    val length = body.contentLength()
                    val total = if (length < 0) 0L else if (append) have + length else length
                    if (total in 1 until MIN_VIDEO_BYTES) throw IOException("Not a video (${total / 1024} KB). Try another source.")
                    var done = if (append) have else 0L
                    update(id) { it.copy(bytesTotal = total, bytesDone = done) }
                    FileOutputStream(f, append).use { out ->
                        val input = body.byteStream()
                        val buf = ByteArray(256 * 1024)
                        var windowStart = System.currentTimeMillis()
                        var windowBytes = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n; windowBytes += n
                            failures = 0
                            val now = System.currentTimeMillis()
                            if (now - windowStart >= 1000) {
                                speeds[id] = windowBytes * 1000 / (now - windowStart)
                                windowStart = now; windowBytes = 0
                                val d = done
                                update(id) { it.copy(bytesDone = d) }
                            }
                        }
                    }
                    update(id) { it.copy(bytesDone = f.length()) }
                    if (total <= 0 || f.length() >= total) return
                    // The connection ended early: resume below.
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: IOException) {
                coroutineContext.ensureActive()
                if (t.message?.startsWith("Not a video") == true || t.message?.startsWith("The source sent a web page") == true) throw t
                if (++failures >= 10) throw IOException("Connection kept failing: ${t.message}", t)
                speeds.remove(id)
                delay((3_000L * failures).coerceAtMost(30_000))
            } finally {
                cancelHook?.dispose()
            }
        }
    }

    /** An HLS stream: segments 3 at a time, written in order; resumes from the last written one. */
    private suspend fun downloadHls(id: String) {
        val e = get(id) ?: return
        val stream = M3u8Helper.M3u8Stream(e.url, e.quality.takeIf { it > 0 }, e.headers)
        val data = M3u8Helper2.hslLazy(stream, selectBest = true, requireAudio = true)
        val total = data.size
        if (total == 0) throw IOException("The stream has no segments")
        val f = File(e.file).apply { parentFile?.mkdirs() }
        var start = e.segmentsDone
        var written = e.bytesDone
        if (start > 0 && f.isFile && f.length() >= written && start < total) {
            RandomAccessFile(f, "rw").use { it.setLength(written) } // drop a half-written tail
        } else { start = 0; written = 0; f.delete() }
        update(id, force = true) { it.copy(segmentsTotal = total, segmentsDone = start, bytesDone = written) }

        FileOutputStream(f, start > 0).use { out ->
            val next = AtomicInteger(start)
            val pending = ConcurrentHashMap<Int, ByteArray>()
            val writeLock = Mutex()
            var nextWrite = start
            var windowStart = System.currentTimeMillis()
            var windowBytes = 0L
            coroutineScope {
                repeat(HLS_CONNECTIONS) {
                    launch {
                        while (true) {
                            // Keep memory bounded when one segment is slow and later ones pile up.
                            while (pending.size > 40) delay(200)
                            val i = next.getAndIncrement()
                            if (i >= total) break
                            val bytes = data.resolveLinkSafe(i, tries = 5) ?: run {
                                coroutineContext.ensureActive()
                                throw IOException("Segment ${i + 1} of $total kept failing. Resume to try again.")
                            }
                            writeLock.withLock {
                                pending[i] = bytes
                                while (true) {
                                    val b = pending.remove(nextWrite) ?: break
                                    out.write(b)
                                    written += b.size; windowBytes += b.size
                                    nextWrite++
                                }
                                val now = System.currentTimeMillis()
                                if (now - windowStart >= 1000) {
                                    speeds[id] = windowBytes * 1000 / (now - windowStart)
                                    windowStart = now; windowBytes = 0
                                }
                                val (s, w) = nextWrite to written
                                update(id) { it.copy(segmentsDone = s, bytesDone = w) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun update(id: String, force: Boolean = false, change: (DownloadEntry) -> DownloadEntry) {
        synchronized(lock) {
            val i = entries.indexOfFirst { it.id == id }
            if (i < 0) return
            val new = change(entries[i])
            if (new != entries[i]) entries[i] = new
        }
        flush(force)
    }

    /** Saves at most every 3 s while downloading, and at once on status changes. */
    private fun flush(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastFlush < 3000) return
        lastFlush = now
        val snapshot = synchronized(lock) { entries.toList() }
        synchronized(store) {
            runCatching {
                Files.createDirectories(store.parent)
                val tmp = store.resolveSibling("downloads.json.tmp")
                mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), snapshot)
                Files.move(tmp, store, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
        }
    }

    internal fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").replace(Regex("\\s+"), " ").trim().trim('.').take(120).ifBlank { "Untitled" }

    internal fun videoExtension(url: String): String =
        url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
            .takeIf { it in setOf("mp4", "mkv", "webm", "avi", "mov", "m4v") } ?: "mp4"

    private fun uniqueFile(dir: File, base: String, ext: String): File {
        val taken = synchronized(lock) { entries.map { it.file }.toSet() }
        var f = File(dir, "$base.$ext")
        var n = 2
        while (f.absolutePath in taken || f.exists()) { f = File(dir, "$base ($n).$ext"); n++ }
        return f
    }
}
