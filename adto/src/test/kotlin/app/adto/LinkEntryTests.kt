package app.adto

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import app.adto.internal.LinkSource
import app.adto.internal.NoLinks
import app.adto.internal.Wiring
import app.adto.testing.FakeAppStarts
import app.adto.testing.FakeClock
import app.adto.testing.Harness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which intents bring a link, and what is read of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 34])
class LinkEntryTests {
    private val arrived = mutableListOf<String>()
    private val h = Harness(
        Wiring(
            links = {
                object : NoLinks() {
                    override fun arrive(url: String, source: LinkSource, receivedAtMs: Long, launchReferrer: String?) {
                        arrived += "$source $url after ${receivedAtMs - FakeClock.START_MS} from $launchReferrer"
                    }

                    override fun noLaunchLink() {
                        arrived += "no launch link"
                    }
                }
            },
        ),
    ).also { it.start() }

    private val spring = "https://demo.adto.app/spring"

    /** Android's own word for who opened an activity, when the intent has none. This is Robolectric's. */
    private val opener = "android-app://referrer"

    private fun link() = FakeAppStarts.link(spring)

    private fun arrived(): List<String> {
        h.settle()
        return arrived.toList().also { arrived.clear() }
    }

    @Test
    fun `the first activity has the launch link, and every later one a link like any other`() {
        h.advance(5)
        Robolectric.buildActivity(Activity::class.java, link().putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://com.example"))).setup()
        // The time is that of the arrival, however late the line comes to it.
        h.clock.wallShiftMs = 700
        assertEquals(listOf("LAUNCH $spring after 5 from android-app://com.example"), arrived())
        Robolectric.buildActivity(Activity::class.java, link()).setup()
        assertEquals(listOf("SYSTEM $spring after 705 from $opener"), arrived())
        Robolectric.buildActivity(Activity::class.java, Intent(Intent.ACTION_MAIN)).setup()
        assertEquals("only the first one is asked for it", emptyList<String>(), arrived())
    }

    @Test
    fun `an activity that is made again brings no link`() {
        val activity = Robolectric.buildActivity(Activity::class.java, link()).setup()
        assertEquals(1, arrived().size)
        activity.recreate()
        assertEquals(emptyList<String>(), arrived())

        h.relaunch()
        Robolectric.buildActivity(Activity::class.java, link()).create(Bundle())
        assertEquals("also as the first of a process", listOf("no launch link"), arrived())
    }

    @Test
    fun `an intent from the list of recent apps, or with something to share, brings no link`() {
        val none = listOf(
            link().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK),
            link().setAction(Intent.ACTION_SEND),
            link().setAction(Intent.ACTION_SEND_MULTIPLE),
            link().setAction(Intent.ACTION_SENDTO),
            Intent(Intent.ACTION_VIEW),
        )
        for (intent in none) {
            Adto.onNewIntent(intent)
            assertEquals("$intent", emptyList<String>(), arrived())
            h.relaunch()
            h.starts.activityCreated(intent)
            assertEquals("$intent", listOf("no launch link"), arrived())
        }
        Adto.onNewIntent(null)
        assertEquals(emptyList<String>(), arrived())
        // A launcher or another SDK may leave the action out.
        Adto.onNewIntent(link().setAction(null))
        assertEquals(1, arrived().size)
    }

    @Test
    fun `a new intent brings its own referrer`() {
        val referrers = listOf(
            link().putExtra(Intent.EXTRA_REFERRER, Uri.parse("https://example.org/page")) to "https://example.org/page",
            link().putExtra(Intent.EXTRA_REFERRER_NAME, "android-app://com.example") to "android-app://com.example",
            link().putExtra(Intent.EXTRA_REFERRER, Uri.parse("https://a.example")).putExtra(Intent.EXTRA_REFERRER_NAME, "https://b.example") to "https://a.example",
            link().putExtra(Intent.EXTRA_REFERRER_NAME, " ") to null,
            link().putExtra(Intent.EXTRA_REFERRER, "a text") to null,
            link() to null,
        )
        for ((intent, referrer) in referrers) {
            Adto.onNewIntent(intent)
            assertEquals(listOf("SYSTEM $spring after 0 from $referrer"), arrived())
        }
    }

    /** Of another app: this one does not have the class. */
    private class Foreign : Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(out: Parcel, flags: Int) = Unit
    }

    /** As it comes from another app, with extras that cannot be unpacked. */
    private fun foreignIntent(): Intent {
        val parcel = Parcel.obtain()
        try {
            link().putExtra(Intent.EXTRA_REFERRER, Foreign()).writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return Intent.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun `extras that cannot be unpacked cost the referrer only, and stay as they were for the app`() {
        @Suppress("DEPRECATION")
        fun read(intent: Intent) = intent.getParcelableExtra<Parcelable>(Intent.EXTRA_REFERRER)
        assertThrows(BadParcelableException::class.java) { read(foreignIntent()) }

        h.starts.activityCreated(foreignIntent())
        assertEquals(listOf("LAUNCH $spring after 0 from $opener"), arrived())

        val intent = foreignIntent()
        Adto.onNewIntent(intent)
        assertEquals(listOf("SYSTEM $spring after 0 from null"), arrived())
        assertThrows(BadParcelableException::class.java) { read(intent) }
    }

    @Test
    fun `an intent that breaks when it is read reaches neither the app nor the wait for the launch link`() {
        class Broken : Intent(ACTION_VIEW) {
            override fun getDataString(): String = throw StackOverflowError()
        }
        Adto.onNewIntent(Broken())
        assertEquals(emptyList<String>(), arrived())
        val activity = object : Activity() {
            override fun getIntent(): Intent = throw StackOverflowError()
        }
        h.sdk.appStarts!!.onActivityCreated(activity, null)
        assertEquals(listOf("no launch link"), arrived())
        assertNull(h.log.warnings.firstOrNull())
        assertEquals(List(2) { "A part of an intent could not be read: StackOverflowError" }, h.log.debugged.toList())
    }
}
