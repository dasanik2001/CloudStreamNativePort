package com.lagradost.cloudstream4.ui

import android.content.DesktopContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Browse choices that survive restarts: the Home provider and recent searches, as on Android. */
object AppPrefs {
    private val prefs by lazy { DesktopContext.getSharedPreferences("browse", 0) }
    private const val MAX_HISTORY = 20

    var homeProvider by mutableStateOf<String?>(null)
        private set

    /** Most recent first. */
    val searchHistory = mutableStateListOf<String>()

    init {
        runCatching {
            homeProvider = prefs.getString("home_provider", null)
            prefs.getString("search_history", null)?.split('\n')?.filter { it.isNotBlank() }?.let(searchHistory::addAll)
        }
    }

    fun saveHomeProvider(name: String) {
        homeProvider = name
        runCatching { prefs.edit().putString("home_provider", name).apply() }
    }

    fun addSearch(query: String) {
        val q = query.trim().replace('\n', ' ')
        if (q.isEmpty()) return
        searchHistory.removeAll { it.equals(q, ignoreCase = true) }
        searchHistory.add(0, q)
        while (searchHistory.size > MAX_HISTORY) searchHistory.removeAt(searchHistory.lastIndex)
        saveHistory()
    }

    fun removeSearch(query: String) { searchHistory.remove(query); saveHistory() }

    fun clearSearches() { searchHistory.clear(); saveHistory() }

    private fun saveHistory() {
        runCatching { prefs.edit().putString("search_history", searchHistory.joinToString("\n")).apply() }
    }
}
