package android.content

/**
 * Desktop stand-in for `android.content.SharedPreferences`, limited to the members measured in
 * converted extension bytecode. Values persist per store name; see [DesktopSharedPreferences].
 */
interface SharedPreferences {
    fun getAll(): Map<String, *>
    fun getString(key: String?, defValue: String?): String?
    fun getLong(key: String?, defValue: Long): Long
    fun getInt(key: String?, defValue: Int): Int
    fun getBoolean(key: String?, defValue: Boolean): Boolean
    fun contains(key: String?): Boolean
    fun edit(): Editor

    interface Editor {
        fun putString(key: String?, value: String?): Editor
        fun putLong(key: String?, value: Long): Editor
        fun putInt(key: String?, value: Int): Editor
        fun putBoolean(key: String?, value: Boolean): Editor
        fun remove(key: String?): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}
