package android.content

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * File-backed [SharedPreferences]: one `<name>.properties` file per store. Values keep their type
 * with a one-letter prefix (s, l, i, b) so getLong/getString behave like Android's.
 */
class DesktopSharedPreferences private constructor(private val file: Path) : SharedPreferences {
    private val values = ConcurrentHashMap<String, Any>()

    init {
        if (Files.exists(file)) {
            val props = Properties()
            Files.newBufferedReader(file).use(props::load)
            for (name in props.stringPropertyNames()) {
                val raw = props.getProperty(name)
                if (raw.length < 2 || raw[1] != ':') continue
                val v = raw.substring(2)
                values[name] = when (raw[0]) {
                    'l' -> v.toLongOrNull() ?: continue
                    'i' -> v.toIntOrNull() ?: continue
                    'b' -> v.toBoolean()
                    else -> v
                }
            }
        }
    }

    override fun getAll(): Map<String, *> = HashMap(values)
    override fun getString(key: String?, defValue: String?) = values[key] as? String ?: defValue
    override fun getLong(key: String?, defValue: Long) = (values[key] as? Number)?.toLong() ?: defValue
    override fun getInt(key: String?, defValue: Int) = (values[key] as? Number)?.toInt() ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean) = values[key] as? Boolean ?: defValue
    override fun contains(key: String?) = key != null && values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()

    @Synchronized
    private fun save() {
        val props = Properties()
        for ((k, v) in values) {
            props.setProperty(k, when (v) {
                is Long -> "l:$v"
                is Int -> "i:$v"
                is Boolean -> "b:$v"
                else -> "s:$v"
            })
        }
        Files.createDirectories(file.parent)
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.newBufferedWriter(tmp).use { props.store(it, null) }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private inner class Editor : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any?>() // null value = remove
        private var clear = false

        override fun putString(key: String?, value: String?) = apply { key?.let { changes[it] = value } }
        override fun putLong(key: String?, value: Long) = apply { key?.let { changes[it] = value } }
        override fun putInt(key: String?, value: Int) = apply { key?.let { changes[it] = value } }
        override fun putBoolean(key: String?, value: Boolean) = apply { key?.let { changes[it] = value } }
        override fun remove(key: String?) = apply { key?.let { changes[it] = null } }
        override fun clear() = apply { clear = true }

        override fun commit(): Boolean {
            synchronized(this@DesktopSharedPreferences) {
                if (clear) values.clear()
                for ((k, v) in changes) if (v == null) values.remove(k) else values[k] = v
                save()
            }
            return true
        }

        // Android's apply() is asynchronous; writing synchronously is simpler and still correct.
        override fun apply() {
            commit()
        }
    }

    companion object {
        private val stores = ConcurrentHashMap<String, DesktopSharedPreferences>()

        /** Root directory; override with -Dcloudstream.prefs.dir=... for tests. */
        private val root: Path = Path.of(
            System.getProperty("cloudstream.prefs.dir")
                ?: Path.of(System.getProperty("user.home"), ".cloudstream-desktop", "prefs").toString()
        )

        fun get(name: String): SharedPreferences =
            stores.computeIfAbsent(name) {
                val safe = it.replace(Regex("[^A-Za-z0-9._-]"), "_")
                DesktopSharedPreferences(root.resolve("$safe.properties"))
            }
    }
}
