package com.lagradost.cloudstream4.player

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream4.plugins.DesktopPlugins
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/** Resume positions, like Android's "continue watching" position per episode. */
object WatchProgress {
    data class Entry(val positionMs: Long, val durationMs: Long, val updated: Long)

    private val mapper = jacksonObjectMapper()
    private val file = DesktopPlugins.root.resolve("watch-progress.json")
    private val entries: ConcurrentHashMap<String, Entry> by lazy {
        ConcurrentHashMap(runCatching { mapper.readValue<Map<String, Entry>>(file.toFile()) }.getOrDefault(emptyMap()))
    }

    fun key(apiName: String, data: String) = "$apiName|$data"

    /** Where to resume, or 0 when the item wasn't started or was nearly finished. */
    fun resumeAt(key: String): Long {
        val e = entries[key] ?: return 0
        return if (e.positionMs > 30_000 && e.durationMs > 0 && e.positionMs < e.durationMs * 0.95) e.positionMs else 0
    }

    fun get(key: String): Entry? = entries[key]

    fun save(key: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) return
        entries[key] = Entry(positionMs, durationMs, System.currentTimeMillis())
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
