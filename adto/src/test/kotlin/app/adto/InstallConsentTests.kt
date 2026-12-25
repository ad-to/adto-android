package app.adto

import app.adto.device.StateFile
import app.adto.internal.Core
import app.adto.internal.IsoTime
import app.adto.internal.NoClaims
import app.adto.internal.ReferrerAnswer
import app.adto.internal.RegisteredInstall
import app.adto.testing.EVENTS
import app.adto.testing.FakeTransport
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.INSTALL_ID
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import app.adto.testing.reopen
import app.adto.testing.savedInstall
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A no, and a yes after it, at every moment of a registration. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallConsentTests {
    /** The app is opened and stands still at one moment of its first registration. */
    private class Run(moment: Moment) {
        val afterRegistered = mutableListOf<String?>()
        var stores: CompletableDeferred<Unit>? = null
        val h: Harness = installHarness { Claims(it) }

        inner class Claims(@Suppress("unused") core: Core) : NoClaims() {
            override suspend fun referrers(timeoutMs: Long): ReferrerAnswer {
                stores?.await()
                return ReferrerAnswer("not_available")
            }

            override fun afterRegistered(outcome: RegisteredInstall, generation: Int) {
                afterRegistered += outcome.install.installId
            }
        }

        val goOn: () -> Unit = moment.reach(this)

        private val afterMs = moment.afterMs

        fun open() = apply {
            h.open()
            h.advance(afterMs)
        }

        /** How many registrations left the phone. */
        val sent get() = h.installs.size
    }

    /** [reach] sets the moment up before the start, and gives what lets the SDK go on. [sent]: requests that are out by then. */
    private class Moment(val name: String, val sent: Int = 0, val afterMs: Long = 0, val reach: Run.() -> () -> Unit)

    private fun held(read: String): Run.() -> () -> Unit = {
        h.device.hold(read);
        { h.device.release(read) }
    }

    /** The settings wait for this read too, but only 2.5 s. Then the try begins. */
    private val beforeTheFile = Moment("the time of the install is read", afterMs = 2600, reach = held("appInfo"))

    private val aboutToLeave = Moment("the request is about to leave") { h.transport.holdBeforeSend(INSTALLS)::release }

    private val whileReading = listOf(
        Moment("the device id is read", reach = held("deviceId")),
        Moment("the certificate is read", reach = held("signingCertificate")),
        Moment("the display is read", reach = held("displaySettings")),
        Moment("the stores are asked") {
            val gate = CompletableDeferred<Unit>()
            stores = gate;
            { gate.complete(Unit) }
        },
        aboutToLeave,
    )

    /** The first request was refused, and the second one waits its three seconds. */
    private val inThePause = Moment("the pause before the second request", sent = 1) {
        var first = true
        h.transport.answer = { sent ->
            if (sent.path == INSTALLS && first) Answer(503, "busy", mapOf("retry-after" to "3")).also { first = false } else null
        };
        {}
    }

    @Test
    fun `a no before the registration has left stops it`() {
        for (moment in whileReading + inThePause) {
            val run = Run(moment).open()
            assertEquals(moment.name, moment.sent, run.sent)
            assertEquals(moment.name, "pending", run.h.savedInstall!!["status"])
            run.h.setEnabled(false)
            run.h.settle()
            // The try has ended at once, though the phone still reads. Only a request that began has to end first.
            if (moment != aboutToLeave) assertEquals(moment.name, "failed", run.h.savedInstall!!["status"])
            run.goOn()
            run.h.settle()
            assertEquals(moment.name, "failed", run.h.savedInstall!!["status"])
            assertEquals(moment.name, "interrupted", run.h.savedInstall!!["last_error"])
            run.h.advance(3_600_000)
            run.h.starts.comeBack()
            run.h.settle()
            assertEquals(moment.name, moment.sent, run.sent)
            assertNull(Adto.currentInstall)
        }
    }

    @Test
    fun `a no while the settings are waited for leaves nothing behind, and the yes after it makes the first try`() {
        val run = Run(Moment("") { h.transport.hold("/api/v1/sdk-config")::release }).open()
        run.h.setEnabled(false)
        run.goOn()
        run.h.advance(3_600_000)
        assertNull(run.h.savedInstall)
        assertEquals(0, run.sent)
        run.h.setEnabled(true)
        run.h.settle()
        assertEquals(1L, run.h.installs.single()["attempt"])
        assertFalse("previous_error" in run.h.installs.single())
    }

    @Test
    fun `a no before the look at the file leaves nothing behind, and the yes after it makes the first try`() {
        for (together in listOf(true, false)) {
            val run = Run(beforeTheFile).open()
            run.h.setEnabled(false)
            if (!together) {
                run.h.settle()
                assertNull(run.h.savedInstall)
                run.goOn()
                run.h.advance(3_600_000)
                assertNull(run.h.savedInstall)
                assertEquals(0, run.sent)
            }
            run.h.setEnabled(true)
            run.h.settle()
            run.goOn()
            run.h.advance(3_600_000)
            assertEquals("$together", 1L, run.h.installs.single()["attempt"])
            assertFalse("$together", "previous_error" in run.h.installs.single())
            assertEquals("$together", "tracked", run.h.savedInstall!!["status"])
        }
    }

    @Test
    fun `a no at any turn of a start that waits for the last process's try starts no other one`() {
        for (steps in 0..60) {
            val h = installHarness()
            val begun = IsoTime.write(h.clock.wallMs() - 10_000)
            h.storage.put(StateFile.INSTALL, """{"v":2,"status":"pending","install_attempt_id":"a","attempt":1,"created_at":"$begun","attempted_at":"$begun"}""")
            h.start()
            h.starts.open()
            h.onLineAfter(steps) { h.setEnabled(false) }
            h.advance(3_600_000)
            assertEquals("$steps", emptyList<Any>(), h.installs)
            assertEquals("$steps", "pending", h.savedInstall!!["status"])
        }
    }

    @Test
    fun `a yes after that no registers once, as the next try of the same install`() {
        for (together in listOf(true, false)) {
            for (moment in whileReading + inThePause) {
                val at = "${moment.name}, together: $together"
                val run = Run(moment).open()
                val id = run.h.savedInstall!!["install_attempt_id"]
                run.h.setEnabled(false)
                if (!together) run.h.advance(60_000)
                run.h.setEnabled(true)
                run.h.setEnabled(true)
                run.h.settle()
                run.goOn()
                run.h.advance(3_600_000)
                assertEquals(at, moment.sent + 1, run.sent)
                val sent = run.h.installs.last()
                assertEquals(at, 2L, sent["attempt"])
                assertEquals(at, "interrupted", sent["previous_error"])
                assertEquals(at, id, sent["install_attempt_id"])
                assertEquals(at, "tracked", run.h.savedInstall!!["status"])
                assertEquals(at, listOf<String?>(INSTALL_ID), run.afterRegistered)
            }
        }
    }

    /** The registration is on its way when the user says no. Then it is answered. */
    private fun answered(yes: Boolean, answer: FakeTransport.() -> Unit = {}): Run {
        lateinit var gate: FakeTransport.Hold
        val run = Run(Moment("", sent = 1) { h.transport.hold(INSTALLS).also { gate = it }::release }).open()
        assertEquals(1, gate.waiting)
        run.h.transport.answer()
        run.h.setEnabled(false)
        if (yes) run.h.setEnabled(true)
        run.h.settle()
        assertEquals("one at a time", 1, run.sent)
        run.goOn()
        run.h.settle()
        return run
    }

    @Test
    fun `an answer after a no is saved and told, and nothing follows it`() {
        val run = answered(yes = false)
        assertEquals("tracked", run.h.savedInstall!!["status"])
        assertEquals(INSTALL_ID, run.h.onLine { it.state.installId })
        assertEquals(INSTALL_ID, Adto.currentInstall?.installId)
        assertEquals(emptyList<String?>(), run.afterRegistered)

        run.h.setEnabled(true)
        run.h.advance(3_600_000)
        assertEquals("the next yes registers nothing", 1, run.sent)
        run.h.reopen()
        assertEquals(0, run.sent)
    }

    @Test
    fun `an answer after a no and a yes is the registration`() {
        val run = answered(yes = true)
        run.h.advance(3_600_000)
        assertEquals(1, run.sent)
        assertEquals("tracked", run.h.savedInstall!!["status"])
    }

    @Test
    fun `a refusal after a no is not followed by another request`() {
        for ((status, body) in listOf(503 to "busy", 401 to """{"error":{"code":"stale_timestamp"}}""", 400 to "{}")) {
            val run = answered(yes = false) {
                serverAheadMs = 7_200_000
                answer(INSTALLS, status, body, mapOf("retry-after" to "0"))
            }
            run.h.advance(3_600_000)
            assertEquals("$status", 1, run.sent)
            assertEquals("$status", "interrupted", run.h.savedInstall!!["last_error"])
        }
    }

    @Test
    fun `a refusal after a no and a yes is followed by a new try at once`() {
        var refused = false
        val run = answered(yes = true) { answer = { if (it.path == INSTALLS && !refused) Answer(400, "{}").also { refused = true } else null } }
        assertEquals(2, run.sent)
        assertEquals(listOf(1L, 2L), run.h.installs.map { it["attempt"] })
        assertEquals("tracked", run.h.savedInstall!!["status"])
    }

    @Test
    fun `a no stops the timer of the next try, and a yes does not wait for it`() {
        val run = Run(Moment("") { {} })
        run.h.transport.answer(INSTALLS, 503, "{}", mapOf("retry-after" to "300"))
        run.open()
        run.h.setEnabled(false)
        run.h.advance(3_600_000)
        run.h.starts.comeBack()
        run.h.settle()
        assertEquals(1, run.sent)
        run.h.setEnabled(true)
        run.h.settle()
        assertEquals(2, run.sent)
        assertEquals("the failure of before the no", "http_503", run.h.installs.last()["previous_error"])
    }

    @Test
    fun `a yes that waits for the settings starts the registration after them`() {
        val run = Run(whileReading[0])
        run.h.transport.answer("/api/v1/sdk-config", "{}")
        run.open()
        val settings = run.h.transport.hold("/api/v1/sdk-config")
        run.h.setEnabled(false)
        run.h.setEnabled(true)
        run.goOn()
        run.h.settle()
        assertEquals(1, settings.waiting)
        assertEquals(0, run.sent)
        run.h.starts.comeBack()
        run.h.settle()
        assertEquals("coming back does not go around that", 0, run.sent)
        run.h.advance(2500)
        assertEquals(1, run.sent)
    }

    @Test
    fun `without a choice nothing is registered or noted, and a first yes registers`() {
        val h = installHarness()
        h.start(Harness.config().enabled(false).build())
        h.starts.open()
        h.advance(3_600_000)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertNull(h.savedInstall)
        h.setEnabled(true)
        h.settle()
        assertEquals(1L, h.installs.single()["attempt"])
    }

    @Test
    fun `a second yes while a try runs starts no other one`() {
        val run = Run(whileReading[0]).open()
        run.h.setEnabled(true)
        run.goOn()
        run.h.advance(3_600_000)
        assertEquals(1, run.sent)
        assertEquals(1L, run.h.installs.single()["attempt"])
    }

    // --- a batch that waits ---

    private fun Run.await(): Harness.Call<Unit> {
        val install = h.onLine { it.install to it.generation }
        return h.call { install.first.awaitBeforeEvents(install.second) }.also { h.settle() }
    }

    @Test
    fun `the wait for the install ends at a no, also when a yes follows at once`() {
        for (yes in listOf(true, false)) {
            val run = Run(Moment("") { h.transport.hold(INSTALLS)::release }).open()
            val wait = run.await()
            assertFalse(wait.isDone)
            run.h.setEnabled(false)
            if (yes) run.h.setEnabled(true)
            run.h.settle()
            assertTrue(wait.isDone)
        }
    }

    @Test
    fun `an event after a no and a yes waits for the try of before, and for the one that follows it`() {
        var refused = false
        val run = Run(Moment("") { h.transport.hold(INSTALLS)::release }).open()
        run.h.transport.answer = { if (it.path == INSTALLS && !refused) Answer(400, "{}").also { refused = true } else null }
        run.h.setEnabled(false)
        run.h.setEnabled(true)
        Adto.trackEvent("after")
        run.h.flush()
        run.h.settle()
        assertEquals(0, run.h.transport.sentTo(EVENTS).size)
        run.goOn()
        run.h.settle()
        assertEquals(INSTALL_ID, run.h.transport.sentTo(EVENTS).single().json["install_id"])
    }

    @Test
    fun `there is nothing to wait for when no try runs`() {
        val run = Run(Moment("") { {} }).open()
        assertTrue(run.await().isDone)
        run.h.setEnabled(false)
        assertTrue(run.await().isDone)
    }

    // --- a saved choice that cannot be read ---

    @Test
    fun `a yes over a choice that cannot be read finds the install in its own file`() {
        val h = installHarness()
        h.open()
        h.storage.failReads += StateFile.SDK_STATE
        h.reopen()
        assertEquals(0, h.transport.sent.size)
        h.setEnabled(true)
        h.advance(60_000)
        assertEquals(0, h.installs.size)
        assertEquals(INSTALL_ID, h.onLine { it.state.installId })
    }

    @Test
    fun `without both files a yes registers the phone again`() {
        val h = installHarness()
        h.open()
        h.storage.failReads += setOf(StateFile.SDK_STATE, StateFile.INSTALL)
        h.reopen()
        h.setEnabled(true)
        h.settle()
        assertEquals(1L, h.installs.single()["attempt"])
    }

    @Test
    fun `a no and a yes in one turn at any step still register the install once`() {
        for (steps in 0..40) {
            val h = installHarness()
            h.start()
            h.starts.open()
            h.onLineAfter(steps) {
                h.setEnabled(false)
                h.setEnabled(true)
            }
            h.advance(20_000)
            assertEquals("$steps", "tracked", h.savedInstall!!["status"])
            assertEquals("$steps", 1, h.installs.map { it["install_attempt_id"] }.distinct().size)
        }
    }
}
