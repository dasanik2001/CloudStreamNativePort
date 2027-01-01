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
import kotlin.test.assertFalse
import kotlin.test.assertNull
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
    private val running = java.util.concurrent.atomic.AtomicInteger()
    private val maxRunning = java.util.concurrent.atomic.AtomicInteger()
    private lateinit var server: HttpServer
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/slow.mp4") { ex ->
            val from = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            ex.responseHeaders.add("Content-Type", "video/mp4")
            if (from > 0) ex.responseHeaders.add("Content-Range", "bytes $from-${video.size - 1}/${video.size}")
            ex.sendResponseHeaders(if (from > 0) 206 else 200, (video.size - from).toLong())
            // Stream in small chunks with pauses so the download stays actively open while we pause/delete it.
            var pos = from
            val step = 256 * 1024
            runCatching {
                while (pos < video.size) {
                    val n = minOf(step, video.size - pos)
                    ex.responseBody.write(video, pos, n)
                    ex.responseBody.flush()
                    pos += n
                    Thread.sleep(25)
                }
            }
            ex.close()
        }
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
        server.createContext("/ep/") { ex -> // a season's episodes, slow enough to see how many run at once
            val now = running.incrementAndGet()
            maxRunning.accumulateAndGet(now) { x, y -> maxOf(x, y) }
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.sendResponseHeaders(200, video.size.toLong())
            runCatching { for (off in video.indices step (1 shl 20)) { ex.responseBody.write(video, off, minOf(1 shl 20, video.size - off)); Thread.sleep(40) } }
            running.decrementAndGet()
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

    @Test
    fun seasonDownloadsTwoAtATimeInOrderAndSkipsABrokenSource() = runBlocking {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        Downloads.sourceFinder = { _, data ->
            asked += data
            // The 1080p source is an error page; the 720p one works.
            listOf(
                newExtractorLink("Bad", "Bad 1080p", "$base/tiny.mp4?$data", ExtractorLinkType.VIDEO) { quality = 1080 },
                newExtractorLink("Good", "Good 720p", "$base/ep/$data.mp4", ExtractorLinkType.VIDEO) { quality = 720 },
            ) to null
        }
        val items = (1..5).map { Downloads.SeasonItem("s1e$it", "Show · S1 E$it", "e$it") }
        assertEquals(5, Downloads.startSeason("TestApi", "$base/show", "Show", null, emptyMap(), items))
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline && items.any { Downloads.get(it.id)?.status != DownloadStatus.Done }) {
            assertTrue(Downloads.entries.count { it.status == DownloadStatus.Downloading } <= 2)
            assertTrue(items.none { Downloads.get(it.id)?.status == DownloadStatus.Failed }, Downloads.entries.toString())
            Thread.sleep(50)
        }
        items.forEach { item ->
            val e = Downloads.get(item.id)!!
            assertEquals(DownloadStatus.Done, e.status, e.toString())
            assertEquals("Good 720p", e.linkName)
            assertContentEquals(video, File(e.file).readBytes())
        }
        assertEquals(2, maxRunning.get(), "two episodes should download at once")
        assertEquals(listOf("e1", "e2"), asked.take(2).sorted()) // episode order
        // Already queued or done: nothing new.
        assertEquals(0, Downloads.startSeason("TestApi", "$base/show", "Show", null, emptyMap(), items))
    }

    @Test
    fun deletingAnActiveDownloadRemovesItsPartialFile() {
        val link = runBlocking { newExtractorLink("Test", "Test source", "$base/slow.mp4", ExtractorLinkType.VIDEO) }
        Downloads.start("ep-del", "TestApi", "$base/show", "Test Show", "Test Show · ep-del", "ep-del", null, emptyMap(), link, null)
        val file = File(Downloads.get("ep-del")!!.file)
        val writeDeadline = System.currentTimeMillis() + 10_000
        while ((!file.exists() || file.length() == 0L) && System.currentTimeMillis() < writeDeadline) Thread.sleep(25)
        assertTrue(file.exists() && file.length() > 0L, "download should have created a partial file before delete")

        Downloads.delete("ep-del")
        assertNull(Downloads.get("ep-del"))

        val deleteDeadline = System.currentTimeMillis() + 10_000
        while (file.exists() && System.currentTimeMillis() < deleteDeadline) Thread.sleep(50)
        assertFalse(file.exists(), "partial file should be deleted even when cancelled mid-stream: $file")
    }

    @Test
    fun rapidPauseAndResumeKeepsJobTrackedAndFileIntact() {
        val link = runBlocking { newExtractorLink("Test", "Test source", "$base/slow.mp4", ExtractorLinkType.VIDEO) }
        Downloads.start("ep-pr", "TestApi", "$base/show", "Test Show", "Test Show · ep-pr", "ep-pr", null, emptyMap(), link, null)
        val file = File(Downloads.get("ep-pr")!!.file)
        val startDeadline = System.currentTimeMillis() + 10_000
        while ((!file.exists() || file.length() == 0L) && System.currentTimeMillis() < startDeadline) Thread.sleep(25)

        // Immediately pause and resume while the first coroutine is unwinding, then pause again
        // to confirm the resumed job is still tracked and controllable.
        Downloads.pause("ep-pr")
        Downloads.resume("ep-pr")
        Thread.sleep(150)
        Downloads.pause("ep-pr")
        assertEquals(DownloadStatus.Paused, Downloads.get("ep-pr")?.status)
        val sizeWhenPaused = file.length()
        Thread.sleep(400)
        assertEquals(DownloadStatus.Paused, Downloads.get("ep-pr")?.status)
        assertTrue(file.length() - sizeWhenPaused <= 512 * 1024, "paused download should stop writing")

        // Resume to completion and verify the bytes are completely intact.
        Downloads.resume("ep-pr")
        val doneDeadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < doneDeadline) {
            val e = Downloads.get("ep-pr")!!
            if (e.status == DownloadStatus.Done || e.status == DownloadStatus.Failed) break
            Thread.sleep(100)
        }
        val final = Downloads.get("ep-pr")!!
        assertEquals(DownloadStatus.Done, final.status, final.error)
        assertContentEquals(video, file.readBytes())
    }
}
