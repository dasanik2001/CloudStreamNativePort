package android.os

/** Android's Build, for extensions that check the OS version: reports a current Android (14). */
object Build {
    @JvmField val MANUFACTURER: String = "desktop"
    @JvmField val MODEL: String = System.getProperty("os.name") ?: "desktop"

    object VERSION {
        @JvmField val SDK_INT: Int = 34
        @JvmField val RELEASE: String = "14"
    }

    object VERSION_CODES {
        const val O = 26
        const val P = 28
        const val Q = 29
        const val R = 30
        const val S = 31
        const val TIRAMISU = 33
        const val UPSIDE_DOWN_CAKE = 34
    }
}
