package com.lagradost.cloudstream3

import android.content.Context
import android.content.DesktopContext
import com.lagradost.api.Log
import com.lagradost.cloudstream3.utils.AppUtils.toJsonLiteral
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.utils.DataStore.getSharedPrefs

/**
 * Desktop subset of the Android app's `CloudStreamApp` key-value helpers, with the same JVM
 * signatures (`CloudStreamApp.Companion.setKey(String, Object)` etc.) and storage format (JSON
 * strings in the `rebuild_preference` store), so extension settings behave the same.
 *
 * `getKey` is an inline reified function on Android, so its body is compiled into each extension
 * and only needs [Companion.getContext] plus `DataStore.getSharedPrefs` at runtime.
 */
class CloudStreamApp {
    companion object {
        private const val TAG = "CloudStreamApp"

        val context: Context?
            get() = DesktopContext

        fun <T> setKey(path: String, value: T) {
            try {
                context?.getSharedPrefs()?.edit()?.putString(path, value?.toJsonLiteral())?.apply()
            } catch (e: Exception) {
                Log.e(TAG, "setKey($path) failed: $e")
            }
        }

        fun <T> setKey(folder: String, path: String, value: T) = setKey(getFolderName(folder, path), value)

        fun getKeys(folder: String): List<String>? {
            val fixed = folder.trimEnd('/') + "/"
            return context?.getSharedPrefs()?.getAll()?.keys?.filter { it.startsWith(fixed) }
        }

        fun removeKey(path: String) {
            context?.getSharedPrefs()?.edit()?.remove(path)?.apply()
        }

        fun removeKey(folder: String, path: String) = removeKey(getFolderName(folder, path))

        fun removeKeys(folder: String): Int? {
            val keys = getKeys(folder) ?: return null
            val editor = context?.getSharedPrefs()?.edit() ?: return null
            keys.forEach { editor.remove(it) }
            editor.apply()
            return keys.size
        }
    }
}
