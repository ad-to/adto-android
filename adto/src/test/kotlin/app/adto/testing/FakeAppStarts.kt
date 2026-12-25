package app.adto.testing

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import app.adto.Adto
import org.robolectric.Robolectric
import org.robolectric.util.ReflectionHelpers

/** What the app's activities do, as Android would report it to the SDK. */
internal class FakeAppStarts(private val harness: Harness) {
    private val screens get() = harness.sdk.appStarts
    private var visible = mutableListOf<Activity>()

    /** [restored]: Android made it again, for example after a rotation. */
    fun activityCreated(intent: Intent = Intent(Intent.ACTION_MAIN), restored: Boolean = false): Activity {
        // Not started for real: only its intent is asked for.
        val activity = Robolectric.buildActivity(Activity::class.java, intent).get()
        screens?.onActivityCreated(activity, if (restored) Bundle() else null)
        return activity
    }

    fun started(activity: Activity = activityCreated()) {
        visible += activity
        screens?.onActivityStarted(activity)
    }

    /** [remade]: Android will make it again at once. */
    fun stopped(activity: Activity = visible.last(), remade: Boolean = false) {
        visible -= activity
        ReflectionHelpers.setField(activity, "mChangingConfigurations", remade)
        screens?.onActivityStopped(activity)
    }

    fun newIntent(intent: Intent) = Adto.onNewIntent(intent)

    /** The first screen of the app, opened from its icon. */
    fun open() = started(activityCreated())

    /** The user leaves the app and comes back to the same screen. */
    fun comeBack() {
        val activity = visible.last()
        stopped(activity)
        started(activity)
    }

    fun relaunch() = visible.clear()

    companion object {
        fun link(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    }
}
