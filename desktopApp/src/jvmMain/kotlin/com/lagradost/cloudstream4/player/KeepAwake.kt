package com.lagradost.cloudstream4.player

import com.sun.jna.Library
import com.sun.jna.Native
import java.util.concurrent.Executors

/**
 * Stops the display from sleeping while a video plays, like Android's player keeping the screen
 * on. macOS: Apple's `caffeinate -d` for as long as playback lasts (`-w` ties it to this app, so
 * it ends even if the app crashes). Windows: SetThreadExecutionState with ES_DISPLAY_REQUIRED,
 * which holds only while the calling thread lives, hence one dedicated thread.
 */
object KeepAwake {
    private val os = System.getProperty("os.name").lowercase()
    private var caffeinate: Process? = null
    private var on = false

    private interface Kernel32 : Library {
        fun SetThreadExecutionState(flags: Int): Int
    }

    private const val ES_CONTINUOUS = 0x80000000.toInt()
    private const val ES_SYSTEM_REQUIRED = 0x00000001
    private const val ES_DISPLAY_REQUIRED = 0x00000002

    private val windows by lazy {
        runCatching { Native.load("kernel32", Kernel32::class.java) }.getOrNull()
    }
    private val windowsThread by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "keep-awake").apply { isDaemon = true } }
    }

    /** Whether the screen is currently being kept awake (for tests and Settings). */
    val active: Boolean get() = on

    @Synchronized
    fun set(keepAwake: Boolean) {
        if (keepAwake == on) return
        on = keepAwake
        when {
            os.contains("mac") -> if (keepAwake) {
                caffeinate = runCatching {
                    ProcessBuilder("/usr/bin/caffeinate", "-d", "-i", "-w", ProcessHandle.current().pid().toString())
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
                }.getOrNull()
            } else {
                caffeinate?.destroy()
                caffeinate = null
            }
            os.contains("win") -> windowsThread.execute {
                windows?.SetThreadExecutionState(
                    if (keepAwake) ES_CONTINUOUS or ES_DISPLAY_REQUIRED or ES_SYSTEM_REQUIRED else ES_CONTINUOUS,
                )
            }
        }
    }
}
