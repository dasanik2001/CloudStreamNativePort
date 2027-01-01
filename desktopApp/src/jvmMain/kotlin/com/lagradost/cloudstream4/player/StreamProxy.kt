package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.coroutineContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A local HTTP server between libVLC and the source that reads ahead over several connections at
 * once. libVLC fetches a stream over a single connection, so a host that limits speed per
 * connection buffers often; Android's ExoPlayer has the same limit but buffers much further ahead.
 *
 * Direct files: the stream is split into 1 MB pieces fetched [CONNECTIONS] at a time with Range
 * requests, keeping up to [AHEAD] pieces ready past each point libVLC is reading (a seek moves the
 * window). A host that ignores Range gets a redirect, so libVLC reads it directly as before.
 * HLS: playlists are rewritten so segments come through here; the next [HLS_AHEAD] segments are
 * fetched in parallel while one plays. The proxy also sends every header the source asks for,
 * where libVLC can only send Referer and User-Agent.
 */
object StreamProxy {
    internal const val CHUNK = 1 shl 20
    internal const val CONNECTIONS = 4
    private const val AHEAD = 32
    private const val BEHIND = 2
    private const val HLS_AHEAD = 6
    /** A seek this far past a piece's received bytes fetches from the seek point instead. */
    private const val SEEK_GAP = 128 * 1024

    private val sessions = ConcurrentHashMap<String, Session>()

    // Built from the current shared client each time, so a DNS-over-HTTPS change applies.
    private val client: OkHttpClient get() =
        app.baseClient.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followRedirects(true).build()

    private val server: HttpServer? by lazy {
        runCatching {
            HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 64).apply {
                executor = Executors.newCachedThreadPool { r -> Thread(r, "stream-proxy").apply { isDaemon = true } }
                createContext("/") { ex -> handle(ex) }
                start()
            }
        }.getOrNull()
    }

    /**
     * Effective headers to send for [link]: its own headers, Referer (if set), and a browser
     * User-Agent when absent (many hosts reject OkHttp's default User-Agent with HTTP 403).
     */
    internal fun effectiveStreamHeaders(link: ExtractorLink): Map<String, String> = buildMap {
        putAll(link.headers)
        if (link.referer.isNotBlank() && keys.none { it.equals("referer", true) }) put("Referer", link.referer)
        if (keys.none { it.equals("user-agent", true) }) put("User-Agent", USER_AGENT)
    }

    /**
     * Whether [link] should go through the local proxy: always for HLS, whenever DNS over HTTPS
     * or multi-connection read-ahead is on, or whenever the link has headers libVLC can't send
     * (anything beyond Referer and User-Agent).
     */
    internal fun shouldProxyStream(
        link: ExtractorLink,
        headers: Map<String, String>,
        fastBuffering: Boolean,
        dohEnabled: Boolean,
    ): Boolean {
        if (!link.url.startsWith("http", ignoreCase = true)) return false
        if (link.type != ExtractorLinkType.VIDEO && link.type != ExtractorLinkType.M3U8) return false
        if (fastBuffering || dohEnabled || link.type == ExtractorLinkType.M3U8) return true
        return headers.keys.any { !it.equals("referer", true) && !it.equals("user-agent", true) }
    }

    /** Next highest-ranked source that hasn't failed yet, for startup auto-fallback. */
    internal fun nextUntriedSource(
        links: List<ExtractorLink>,
        preferredResolution: Int,
        triedUrls: Set<String>,
    ): ExtractorLink? = Resolution.sorted(links, preferredResolution).firstOrNull { it.url !in triedUrls }

    /**
     * The address libVLC should open instead of [link], or null to open it directly (DASH,
     * torrents, local files, or the local server couldn't start). Ends earlier sessions: one
     * video plays at a time. When [readAhead] is false for a direct video, streams single-connection
     * passthrough so DoH and all custom headers apply without 1 MB chunking overhead.
     */
    fun urlFor(link: ExtractorLink, headers: Map<String, String>, readAhead: Boolean = true): String? {
        if (!link.url.startsWith("http", ignoreCase = true)) return null
        val session = when (link.type) {
            ExtractorLinkType.VIDEO -> if (readAhead) FileSession(link.url, headers) else PassthroughSession(link.url, headers)
            ExtractorLinkType.M3U8 -> HlsSession(headers)
            else -> return null
        }
        val port = server?.address?.port ?: return null
        closeAll()
        val id = UUID.randomUUID().toString().take(12)
        sessions[id] = session
        return when (session) {
            is FileSession -> "http://127.0.0.1:$port/f/$id"
            is PassthroughSession -> "http://127.0.0.1:$port/p/$id"
            is HlsSession -> "http://127.0.0.1:$port/h/$id/p/${encode(link.url)}/index.m3u8"
        }
    }

    fun closeAll() {
        sessions.values.forEach { it.close() }
        sessions.clear()
    }

    private fun handle(ex: HttpExchange) {
        try {
            val parts = ex.requestURI.rawPath.trim('/').split('/')
            val session = sessions[parts.getOrNull(1)]
            when {
                session is FileSession && parts[0] == "f" -> session.serve(ex)
                session is PassthroughSession && parts[0] == "p" -> session.serve(ex)
                session is HlsSession && parts[0] == "h" && parts.size >= 4 -> {
                    val target = decode(parts[3])
                    if (parts[2] == "p") session.servePlaylist(ex, target, "http://127.0.0.1:${server!!.address.port}/h/${parts[1]}")
                    else session.serveSegment(ex, target)
                }
                else -> ex.sendResponseHeaders(404, -1)
            }
        } catch (_: IOException) {
            // libVLC closed the connection (a seek or stop): normal.
        } catch (t: Throwable) {
            runCatching { ex.sendResponseHeaders(502, -1) }
        } finally {
            ex.close()
        }
    }

    internal fun encode(url: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray())
    internal fun decode(s: String): String = String(Base64.getUrlDecoder().decode(s))

    private fun request(url: String, headers: Map<String, String>, range: String? = null): Request =
        Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> runCatching { header(k, v) } }
            if (range != null) header("Range", range)
        }.build()

    private sealed class Session {
        abstract fun close()
    }

    /**
     * Single-connection passthrough for direct video links: forwards the exact Range/HEAD/GET
     * request and every custom header through the DoH-enabled OkHttp client without 1 MB chunking.
     */
    private class PassthroughSession(val url: String, val headers: Map<String, String>) : Session() {
        private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
        @Volatile private var closed = false

        fun serve(ex: HttpExchange) {
            if (closed) { ex.sendResponseHeaders(503, -1); return }
            val isHead = ex.requestMethod.equals("HEAD", ignoreCase = true)
            val range = ex.requestHeaders.getFirst("Range")
            val req = Request.Builder().url(url).apply {
                headers.forEach { (k, v) -> runCatching { header(k, v) } }
                if (range != null) header("Range", range)
                if (isHead) head()
            }.build()
            val call = client.newCall(req)
            activeCalls.add(call)
            try {
                if (closed) { call.cancel(); return }
                call.execute().use { r ->
                    r.header("Content-Type")?.let { ex.responseHeaders.add("Content-Type", it) }
                    r.header("Content-Range")?.let { ex.responseHeaders.add("Content-Range", it) }
                    r.header("Accept-Ranges")?.let { ex.responseHeaders.add("Accept-Ranges", it) }
                    val len = r.body.contentLength()
                    if (isHead || r.code == 204 || r.code == 304 || r.code == 416) {
                        ex.sendResponseHeaders(r.code, -1)
                        return
                    }
                    ex.sendResponseHeaders(r.code, if (len >= 0) len else 0L)
                    val input = r.body.byteStream()
                    val out = ex.responseBody
                    val buf = ByteArray(64 * 1024)
                    while (!closed) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            } finally {
                activeCalls.remove(call)
            }
        }

        override fun close() {
            closed = true
            activeCalls.forEach { it.cancel() }
            activeCalls.clear()
        }
    }

    /**
     * One 1 MB piece, filled as its bytes arrive so readers don't wait for the whole piece. [from]:
     * where a seek landed inside it; bytes before that aren't fetched (valid range: from until filled).
     */
    private class Piece(val size: Int, val from: Int = 0) {
        val data = ByteArray(size)
        @Volatile var filled = from
        @Volatile var error: Throwable? = null
        private val lock = Object()

        fun append(buf: ByteArray, n: Int) {
            System.arraycopy(buf, 0, data, filled, n)
            synchronized(lock) { filled += n; lock.notifyAll() }
        }

        fun fail(t: Throwable) = synchronized(lock) { error = t; lock.notifyAll() }

        /** Waits until more than [have] bytes are in, or the piece failed; returns the fill level. */
        fun awaitMore(have: Int): Int = synchronized(lock) {
            val deadline = System.currentTimeMillis() + 60_000
            while (filled <= have && error == null) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) throw IOException("no data for 60 s")
                lock.wait(left)
            }
            error?.let { throw IOException("piece failed", it) }
            filled
        }
    }

    /**
     * A direct file, read ahead in 1 MB pieces over [CONNECTIONS] connections. The piece being
     * watched is always fetched first and passed on as its bytes arrive, as a direct connection
     * would; the other connections fill the pieces after it.
     */
    private class FileSession(val url: String, val headers: Map<String, String>) : Session() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pieces = ConcurrentHashMap<Int, Piece>()
        private val claimed = ConcurrentHashMap.newKeySet<Int>()
        /** Piece each open libVLC connection is reading; read-ahead follows all of them. */
        private val readers = ConcurrentHashMap<Long, Int>()
        private val wake = Object()
        @Volatile private var total = -1L
        @Volatile private var rangeOk: Boolean? = null
        @Volatile private var contentType = "application/octet-stream"
        @Volatile private var started = false
        @Volatile private var closed = false

        @Synchronized
        private fun probe() {
            if (rangeOk != null) return
            // Any trouble checking the host: hand the link to libVLC directly, as without the proxy.
            rangeOk = runCatching {
                client.newCall(request(url, headers, "bytes=0-0")).execute().use { r ->
                    val size = r.header("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull()
                    r.header("Content-Type")?.takeIf { !it.startsWith("text/") }?.let { contentType = it }
                    if (r.code == 206 && size != null && size > 0) { total = size; true } else false
                }
            }.getOrDefault(false)
        }

        private fun lastChunk() = ((total - 1) / CHUNK).toInt()
        private fun sizeOf(i: Int) = (minOf(total, (i + 1L) * CHUNK) - i.toLong() * CHUNK).toInt()
        private fun piece(i: Int) = pieces.computeIfAbsent(i) { Piece(sizeOf(i)) }

        /** The piece for a reader starting at [off] inside it: fetched from there, not from its start. */
        @Synchronized
        private fun pieceFrom(i: Int, off: Int): Piece {
            if (closed) throw IOException("session closed")
            val p = pieces[i]
            // Reuse it unless the seek landed before its data or far past what has arrived so far
            // (waiting for the gap to fill would be slower than fetching from the seek point).
            if (p != null && off >= p.from && (p.error == null) && off - p.filled < SEEK_GAP) return p
            val fresh = Piece(sizeOf(i), off)
            pieces[i] = fresh
            claimed.remove(i) // a worker fetches it again, from [off]
            synchronized(wake) { wake.notifyAll() }
            return fresh
        }

        @Synchronized
        private fun startWorkers() {
            if (started) return
            started = true
            repeat(CONNECTIONS) {
                scope.launch {
                    while (isActive && !closed) {
                        val j = nextWanted()
                        if (j == null) { synchronized(wake) { wake.wait(200) }; continue }
                        fetch(j)
                    }
                }
            }
        }

        /** The unclaimed piece nearest ahead of any reader: the one being watched comes first. */
        @Synchronized
        private fun nextWanted(): Int? {
            val positions = readers.values.toSortedSet()
            if (positions.isEmpty()) return null
            for (p in positions) if (claimed.add(p)) return p
            // Read further ahead only once the piece being watched is half in, so the first frames
            // after a start or seek get the whole connection rather than a share of it.
            if (positions.any { p -> (pieces[p]?.let { (it.filled - it.from) * 2 < it.size - it.from } ?: true) }) return null
            for (d in 1..AHEAD) for (p in positions) {
                val j = p + d
                if (j <= lastChunk() && claimed.add(j)) return j
            }
            return null
        }

        /** Fills piece [i] from the source, resuming mid-piece after a dropped connection. */
        private suspend fun fetch(i: Int) {
            val p = piece(i)
            val start = i.toLong() * CHUNK
            var last: Throwable? = null
            repeat(6) { attempt ->
                if (pieces[i] !== p) return // dropped: nobody needs it any more
                try {
                    val from = start + p.filled
                    val call = client.newCall(request(url, headers, "bytes=$from-${start + p.size - 1}"))
                    val cancelHook = coroutineContext[Job]?.invokeOnCompletion { call.cancel() }
                    try {
                        call.execute().use { r ->
                            if (r.code != 206) throw IOException("HTTP ${r.code}")
                            val input = r.body.byteStream()
                            val buf = ByteArray(64 * 1024)
                            while (p.filled < p.size) {
                                if (closed || pieces[i] !== p) return
                                val n = input.read(buf, 0, minOf(buf.size, p.size - p.filled))
                                if (n < 0) throw IOException("connection closed early")
                                p.append(buf, n)
                            }
                        }
                    } finally {
                        cancelHook?.dispose()
                    }
                    return
                } catch (t: IOException) {
                    if (closed) return
                    last = t
                    delay(500L * (attempt + 1))
                }
            }
            p.fail(last ?: IOException("piece $i failed"))
            if (pieces.remove(i, p)) claimed.remove(i) // a later reader may try it again
        }

        /** Drops pieces no reader needs, so memory stays around (readers x 34 MB). */
        private fun evict() {
            val positions = readers.values.toList()
            pieces.keys.filter { k -> positions.none { p -> k in (p - BEHIND)..(p + AHEAD) } }.forEach { k ->
                pieces.remove(k); claimed.remove(k)
            }
        }

        fun serve(ex: HttpExchange) {
            probe()
            if (rangeOk != true) {
                // No Range support: let libVLC read it directly, as without the proxy.
                ex.responseHeaders.add("Location", url)
                ex.sendResponseHeaders(302, -1)
                return
            }
            val rangeHeader = ex.requestHeaders.getFirst("Range")
            val range = if (rangeHeader == null) 0L..(total - 1) else parseRange(rangeHeader, total)
            if (range == null) {
                ex.responseHeaders.add("Content-Range", "bytes */$total")
                ex.sendResponseHeaders(416, -1)
                return
            }
            val from = range.first
            val to = range.last
            ex.responseHeaders.add("Content-Type", contentType)
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            if (rangeHeader != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
            val length = to - from + 1
            if (ex.requestMethod.equals("HEAD", true)) { ex.sendResponseHeaders(if (rangeHeader != null) 206 else 200, -1); return }
            ex.sendResponseHeaders(if (rangeHeader != null) 206 else 200, length)

            val reader = Thread.currentThread().id
            val out = ex.responseBody
            startWorkers()
            try {
                var pos = from
                while (pos <= to) {
                    val i = (pos / CHUNK).toInt()
                    var off = (pos - i.toLong() * CHUNK).toInt()
                    val p = pieceFrom(i, off)
                    if (readers.put(reader, i) != i) { evict(); synchronized(wake) { wake.notifyAll() } }
                    val end = minOf(p.size, (to - i.toLong() * CHUNK + 1).toInt())
                    while (off < end) {
                        val have = minOf(p.awaitMore(off), end)
                        out.write(p.data, off, have - off)
                        out.flush()
                        pos += have - off
                        off = have
                    }
                }
            } finally {
                readers.remove(reader)
            }
        }

        override fun close() {
            closed = true
            scope.cancel()
            val err = IOException("session closed")
            pieces.values.forEach { it.fail(err) }
            pieces.clear()
            claimed.clear()
            readers.clear()
            synchronized(wake) { wake.notifyAll() }
        }
    }

    /** HLS: playlists rewritten to come through here; upcoming segments fetched in parallel. */
    private class HlsSession(val headers: Map<String, String>) : Session() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @OptIn(ExperimentalCoroutinesApi::class)
        private val fetchers = Dispatchers.IO.limitedParallelism(CONNECTIONS)
        /** Segment URLs in playback order, from the media playlists seen so far. */
        private val order = ConcurrentHashMap<String, Pair<List<String>, Int>>()
        private val cache = ConcurrentHashMap<String, Deferred<Pair<ByteArray, String?>>>()

        private fun get(url: String): Deferred<Pair<ByteArray, String?>> {
            cache[url]?.takeUnless { it.isCancelled }?.let { return it }
            lateinit var deferred: Deferred<Pair<ByteArray, String?>>
            deferred = scope.async(fetchers, start = CoroutineStart.LAZY) {
                var last: Throwable? = null
                repeat(4) { attempt ->
                    try {
                        client.newCall(request(url, headers)).execute().use { r ->
                            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                            return@async r.body.bytes() to r.header("Content-Type")
                        }
                    } catch (t: IOException) {
                        last = t
                        delay(500L * (attempt + 1))
                    }
                }
                cache.remove(url, deferred)
                throw IOException("segment failed", last)
            }
            deferred.invokeOnCompletion { cause -> if (cause != null) cache.remove(url, deferred) }
            val raced = cache.putIfAbsent(url, deferred)
            if (raced != null) {
                deferred.cancel()
                return raced
            }
            deferred.start()
            return deferred
        }

        fun servePlaylist(ex: HttpExchange, url: String, base: String) {
            val text = client.newCall(request(url, headers)).execute().use { r ->
                if (!r.isSuccessful) { ex.sendResponseHeaders(r.code, -1); return }
                r.body.string()
            }
            val (rewritten, segments) = rewrite(text, url, base)
            segments.forEachIndexed { i, s -> order[s] = segments to i }
            val bytes = rewritten.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes)
        }

        fun serveSegment(ex: HttpExchange, url: String) {
            order[url]?.let { (list, i) ->
                for (j in i until minOf(list.size, i + 1 + HLS_AHEAD)) get(list[j])
                // Keep memory bounded: segments well behind or far ahead aren't needed now.
                val keep = list.subList(maxOf(0, i - 2), minOf(list.size, i + 1 + HLS_AHEAD)).toSet()
                cache.keys.filter { order.containsKey(it) && it !in keep }.forEach { cache.remove(it)?.cancel() }
            }
            val (bytes, type) = runCatching { runBlocking { get(url).await() } }.getOrElse {
                ex.sendResponseHeaders(502, -1)
                return
            }
            ex.responseHeaders.add("Content-Type", type ?: "video/mp2t")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes)
        }

        override fun close() { scope.cancel(); cache.clear(); order.clear() }
    }

    /** Parses a single HTTP `bytes=...` Range header against [total] bytes; null if unsatisfiable. */
    internal fun parseRange(header: String, total: Long): LongRange? {
        if (total <= 0) return null
        val spec = header.trim()
        if (!spec.startsWith("bytes=", ignoreCase = true)) return null
        val first = spec.substring(6).substringBefore(',').trim()
        val dash = first.indexOf('-')
        if (dash < 0) return null
        val startStr = first.substring(0, dash).trim()
        val endStr = first.substring(dash + 1).trim()
        return if (startStr.isEmpty()) {
            val suffix = endStr.toLongOrNull() ?: return null
            if (suffix <= 0) return null
            (total - suffix).coerceAtLeast(0L)..(total - 1)
        } else {
            val from = startStr.toLongOrNull() ?: return null
            if (from < 0 || from >= total) return null
            val to = if (endStr.isEmpty()) total - 1 else (endStr.toLongOrNull() ?: return null).coerceAtMost(total - 1)
            if (from > to) return null
            from..to
        }
    }

    /**
     * Points every URI in an HLS playlist at the proxy: variant and rendition playlists at
     * "p" (rewritten again when fetched), segments, keys and init maps at "s". Returns the
     * playlist and its segment URLs in order.
     */
    internal fun rewrite(text: String, playlistUrl: String, base: String): Pair<String, List<String>> {
        val segments = mutableListOf<String>()
        var nextIsPlaylist = false
        val uriAttr = Regex("URI=\"([^\"]+)\"")
        fun abs(u: String) = runCatching { URI(playlistUrl).resolve(u.trim()).toString() }.getOrElse { u.trim() }
        fun proxied(kind: String, u: String) = "$base/$kind/${encode(abs(u))}/" + if (kind == "p") "index.m3u8" else "seg"
        val out = text.lines().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") -> {
                    if (t.startsWith("#EXT-X-STREAM-INF")) nextIsPlaylist = true
                    val kind = if (t.startsWith("#EXT-X-MEDIA") || t.startsWith("#EXT-X-I-FRAME-STREAM-INF")) "p" else "s"
                    uriAttr.replace(line) { m -> "URI=\"${proxied(kind, m.groupValues[1])}\"" }
                }
                nextIsPlaylist -> { nextIsPlaylist = false; proxied("p", t) }
                else -> { segments += abs(t); proxied("s", t) }
            }
        }
        return out to segments
    }
}
