package com.lagradost.cloudstream4.ui

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsShortcutsTest {
    @Test
    fun resolveLauncherExeAcceptsPackagedExeAndRejectsJava() {
        val dir = Files.createTempDirectory("cs-win-shortcut-").toFile()
        try {
            val appExe = File(dir, "CloudStream.exe").apply { writeText("stub") }
            val javaExe = File(dir, "java.exe").apply { writeText("stub") }
            val javawExe = File(dir, "javaw.exe").apply { writeText("stub") }

            assertEquals(appExe, WindowsShortcuts.resolveLauncherExe(appExe.absolutePath, javaExe.absolutePath))
            assertEquals(appExe, WindowsShortcuts.resolveLauncherExe(null, appExe.absolutePath))
            assertNull(WindowsShortcuts.resolveLauncherExe(null, javaExe.absolutePath))
            assertNull(WindowsShortcuts.resolveLauncherExe(null, javawExe.absolutePath))
            assertNull(WindowsShortcuts.resolveLauncherExe(File(dir, "missing.exe").absolutePath, null))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun scriptEscapesSingleQuotesInPaths() {
        val dir = File("C:\\Users\\O'Connor\\Apps\\CloudStream")
        val exe = File(dir, "CloudStream.exe")
        val lnk = File("C:\\Users\\O'Connor\\Desktop\\CloudStream.lnk")
        val script = WindowsShortcuts.createShortcutScript(exe, lnk)

        assertTrue(script.contains("O''Connor\\Apps\\CloudStream\\CloudStream.exe"), script)
        assertTrue(script.contains("O''Connor\\Desktop\\CloudStream.lnk"), script)
        assertTrue(script.contains("IconLocation = '${WindowsShortcuts.psEscape(exe.absolutePath)},0'"), script)
    }

    @Test
    fun createsShortcutFileOnWindows() {
        if (!System.getProperty("os.name").lowercase().contains("win")) return
        val dir = Files.createTempDirectory("cs-lnk-test-").toFile()
        try {
            val exe = File(dir, "CloudStream.exe").apply { writeText("stub") }
            val lnk = File(dir, "CloudStream.lnk")
            val result = WindowsShortcuts.createShortcut(exe, lnk)
            assertTrue(result.isSuccess, result.exceptionOrNull()?.message)
            assertTrue(lnk.isFile && lnk.length() > 0, "expected non-empty .lnk file")
        } finally {
            dir.deleteRecursively()
        }
    }
}
