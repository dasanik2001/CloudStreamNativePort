package com.lagradost.cloudstream4.plugins

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.fasterxml.jackson.databind.DeserializationFeature
import com.googlecode.d2j.dex.Dex2jar
import android.content.DesktopContext
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Loads CloudStream `.cs3` extensions on the desktop JVM.
 *
 * A `.cs3` file is a zip with `manifest.json` and Android `classes.dex`. The desktop JVM cannot
 * run DEX, so the DEX is translated to a JVM jar once (cached by content hash) and loaded with a
 * [URLClassLoader] whose parent is the app's class loader, so the plugin sees the same `library`
 * classes (MainAPI, APIHolder, ...) the app uses.
 */
class DesktopPluginLoader(private val cacheDir: Path) {

    data class LoadedPlugin(
        val file: File,
        val manifest: BasePlugin.Manifest,
        val instance: BasePlugin,
        val classLoader: URLClassLoader,
    )

    sealed class LoadResult {
        data class Success(val plugin: LoadedPlugin) : LoadResult()
        data class Failure(val file: File, val reason: String, val error: Throwable? = null) : LoadResult()
    }

    private companion object {
        const val CONVERTER_VERSION = 3
    }

    private val mapper = jacksonObjectMapper()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    fun load(file: File): LoadResult {
        return try {
            val (manifestBytes, dexBytes) = ZipFile(file).use { zip ->
                val manifest = zip.getEntry("manifest.json")
                    ?: return LoadResult.Failure(file, "No manifest.json")
                val dex = zip.getEntry("classes.dex")
                    ?: return LoadResult.Failure(file, "No classes.dex")
                zip.getInputStream(manifest).readBytes() to zip.getInputStream(dex).readBytes()
            }
            val manifest: BasePlugin.Manifest = mapper.readValue(manifestBytes)
            val className = manifest.pluginClassName
                ?: return LoadResult.Failure(file, "Manifest has no pluginClassName")
            if (manifest.requiresResources) {
                // Android resources (layouts, drawables) have no desktop equivalent yet.
                return LoadResult.Failure(file, "Plugin requires Android resources (not supported on desktop)")
            }

            val jar = translatedJar(dexBytes)
            val loader = URLClassLoader(
                "cs3:${file.name}",
                arrayOf(jar.toUri().toURL()),
                DesktopPluginLoader::class.java.classLoader,
            )
            val clazz = loader.loadClass(className)
            if (!BasePlugin::class.java.isAssignableFrom(clazz)) {
                loader.close()
                return LoadResult.Failure(file, "$className extends ${clazz.superclass?.name}, not BasePlugin")
            }
            val instance = clazz.getDeclaredConstructor().newInstance() as BasePlugin
            instance.filename = file.absolutePath
            // Same dispatch as Android's PluginManager: Plugin subclasses get a Context.
            if (instance is Plugin) instance.load(DesktopContext) else instance.load()
            LoadResult.Success(LoadedPlugin(file, manifest, instance, loader))
        } catch (t: Throwable) {
            LoadResult.Failure(file, "${t::class.java.name}: ${t.message}", t)
        }
    }

    /** Converts the extension's DEX ahead of [load] (safe to call in parallel); failures surface in [load]. */
    fun prepare(file: File) {
        runCatching {
            val dex = ZipFile(file).use { zip -> zip.getEntry("classes.dex")?.let { zip.getInputStream(it).readBytes() } } ?: return
            translatedJar(dex)
        }
    }

    /** DEX -> JVM jar, cached by SHA-256 of the DEX so each plugin version is translated once. */
    private fun translatedJar(dex: ByteArray): Path {
        val hash = MessageDigest.getInstance("SHA-256").digest(dex).joinToString("") { "%02x".format(it) }
        Files.createDirectories(cacheDir)
        // Bump CONVERTER_VERSION whenever translation options change, so stale jars are redone.
        val out = cacheDir.resolve("$hash-v$CONVERTER_VERSION.jar")
        if (Files.exists(out)) return out
        val tmp = Files.createTempFile(cacheDir, hash, ".jar.tmp")
        Files.delete(tmp) // Dex2jar.to() creates the zip itself
        Dex2jar.from(dex)
            .computeFrames(true) // the JVM verifier needs stack map frames; Android's doesn't
            .skipDebug(false)
            // Keep names like Kotlin's `constructor-impl` (inline classes) intact; dex2jar would
            // otherwise rename them to `constructor_impl` and break calls into kotlin-stdlib.
            .dontSanitizeNames(true)
            .to(tmp)
        ComposeStability.patch(tmp)
        runCatching { Files.move(tmp, out, java.nio.file.StandardCopyOption.ATOMIC_MOVE) }
            .onFailure { Files.deleteIfExists(tmp); if (!Files.exists(out)) throw it }
        return out
    }
}
