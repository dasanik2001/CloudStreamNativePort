package com.lagradost.cloudstream4.player

import android.content.DesktopContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities

/** Resolution tiers for sources, like the Android player's "preferred video quality". */
object Resolution {
    /** Tiers shown as filters, best first. [AUTO] covers adaptive (HLS "Auto") and unknown quality. */
    val TIERS = listOf(2160, 1440, 1080, 720, 480, 360, 240, 144)
    const val AUTO = 0
    const val ALL = -1

    fun label(tier: Int) = when (tier) {
        ALL -> "All"
        AUTO -> "Auto/Other"
        2160 -> "4K"
        else -> "${tier}p"
    }

    /** The tier a link belongs to: the nearest standard resolution, or [AUTO] when it isn't known. */
    fun tierOf(link: ExtractorLink): Int = tierOf(link.quality)

    fun tierOf(q: Int): Int {
        if (q <= 0 || q == Qualities.Unknown.value) return AUTO
        return TIERS.minBy { kotlin.math.abs(it - q) }
    }

    /**
     * Order for auto-play and for the "All" list: the preferred tier, then lower tiers (closest
     * first), then higher ones, then Auto/unknown; Android picks the same way.
     */
    fun rank(link: ExtractorLink, preferred: Int): Int {
        val t = tierOf(link)
        if (t == AUTO) return 10_000
        if (preferred == ALL || preferred == AUTO) return -t // best first
        return when {
            t == preferred -> 0
            t < preferred -> 100 + (preferred - t)
            else -> 5_000 + (t - preferred)
        }
    }

    fun sorted(links: List<ExtractorLink>, preferred: Int): List<ExtractorLink> =
        links.sortedWith(compareBy<ExtractorLink> { rank(it, preferred) }.thenByDescending { it.quality })
}

/** Player preferences, saved with the app's other preferences. */
object PlayerSettings {
    private val prefs by lazy { DesktopContext.getSharedPreferences("player", 0) }

    /** Preferred resolution tier; 1080p by default. */
    var preferredResolution by mutableIntStateOf(1080)
        private set

    /**
     * Read ahead over several connections (StreamProxy). Off by default: on hosts that are slow to
     * answer each request, fetching in 1 MB pieces made streaming slower than one connection.
     */
    var fastBuffering by androidx.compose.runtime.mutableStateOf(false)
        private set

    init {
        runCatching { preferredResolution = prefs.getInt("preferred_resolution", 1080) }
        runCatching { fastBuffering = prefs.getBoolean("fast_buffering_v2", false) }
    }

    fun saveFastBuffering(on: Boolean) {
        fastBuffering = on
        runCatching { prefs.edit().putBoolean("fast_buffering_v2", on).apply() }
    }

    fun savePreferredResolution(tier: Int) {
        preferredResolution = tier
        runCatching { prefs.edit().putInt("preferred_resolution", tier).apply() }
    }
}
