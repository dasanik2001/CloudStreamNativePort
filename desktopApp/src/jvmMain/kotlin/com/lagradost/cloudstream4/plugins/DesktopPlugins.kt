package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.utils.extractorApis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile

/**
 * Desktop counterpart of Android's PluginManager: keeps track of loaded extensions and loads or
 * unloads them at runtime. All state lives under ~/.cloudstream-desktop.
 */
object DesktopPlugins {
    val root: Path = Path.of(System.getProperty("user.home"), ".cloudstream-desktop")
    val pluginsDir: Path = root.resolve("plugins")
    val localDir: Path = pluginsDir.resolve("local")

    private val loader = DesktopPluginLoader(root.resolve("plugin-cache"))
    private val loaded = ConcurrentHashMap<String, DesktopPluginLoader.LoadedPlugin>()

    /** Load failures by absolute file path, for the Extensions screen. */
    val failures = ConcurrentHashMap<String, String>()

    private val _changes = MutableStateFlow(0)

    /** Increments whenever the set of loaded providers changes, so screens can refresh. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun isLoaded(path: String) = loaded.containsKey(path)

    @Synchronized
    fun load(file: File): DesktopPluginLoader.LoadResult {
        val path = file.absolutePath
        unloadInternal(path)
        val result = loader.load(file)
        when (result) {
            is DesktopPluginLoader.LoadResult.Success -> {
                loaded[path] = result.plugin
                failures.remove(path)
            }
            is DesktopPluginLoader.LoadResult.Failure -> { removeRegistered(path); failures[path] = result.reason }
        }
        _changes.value++
        return result
    }

    @Synchronized
    fun unload(path: String) {
        unloadInternal(path)
        failures.remove(path)
        _changes.value++
    }

    /** Same steps as Android's PluginManager.unloadPlugin. */
    private fun unloadInternal(path: String) {
        val plugin = loaded.remove(path)
        if (plugin != null) runCatching { plugin.instance.beforeUnload() }
        removeRegistered(path)
        if (plugin != null) runCatching { plugin.classLoader.close() }
    }

    /**
     * Drops every provider and extractor a plugin file registered. Also needed when load() throws
     * halfway: whatever it registered before failing would otherwise stay, and each retry would
     * add another copy.
     */
    private fun removeRegistered(path: String) {
        APIHolder.apis.filter { it.sourcePlugin == path }.forEach { APIHolder.removePluginMapping(it) }
        APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == path } }
        extractorApis.withLock { extractorApis.removeAll { it.sourcePlugin == path } }
    }

    /**
     * Load every installed .cs3 (repository and local) at startup, in parallel like Android's
     * PluginManager. Converted jars are cached, so after the first run this is mostly class loading.
     */
    fun loadAllInstalled() {
        if (!Files.isDirectory(pluginsDir)) return
        val files = Files.walk(pluginsDir).use { paths ->
            paths.filter { it.isRegularFile() && it.extension == "cs3" }.toList()
        }.map { it.toFile() }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        try {
            // The slow part (DEX -> JVM conversion on first run) in parallel...
            files.map { f -> pool.submit { loader.prepare(f) } }.forEach { runCatching { it.get() } }
        } finally {
            pool.shutdown()
        }
        // ...then class loading and registration in order, since APIHolder's mapping isn't safe to update concurrently.
        synchronized(this) {
            files.forEach { f ->
                when (val result = loader.load(f)) {
                    is DesktopPluginLoader.LoadResult.Success -> loaded[f.absolutePath] = result.plugin
                    is DesktopPluginLoader.LoadResult.Failure -> { removeRegistered(f.absolutePath); failures[f.absolutePath] = result.reason }
                }
            }
        }
        _changes.value++
    }
}
