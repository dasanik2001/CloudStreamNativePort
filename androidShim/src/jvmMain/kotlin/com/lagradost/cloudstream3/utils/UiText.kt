package com.lagradost.cloudstream3.utils

import android.content.Context

/** Desktop stand-in for the Android app's UiText. String resources have no desktop equivalent. */
sealed class UiText {
    data class DynamicString(val value: String) : UiText() {
        override fun toString(): String = value
    }

    class StringResource(val resId: Int, val args: List<Any>) : UiText() {
        override fun toString(): String = "resId = $resId"
    }

    fun asString(context: Context?): String = when (this) {
        is DynamicString -> value
        is StringResource -> toString()
    }
}
