package com.lagradost.cloudstream3.plugins

import android.content.Context
import android.content.res.Resources

/**
 * Desktop build of the Android app's `Plugin` base class (app/.../plugins/Plugin.kt), with the
 * same JVM signatures so converted `.cs3` extensions link against it.
 *
 * Left out for now: `registerVideoClickAction`, because `VideoClickAction` lives in the Android app
 * and none of the surveyed extensions call it. An extension that does fails with NoSuchMethodError
 * when it calls it, which the desktop loader reports as a load failure.
 */
abstract class Plugin : BasePlugin() {
    @Throws(Throwable::class)
    open fun load(context: Context) {
        load()
    }

    /** Always null on desktop: plugins that need Android resources are refused by the loader. */
    var resources: Resources? = null

    /** Extensions may set this; desktop has no settings UI for it yet. */
    var openSettings: ((context: Context) -> Unit)? = null
}
