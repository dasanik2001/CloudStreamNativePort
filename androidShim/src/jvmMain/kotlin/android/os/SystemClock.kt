package android.os

/** Android's SystemClock: time since the app started stands in for time since boot. */
object SystemClock {
    private val start = System.nanoTime()

    @JvmStatic fun elapsedRealtime(): Long = (System.nanoTime() - start) / 1_000_000
    @JvmStatic fun uptimeMillis(): Long = elapsedRealtime()
}
