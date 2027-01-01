package com.lagradost.cloudstream4.player

/**
 * Tracks which episode the shared libVLC player is actually showing, so progress is always saved
 * to that episode. After Next is pressed the old video keeps playing while the next episode's
 * sources load; saves must stay with the old episode until [switchTo] records the new stream that
 * has just been opened in the player.
 */
internal class EpisodeProgressTracker(
    private val persist: (key: String, positionMs: Long, durationMs: Long, title: String?, show: WatchProgress.ShowInfo?) -> Unit =
        WatchProgress::save,
) {
    private data class Owner(val key: String, val title: String, val show: WatchProgress.ShowInfo?)

    private var owner: Owner? = null

    /** Key of the episode currently loaded in the player, or null before the first source opens. */
    val currentKey: String? get() = owner?.key

    /** Saves progress for the episode currently in the player; ignores saves before playback starts. */
    fun save(positionMs: Long, durationMs: Long) {
        val o = owner ?: return
        if (durationMs <= 0) return
        persist(o.key, positionMs, durationMs, o.title, o.show)
    }

    /**
     * Records the episode whose stream is about to be opened. If it differs from the previous one,
     * the old episode's progress is saved first, before the player overwrites its time and length.
     */
    fun switchTo(key: String, title: String, show: WatchProgress.ShowInfo?, positionMs: Long, durationMs: Long) {
        if (owner?.key != key) save(positionMs, durationMs)
        owner = Owner(key, title, show)
    }
}
