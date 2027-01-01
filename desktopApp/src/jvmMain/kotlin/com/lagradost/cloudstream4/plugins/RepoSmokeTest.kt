package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream4.ui.OFFICIAL_REPO
import com.lagradost.cloudstream4.ui.Providers
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess
import kotlin.uuid.Uuid

/**
 * Checks the install path the Extensions screen uses, without the UI:
 * fetch a repository, download + verify + load one extension, search with it, delete it.
 * Usage: repoSmokeTest [repoUrl] [internalName] [query] [keep]
 * With `keep`, the repository and extension stay installed (used to seed a UI test folder).
 */
fun main(args: Array<String>): Unit = runBlocking {
    val repoUrl = args.getOrNull(0) ?: OFFICIAL_REPO
    val wanted = args.getOrNull(1) ?: "InternetArchiveProvider"
    val query = args.getOrNull(2) ?: "apollo 11"
    DesktopRuntime.init()
    val (info, plugins) = DesktopRepositoryManager.getPlugins(RepositoryInfo(null, "Pending", repoUrl), Uuid.random())
    println("REPO ${info.name}: ${plugins.size} extensions (${plugins.joinToString { it.info.internalName }})")
    val plugin = plugins.firstOrNull { it.info.internalName == wanted } ?: run { println("FAIL no $wanted"); exitProcess(1) }
    var last = 0L
    val path = DesktopRepositoryManager.downloadPlugin(plugin.source!!) { done, _ -> last = done }
    println("INSTALLED $path ($last bytes, digest ${if (plugin.source!!.digest != null) "checked" else "not provided"})")
    val apis = Providers.all()
    println("PROVIDERS ${apis.joinToString { it.name }}")
    val results = Providers.search(apis.first(), query)
    println("SEARCH \"$query\": ${results.size} results; first: ${results.firstOrNull()?.name}")
    if (args.getOrNull(3) == "keep") {
        DesktopRepositoryManager.updateRepositoryInfo(info)
        println("KEPT")
        exitProcess(0)
    }
    DesktopRepositoryManager.deletePlugin(path)
    println("DELETED; providers now ${Providers.all().size}")
    exitProcess(if (results.isNotEmpty() && Providers.all().isEmpty()) 0 else 1)
}
