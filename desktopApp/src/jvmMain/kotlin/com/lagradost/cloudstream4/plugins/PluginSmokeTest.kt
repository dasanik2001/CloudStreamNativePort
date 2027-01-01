package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Phase 1 check: load `.cs3` files on the desktop JVM, then run search -> load -> loadLinks.
 *
 * ./gradlew :desktopApp:pluginSmokeTest -Pcs3=/path/Plugin.cs3[,/path/Other.cs3] -Pquery="night of the living dead"
 */
fun main(args: Array<String>): Unit = runBlocking {
    val files = args.getOrNull(0)?.split(",")?.map(::File)
        ?: run { System.err.println("usage: PluginSmokeTest <a.cs3[,b.cs3]> [query]"); exitProcess(2) }
    val query = args.getOrNull(1) ?: "night of the living dead"
    DesktopRuntime.init()
    val loader = DesktopPluginLoader(Path.of(System.getProperty("user.home"), ".cloudstream-desktop", "plugin-cache"))

    var failed = false
    for (file in files) {
        when (val result = loader.load(file)) {
            is DesktopPluginLoader.LoadResult.Failure -> {
                failed = true
                println("LOAD FAIL  ${file.name}: ${result.reason}")
                result.error?.printStackTrace()
            }
            is DesktopPluginLoader.LoadResult.Success ->
                println("LOAD OK    ${file.name} -> ${result.plugin.manifest.pluginClassName} v${result.plugin.manifest.version}")
        }
    }

    val providers = APIHolder.allProviders.toList()
    println("Providers registered: ${providers.map { it.name }}")

    // Load-only: prove extensions link and register, without contacting their sites.
    if (args.getOrNull(2) == "load-only") {
        println("SUMMARY load-only: ${files.size} files, ${providers.size} providers registered, failed=$failed")
        exitProcess(if (failed) 1 else 0)
    }

    for (api in providers) {
        println("\n== ${api.name} (${api.mainUrl})")
        val step = runCatching {
            val results = api.search(query, 1)?.items.orEmpty()
            println("search(\"$query\"): ${results.size} results")
            results.take(3).forEach { println("  - ${it.name}  ${it.url}") }
            if (results.isEmpty()) error("no search results")

            // Search ranking is the site's; try a few results until one has playable links.
            var links = 0
            for (result in results.take(5)) {
                val loaded = runCatching { api.load(result.url) }.getOrNull() ?: continue
                val data = when (loaded) {
                    is MovieLoadResponse -> loaded.dataUrl
                    is TvSeriesLoadResponse -> loaded.episodes.firstOrNull()?.data ?: continue
                    else -> continue
                }
                var subs = 0
                api.loadLinks(data, false, { subs++ }) { link ->
                    links++
                    if (links <= 3) println("  link: ${link.name} q=${link.quality} type=${link.type} ${link.url.take(100)}")
                }
                println("load(\"${loaded.name}\"): ${loaded::class.simpleName}; loadLinks(): $links links, $subs subtitles")
                if (links > 0) break
            }
            if (links == 0) error("no links from the top 5 results")
        }
        step.exceptionOrNull()?.let {
            failed = true
            println("FAIL: ${it::class.java.name}: ${it.message}")
            it.printStackTrace()
        }
    }
    exitProcess(if (failed || providers.isEmpty()) 1 else 0)
}
