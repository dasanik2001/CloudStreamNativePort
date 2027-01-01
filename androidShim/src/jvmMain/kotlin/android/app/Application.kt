package android.app

import android.content.Context
import android.os.Bundle

/**
 * Android's Application. Desktop has none: extensions check `getApplicationContext() is
 * Application` before registering lifecycle callbacks, which is never true here, so the class
 * only has to exist (IndStream's load fails with NoClassDefFoundError otherwise).
 */
open class Application : Context() {
    interface ActivityLifecycleCallbacks {
        fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?)
        fun onActivityStarted(activity: Activity)
        fun onActivityResumed(activity: Activity)
        fun onActivityPaused(activity: Activity)
        fun onActivityStopped(activity: Activity)
        fun onActivitySaveInstanceState(activity: Activity, outState: Bundle)
        fun onActivityDestroyed(activity: Activity)
    }

    open fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {}
    open fun unregisterActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {}
}
