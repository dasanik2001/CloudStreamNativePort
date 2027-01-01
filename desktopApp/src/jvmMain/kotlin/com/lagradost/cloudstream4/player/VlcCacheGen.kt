package com.lagradost.cloudstream4.player

import kotlin.system.exitProcess

/**
 * Packaging step (./gradlew :desktopApp:vlcPluginCache): starts the bundled libVLC once with
 * --reset-plugins-cache, which writes plugins.dat next to its plugins. VLC's own downloads don't
 * include one, and without it every app start opens and checks each plugin (minutes on a cold Mac).
 */
fun main() {
    System.setProperty("cloudstream.vlc.writeCache", "true")
    val t = System.currentTimeMillis()
    val factory = Vlc.factory ?: run { System.err.println("libVLC not found"); exitProcess(1) }
    println("libVLC from ${Vlc.libVlcPath} started in ${System.currentTimeMillis() - t} ms")
    factory.release()
    exitProcess(0)
}
