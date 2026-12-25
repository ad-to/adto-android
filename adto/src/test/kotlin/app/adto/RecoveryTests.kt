package app.adto

import app.adto.device.StateFile
import app.adto.testing.EVENTS
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Fixtures
import app.adto.testing.INSTALLS
import app.adto.testing.INSTALL_ID
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import app.adto.testing.reopen
import app.adto.testing.savedInstall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The server no longer knows the install. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveryTests {
    private val h = installHarness()
    private val newId = "00000003-0000-4000-8000-000000000000"

    /** The app is open with a registered install, and the server gives out [newId] from now on. */
    private fun registered() {
        h.open()
        assertEquals(1, h.installs.size)
        h.transport.sent.clear()
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic").replace(INSTALL_ID, newId))
    }

    private fun lose(id: String = INSTALL_ID) {
        h.onLine { it.install.recover(id) }
        h.settle()
    }

    @Test
    fun `an install the server lost is registered again, and names the lost one`() {
        h.open()
        val first = h.installs.single()
        h.transport.answer(EVENTS, """{"accepted":1,"duplicates":0,"rejected":[],"code":"install_not_found","action":"reregister"}""")
        Adto.trackEvent("after_restore")
        h.flush()
        h.settle()
        assertEquals(2, h.installs.size)
        val again = h.installs.last()
        assertEquals(INSTALL_ID, again["recovered_from"])
        assertEquals("reinstall", again["install_state"])
        assertEquals(1L, again["attempt"])
        assertFalse("previous_error" in again)
        assertNotEquals(first["install_attempt_id"], again["install_attempt_id"])
        assertFalse("recovered_from" in first)
    }

    @Test
    fun `the new id is the install's from then on`() {
        registered()
        lose()
        assertEquals(newId, h.onLine { it.installId })
        assertEquals(newId, h.savedInstall!!["install_id"])
        assertEquals(newId, Adto.currentInstall?.installId)
        h.reopen()
        assertEquals(0, h.installs.size)
        assertEquals(newId, h.onLine { it.installId })
    }

    @Test
    fun `while the new one is not registered no event names the lost one`() {
        registered()
        h.transport.answer(INSTALLS, 503, "{}")
        lose()
        assertNull(h.onLine { it.installId })
        h.advance(1000)
        Adto.trackEvent("e")
        h.flush()
        h.settle()
        assertFalse("install_id" in h.transport.sentTo(EVENTS).single().json)
        h.reopen()
        assertNull("after a restart too", h.onLine { it.installId })
        assertEquals(INSTALL_ID, h.installs.first()["recovered_from"])
        assertEquals("http_503", h.installs.first()["previous_error"])
    }

    @Test
    fun `an answer that comes twice, or late, starts one recovery`() {
        registered()
        lose()
        lose()
        lose("some-other-install")
        assertEquals(1, h.installs.size)
        assertEquals(newId, h.onLine { it.installId })
        // The new one can be lost too.
        lose(newId)
        assertEquals(2, h.installs.size)
        assertEquals(newId, h.installs.last()["recovered_from"])
    }

    @Test
    fun `a loss that is told again while the new registration is on its way changes nothing`() {
        registered()
        val answer = h.transport.hold(INSTALLS)
        lose()
        val id = h.savedInstall!!["install_attempt_id"]
        lose()
        assertEquals(1, h.installs.size)
        assertEquals(id, h.savedInstall!!["install_attempt_id"])
        answer.release()
        h.settle()
        assertEquals("tracked", h.savedInstall!!["status"])
    }

    @Test
    fun `an id the server lost before and gave out again is not recovered twice`() {
        registered()
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic"))
        lose()
        assertEquals(INSTALL_ID, h.onLine { it.installId })
        lose()
        assertEquals("or it would go on for ever", 1, h.installs.size)
    }

    @Test
    fun `the pauses of a recovery begin with the shortest`() {
        h.transport.answer(INSTALLS, 503, "{}")
        h.open()
        h.advance(200_000)
        assertEquals("the pauses have grown", 3L, h.installs.last()["attempt"])
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic"))
        h.advance(300_000)
        assertEquals("tracked", h.savedInstall!!["status"])
        h.transport.answer(INSTALLS, 503, "{}")
        h.transport.sent.clear()
        lose()
        h.advance(1000)
        assertEquals(2, h.installs.size)
        h.advance(30_000)
        assertEquals(2L, h.installs.last()["attempt"])
    }

    @Test
    fun `a no stops a recovery, and the next yes goes on with it`() {
        registered()
        val gate = h.transport.holdBeforeSend(INSTALLS)
        lose()
        h.setEnabled(false)
        gate.release()
        h.advance(60_000)
        assertEquals(0, h.installs.size)
        h.setEnabled(true)
        h.settle()
        assertEquals(INSTALL_ID, h.installs.single()["recovered_from"])
        assertEquals("interrupted", h.installs.single()["previous_error"])
    }

    @Test
    fun `with collection off a loss starts nothing`() {
        registered()
        h.setEnabled(false)
        lose()
        assertEquals("tracked", h.savedInstall!!["status"])
        h.setEnabled(true)
        h.settle()
        assertEquals(0, h.installs.size)
    }

    @Test
    fun `before the first screen a loss starts nothing`() {
        registered()
        h.relaunch()
        h.settle()
        lose()
        assertEquals(0, h.installs.size)
        assertEquals("tracked", h.savedInstall!!["status"])
    }

    @Test
    fun `a loss that is told while a start still looks at its files counts when it is told again`() {
        registered()
        h.device.hold("appInfo")
        h.reopen()
        lose()
        h.device.release("appInfo")
        h.settle()
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals(0, h.installs.size)
        lose()
        assertEquals(INSTALL_ID, h.installs.single()["recovered_from"])
        assertEquals(newId, h.onLine { it.installId })
    }

    @Test
    fun `a loss at any moment of a start ends in one new install, once it is told again`() {
        for (steps in 0..60) {
            val h = installHarness()
            h.open()
            h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic").replace(INSTALL_ID, newId))
            h.relaunch()
            h.starts.open()
            h.onLineAfter(steps) { it.install.recover(INSTALL_ID) }
            h.settle()
            h.onLine { it.install.recover(INSTALL_ID) }
            h.settle()
            assertEquals("$steps", INSTALL_ID, h.installs.single()["recovered_from"])
            assertEquals("$steps", newId, h.onLine { it.installId })
        }
    }

    @Test
    fun `a process that ends in any step on the disk of a recovery ends with one new install`() {
        val before = installHarness().also { it.open() }.storage.operations
        for (n in 1..3) {
            val h = installHarness()
            h.open()
            assertEquals(before, h.storage.operations)
            h.storage.cutOperation = before + n
            h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic").replace(INSTALL_ID, newId))
            h.onLine { it.install.recover(INSTALL_ID) }
            h.settle()
            h.clock.wallShiftMs = 100_000
            h.reopen()
            val at = h.storage.log[before + n - 1]
            // Lost in the first step: the server says it again.
            h.onLine { if (it.installId == INSTALL_ID) it.install.recover(INSTALL_ID) }
            h.settle()
            assertEquals("$n: $at", INSTALL_ID, h.installs.single()["recovered_from"])
            assertEquals("$n: $at", newId, h.onLine { it.state.installId })
            assertTrue(newId in h.storage.text(StateFile.INSTALL)!!)
        }
    }

    @Test
    fun `an answer from before the recovery does not replace the new install`() {
        // A state file with an id beside a registration that was never noted: a try runs while the id is said to be lost.
        h.storage.put(StateFile.SDK_STATE, """{"install_id":"lost"}""")
        val answer = h.transport.hold(INSTALLS)
        h.open()
        h.onLine { it.install.recover("lost") }
        h.settle()
        answer.release()
        h.settle()
        assertEquals(1, h.installs.size)
        assertEquals(INSTALL_ID, h.onLine { it.installId })
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals("what is saved is what was sent", h.installs.single()["install_attempt_id"], h.savedInstall!!["install_attempt_id"])
    }

    @Test
    fun `a lost id that came back with a restart starts no try before its time`() {
        registered()
        h.transport.answer(INSTALLS, 503, "{}")
        // The phone could not note that the id is gone.
        h.storage.failWrites += StateFile.SDK_STATE
        lose()
        h.advance(1000)
        h.reopen()
        h.advance(1000)
        assertEquals(INSTALL_ID, h.onLine { it.installId })
        assertEquals(2, h.installs.size)
        lose()
        h.advance(1000)
        assertEquals(2, h.installs.size)
        assertEquals("one recovery", 1, (h.installs.map { it["install_attempt_id"] } + h.savedInstall!!["install_attempt_id"]).toSet().size)
    }

    @Test
    fun `a new install that is refused is tried again as the recovery it is`() {
        registered()
        h.transport.answer = { if (it.path == INSTALLS) Answer(400, "{}") else null }
        lose()
        h.transport.answer = null
        h.reopen()
        val sent = h.installs.single()
        assertEquals(listOf(INSTALL_ID, "reinstall", 2L), listOf("recovered_from", "install_state", "attempt").map(sent::get))
    }
}
