package com.lagradost.cloudstream3.utils

import android.content.Context
import android.content.SharedPreferences

/** Same store name as the Android app (app/.../utils/DataStore.kt). */
const val PREFERENCES_NAME = "rebuild_preference"

/**
 * Desktop subset of the Android app's `DataStore`: the members extensions reach from the inlined
 * bodies of `CloudStreamApp.getKey(...)`, as measured in converted extension bytecode.
 */
object DataStore {
    fun Context.getSharedPrefs(): SharedPreferences = getSharedPreferences(PREFERENCES_NAME, 0)

    fun getFolderName(folder: String, path: String): String = "$folder/$path"
}
