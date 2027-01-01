package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The read-ahead proxy against a local host that limits each connection to 2 MB/s. */
class StreamProxyTest {
    private val video = ByteArray(16 shl 20) { (it * 7 + it / 13).toByte() }
    private val segments = List(8) { s -> ByteArray(200_000) { (s + it).toByte() } }
    private lateinit var server: HttpServer
    private val base get() = "http://127.0.0.1:${server.address.port}"

    /** Writes at about [bytesPerSecond] per connection, like a host that throttles each stream. */
    private fun throttled(out: java.io.OutputStream, data: ByteArray, from: Int, len: Int, bytesPerSecond: Int) {
        val step = 64 * 1024
        var pos = from
        while (pos < from + len) {
            val n = minOf(step, from + len - pos)
            out.write(data, pos, n); pos += n
            Thread.sleep(1000L * n / bytesPerSecond)
        }
    }

    @BeforeTest fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 64)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/video.mp4") { ex ->
            val r = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
            val from = r?.substringBefore('-')?.toInt() ?: 0
            val to = r?.substringAfter('-')?.toIntOrNull() ?: (video.size - 1)
            ex.responseHeaders.add("Content-Type", "video/mp4")
            if (r != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/${video.size}")
            ex.sendResponseHeaders(if (r != null) 206 else 200, (to - from + 1).toLong())
            runCatching { throttled(ex.responseBody, video, from, to - from + 1, 2 shl 20) }
            ex.close()
        }
        server.createContext("/norange.mp4") { ex -> // ignores Range
            ex.sendResponseHeaders(200, video.size.toLong()); runCatching { ex.responseBody.write(video) }; ex.close()
        }
        server.createContext("/hls/") { ex ->
            val name = ex.requestURI.path.substringAfterLast('/')
            val body = when (name) {
                "master.m3u8" -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\nmedia.m3u8\n".toByteArray()
                "media.m3u8" -> buildString {
                    append("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=NONE\n")
                    segments.indices.forEach { append("#EXTINF:4.0,\nseg$it.ts\n") }
                    append("#EXT-X-ENDLIST\n")
                }.toByteArray()
                else -> segments[name.removePrefix("seg").removeSuffix(".ts").toInt()]
            }
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.write(body); ex.close()
        }
        server.start()
    }

    @AfterTest fun stop() { StreamProxy.closeAll(); server.stop(0) }

    private fun proxyFor(path: String, type: ExtractorLinkType) = runBlocking {
        assertNotNull(StreamProxy.urlFor(newExtractorLink("T", "T", "$base$path", type), mapOf("Referer" to "https://example.test/")))
    }

    private fun get(url: String, range: String? = null): Pair<Int, ByteArray> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        if (range != null) c.setRequestProperty("Range", range)
        return c.responseCode to c.inputStream.use { it.readBytes() }
    }

    @Test
    fun fileIsIdenticalAndFasterThanOneConnection() {
        val direct = System.nanoTime().also { get("$base/video.mp4") }.let { (System.nanoTime() - it) / 1_000_000 }
        val url = proxyFor("/video.mp4", ExtractorLinkType.VIDEO)
        val t = System.nanoTime()
        val (code, bytes) = get(url)
        val proxied = (System.nanoTime() - t) / 1_000_000
        assertEquals(200, code)
        assertContentEquals(video, bytes)
        println("16 MB at 2 MB/s per connection: direct $direct ms, through the proxy $proxied ms")
        assertTrue(proxied * 2 < direct, "proxy ($proxied ms) should be at least 2x faster than one connection ($direct ms)")
    }

    /** Milliseconds until the first 64 KB from [from] arrive, checking the bytes. */
    private fun firstBytesMs(url: String, from: Int): Long {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.setRequestProperty("Range", "bytes=$from-")
        val t = System.nanoTime()
        val first = c.inputStream.use { input -> ByteArray(64 * 1024).also { buf -> var n = 0; while (n < buf.size) n += input.read(buf, n, buf.size - n) } }
        val ms = (System.nanoTime() - t) / 1_000_000
        assertContentEquals(video.copyOfRange(from, from + first.size), first)
        return ms
    }

    @Test
    fun aSeekStartsAboutAsFastAsADirectConnection() {
        val url = proxyFor("/video.mp4", ExtractorLinkType.VIDEO)
        firstBytesMs(url, 0) // playback start (and the proxy's one-time range check)
        val direct = firstBytesMs("$base/video.mp4", 9_000_000)
        val proxied = firstBytesMs(url, 12_000_000) // a seek during playback
        println("first 64 KB after a seek: direct $direct ms, through the proxy $proxied ms")
        // Waiting for a whole 1 MB piece would take 500+ ms at 2 MB/s.
        assertTrue(proxied < direct + 150, "seek through the proxy took $proxied ms vs $direct ms direct")
    }

    @Test
    fun rangeRequestsReturnExactBytes() {
        val url = proxyFor("/video.mp4", ExtractorLinkType.VIDEO)
        val (code, bytes) = get(url, "bytes=5000000-5999999")
        assertEquals(206, code)
        assertContentEquals(video.copyOfRange(5_000_000, 6_000_000), bytes)
        val (_, tail) = get(url, "bytes=${video.size - 100}-")
        assertContentEquals(video.copyOfRange(video.size - 100, video.size), tail)
    }

    @Test
    fun hostWithoutRangeSupportIsReadDirectly() {
        val url = proxyFor("/norange.mp4", ExtractorLinkType.VIDEO)
        val (code, bytes) = get(url) // the proxy redirects; HttpURLConnection follows, like libVLC
        assertEquals(200, code)
        assertContentEquals(video, bytes)
    }

    @Test
    fun hlsPlaylistsAreRewrittenAndSegmentsServed() {
        val master = proxyFor("/hls/master.m3u8", ExtractorLinkType.M3U8)
        val masterText = String(get(master).second)
        val mediaUrl = masterText.lines().first { it.startsWith("http") }
        assertTrue(mediaUrl.startsWith("http://127.0.0.1:"), masterText)
        val mediaText = String(get(mediaUrl).second)
        val segUrls = mediaText.lines().filter { it.startsWith("http") }
        assertEquals(8, segUrls.size)
        assertTrue(segUrls.all { it.startsWith("http://127.0.0.1:") }, mediaText)
        segUrls.forEachIndexed { i, u -> assertContentEquals(segments[i], get(u).second) }
    }

    @Test
    fun rewriteResolvesRelativeUrisAndKeys() {
        val (text, segs) = StreamProxy.rewrite(
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:4,\n../a/seg1.ts\n#EXTINF:4,\nhttps://cdn.test/seg2.ts\n",
            "https://host.test/show/ep/index.m3u8", "http://127.0.0.1:1/h/x",
        )
        assertEquals(listOf("https://host.test/show/a/seg1.ts", "https://cdn.test/seg2.ts"), segs)
        assertTrue(text.contains("URI=\"http://127.0.0.1:1/h/x/s/${StreamProxy.encode("https://host.test/show/ep/key.bin")}/seg\""), text)
    }
}
