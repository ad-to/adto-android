package app.adto.internal

import android.app.Activity
import android.app.Application
import android.os.Bundle
import app.adto.device.Device

/**
 * Tells the SDK what the app's screens do. An app can run for days without one:
 * a push message or a job starts its process too, and then nobody opened it.
 *
 * [watch] can come from any thread. All the rest runs on the main thread, some
 * of it in the app's own code, so it throws nothing and only posts.
 */
internal class AppStarts(
    private val line: Line,
    private val device: Device,
    private val linkEntry: LinkEntrySlot,
    private val log: Logger,
    /** Runs something on the main thread once that has nothing else to do. */
    private val whenMainIsIdle: (() -> Unit) -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private val started = mutableSetOf<Activity>()
    private var shown = false

    /** The app was on the screen before the SDK started, with activities that nobody told us of. They may still be there. */
    private var hasUnknown = false

    /** The last activity stopped only to be made again, for example after a rotation. */
    private var remaking = false

    fun watch(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
        // Not now: Android calls a normal start "on the screen" before its first activity, whose turn is next.
        whenMainIsIdle { guarded(::lookForUnknown) }
    }

    private fun lookForUnknown() {
        if (shown || !device.isOnScreen()) return
        hasUnknown = true
        show()
    }

    private fun show() {
        shown = true
        line.post { it.onScreenShown() }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = guarded {
        linkEntry.activityCreated(activity, savedInstanceState)
    }

    override fun onActivityStarted(activity: Activity) = guarded {
        device.activityStarted(activity)
        val isBack = started.isEmpty() && !hasUnknown && !remaking
        started += activity
        remaking = false
        if (!shown) show() else if (isBack) line.post { it.onForeground() }
    }

    override fun onActivityStopped(activity: Activity) = guarded {
        started -= activity
        // There may be more than one of them.
        if (hasUnknown) hasUnknown = device.isOnScreen()
        remaking = activity.isChangingConfigurations
    }

    private inline fun guarded(step: () -> Unit) {
        try {
            step()
        } catch (e: Throwable) {
            log.warn("The SDK could not follow a screen of the app: ${e.javaClass.simpleName}")
        }
    }

    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
