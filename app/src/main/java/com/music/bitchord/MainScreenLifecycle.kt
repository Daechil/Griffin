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
    override val lifecycle: Lifecycle get() = registry

    /** From Application.onCreate, before any activity can start. */
    fun install(app: Application) = app.registerActivityLifecycleCallbacks(this)

    override fun onActivityStarted(activity: Activity) {
        eventFor(started = true, mainScreen = activity is MainActivity)?.let(registry::handleLifecycleEvent)
    }

    override fun onActivityStopped(activity: Activity) {
        eventFor(
            started = false,
            mainScreen = activity is MainActivity,
            changingConfigurations = activity.isChangingConfigurations,
        )?.let(registry::handleLifecycleEvent)
    }

    /** Null when the main screen is no more or less visible than before: another activity, or a rotation. */
    internal fun eventFor(started: Boolean, mainScreen: Boolean, changingConfigurations: Boolean = false): Lifecycle.Event? =
        when {
            !mainScreen || changingConfigurations -> null
            started -> Lifecycle.Event.ON_START
            else -> Lifecycle.Event.ON_STOP
        }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
