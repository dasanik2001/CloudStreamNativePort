package com.lagradost.cloudstream3

import android.app.Activity

/**
 * The Android app's CommonActivity, as extensions use it: the current activity (none on desktop,
 * so extensions skip what needs one) and toast messages, which the desktop app shows through
 * [toastHandler] or prints.
 */
object CommonActivity {
    @JvmStatic
    var activity: Activity? = null

    /** Set by the app to show a message; called from any thread. */
    @Volatile
    var toastHandler: ((String) -> Unit)? = null

    fun showToast(message: String?, duration: Int? = null) {
        val text = message?.takeIf { it.isNotBlank() } ?: return
        toastHandler?.invoke(text) ?: println("Extension: $text")
    }

    fun showToast(activity: Activity?, message: String?, duration: Int? = null) = showToast(message, duration)
}
