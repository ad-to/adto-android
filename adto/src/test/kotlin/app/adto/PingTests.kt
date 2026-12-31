package app.adto

import app.adto.device.AppInfo
import app.adto.device.StateFile
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Harness
import app.adto.testing.PING
import app.adto.testing.installHarness
import app.adto.testing.open
import app.adto.testing.reopen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One ping for each day of the server on which the app was used. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PingTests {
    private val h = installHarness()
    private val today = "2026-12-25"

    private val pings get() = h.transport.sentTo(PING)
    private val savedDay get() = h.onLine { it.state.pingDay }

    @Test
    fun `the first start of a day pings, and the others do not`() {
        h.open()
        assertEquals(mapOf("device_id" to "0123456789abcdef", "app_version" to "1.2.3", "os" to "android"), pings.single().json)
        assertEquals(today, savedDay)
        h.reopen()
        assertEquals(0, pings.size)
        h.clock.wallShiftMs = 86_400_000
        h.reopen()
        assertEquals(1, pings.size)
        assertEquals("2026-12-26", savedDay)
    }

    @Test
    fun `without the device tier there is no ping`() {
        h.start(Harness.config().collect(emptySet()).build())
        h.starts.open()
        h.settle()
        assertEquals(0, pings.size)
        assertNull(savedDay)
    }

    @Test
    fun `a phone that gives no id does not ping, and one that gives no version does`() {
        h.device.deviceIdValue = null
        h.open()
        assertEquals(0, pings.size)
        h.device.deviceIdValue = "device"
        h.device.appInfoValue = AppInfo("com.example.app")
        h.reopen()
        assertEquals(mapOf("device_id" to "device", "os" to "android"), pings.single().json)
    }

    @Test
    fun `a stuck read of the app holds the ping up for three seconds`() {
        h.device.hold("appInfo")
        h.start()
        h.starts.open()
        h.advance(2500 + 2999)
        assertEquals(0, pings.size)
        h.advance(1)
        assertEquals(1, pings.size)
    }

    @Test
    fun `before the first screen there is no ping`() {
        h.start()
        h.advance(60_000)
        assertEquals(0, pings.size)
    }

    @Test
    fun `the day that counts is the server's, as the answer told it`() {
        h.transport.serverAheadMs = 86_400_000
        // Nothing else has told the time.
        h.transport.answer = { if (it.path == PING) null else Answer(200, "{}", fromServer = false) }
        h.open()
        assertEquals(1, pings.size)
        assertEquals("2026-12-26", savedDay)
    }

    @Test
    fun `a day that began while the ping was on its way is the one that is saved`() {
        h.clock.wallShiftMs = 14 * 3_600_000L - 1000
        val answer = h.transport.hold(PING)
        h.open()
        h.advance(2000)
        answer.release()
        h.settle()
        assertEquals("2026-12-26", savedDay)
    }

    @Test
    fun `a ping that is not taken is sent at the next start, not before`() {
        for (answer in listOf(
            Answer(503, "{}"),
            Answer(401, """{"error":{"code":"stale_timestamp"}}"""),
            Answer(400, "{}"),
            // Of a Wi-Fi network's login page.
            Answer(200, """{"ok":true}""", fromServer = false),
        )) {
            val h = installHarness()
            h.transport.serverAheadMs = 7_200_000
            h.transport.answer = { if (it.path == PING) answer else Answer(200, "{}", fromServer = false) }
            h.open()
            h.advance(3_600_000)
            h.starts.comeBack()
            h.settle()
            assertEquals("${answer.status}", 1, h.transport.sentTo(PING).size)
            assertNull(h.onLine { it.state.pingDay })
            h.transport.answer = null
            h.reopen()
            assertEquals("${answer.status}", 1, h.transport.sentTo(PING).size)
            assertTrue("ping_day" in h.storage.text(StateFile.SDK_STATE)!!)
        }
    }

    @Test
    fun `any answer in the two hundreds counts`() {
        h.transport.answer(PING, 204, "")
        h.open()
        assertEquals(today, savedDay)
    }

    @Test
    fun `a no while the phone is read stops the ping, and a yes sends one`() {
        for (read in listOf("deviceId", "appInfo")) {
            val h = installHarness()
            h.device.hold(read)
            h.open()
            // The settings wait for the name of the app.
            h.advance(2500)
            h.setEnabled(false)
            h.settle()
            h.device.release(read)
            h.advance(60_000)
            assertEquals(read, 0, h.transport.sentTo(PING).size)
            h.setEnabled(true)
            h.settle()
            assertEquals(read, 1, h.transport.sentTo(PING).size)
        }
    }

    @Test
    fun `a no right before the ping leaves stops it`() {
        val gate = h.transport.holdBeforeSend(PING)
        h.open()
        assertEquals(1, gate.waiting)
        h.setEnabled(false)
        gate.release()
        h.advance(60_000)
        assertEquals(0, pings.size)
        assertNull(savedDay)
    }

    @Test
    fun `the answer to a ping that had left is kept after a no, so that a yes does not repeat it`() {
        val answer = h.transport.hold(PING)
        h.open()
        h.setEnabled(false)
        answer.release()
        h.settle()
        assertEquals(today, savedDay)
        h.setEnabled(true)
        h.settle()
        assertEquals(1, pings.size)
    }
}
