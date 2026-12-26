package app.adto

import app.adto.device.StateFile
import app.adto.internal.Core
import app.adto.internal.EventQueue
import app.adto.internal.NoInstall
import app.adto.internal.Wiring
import app.adto.internal.asObject
import app.adto.internal.time
import app.adto.testing.FakeTransport
import app.adto.testing.Harness
import app.adto.testing.SmallInstall
import app.adto.testing.SmallLinks
import app.adto.testing.installHarness
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What an event batch carries, what its answer does, and what a no does to it on its way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConsentQueueTests {
    private val h = installHarness(links = ::SmallLinks)
    private val events = "/api/v1/events"
    private val asked = mutableListOf<String>()

    private val batches get() = h.transport.sentTo(events)
    private val names get() = batches.map { batch -> (batch.json["events"] as List<*>).map { it.asObject()!!["event_name"] } }
    private val stored get() = h.storage.text(StateFile.EVENT_QUEUE).orEmpty()

    private fun launch() {
        h.start()
        h.starts.open()
        h.settle()
    }

    private fun flush() = h.flush().also { h.settle() }

    // --- the answers ---

    @Test
    fun `an answer decides whether a batch stays`() {
        val kept = listOf(300, 401, 408, 429, 500, 503)
        val dropped = listOf(200, 202, 204, 400, 404, 413, 422)
        launch()
        for (status in kept + dropped) {
            h.transport.answer(events, status, "{}")
            Adto.trackEvent("x")
            assertTrue(flush().isDone)
            assertEquals("$status", status in kept, "\"x\"" in stored)
            h.onLine { it.events.clear() }
        }
        h.transport.fail(events)
        Adto.trackEvent("x")
        assertTrue(flush().isDone)
        assertTrue("\"x\"" in stored)
    }

    @Test
    fun `a batch counts as sent when the server took it and its answer is broken, but not for a login page`() {
        launch()
        h.transport.answer(events, "<html>")
        Adto.trackEvent("x")
        flush()
        assertFalse("\"x\"" in stored)
        for (page in listOf("<html>", """{"ok":true}""")) {
            h.transport.answer = { FakeTransport.Answer(200, page, fromServer = false) }
            Adto.trackEvent("x")
            flush()
            assertTrue(page, "\"x\"" in stored)
            h.onLine { it.events.clear() }
        }
    }

    @Test
    fun `an answer that is not from AdTo keeps a batch for the next flush, whatever its status is`() {
        launch()
        for (status in listOf(200, 302, 400, 403, 404, 413, 503)) {
            val before = batches.size
            h.transport.answer = { FakeTransport.Answer(status, "<html>Sign in</html>", fromServer = false) }
            Adto.trackEvent("x")
            assertTrue(flush().isDone)
            assertEquals("$status", 1, batches.size - before)
            assertTrue("$status", "\"x\"" in stored)
            h.advance(EventQueue.TICK_MS)
            assertEquals("$status: once in each tick", 2, batches.size - before)
            assertTrue("$status", "\"x\"" in stored)
            // The same refusal from AdTo itself is for good.
            h.transport.answer = { FakeTransport.Answer(403, "{}") }
            h.advance(EventQueue.TICK_MS)
            assertEquals("$status", 3, batches.size - before)
            assertFalse("$status", "\"x\"" in stored)
        }
    }

    @Test
    fun `a batch names the phone and the install as they are when it is signed`() {
        h.transport.answer("/api/v1/app-installs", """{"install_id":"install-7"}""")
        val install = h.transport.hold("/api/v1/app-installs")
        launch()
        Adto.trackEvent("x")
        val flush = flush()
        assertEquals("it waits for the registration", 0, batches.size)
        install.release()
        h.settle()
        assertTrue(flush.isDone)
        assertEquals("0123456789abcdef", batches.single().json["device_id"])
        assertEquals("install-7", batches.single().json["install_id"])
    }

    @Test
    fun `an install that only the registration's own file knows is named too`() {
        h.wiring = Wiring(
            install = {
                object : NoInstall() {
                    override val installId = "install-9"
                }
            },
        )
        launch()
        Adto.trackEvent("x")
        flush()
        assertEquals("install-9", batches.single().json["install_id"])
    }

    @Test
    fun `a registration that never ends holds events up for 45 seconds, not forever`() {
        var retries = 0
        h.wiring = Wiring(
            install = {
                object : NoInstall() {
                    override suspend fun awaitBeforeEvents(generation: Int) = awaitCancellation()
                    override fun retry(force: Boolean) {
                        retries++
                    }
                }
            },
        )
        launch()
        Adto.trackEvent("x")
        val call = flush()
        h.advance(44_999)
        assertEquals(emptyList<Any>(), names)
        assertFalse(call.isDone)
        h.advance(1)
        assertEquals(listOf(listOf("x")), names)
        assertTrue(call.isDone)
        assertEquals("its try still runs", 0, retries)
    }

    @Test
    fun `a stuck read of the device id does not hold events up`() {
        // A registration would wait for it too, and the events for that. So the install is registered already.
        h.storage.put(StateFile.INSTALL, """{"v":2,"status":"tracked","install_attempt_id":"a","install_id":"install-7","created_at":"2026-12-01T00:00:00.000Z"}""")
        h.device.hold("deviceId")
        launch()
        Adto.trackEvent("x")
        flush()
        h.advance(1500)
        assertNull(batches.single().json["device_id"])
    }

    /** An install that writes down what a batch asks of it. */
    private class AskedInstall(core: Core, private val asked: MutableList<String>) : SmallInstall(core) {
        override fun retry(force: Boolean) {
            asked += "retry $force"
        }

        override fun recover(lostInstallId: String) {
            asked += "recover $lostInstallId"
        }
    }

    @Test
    fun `a batch that got through asks for the install that is missing or lost`() {
        h.wiring = Wiring(install = { AskedInstall(it, asked) })
        // This registration gets no id.
        h.transport.answer("/api/v1/app-installs", "{}")
        launch()
        Adto.trackEvent("x")
        flush()
        assertEquals("the connection works again", listOf("retry true"), asked)
        asked.clear()
        h.onLine { it.state.setInstallId("install-7") }
        Adto.trackEvent("x")
        flush()
        assertEquals(emptyList<String>(), asked)
        h.transport.answer(events, """{"action":"reregister"}""")
        Adto.trackEvent("x")
        flush()
        assertEquals(listOf("recover install-7"), asked)

        for (yesAgain in listOf(false, true)) {
            asked.clear()
            val answer = h.transport.hold(events)
            Adto.trackEvent("x")
            flush()
            Adto.setEnabled(false, null)
            if (yesAgain) Adto.setEnabled(true, null)
            h.settle()
            answer.release()
            h.settle()
            assertEquals("not after a no, yes again: $yesAgain", emptyList<String>(), asked)
            Adto.setEnabled(true, null)
            h.settle()
        }
    }

    @Test
    fun `a batch refused for the clock waits for the next flush, which has the right times`() {
        launch()
        h.transport.serverAheadMs = 3 * 3_600_000L
        h.transport.answer(events, 401, """{"error":{"code":"stale_timestamp"}}""")
        Adto.trackEvent("x")
        flush()
        assertEquals(1, batches.size)
        h.transport.answer(events, "{}")
        flush()
        assertEquals(2, batches.size)
        val signedAt = batches.last().header("x-adto-timestamp")!!.toLong() * 1000
        assertEquals("the server's time", h.clock.wallMs() + 3 * 3_600_000L, signedAt)
        val sent = (batches.last().json["events"] as List<*>).single().asObject()!!
        assertFalse("the note is not sent", sent.keys.any { it.startsWith("_adto") })
        assertFalse("\"x\"" in stored)
    }

    @Test
    fun `an event from a process that never learned the time moves to the server's clock`() {
        h.transport.serverAheadMs = 3 * 3_600_000L
        h.start(Harness.config().enabled(false).build())
        Adto.trackEvent("x")
        Adto.setEnabled(true, null)
        h.starts.open()
        h.settle()
        val sent = (batches.single().json["events"] as List<*>).single().asObject()!!
        assertEquals(h.clock.wallMs() + 3 * 3_600_000L, sent.time("client_timestamp"))
    }

    // --- a no on the way ---

    @Test
    fun `a batch taken as a no begins is not sent after a yes`() {
        val install = h.transport.hold("/api/v1/app-installs")
        launch()
        Adto.identify(AdtoUser.Builder("old").build())
        Adto.trackEvent("before")
        val flush = h.flush()
        Adto.setEnabled(false, null)
        Adto.setEnabled(true, null)
        h.settle()
        install.release()
        h.settle()
        Adto.trackEvent("fresh")
        flush()
        assertTrue(flush.isDone)
        assertEquals(listOf(listOf("fresh")), names)
        assertFalse("old" in batches.single().text)
    }

    @Test
    fun `a batch that waits for the install is not sent after a no`() {
        val install = h.transport.hold("/api/v1/app-installs")
        launch()
        Adto.trackEvent("before")
        val flush = flush()
        Adto.setEnabled(false, null)
        h.settle()
        assertTrue("nobody waits for what was stopped", flush.isDone)
        install.release()
        h.advance(60_000)
        assertEquals(0, batches.size)
    }

    @Test
    fun `a new yes sends its events though an old batch still waits`() {
        launch()
        val answer = h.transport.hold(events)
        Adto.trackEvent("before")
        flush()
        Adto.setEnabled(false, null)
        Adto.trackEvent("held")
        Adto.setEnabled(true, null)
        Adto.trackEvent("fresh")
        h.settle()
        assertEquals("one at a time", listOf(listOf("before")), names)
        answer.release()
        h.settle()
        assertEquals(listOf(listOf("before"), listOf("fresh")), names)
        assertFalse("\"fresh\"" in stored)
    }

    @Test
    fun `the queue ends as the last of several answers says`() {
        launch()
        Adto.setEnabled(false, null)
        Adto.setEnabled(true, null)
        Adto.trackEvent("after_consent")
        flush()
        assertEquals(listOf(listOf("after_consent")), names)
        Adto.setEnabled(true, null)
        Adto.setEnabled(false, null)
        Adto.trackEvent("no")
        flush()
        assertEquals(1, names.size)
        assertEquals("", stored)
    }

    @Test
    fun `stored events go out though no install is registered`() {
        h.wiring = Wiring()
        h.storage.put(StateFile.EVENT_QUEUE, """{"type":"custom","event_name":"old","client_event_id":"old-1"}""" + "\n")
        launch()
        assertEquals(listOf(listOf("old")), names)
        assertEquals("", stored)
    }
}
