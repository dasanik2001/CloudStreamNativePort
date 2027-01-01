package com.lagradost.cloudstream4.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.media.MediaSlaveType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.base.TrackDescription
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.nio.ByteBuffer

/** Finds libVLC once: a bundled copy next to the app first, then an installed VLC. */
object Vlc {
    val factory: MediaPlayerFactory? by lazy {
        runCatching {
            // A copy bundled in the installer wins: vlcj's discovery checks jna.library.path first
            // and then sets VLC_PLUGIN_PATH in the process environment (lib/../plugins on macOS,
            // lib\\plugins on Windows). Otherwise it finds an installed VLC.
            bundledVlcDir()?.let { System.setProperty("jna.library.path", it.resolve("lib").absolutePath) }
            val started = System.currentTimeMillis()
            val discovery = NativeDiscovery()
            if (!discovery.discover()) return@runCatching null
            libVlcPath = discovery.discoveredPath()
            // Hardware decoding is libVLC's default (VideoToolbox on macOS, D3D11/DXVA on Windows).
            // --http-reconnect: many streaming hosts close the connection on a seek (range request);
            // without it libVLC stalls there instead of reconnecting.
            // --reset-plugins-cache (packaging only, see vlcPluginCache): writes plugins.dat next to
            // the plugins. Without that cache libVLC opens and checks every plugin (~340) at each start.
            val cacheGen = System.getProperty("cloudstream.vlc.writeCache") == "true"
            val args = listOf("--no-video-title-show", "--quiet", "--network-caching=3000", "--http-reconnect") +
                (if (cacheGen) listOf("--reset-plugins-cache") else emptyList())
            MediaPlayerFactory(*args.toTypedArray()).also {
                println("libVLC ready in ${System.currentTimeMillis() - started} ms from $libVlcPath")
            }
        }.getOrNull().also { state = if (it != null) State.Ready else State.Missing }
    }

    enum class State { Loading, Ready, Missing }

    /** Observable: Loading until [warmUp]'s background load finishes. */
    var state by androidx.compose.runtime.mutableStateOf(State.Loading)
        private set

    /**
     * Loads libVLC on a background thread. Started at app launch: loading can take a while (long
     * without a plugin cache), and doing it on the UI thread froze the window on the first episode
     * click.
     */
    fun warmUp() {
        if (state != State.Loading) return
        Thread({ factory }, "libvlc-init").apply { isDaemon = true }.start()
    }

    /** Blocks until libVLC has loaded; don't call on the UI thread. */
    val available: Boolean get() = factory != null

    /** Folder libVLC was loaded from, shown in Settings. */
    var libVlcPath: String? = null
        private set

    private fun bundledVlcDir(): File? =
        System.getProperty("compose.application.resources.dir")?.let(::File)?.resolve("vlc")?.takeIf { it.resolve("lib").isDirectory }
}

/**
 * One libVLC player that renders into a Skia bitmap, so video is drawn by Compose like any other
 * content (the only approach that works on macOS). Decoding stays in libVLC on the GPU where
 * available; each frame costs one copy into the bitmap.
 */
class VlcPlayer {
    val player: EmbeddedMediaPlayer = Vlc.factory!!.mediaPlayers().newEmbeddedMediaPlayer()

    // --- State read by the UI (written from libVLC threads; Compose state is thread-safe to write) ---
    var frame by mutableIntStateOf(0); private set
    var bitmap: Bitmap? = null; private set
    var videoWidth by mutableIntStateOf(0); private set
    var videoHeight by mutableIntStateOf(0); private set
    var timeMs by mutableLongStateOf(0); private set
    var lengthMs by mutableLongStateOf(0); private set
    var isPlaying by mutableStateOf(false); private set
    var buffering by mutableStateOf(true); private set
    var ended by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var tracksVersion by mutableIntStateOf(0); private set

    private val lock = Any()
    private var info: ImageInfo? = null
    /** The bitmap's own pixel memory, so each frame is one native copy (no Java array in between). */
    private var target: ByteBuffer? = null

    private val formatCallback = object : BufferFormatCallback {
        override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
            synchronized(lock) {
                info = ImageInfo(sourceWidth, sourceHeight, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                val b = Bitmap().apply { allocPixels(info!!) }
                val addr = b.peekPixels()!!.addr
                target = com.sun.jna.Pointer(addr).getByteBuffer(0, sourceWidth.toLong() * sourceHeight * 4)
                bitmap?.close()
                bitmap = b
            }
            videoWidth = sourceWidth
            videoHeight = sourceHeight
            return RV32BufferFormat(sourceWidth, sourceHeight)
        }

        override fun allocatedBuffers(buffers: Array<out ByteBuffer>) {}
    }

    private val renderCallback = RenderCallback { _, buffers, _ ->
        synchronized(lock) {
            val b = bitmap ?: return@RenderCallback
            val dst = target ?: return@RenderCallback
            val src = buffers[0].duplicate().apply { rewind() }
            dst.clear()
            if (src.remaining() > dst.remaining()) src.limit(src.position() + dst.remaining())
            dst.put(src) // native memcpy into Skia's memory
            b.notifyPixelsChanged()
        }
        frame++
    }

    /** Runs [block] with the current frame while libVLC can't swap it underneath. */
    fun <T> withFrame(block: (Bitmap) -> T): T? = synchronized(lock) { bitmap?.let(block) }

    init {
        player.videoSurface().set(Vlc.factory!!.videoSurfaces().newVideoSurface(formatCallback, renderCallback, true))
        player.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
            override fun playing(mediaPlayer: MediaPlayer) { isPlaying = true; buffering = false; ended = false; tracksVersion++ }
            override fun paused(mediaPlayer: MediaPlayer) { isPlaying = false }
            override fun stopped(mediaPlayer: MediaPlayer) { isPlaying = false }
            override fun finished(mediaPlayer: MediaPlayer) { isPlaying = false; ended = true }
            override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) { buffering = newCache < 100f }
            override fun timeChanged(mediaPlayer: MediaPlayer, newTime: Long) { timeMs = newTime }
            override fun lengthChanged(mediaPlayer: MediaPlayer, newLength: Long) { lengthMs = newLength; tracksVersion++ }
            override fun error(mediaPlayer: MediaPlayer) { error = "This source couldn't be played"; buffering = false }
        })
    }

    /** Starts a stream. Headers libVLC can pass are Referer and User-Agent. */
    private var lastOpen: (Long) -> Unit = {}

    /** Time of the last seek that hasn't been confirmed by playback yet, or null. */
    var pendingSeekMs by mutableStateOf<Long?>(null); private set
    private var pendingSince = 0L

    /**
     * [isStream]: HLS/DASH, which libVLC's adaptive module already downloads segments ahead for.
     * Plain video files get a 64 MB read-ahead (about a minute of 1080p) so a slow or uneven host
     * doesn't stall playback; libVLC otherwise only buffers [network-caching], 3 s. Android's
     * ExoPlayer keeps up to 50 s buffered.
     */
    fun open(url: String, referer: String?, userAgent: String?, startAtMs: Long, audioTracks: List<String>, isStream: Boolean = false) {
        lastOpen = { at -> open(url, referer, userAgent, at, audioTracks, isStream) }
        pendingSeekMs = null
        error = null; ended = false; buffering = true; timeMs = startAtMs; lengthMs = 0
        val options = buildList {
            if (!referer.isNullOrBlank()) add(":http-referrer=$referer")
            if (!userAgent.isNullOrBlank()) add(":http-user-agent=$userAgent")
            if (startAtMs > 0) add(":start-time=${startAtMs / 1000.0}")
            if (!isStream) { add(":stream-filter=prefetch"); add(":prefetch-buffer-size=65536") }
        }
        player.submit {
            player.media().play(url, *options.toTypedArray())
            audioTracks.forEach { player.media().addSlave(MediaSlaveType.AUDIO, it, false) }
        }
    }

    fun togglePause() = player.submit { if (player.status().isPlaying) player.controls().pause() else player.controls().play() }
    fun seekTo(ms: Long) {
        val target = ms.coerceAtLeast(0).let { if (lengthMs > 0) it.coerceAtMost(lengthMs - 1000) else it }
        timeMs = target
        pendingSeekMs = target; pendingSince = System.currentTimeMillis()
        player.submit { player.controls().setTime(target) }
    }

    /**
     * Called about once a second. If a seek hasn't resumed playback within [stallMs] (the server
     * didn't answer the range request), reopen the stream at the target, like a fresh start.
     * Returns true when it had to reopen.
     */
    fun checkSeekStall(stallMs: Long = 8000): Boolean {
        val target = pendingSeekMs ?: return false
        val actual = runCatching { player.status().time() }.getOrDefault(-1)
        if (actual >= 0 && kotlin.math.abs(actual - target) < 15_000 && player.status().isPlaying && !buffering) {
            pendingSeekMs = null
            return false
        }
        if (System.currentTimeMillis() - pendingSince < stallMs) return false
        pendingSeekMs = null
        lastOpen(target)
        return true
    }
    /** Opens the current source again where it stopped, after an error. */
    fun retry() { val at = timeMs; lastOpen(at) }

    /** Repeated presses add up from the last target, so holding an arrow key doesn't fight libVLC. */
    fun seekBy(deltaMs: Long) = seekTo((pendingSeekMs ?: timeMs) + deltaMs)
    fun setRate(rate: Float) = player.submit { player.controls().setRate(rate) }
    fun setVolume(percent: Int) = player.submit { player.audio().setVolume(percent.coerceIn(0, 200)) }
    fun setMute(mute: Boolean) = player.submit { player.audio().setMute(mute) }

    // Subtitles: embedded tracks come from libVLC; external files are added with setSubTitleFile.
    fun subtitleTracks(): List<TrackDescription> = runCatching { player.subpictures().trackDescriptions() }.getOrDefault(emptyList())
    fun subtitleTrack(): Int = runCatching { player.subpictures().track() }.getOrDefault(-1)
    fun setSubtitleTrack(id: Int) = player.submit { player.subpictures().setTrack(id); tracksVersion++ }
    fun setSubtitleFile(file: File) = player.submit { player.subpictures().setSubTitleFile(file); tracksVersion++ }
    /** Positive delay shows subtitles later. */
    fun setSubtitleDelayMs(ms: Long) = player.submit { player.subpictures().setDelay(ms * 1000) }

    fun audioTracks(): List<TrackDescription> = runCatching { player.audio().trackDescriptions() }.getOrDefault(emptyList())
    fun audioTrack(): Int = runCatching { player.audio().track() }.getOrDefault(-1)
    fun setAudioTrack(id: Int) = player.submit { player.audio().setTrack(id); tracksVersion++ }

    fun release() {
        runCatching { player.controls().stop() }
        runCatching { player.release() }
    }
}
