package com.lagradost.cloudstream4.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeepAwakeTest {
    /** The display-sleep assertions macOS reports for this process (pmset lists them by pid). */
    private fun macAssertions(): Int {
        // pmset lists the assertion under caffeinate's own pid, which is a child of this process.
        val children = ProcessHandle.current().children().map { it.pid().toString() }.toList()
        val out = ProcessBuilder("pmset", "-g", "assertions").start().inputStream.bufferedReader().readText()
        return out.lines().count { line ->
            line.contains("PreventUserIdleDisplaySleep") && children.any { line.contains("pid $it(caffeinate)") }
        }
    }

    @Test
    fun displayStaysAwakeOnlyWhilePlaying() {
        val mac = System.getProperty("os.name").lowercase().contains("mac")
        KeepAwake.set(true)
        assertTrue(KeepAwake.active)
        if (mac) { Thread.sleep(500); assertEquals(1, macAssertions(), "caffeinate should hold the display awake") }
        KeepAwake.set(true) // repeated calls don't start a second one
        if (mac) assertEquals(1, macAssertions())
        KeepAwake.set(false)
        assertFalse(KeepAwake.active)
        if (mac) { Thread.sleep(500); assertEquals(0, macAssertions(), "released when playback stops") }
    }
}
