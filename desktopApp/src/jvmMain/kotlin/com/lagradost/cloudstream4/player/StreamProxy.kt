package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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

    private val sessions = ConcurrentHashMap<String, Session>()

    private val client: OkHttpClient by lazy {
        app.baseClient.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followRedirects(true).build()
    }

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
     * The address libVLC should open instead of [link], or null to open it directly (DASH,
     * torrents, local files, or the local server couldn't start). Ends earlier sessions: one
     * video plays at a time.
     */
    fun urlFor(link: ExtractorLink, headers: Map<String, String>): String? {
        if (!link.url.startsWith("http", ignoreCase = true)) return null
        val session = when (link.type) {
            ExtractorLinkType.VIDEO -> FileSession(link.url, headers)
            ExtractorLinkType.M3U8 -> HlsSession(headers)
            else -> return null
        }
        val port = server?.address?.port ?: return null
        closeAll()
        val id = UUID.randomUUID().toString().take(12)
        sessions[id] = session
        return when (session) {
            is FileSession -> "http://127.0.0.1:$port/f/$id"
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

    /** A direct file, read ahead in 1 MB pieces over [CONNECTIONS] connections. */
    private class FileSession(val url: String, val headers: Map<String, String>) : Session() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @OptIn(ExperimentalCoroutinesApi::class)
        private val fetchers = Dispatchers.IO.limitedParallelism(CONNECTIONS)
        private val chunks = ConcurrentHashMap<Int, Deferred<ByteArray>>()
        /** Piece each open libVLC connection is reading; read-ahead follows all of them. */
        private val readers = ConcurrentHashMap<Long, Int>()
        @Volatile private var total = -1L
        @Volatile private var rangeOk: Boolean? = null
        @Volatile private var contentType = "application/octet-stream"

        @Synchronized
        private fun probe() {
            if (rangeOk != null) return
            client.newCall(request(url, headers, "bytes=0-0")).execute().use { r ->
                val size = r.header("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull()
                rangeOk = r.code == 206 && size != null && size > 0
                if (rangeOk == true) total = size!!
                r.header("Content-Type")?.takeIf { !it.startsWith("text/") }?.let { contentType = it }
            }
        }

        private fun lastChunk() = ((total - 1) / CHUNK).toInt()

        private fun chunk(i: Int): Deferred<ByteArray> = chunks.computeIfAbsent(i) {
            scope.async(fetchers) { fetch(i) }
        }

        private suspend fun fetch(i: Int): ByteArray {
            val start = i.toLong() * CHUNK
            val end = minOf(total, start + CHUNK) - 1
            var last: Throwable? = null
            repeat(6) { attempt ->
                try {
                    client.newCall(request(url, headers, "bytes=$start-$end")).execute().use { r ->
                        if (r.code != 206) throw IOException("HTTP ${r.code}")
                        val bytes = r.body.bytes()
                        if (bytes.size.toLong() != end - start + 1) throw IOException("short read ${bytes.size}")
                        return bytes
                    }
                } catch (t: IOException) {
                    last = t
                    delay(500L * (attempt + 1))
                }
            }
            throw IOException("piece $i failed", last)
        }

        /** Starts pieces around every reader, nearest first, and drops ones no reader needs. */
        private fun window() {
            val positions = readers.values.toList()
            positions.sorted().forEach { p -> for (j in p..minOf(lastChunk(), p + AHEAD)) chunk(j) }
            chunks.keys.filter { k -> positions.none { p -> k in (p - BEHIND)..(p + AHEAD) } }
                .forEach { k -> chunks.remove(k)?.cancel() }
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
            val from = rangeHeader?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
            val to = rangeHeader?.substringAfter('-', "")?.substringBefore(',')?.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
            if (from >= total || from > to) {
                ex.responseHeaders.add("Content-Range", "bytes */$total")
                ex.sendResponseHeaders(416, -1)
                return
            }
            ex.responseHeaders.add("Content-Type", contentType)
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            if (rangeHeader != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
            val length = to - from + 1
            if (ex.requestMethod.equals("HEAD", true)) { ex.sendResponseHeaders(if (rangeHeader != null) 206 else 200, -1); return }
            ex.sendResponseHeaders(if (rangeHeader != null) 206 else 200, length)

            val reader = Thread.currentThread().id
            val out = ex.responseBody
            try {
                var pos = from
                while (pos <= to) {
                    val i = (pos / CHUNK).toInt()
                    readers[reader] = i
                    window()
                    val data = runBlocking { chunk(i).await() }
                    val off = (pos - i.toLong() * CHUNK).toInt()
                    val n = minOf(data.size - off, (to - pos + 1).toInt())
                    out.write(data, off, n)
                    pos += n
                }
                out.flush()
            } finally {
                readers.remove(reader)
            }
        }

        override fun close() { scope.cancel(); chunks.clear(); readers.clear() }
    }

    /** HLS: playlists rewritten to come through here; upcoming segments fetched in parallel. */
    private class HlsSession(val headers: Map<String, String>) : Session() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @OptIn(ExperimentalCoroutinesApi::class)
        private val fetchers = Dispatchers.IO.limitedParallelism(CONNECTIONS)
        /** Segment URLs in playback order, from the media playlists seen so far. */
        private val order = ConcurrentHashMap<String, Pair<List<String>, Int>>()
        private val cache = ConcurrentHashMap<String, Deferred<Pair<ByteArray, String?>>>()

        private fun get(url: String): Deferred<Pair<ByteArray, String?>> = cache.computeIfAbsent(url) {
            scope.async(fetchers) {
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
                throw IOException("segment failed", last)
            }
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
            val (bytes, type) = runBlocking { get(url).await() }
            ex.responseHeaders.add("Content-Type", type ?: "video/mp2t")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes)
        }

        override fun close() { scope.cancel(); cache.clear(); order.clear() }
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
