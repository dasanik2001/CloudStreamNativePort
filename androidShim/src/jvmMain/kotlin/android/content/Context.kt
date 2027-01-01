package android.content

/**
 * Desktop stand-in for `android.content.Context`.
 *
 * Extensions see it only as the parameter of `Plugin.load(Context)`; none of the surveyed
 * shim-group extensions call methods on it. Add members here only when measured bytecode needs them.
 */
abstract class Context {
    /** Used by the copied donation helper in several extensions at load time. */
    open fun getApplicationContext(): Context = this

    /** `mode` is ignored; desktop stores are private to the user account anyway. */
    open fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        DesktopSharedPreferences.get(name ?: "default")

    open fun getPackageName(): String = "com.lagradost.cloudstream3"
}

/** The single Context instance handed to extensions on desktop. */
object DesktopContext : Context()
