package com.lagradost.cloudstream4.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/** Resume positions, like Android's "continue watching" position per episode. */
object WatchProgress {
    /** The title an episode belongs to, so Home can show and reopen it ("Continue watching"). */
    data class ShowInfo(
        val apiName: String,
        val url: String,
        val name: String,
        val posterUrl: String? = null,
        val posterHeaders: Map<String, String> = emptyMap(),
    )

    data class Entry(
        val positionMs: Long,
        val durationMs: Long,
        val updated: Long,
        /** What was playing, e.g. "Panchayat · S3 E5 Shanti Samjhauta". */
        val title: String? = null,
        val show: ShowInfo? = null,
    ) {
        /** Started, not nearly finished: the same rule as resuming. */
        fun inProgress() = positionMs > 30_000 && durationMs > 0 && positionMs < durationMs * 0.95
    }

    // Older files have no title/show; newer versions may add fields. Neither should lose progress.
    internal val mapper = jacksonObjectMapper()
        .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    private val file = DesktopPlugins.root.resolve("watch-progress.json")
    private val entries: ConcurrentHashMap<String, Entry> by lazy {
        ConcurrentHashMap(runCatching { mapper.readValue<Map<String, Entry>>(file.toFile()) }.getOrDefault(emptyMap()))
    }

    fun key(apiName: String, data: String) = "$apiName|$data"

    /** Where to resume, or 0 when the item wasn't started or was nearly finished. */
    fun resumeAt(key: String): Long {
        val e = entries[key] ?: return 0
        return if (e.inProgress()) e.positionMs else 0
    }

    fun get(key: String): Entry? = entries[key]

    fun save(key: String, positionMs: Long, durationMs: Long, title: String? = null, show: ShowInfo? = null) {
        if (durationMs <= 0) return
        val old = entries[key]
        entries[key] = Entry(positionMs, durationMs, System.currentTimeMillis(), title ?: old?.title, show ?: old?.show)
        version++
        flush()
    }

    /** Bumped on every change, so Home's row refreshes. */
    var version by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /**
     * Home's "Continue watching": the latest unfinished episode of each title, newest first.
     * Finishing an episode takes the title off the row until the next one is started.
     */
    fun continueWatching(limit: Int = 20): List<Pair<String, Entry>> = pickContinue(entries, limit)

    internal fun pickContinue(all: Map<String, Entry>, limit: Int = 20): List<Pair<String, Entry>> =
        all.entries.filter { it.value.show != null }
            .sortedByDescending { it.value.updated }
            .distinctBy { it.value.show!!.apiName + "|" + it.value.show!!.url }
            .filter { it.value.inProgress() }
            .take(limit)
            .map { it.key to it.value }

    /** Takes a title off "Continue watching" (its episodes keep their progress bars as finished). */
    fun dismiss(show: ShowInfo) {
        entries.replaceAll { _, e ->
            if (e.show?.apiName == show.apiName && e.show.url == show.url && e.inProgress()) e.copy(positionMs = e.durationMs) else e
        }
        version++
        flush()
    }

    @Synchronized
    private fun flush() {
        runCatching {
            Files.createDirectories(file.parent)
            val tmp = file.resolveSibling("watch-progress.json.tmp")
            mapper.writeValue(tmp.toFile(), entries.toMap())
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
