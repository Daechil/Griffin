package com.music.bitchord

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * Started while [MainActivity] is on screen. ProcessLifecycleOwner counts every
 * activity, and the lock screen player and lyrics are activities too: with music
 * playing behind a locked phone it says the app is open, though nothing that
 * needs the app's own screen (the lossless check, its banner) can run there.
 */
internal object MainScreenLifecycle : Application.ActivityLifecycleCallbacks, LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    private val screens = StartedMainScreens()
    override val lifecycle: Lifecycle get() = registry

    /** From Application.onCreate, before any activity can start. */
    fun install(app: Application) = app.registerActivityLifecycleCallbacks(this)

    override fun onActivityStarted(activity: Activity) {
        screens.eventFor(activity, started = true, mainScreen = activity is MainActivity)?.let(registry::handleLifecycleEvent)
    }

    override fun onActivityStopped(activity: Activity) {
        screens.eventFor(
            activity,
            started = false,
            mainScreen = activity is MainActivity,
            changingConfigurations = activity.isChangingConfigurations,
        )?.let(registry::handleLifecycleEvent)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** The main screens started now: a second window, or one opening as another closes, overlaps the first. */
internal class StartedMainScreens {
    private val started = mutableSetOf<Any>()

    /** Null when the app is no more or less visible than before: another activity, a rotation, or one main screen of two. */
    fun eventFor(
        screen: Any,
        started: Boolean,
        mainScreen: Boolean,
        changingConfigurations: Boolean = false,
    ): Lifecycle.Event? {
        if (!mainScreen) return null
        if (started) this.started += screen else this.started -= screen
        return when {
            started -> Lifecycle.Event.ON_START
            changingConfigurations || this.started.isNotEmpty() -> null
            else -> Lifecycle.Event.ON_STOP
        }
    }
}
