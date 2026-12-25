package app.adto.testing

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import app.adto.Adto
import org.robolectric.Robolectric

/** What the app's activities do, as Android would report it. */
internal class FakeAppStarts(private val harness: Harness) {
    private var visible = 0
    private var shown = false

    /** [restored]: Android made it again, for example after a rotation. */
    fun activityCreated(intent: Intent = Intent(Intent.ACTION_MAIN), restored: Boolean = false): Activity {
        // Not started for real: only its intent is asked for.
        val activity = Robolectric.buildActivity(Activity::class.java, intent).get()
        harness.sdk.linkEntry?.activityCreated(activity, if (restored) Bundle() else null)
        return activity
    }

    fun started(activity: Activity = activityCreated()) {
        harness.device.activityStarted(activity)
        if (visible++ > 0) return
        val first = !shown
        shown = true
        harness.sdk.postIfStarted { if (first) it.onScreenShown() else it.onForeground() }
    }

    fun stopped() {
        visible--
    }

    fun newIntent(intent: Intent) = Adto.onNewIntent(intent)

    /** The first screen of the app, opened from its icon. */
    fun open() = started(activityCreated())

    fun relaunch() {
        visible = 0
        shown = false
    }

    companion object {
        fun link(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    }
}
