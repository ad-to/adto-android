package app.adto

import app.adto.testing.EVENTS
import app.adto.testing.Fixtures
import app.adto.testing.INSTALLS
import app.adto.testing.INSTALL_ID
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.listen
import app.adto.testing.open
import app.adto.testing.openWith
import app.adto.testing.sentEvents
import app.adto.testing.slugs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The install, the links and the events as they are in an app, with nothing in the place of one of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TogetherTests {
    private val h = installHarness()
    private val newId = "00000003-0000-4000-8000-000000000000"

    private val batches get() = h.transport.sentTo(EVENTS)
    private val names get() = h.sentEvents.map { it["event_name"] }

    private fun flush() = h.flush().also { h.settle() }

    @Test
    fun `events from before the answer to the registration leave after it, with its id`() {
        val answer = h.transport.hold(INSTALLS)
        h.start()
        Adto.trackEvent("before the first screen")
        h.starts.open()
        h.settle()
        Adto.trackEvent("while it is on its way")
        val flush = flush()
        h.advance(10_000)
        assertEquals(1, h.installs.size)
        assertEquals("they wait", 0, batches.size)
        answer.release()
        h.settle()
        assertTrue(flush.isDone)
        // The other one was too late for the batch that waited, and goes with the next.
        assertEquals(listOf("before the first screen"), names)
        h.advance(30_000)
        assertEquals(listOf("before the first screen", "while it is on its way"), names)
        assertEquals(setOf<Any?>(INSTALL_ID), batches.map { it.json["install_id"] }.toSet())
    }

    @Test
    fun `a batch of an install that the server lost ends in a new one, and the next batch leaves with its id`() {
        h.open()
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic").replace(INSTALL_ID, newId))
        // The server keeps these events, so they are not sent again.
        h.transport.answer(EVENTS, """{"accepted":1,"duplicates":0,"rejected":[],"code":"install_not_found","action":"reregister"}""")
        val answer = h.transport.hold(INSTALLS)
        Adto.trackEvent("lost")
        flush()
        assertEquals(2, h.installs.size)
        assertEquals(INSTALL_ID, h.installs.last()["recovered_from"])
        h.transport.answer(EVENTS, """{"accepted":1,"duplicates":0,"rejected":[]}""")
        Adto.trackEvent("next")
        flush()
        assertEquals("it waits for the new id", listOf("lost"), names)
        answer.release()
        h.settle()
        assertEquals(listOf("lost", "next"), names)
        assertEquals(listOf(INSTALL_ID, newId), batches.map { it.json["install_id"] })
        h.advance(3_600_000)
        assertEquals("one new install", 2, h.installs.size)
        assertEquals(newId, Adto.currentInstall?.installId)
    }

    @Test
    fun `a link that opens the app reaches it though the registration has no answer yet`() {
        val answer = h.transport.hold(INSTALLS)
        val clicks = h.listen()
        h.start()
        h.openWith("https://demo.adto.app/spring")
        h.settle()
        assertEquals(1, answer.waiting)
        assertEquals(listOf("spring"), clicks.slugs)
        assertEquals("spring", h.now { Adto.getInitialLink() }?.slug)
        assertFalse(Adto.currentInstall != null)
        answer.release()
        h.settle()
        assertEquals("once", listOf("spring"), clicks.slugs)
        assertEquals(INSTALL_ID, Adto.currentInstall?.installId)
    }
}
