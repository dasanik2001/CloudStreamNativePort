package com.lagradost.cloudstream4.downloads

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Real downloads against a local server: resume after a dropped connection, HLS order, error pages. */
class DownloadsTest {
    companion object {
        private val tmp: File = Files.createTempDirectory("cs-downloads-test").toFile()
        init {
            // Must be set before Downloads is first touched, so nothing goes to the real folders.
            System.setProperty("cloudstream.downloads.dir", File(tmp, "files").path)
            System.setProperty("cloudstream.downloads.store", File(tmp, "downloads.json").path)
        }
    }

    private val video = ByteArray(12 shl 20) { (it * 31 + it / 7).toByte() }
    private val segments = List(5) { s -> ByteArray(300) { (s * 50 + it - 128).toByte() } }
    private var firstFullRequest = true
    private lateinit var server: HttpServer
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mp4") { ex ->
            val from = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            ex.responseHeaders.add("Content-Type", "video/mp4")
            if (from > 0) ex.responseHeaders.add("Content-Range", "bytes $from-${video.size - 1}/${video.size}")
            ex.sendResponseHeaders(if (from > 0) 206 else 200, (video.size - from).toLong())
            // The first full request drops after 3 MB, like a flaky host; the download must resume.
            val end = if (from == 0 && firstFullRequest) { firstFullRequest = false; 3 shl 20 } else video.size
            runCatching { ex.responseBody.write(video, from, end - from); ex.responseBody.flush() }
            ex.close()
        }
        server.createContext("/tiny.mp4") { ex ->
            val page = "<html>not found</html>".toByteArray()
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.sendResponseHeaders(200, page.size.toLong()); ex.responseBody.write(page); ex.close()
        }
        server.createContext("/hls/") { ex ->
            val name = ex.requestURI.path.substringAfterLast('/')
            val body = if (name == "index.m3u8") buildString {
                append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n")
                segments.indices.forEach { append("#EXTINF:2.0,\nseg$it.ts\n") }
                append("#EXT-X-ENDLIST\n")
            }.toByteArray() else segments[name.removePrefix("seg").removeSuffix(".ts").toInt()]
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.write(body); ex.close()
        }
        server.start()
    }

    @AfterTest fun stop() {
        server.stop(0)
        Downloads.entries.toList().forEach { Downloads.delete(it.id) }
    }

    private fun download(id: String, path: String, type: ExtractorLinkType): DownloadEntry = runBlocking {
        val link = newExtractorLink("Test", "Test source", "$base$path", type)
        Downloads.start(id, "TestApi", "$base/show", "Test Show", "Test Show · $id", id, null, emptyMap(), link, null)
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            val e = Downloads.get(id)!!
            if (e.status == DownloadStatus.Done || e.status == DownloadStatus.Failed) return@runBlocking e
            Thread.sleep(100)
        }
        error("download $id didn't finish: ${Downloads.get(id)}")
    }

    @Test
    fun fileResumesAfterADroppedConnection() {
        val e = download("ep-file", "/video.mp4", ExtractorLinkType.VIDEO)
        assertEquals(DownloadStatus.Done, e.status, e.error)
        assertTrue(e.file.endsWith("Test Show${File.separator}ep-file.mp4"), e.file)
        assertContentEquals(video, File(e.file).readBytes())
    }

    @Test
    fun hlsSegmentsAreJoinedInOrder() {
        val e = download("ep-hls", "/hls/index.m3u8", ExtractorLinkType.M3U8)
        assertEquals(DownloadStatus.Done, e.status, e.error)
        assertEquals(5, e.segmentsTotal)
        assertContentEquals(segments.reduce { a, b -> a + b }, File(e.file).readBytes())
    }

    @Test
    fun anErrorPageIsNotSavedAsAVideo() {
        val e = download("ep-tiny", "/tiny.mp4", ExtractorLinkType.VIDEO)
        assertEquals(DownloadStatus.Failed, e.status)
        assertTrue(e.error!!.startsWith("Not a video"), e.error)
    }

    @Test
    fun namesAreSafeOnMacAndWindows() {
        assertEquals("S1 E2_ Who_ What_", Downloads.safeName("S1 E2: Who? What*"))
        assertEquals("mkv", Downloads.videoExtension("https://x/a/file.MKV?token=1"))
        assertEquals("mp4", Downloads.videoExtension("https://x/stream/12345"))
    }
}
