package com.lagradost.cloudstream4.plugins

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.Plugin
import com.lagradost.cloudstream4.viewmodels.PluginDownloadSource
import com.lagradost.cloudstream4.viewmodels.PluginInfo
import com.lagradost.cloudstream4.viewmodels.PluginStatus
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import com.lagradost.cloudstream4.viewmodels.RepositoryManager
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.ZipFile
import kotlin.uuid.Uuid

/**
 * Desktop implementation of the shared [RepositoryManager] used by ExtensionsViewModel2.
 * Repository and plugin formats follow the Android app's RepositoryManager (repo.json with
 * `pluginLists`, each a plugins.json array).
 */
object DesktopRepositoryManager : RepositoryManager {
    private val mapper = jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    private val reposFile: Path = DesktopPlugins.root.resolve("repositories.json")
    private val http: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
        .build()
    private val noRedirectHttp: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    private data class RepoJson(
        val name: String? = null,
        val description: String? = null,
        val iconUrl: String? = null,
        val manifestVersion: Int? = null,
        val pluginLists: List<String> = emptyList(),
    )

    /** Same fields as the Android app's SitePlugin. */
    private data class SitePlugin(
        val url: String,
        val status: Int = 1,
        val version: Int = 0,
        val apiVersion: Int = 1,
        val name: String,
        val internalName: String,
        val authors: List<String> = emptyList(),
        val description: String? = null,
        val repositoryUrl: String? = null,
        val tvTypes: List<String>? = null,
        val language: String? = null,
        val iconUrl: String? = null,
        val fileSize: Long? = null,
        val fileHash: String? = null,
    )

    // ---- Repository list -------------------------------------------------------------------

    @Synchronized
    override fun getRepositories(): List<RepositoryInfo> =
        if (Files.exists(reposFile)) runCatching { mapper.readValue<List<RepositoryInfo>>(reposFile.toFile()) }
            .getOrDefault(emptyList()) else emptyList()

    @Synchronized
    private fun saveRepositories(list: List<RepositoryInfo>) {
        Files.createDirectories(reposFile.parent)
        val tmp = reposFile.resolveSibling("repositories.json.tmp")
        mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), list)
        Files.move(tmp, reposFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    override suspend fun updateRepositoryInfo(repository: RepositoryInfo) {
        synchronized(this) {
            val list = getRepositories().toMutableList()
            val i = list.indexOfFirst { it.url == repository.url }
            if (i >= 0) list[i] = repository else list += repository
            saveRepositories(list)
        }
    }

    override suspend fun deleteRepository(repository: RepositoryInfo) {
        synchronized(this) { saveRepositories(getRepositories().filterNot { it.url == repository.url }) }
        val dir = repoDir(repository.url).toFile()
        dir.listFiles()?.forEach { DesktopPlugins.unload(it.absolutePath) }
        dir.deleteRecursively()
    }

    // ---- Fetching ----------------------------------------------------------------------------

    /** Port of Android's RepositoryManager.parseRepoUrl, including cloudstreamrepo:// and shortcodes. */
    suspend fun parseRepoUrl(input: String): String? {
        val url = input.trim()
        val scheme = Regex("^(cloudstreamrepo://)|(https://cs\\.repo/\\??)")
        return when {
            url.contains(Regex("^https?://")) && !url.contains(scheme) -> url
            url.contains(scheme) -> url.replace(scheme, "").let { if (it.contains(Regex("^https?://"))) it else "https://$it" }
            url.matches(Regex("^[a-zA-Z0-9!_-]+$")) -> withContext(Dispatchers.IO) {
                runCatching {
                    val (host, code) = if (url.startsWith("!")) "py.md" to url.removePrefix("!") else "cutt.ly" to url
                    val req = HttpRequest.newBuilder(URI.create("https://$host/$code")).timeout(Duration.ofSeconds(20)).GET().build()
                    val location = noRedirectHttp.send(req, HttpResponse.BodyHandlers.discarding()).headers().firstValue("Location").orElse(null)
                    location?.takeUnless { it.startsWith("https://$host/404") || it.removeSuffix("/") == "https://$host" }
                }.getOrNull()
            }
            else -> null
        }
    }

    override suspend fun getPlugins(repository: RepositoryInfo, repositoryUuid: Uuid): Pair<RepositoryInfo, List<Plugin>> =
        withContext(Dispatchers.IO) {
            val url = parseRepoUrl(repository.url) ?: throw IllegalArgumentException("Not a repository URL: ${repository.url}")
            val repo: RepoJson = mapper.readValue(fetchText(url))
            if (repo.pluginLists.isEmpty()) throw IllegalStateException("Repository has no plugin lists")
            val sitePlugins = coroutineScope {
                repo.pluginLists.map { list ->
                    async { runCatching { mapper.readValue<List<SitePlugin>>(fetchText(list)) }.getOrDefault(emptyList()) }
                }.awaitAll().flatten()
            }
            val info = RepositoryInfo(
                iconUrl = repo.iconUrl,
                name = repo.name ?: url,
                url = url,
                description = repo.description,
            )
            info to sitePlugins.map { it.toPlugin(url, repositoryUuid) }
        }

    private fun SitePlugin.toPlugin(repoUrl: String, repoUuid: Uuid): Plugin {
        val file = pluginFile(repoUrl, internalName)
        return Plugin(
            info = PluginInfo(
                name = name,
                internalName = internalName,
                version = version,
                tvTypes = tvTypes.orEmpty().mapNotNull { t -> TvType.entries.firstOrNull { it.name == t } }.toPersistentList(),
                authors = authors.toPersistentList(),
                status = status,
                iconUrl = iconUrl,
                language = language,
                description = description,
                repositoryUrl = repositoryUrl,
            ),
            source = PluginDownloadSource(
                size = fileSize,
                internalName = internalName,
                pluginUrl = url,
                repositoryUrl = repoUrl,
                digest = DigestPair.parse(fileHash),
            ),
            status = failureStatus(file),
            downloadLocation = file.takeIf { it.exists() }?.absolutePath,
            repository = repoUuid,
        )
    }

    private fun failureStatus(file: File): PluginStatus =
        DesktopPlugins.failures[file.absolutePath]?.let { PluginStatus.Failed(IllegalStateException(it)) }
            ?: PluginStatus.Idle

    override fun getLocalPlugins(localUuid: Uuid): List<Plugin> {
        val files = DesktopPlugins.localDir.toFile().listFiles { f -> f.extension == "cs3" }.orEmpty()
        return files.map { file ->
            val manifest = runCatching {
                ZipFile(file).use { z -> mapper.readValue<BasePlugin.Manifest>(z.getInputStream(z.getEntry("manifest.json"))) }
            }.getOrNull()
            val name = manifest?.name ?: file.nameWithoutExtension
            Plugin(
                info = PluginInfo(
                    name = name, internalName = name, version = manifest?.version ?: 0,
                    tvTypes = emptyList<TvType>().toPersistentList(), authors = emptyList<String>().toPersistentList(),
                    status = 1, iconUrl = null, language = null, description = "Local file", repositoryUrl = null,
                ),
                source = null,
                status = failureStatus(file),
                downloadLocation = file.absolutePath,
                repository = localUuid,
            )
        }
    }

    // ---- Install / remove ------------------------------------------------------------------------

    override suspend fun downloadPlugin(source: PluginDownloadSource, downloadProgress: (Long, Long?) -> Unit): String =
        withContext(Dispatchers.IO) {
            val target = pluginFile(source.repositoryUrl, source.internalName)
            Files.createDirectories(target.toPath().parent)
            val tmp = File(target.parentFile, target.name + ".download")
            val req = HttpRequest.newBuilder(URI.create(source.pluginUrl)).timeout(Duration.ofMinutes(2)).GET().build()
            val resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream())
            if (resp.statusCode() !in 200..299) throw IllegalStateException("HTTP ${resp.statusCode()} for ${source.pluginUrl}")
            val total = source.size ?: resp.headers().firstValueAsLong("content-length").takeIf { it.isPresent }?.asLong
            val algo = source.digest?.algorithm?.let { javaDigestName(it) }
            val md = algo?.let { MessageDigest.getInstance(it) }
            var read = 0L
            resp.body().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md?.update(buf, 0, n)
                        read += n
                        downloadProgress(read, total)
                    }
                }
            }
            if (source.size != null && source.size != read) {
                tmp.delete(); throw IllegalStateException("Size mismatch: got $read bytes, expected ${source.size}")
            }
            if (md != null && !md.digest().contentEquals(source.digest!!.digest)) {
                tmp.delete(); throw IllegalStateException("Checksum mismatch for ${source.internalName}")
            }
            DesktopPlugins.unload(target.absolutePath)
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            when (val r = DesktopPlugins.load(target)) {
                is DesktopPluginLoader.LoadResult.Success -> target.absolutePath
                // Keep the file so the failure stays visible; the user can delete it from the list.
                is DesktopPluginLoader.LoadResult.Failure -> throw IllegalStateException("Installed but can't run on desktop: ${r.reason}")
            }
        }

    override suspend fun deletePlugin(location: String) {
        DesktopPlugins.unload(location)
        File(location).delete()
    }

    // ---- Helpers -----------------------------------------------------------------------------

    private fun fetchText(url: String): String {
        val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (resp.statusCode() !in 200..299) throw IllegalStateException("HTTP ${resp.statusCode()} for $url")
        return resp.body()
    }

    private fun javaDigestName(algo: String) = when (algo.lowercase().replace("-", "")) {
        "sha256" -> "SHA-256"
        "sha512" -> "SHA-512"
        "sha1" -> "SHA-1"
        "md5" -> "MD5"
        else -> null
    }

    /** One folder per repository, keyed by a short hash of its URL. */
    private fun repoDir(repoUrl: String): Path {
        val key = MessageDigest.getInstance("SHA-256").digest(repoUrl.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        return DesktopPlugins.pluginsDir.resolve(key)
    }

    private fun pluginFile(repoUrl: String, internalName: String): File {
        val safe = internalName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return repoDir(repoUrl).resolve("$safe.cs3").toFile()
    }
}
