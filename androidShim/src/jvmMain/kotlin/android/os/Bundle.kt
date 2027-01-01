package android.os

/** Android's Bundle, as far as extensions pass one around: a string-keyed map. */
class Bundle {
    private val map = HashMap<String, Any?>()
    fun putString(key: String?, value: String?) { map[key ?: return] = value }
    fun getString(key: String?): String? = map[key] as? String
    fun containsKey(key: String?): Boolean = map.containsKey(key)
}
