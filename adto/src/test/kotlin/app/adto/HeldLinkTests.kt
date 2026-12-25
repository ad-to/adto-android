package app.adto

import android.content.Intent
import app.adto.internal.Reply
import app.adto.testing.FakeAppStarts
import app.adto.testing.Harness
import app.adto.testing.SmallLinkReports
import app.adto.testing.listen
import app.adto.testing.openWith
import app.adto.testing.reported
import app.adto.testing.slugs
import app.adto.testing.tap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A link that nobody listens for when it is ready. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeldLinkTests {
    private val h = SmallLinkReports.harness()
    private val launch = "https://demo.adto.app/spring"
    private val later = "https://demo.adto.app/summer"

    private fun open() {
        h.start()
        h.openWith(launch)
        h.settle()
    }

    /** What a listener hears at once; then it leaves. */
    private fun heard(): List<AdtoLinkClick> {
        val clicks = mutableListOf<AdtoLinkClick>()
        val listener = Adto.addLinkClickListener { clicks += it }
        assertTrue("never in place", clicks.isEmpty())
        h.settle()
        listener.cancel()
        return clicks
    }

    @Test
    fun `the first late listener gets the launch link, once`() {
        open()
        assertEquals(listOf("spring"), heard().slugs)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `only the first of two listeners gets it, and both get the next one`() {
        open()
        val first = h.listen()
        val second = h.listen()
        h.settle()
        assertEquals(listOf("spring"), first.slugs)
        assertEquals(emptyList<String>(), second.slugs)
        h.tap(later)
        h.settle()
        assertEquals(listOf("spring", "summer"), first.slugs)
        assertEquals(listOf("summer"), second.slugs)
    }

    @Test
    fun `a collector is a listener like any other`() {
        open()
        assertEquals("spring", h.now { Adto.linkClicks.first() }.slug)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a listener from before the start gets it as it comes`() {
        val clicks = h.listen()
        open()
        assertEquals(listOf("spring"), clicks.slugs)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `cancelling before delivery keeps the click`() {
        open()
        val cancelled = mutableListOf<AdtoLinkClick>()
        Adto.addLinkClickListener { cancelled += it }.cancel()
        h.settle()
        assertEquals(emptyList<String>(), cancelled.slugs)
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `a repeat after the early listener leaves is skipped`() {
        val clicks = mutableListOf<AdtoLinkClick>()
        val listener = Adto.addLinkClickListener { clicks += it }
        open()
        listener.cancel()
        assertEquals(listOf("spring"), clicks.slugs)
        h.tap(launch)
        h.settle()
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a held link is still delivered just before 60 seconds`() {
        open()
        // Not on the clock that the user can change.
        h.clock.wallShiftMs = 3_600_000
        h.advance(59_999)
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `a held link expires at 60 seconds`() {
        open()
        h.advance(60_000)
        assertEquals(emptyList<String>(), heard().slugs)
        assertEquals("spring", h.now { Adto.getInitialLink() }?.slug)
    }

    @Test
    fun `the 60 seconds start when the click is held`() {
        val resolve = h.transport.hold("/api/v1/resolve/demo/spring")
        open()
        h.advance(3000)
        resolve.release()
        h.settle()
        h.advance(59_000)
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `a later tap on the same URL is a new click`() {
        open()
        val initial = h.now { Adto.getInitialLink() }
        h.advance(11_000)
        h.tap(launch)
        h.settle()
        val next = heard().single()
        assertEquals(launch, next.originalUrl)
        assertNotSame(initial, next)
    }

    @Test
    fun `a handleUrl click is not held and drops an older one`() {
        open()
        assertEquals("summer", h.now { Adto.handleUrl(later) }?.slug)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a handleUrl repeat of an older link drops a newer held one`() {
        open()
        h.tap(later)
        h.settle()
        assertEquals("spring", h.now { Adto.handleUrl(launch) }?.slug)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a slow handleUrl does not replace a newer held link`() {
        open()
        val resolve = h.transport.hold("/api/v1/resolve/demo/winter")
        val inApp = h.call { Adto.handleUrl("https://demo.adto.app/winter") }
        h.settle()
        h.tap(later)
        h.settle()
        resolve.release()
        h.settle()
        assertEquals("winter", inApp.result?.slug)
        assertEquals(listOf("summer"), heard().slugs)
    }

    @Test
    fun `a handleUrl click goes only to who listened when it was ready`() {
        val slow = h.transport.hold("/api/v1/resolve/demo/spring")
        open()
        assertEquals("summer", h.now { Adto.handleUrl(later) }?.slug)
        // It waits for the older link, and somebody comes meanwhile.
        val clicks = h.listen()
        slow.release()
        h.settle()
        assertEquals(listOf("spring"), clicks.slugs)
    }

    @Test
    fun `a handleUrl click is not held for the next one when its listener leaves before it comes`() {
        val slow = h.transport.hold("/api/v1/resolve/demo/spring")
        val listener = Adto.addLinkClickListener { }
        open()
        assertEquals("summer", h.now { Adto.handleUrl(later) }?.slug)
        listener.cancel()
        slow.release()
        h.settle()
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a launch link still resolving does not replace a later tap`() {
        val resolve = h.transport.hold("/api/v1/resolve/demo/spring")
        open()
        h.tap(later)
        h.settle()
        resolve.release()
        h.settle()
        assertEquals(listOf("summer"), heard().slugs)
    }

    @Test
    fun `a link older than a handleUrl click is not held when it resolves`() {
        val resolve = h.transport.hold("/api/v1/resolve/demo/spring")
        open()
        assertEquals("summer", h.now { Adto.handleUrl(later) }?.slug)
        resolve.release()
        h.settle()
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `an older launch read does not erase a newer same-URL tap`() {
        open()
        h.advance(11_000)
        h.tap(launch)
        h.settle()
        val read = h.now { Adto.getInitialLink() }
        val next = heard().single()
        assertNotSame(read, next)
        assertEquals("the launch link is the older one", 11_000, next.receivedAt.time - read!!.receivedAt.time)
    }

    @Test
    fun `a launch from recents is not held for a late listener`() {
        h.start()
        h.starts.started(h.starts.activityCreated(FakeAppStarts.link(launch).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        h.settle()
        assertEquals(emptyList<String>(), heard().slugs)
        assertNull(h.now { Adto.getInitialLink() })
        assertEquals(emptyList<String>(), h.reported)
    }

    @Test
    fun `a launch link read while resolving is not held afterwards`() {
        val resolve = h.transport.hold("/api/v1/resolve/*")
        open()
        val initial = h.call { Adto.getInitialLink() }
        h.settle()
        resolve.release()
        h.settle()
        assertEquals("spring", initial.result?.slug)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a launch link the app read is not held when an older link let it wait`() {
        val resolve = h.transport.hold("/api/v1/resolve/demo/winter")
        h.start()
        h.tap("https://demo.adto.app/winter")
        h.openWith(launch)
        h.settle()
        assertEquals("spring", h.now { Adto.getInitialLink() }?.slug)
        resolve.release()
        h.settle()
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a launch link whose reader is cancelled while an older link holds it back stays for a listener`() {
        val resolve = h.transport.hold("/api/v1/resolve/demo/winter")
        h.start()
        h.tap("https://demo.adto.app/winter")
        h.openWith(launch)
        h.settle()
        readThenLose()()
        h.settle()
        resolve.release()
        h.settle()
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `replaying a parked report does not route its link again`() {
        h.start(Harness.config().enabled(false).build())
        h.openWith(launch)
        h.settle()
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals(listOf("spring"), heard().slugs)
        h.setEnabled(true)
        h.settle()
        assertEquals(listOf("clicks spring", "app-opens spring"), h.reported)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `getInitialLink consumes the held click only once`() {
        open()
        val initial = h.now { Adto.getInitialLink() }
        assertEquals("spring", initial?.slug)
        assertEquals(emptyList<String>(), heard().slugs)
        assertSame(initial, h.now { Adto.getInitialLink() })
    }

    @Test
    fun `a cancelled getInitialLink leaves the link for a listener`() {
        val resolve = h.transport.hold("/api/v1/resolve/*")
        open()
        val initial = h.call { Adto.getInitialLink() }
        h.settle()
        initial.cancel()
        resolve.release()
        h.settle()
        assertTrue("${initial.error}", initial.error is CancellationException)
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `a getInitialLink that is cancelled while the answer is on its way leaves the link too`() {
        open()
        lateinit var initial: Harness.Call<AdtoLinkClick?>
        initial = h.call {
            // The line answers first. Then the caller's thread is still busy when the cancel comes.
            h.sdk.post { it.links.initialLink(cancelling { initial.cancel() }) }
            Adto.getInitialLink()
        }
        h.settle()
        assertTrue("${initial.error}", initial.error is CancellationException)
        assertEquals(listOf("spring"), heard().slugs)
    }

    /** Answers nobody. [then] runs with the answer. */
    private fun cancelling(then: () -> Unit) = object : Reply<AdtoLinkClick?>() {
        override fun deliver(value: AdtoLinkClick?, error: AdtoError?, lost: () -> Unit) {
            lost()
            then()
        }
    }

    @Test
    fun `a callback has the link before it can add a listener`() {
        open()
        val clicks = mutableListOf<AdtoLinkClick>()
        val read = mutableListOf<String?>()
        Adto.getInitialLink(object : AdtoCallback<AdtoLinkClick?> {
            override fun onSuccess(value: AdtoLinkClick?) {
                read += value?.slug
                Adto.addLinkClickListener { clicks += it }
            }

            override fun onError(error: AdtoError) = throw error
        })
        h.settle()
        assertEquals(listOf("spring"), read)
        assertEquals(emptyList<String>(), clicks.slugs)
    }

    @Test
    fun `a listener added right after getInitialLink is not told the same link`() {
        open()
        val clicks = mutableListOf<AdtoLinkClick>()
        val read = mutableListOf<String?>()
        Adto.getInitialLink(object : AdtoCallback<AdtoLinkClick?> {
            override fun onSuccess(value: AdtoLinkClick?) {
                read += value?.slug
            }

            override fun onError(error: AdtoError) = throw error
        })
        Adto.addLinkClickListener { clicks += it }
        h.settle()
        assertEquals(listOf("spring"), read)
        assertEquals(emptyList<String>(), clicks.slugs)
    }

    @Test
    fun `a listener added while getInitialLink waits is not told the same link`() {
        open()
        val initial = h.call { Adto.getInitialLink() }
        val clicks = mutableListOf<AdtoLinkClick>()
        // In a call too, or it would be added before the first one runs.
        h.call { Adto.addLinkClickListener { clicks += it } }
        h.settle()
        assertEquals("spring", initial.result?.slug)
        assertEquals(emptyList<String>(), clicks.slugs)
    }

    @Test
    fun `the link of a cancelled getInitialLink goes to the listener that came meanwhile, once`() {
        open()
        val clicks = mutableListOf<AdtoLinkClick>()
        lateinit var initial: Harness.Call<AdtoLinkClick?>
        initial = h.call {
            h.sdk.post { it.links.initialLink(cancelling { initial.cancel() }) }
            Adto.getInitialLink()
        }
        h.call { Adto.addLinkClickListener { clicks += it } }
        h.settle()
        assertTrue("${initial.error}", initial.error is CancellationException)
        assertEquals(listOf("spring"), clicks.slugs)
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a cancelled getInitialLink does not give back what another one read`() {
        open()
        assertEquals("spring", h.now { Adto.getInitialLink() }?.slug)
        h.sdk.post { it.links.initialLink(cancelling { }) }
        h.settle()
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `getInitialLink without a callback leaves the link for a listener`() {
        open()
        // What a call from Java with null becomes.
        h.sdk.askOr<AdtoLinkClick?>(null, null) { core, reply -> core.links.initialLink(reply) }
        h.settle()
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `a cancelled getInitialLink does not bring back a link after a newer one`() {
        open()
        val giveBack = readThenLose()
        h.tap(later)
        h.settle()
        giveBack()
        h.settle()
        assertEquals(listOf("summer"), heard().slugs)
    }

    /** Reads the launch link. The caller turns out to be cancelled when the result is called. */
    private fun readThenLose(): () -> Unit {
        var giveBack: (() -> Unit)? = null
        val caller = object : Reply<AdtoLinkClick?>() {
            override fun deliver(value: AdtoLinkClick?, error: AdtoError?, lost: () -> Unit) {
                giveBack = lost
            }
        }
        h.sdk.post { it.links.initialLink(caller) }
        h.settle()
        return giveBack!!
    }

    @Test
    fun `a link that was read and given back is not held longer for it`() {
        open()
        h.advance(30_000)
        val giveBack = readThenLose()
        h.advance(30_000)
        giveBack()
        h.settle()
        assertEquals(emptyList<String>(), heard().slugs)
    }

    @Test
    fun `a launch link that repeats a held one stays when its reader is cancelled`() {
        h.start()
        h.tap(launch)
        h.settle()
        h.openWith(launch)
        h.settle()
        readThenLose()()
        h.settle()
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `reading the launch link leaves the latest tap for the listener`() {
        open()
        h.tap(later)
        h.settle()
        assertEquals("spring", h.now { Adto.getInitialLink() }?.slug)
        assertEquals(listOf("summer"), heard().slugs)
    }

    @Test
    fun `errors and sensitive links do not replace a held click`() {
        open()
        h.tap("https://example.org/not-adto")
        h.tap("$later?access_token=secret")
        h.settle()
        assertEquals(listOf("spring"), heard().slugs)
    }

    @Test
    fun `a no keeps the held click for the app`() {
        open()
        h.setEnabled(false)
        h.settle()
        assertEquals(listOf("spring"), heard().slugs)
    }
}
