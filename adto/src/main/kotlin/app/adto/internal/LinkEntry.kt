package app.adto.internal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * Finds the links in the intents that Android opens the app's activities with.
 * It runs inside the app's own code and reads what other apps wrote, so it
 * throws nothing.
 */
internal class LinkEntry(private val line: Line, private val parts: Parts) : LinkEntrySlot {
    /** On the main thread only. */
    private var sawActivity = false

    override fun activityCreated(activity: Activity, savedInstanceState: Bundle?) {
        val isFirst = !sawActivity
        sawActivity = true
        // With a saved state Android makes an activity again, and gives it the intent it had.
        val url = if (savedInstanceState == null) linkOf { activity.intent } else null
        when {
            url != null -> post(url, if (isFirst) LinkSource.LAUNCH else LinkSource.SYSTEM) { parts.device.launchInfo(activity)?.referrer }
            isFirst -> line.post { it.links.noLaunchLink() }
        }
    }

    override fun newIntent(intent: Intent) {
        val url = linkOf { intent } ?: return
        post(url, LinkSource.SYSTEM) { referrerOf(intent) }
    }

    private fun post(url: String, source: LinkSource, referrer: () -> String?) {
        val receivedAtMs = parts.clock.wallMs()
        val launchReferrer = orNull(referrer)
        line.post { it.links.arrive(url, source, receivedAtMs, launchReferrer) }
    }

    private fun linkOf(intent: () -> Intent?): String? = orNull {
        intent()?.takeUnless { it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 || it.action in shares }?.dataString
    }

    /** As `Activity.getReferrer` finds it. An activity that is open already keeps the one of its first intent. */
    @Suppress("DEPRECATION") // The new form does not work on Android 13.
    private fun referrerOf(intent: Intent): String? {
        // A copy: extras that Android fails to unpack are lost for whoever reads them next, and that is the app.
        val copy = Intent(intent)
        return (copy.getParcelableExtra<Uri>(Intent.EXTRA_REFERRER)?.toString() ?: copy.getStringExtra(Intent.EXTRA_REFERRER_NAME))
            ?.ifBlank { null }
    }

    private fun <T> orNull(read: () -> T?): T? = try {
        read()
    } catch (e: Throwable) {
        parts.log.debug { "A part of an intent could not be read: ${e.javaClass.simpleName}" }
        null
    }

    private companion object {
        /** Their address says whom to send something to. */
        val shares = setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_SENDTO)
    }
}
