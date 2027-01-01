package com.lagradost.cloudstream4.ui

import java.io.File

/**
 * Creates or removes Windows Desktop and Start Menu shortcuts (`.lnk`) for the packaged
 * `CloudStream.exe`, so portable/app-image installs can also appear in Windows Search and on
 * the Desktop in one click.
 */
object WindowsShortcuts {
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")

    /** Full path to the running packaged `CloudStream.exe`, or null when running via Gradle/IDE. */
    val launcherExe: File? by lazy {
        if (!isWindows) return@lazy null
        resolveLauncherExe(
            jpackagePath = System.getProperty("jpackage.app-path"),
            processCommand = ProcessHandle.current().info().command().orElse(null),
        )
    }

    val supported: Boolean get() = launcherExe != null

    private val desktopFolder: File by lazy {
        shellFolder("Desktop") ?: File(System.getProperty("user.home"), "Desktop")
    }

    private val startMenuProgramsFolder: File by lazy {
        shellFolder("Programs")
            ?: File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "Microsoft\\Windows\\Start Menu\\Programs")
    }

    val desktopShortcut: File get() = File(desktopFolder, "CloudStream.lnk")
    val startMenuShortcut: File get() = File(startMenuProgramsFolder, "CloudStream.lnk")

    fun hasDesktopShortcut(): Boolean = desktopShortcut.isFile
    fun hasStartMenuShortcut(): Boolean = startMenuShortcut.isFile

    fun addDesktopShortcut(): Result<File> {
        val exe = launcherExe ?: return Result.failure(IllegalStateException("Packaged CloudStream.exe not found"))
        return createShortcut(exe, desktopShortcut)
    }

    fun removeDesktopShortcut(): Result<Unit> = runCatching {
        if (desktopShortcut.exists() && !desktopShortcut.delete()) error("Couldn't remove ${desktopShortcut.absolutePath}")
    }

    fun addStartMenuShortcut(): Result<File> {
        val exe = launcherExe ?: return Result.failure(IllegalStateException("Packaged CloudStream.exe not found"))
        return createShortcut(exe, startMenuShortcut)
    }

    fun removeStartMenuShortcut(): Result<Unit> = runCatching {
        if (startMenuShortcut.exists() && !startMenuShortcut.delete()) error("Couldn't remove ${startMenuShortcut.absolutePath}")
    }

    internal fun resolveLauncherExe(jpackagePath: String?, processCommand: String?): File? {
        fun validExe(path: String?): File? {
            val f = path?.takeIf { it.isNotBlank() }?.let(::File) ?: return null
            val lower = f.name.lowercase()
            if (!lower.endsWith(".exe") || lower == "java.exe" || lower == "javaw.exe") return null
            return f.takeIf { it.isFile }
        }
        return validExe(jpackagePath) ?: validExe(processCommand)
    }

    internal fun psEscape(value: String): String = value.replace("'", "''")

    internal fun createShortcutScript(targetExe: File, shortcutFile: File, description: String = "CloudStream"): String {
        val target = psEscape(targetExe.absolutePath)
        val workDir = psEscape(targetExe.parentFile?.absolutePath.orEmpty())
        val lnk = psEscape(shortcutFile.absolutePath)
        val desc = psEscape(description)
        return "\$ws = New-Object -ComObject WScript.Shell; " +
            "\$s = \$ws.CreateShortcut('$lnk'); " +
            "\$s.TargetPath = '$target'; " +
            "\$s.WorkingDirectory = '$workDir'; " +
            "\$s.IconLocation = '$target,0'; " +
            "\$s.Description = '$desc'; " +
            "\$s.Save()"
    }

    internal fun createShortcut(targetExe: File, shortcutFile: File, description: String = "CloudStream"): Result<File> = runCatching {
        shortcutFile.parentFile?.mkdirs()
        val script = createShortcutScript(targetExe, shortcutFile, description)
        val proc = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText().trim()
        val code = proc.waitFor()
        if (code != 0 || !shortcutFile.isFile) {
            throw IllegalStateException(output.ifBlank { "powershell exited with code $code" })
        }
        shortcutFile
    }

    /** Resolves real Windows shell folders (including OneDrive-redirected Desktop). */
    private fun shellFolder(specialFolder: String): File? = runCatching {
        val proc = ProcessBuilder(
            "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
            "-Command", "[Environment]::GetFolderPath('$specialFolder')",
        ).redirectErrorStream(true).start()
        val path = proc.inputStream.bufferedReader().readText().trim()
        if (proc.waitFor() == 0 && path.isNotBlank()) File(path) else null
    }.getOrNull()
}
