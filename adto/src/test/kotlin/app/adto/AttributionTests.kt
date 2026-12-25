package app.adto

import app.adto.device.StateFile
import app.adto.internal.Json
import app.adto.internal.TransportFailure
import app.adto.testing.FakeTransport
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.INSTALL_ID
import app.adto.testing.claims
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import app.adto.testing.reopen
import app.adto.testing.savedInstall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `getAttributionData`: from memory, or from the server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AttributionTests {
    private val path = "/api/v1/attribution"
    private val deviceId = "0123456789abcdef"

    /** The id in the server's sample answer. */
    private val answered = "00000001-0000-4000-8000-000000000000"
    private val lost = """{"error":{"code":"install_not_found","message":"No such install"}}"""
    private val withoutDeviceId = Harness.config().collect(emptySet()).build()

    private val Harness.asked get() = transport.sentTo(path).map { it.query }
    private val Harness.savedId get() = Json.readObject(storage.text(StateFile.SDK_STATE) ?: "{}")!!["install_id"]

    /** What the app hears. The question is in line at once, before whatever the test does next. */
    private class Heard : AdtoCallback<AdtoInstall?> {
        val answers = mutableListOf<AdtoInstall?>()
        val errors = mutableListOf<AdtoError>()
        val times get() = answers.size + errors.size

        override fun onSuccess(value: AdtoInstall?) {
            answers += value
        }

        override fun onError(error: AdtoError) {
            errors += error
        }
    }

    private fun Harness.ask() = Heard().also { Adto.getAttributionData(it) }

    private fun Harness.answer(): AdtoInstall? = ask().also { settle() }.answers.single()

    /** A later launch of an app whose install is registered: nothing is in memory. With [id] false no file names the install. */
    private fun later(config: AdtoConfig = Harness.config().build(), id: Boolean = true, screen: Boolean = true) = installHarness().apply {
        open()
        end()
        if (!id) {
            storage.put(StateFile.SDK_STATE, "{}")
            storage.put(StateFile.INSTALL, Json.write(savedInstall!! - "install_id"))
        }
        transport.answer(path, Fixtures.wire("attribution"))
        start(config)
        if (screen) starts.open()
        settle()
        transport.sent.clear()
    }

    // --- where the answer comes from ---

    @Test
    fun `the answer of this process needs no request, also after a no`() {
        val h = installHarness()
        h.open()
        val install = h.answer()
        assertEquals(INSTALL_ID, install?.installId)
        h.setEnabled(false)
        assertEquals("the app has it already", install, h.answer())
        assertEquals(emptyList<String>(), h.asked)
    }

    @Test
    fun `a later launch asks by the device id`() {
        val h = later()
        val install = h.answer()
        assertEquals(true, install?.matched)
        assertEquals("promo", install?.slug)
        assertEquals(listOf("device_id=$deviceId"), h.asked)
        val request = h.transport.sentTo(path).single()
        assertEquals("GET", request.method)
        assertNull(request.request.body)
        assertEquals("Bearer ${Harness.API_KEY}", request.header("Authorization"))
        assertTrue(request.header("x-adto-signature") != null)
        assertNull("it is no new answer about the install", Adto.currentInstall)
    }

    @Test
    fun `without a device id it asks by the install`() {
        val forbidden = later(withoutDeviceId)
        assertEquals(true, forbidden.answer()?.matched)
        assertEquals(listOf("install_id=$INSTALL_ID"), forbidden.asked)
        assertEquals("only the first launch read it", 1, forbidden.device.reads.count { it == "deviceId" })

        val slow = later(screen = false)
        slow.device.hold("deviceId")
        val heard = slow.ask()
        slow.advance(1499)
        assertEquals(emptyList<String>(), slow.asked)
        slow.advance(1)
        assertEquals(1, heard.times)
        assertEquals(listOf("install_id=$INSTALL_ID"), slow.asked)
    }

    @Test
    fun `without any id nothing is asked`() {
        val h = later(withoutDeviceId, id = false)
        assertNull(h.answer())
        assertEquals(emptyList<String>(), h.transport.paths)
    }

    @Test
    fun `an id is encoded in the address`() {
        val h = later()
        h.relaunch()
        h.device.deviceIdValue = "a b&c=d"
        h.answer()
        assertEquals(listOf("device_id=a+b%26c%3Dd"), h.asked)
    }

    @Test
    fun `it needs no screen`() {
        val h = later(screen = false)
        assertEquals(true, h.answer()?.matched)
        assertEquals(listOf("GET $path"), h.transport.paths)
    }

    @Test
    fun `early in a start the id in the install's own file is used`() {
        val h = later(withoutDeviceId, screen = false)
        h.end()
        h.storage.put(StateFile.SDK_STATE, "{}")
        // The start looks at that file too, and is not done.
        h.device.delays["appInfo"] = 200
        h.start()
        val heard = h.ask()
        h.advance(200)
        assertEquals(1, heard.times)
        assertEquals(listOf("install_id=$INSTALL_ID"), h.asked)
    }

    @Test
    fun `the id that came with a backup of another phone is not asked for`() {
        val h = later(withoutDeviceId, screen = false)
        h.end()
        h.device.appInfoValue = h.device.appInfoValue.copy(firstInstallTime = 1_798_000_000_000)
        h.device.delays["appInfo"] = 200
        h.start()
        val heard = h.ask()
        h.advance(200)
        assertEquals(listOf(null), heard.answers)
        assertEquals(emptyList<String>(), h.transport.paths)
    }

    // --- collection off ---

    @Test
    fun `with collection off nothing is asked`() {
        for ((state, enabled) in listOf("""{"enabled":false,"install_id":"known"}""" to true, "" to true, """{"install_id":"known"}""" to false)) {
            for (screen in listOf(false, true)) {
                val h = installHarness()
                h.storage.put(StateFile.SDK_STATE, state)
                h.start(Harness.config().enabled(enabled).build())
                if (screen) h.starts.open()
                assertNull(h.answer())
                assertEquals(state, emptyList<String>(), h.transport.paths)
                assertFalse("deviceId" in h.device.reads)
            }
        }
    }

    @Test
    fun `with collection off the answer waits for nothing`() {
        val h = later()
        h.setEnabled(false)
        val order = mutableListOf<String>()
        Adto.getAttributionData(object : AdtoCallback<AdtoInstall?> {
            override fun onSuccess(value: AdtoInstall?) {
                order += "attribution $value"
            }

            override fun onError(error: AdtoError) {
                order += "$error"
            }
        })
        h.onLine { order += "the next call" }
        assertEquals("no job was needed", listOf("attribution null", "the next call"), order)
    }

    @Test
    fun `a no while it waits answers at once, and saves nothing`() {
        for (place in listOf("deviceId", "send", "answer")) {
            val h = later(id = false, screen = place == "answer")
            val gate = when (place) {
                "deviceId" -> null.also { h.device.hold(place) }
                "send" -> h.transport.holdBeforeSend(path)
                else -> h.transport.hold(path)
            }
            val heard = h.ask()
            h.settle()
            assertEquals(place, 0, heard.times)
            h.setEnabled(false)
            h.settle()
            assertEquals(place, listOf(null), heard.answers)
            h.setEnabled(true)
            h.device.release("deviceId")
            gate?.release()
            h.advance(60_000)
            assertEquals("the yes changes nothing for it: $place", 1, heard.times)
            assertNull(place, h.savedId)
            assertEquals(place, if (place == "answer") 1 else 0, h.asked.size)
        }
    }

    /**
     * A no, and a no with a yes after it, at every place between the steps of the
     * call. What was asked before a no is answered with null and changes nothing.
     */
    @Test
    fun `a no at every place`() {
        for (isLost in listOf(false, true)) {
            for (saysYes in listOf(false, true)) {
                val workWasDone = mutableSetOf<Boolean>()
                for (steps in 0..40) {
                    val h = later(if (isLost) withoutDeviceId else Harness.config().build(), id = isLost)
                    if (isLost) h.transport.answer(path, 404, lost)
                    val before = h.savedInstall
                    var idAtTheNo: String? = null
                    var requests = 0
                    var recovering = false
                    val heard = h.ask()
                    h.onLineAfter(steps) { core ->
                        Adto.setEnabled(false, null)
                        core.line.post {
                            idAtTheNo = it.installId
                            requests = h.asked.size
                            recovering = h.savedInstall?.get("recovered_from") != null
                        }
                        if (saysYes) Adto.setEnabled(true, null)
                    }
                    h.advance(60_000)
                    val at = "$isLost $saysYes $steps"
                    assertEquals(at, 1, heard.times)
                    assertEquals(at, requests, h.asked.size)
                    if (isLost) {
                        assertEquals(at, listOf(null), heard.answers)
                        workWasDone += recovering
                        if (!recovering) assertEquals(at, before, h.savedInstall)
                    } else {
                        workWasDone += idAtTheNo != null
                        assertEquals(at, idAtTheNo, h.savedId)
                        // The app may hear nothing of an answer that the no overtook on its way to it.
                        val told = heard.answers.single()?.installId
                        assertTrue(at, told == null || told == idAtTheNo)
                    }
                }
                assertEquals("the no came before the answer, and after it", setOf(false, true), workWasDone)
            }
        }
    }

    // --- what an answer leaves ---

    @Test
    fun `the id of the answer is kept when there is none`() {
        val h = later(id = false)
        h.answer()
        assertEquals(answered, h.savedId)
        h.relaunch(withoutDeviceId)
        h.answer()
        assertEquals("from now on it is the id of the install", listOf("install_id=$answered"), h.asked)
    }

    @Test
    fun `while the install waits to be registered the id of an earlier one is not kept`() {
        val h = installHarness()
        h.transport.answer(path, Fixtures.wire("attribution"))
        h.transport.answer(INSTALLS, 503, "{}")
        h.open()
        h.advance(5_000)
        assertEquals("the try has failed", "failed", h.savedInstall?.get("status"))
        assertEquals("the app hears it all the same", answered, h.answer()?.installId)
        assertEquals(listOf("device_id=$deviceId"), h.asked)
        assertNull(h.savedId)
        Adto.trackEvent("x")
        Adto.flush(null)
        h.settle()
        assertEquals(listOf(false), h.transport.sentTo("/api/v1/events").map { "install_id" in it.json })

        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic"))
        h.advance(30_000)
        assertEquals(INSTALL_ID, h.savedId)
    }

    @Test
    fun `an id that only the answer named gets no claim, and no store is asked for it`() {
        val h = later(id = false)
        h.answer()
        assertEquals(answered, h.savedId)
        // The server has not got the stores' answer for the install that is saved here.
        h.storage.put(StateFile.INSTALL, Json.write(h.savedInstall!! + ("referrer_claimed" to false)))
        h.device.storesAsked.clear()
        for (launch in 1..2) {
            h.reopen()
            h.advance(60_000)
            assertEquals(emptyList<Any>(), h.claims + h.device.storesAsked)
            assertEquals(0L, h.savedInstall?.get("referrer_launches"))
            assertEquals("events do name it", answered, h.savedId)
        }
    }

    /** A backup came here, and the phone does not say when it got the app: so nobody knows yet whose install the files are about. */
    @Test
    fun `while the install's file was not compared with this phone, its id is not asked for and none is kept`() {
        val asking = later(withoutDeviceId, screen = false)
        asking.device.stuck += "appInfo"
        asking.relaunch()
        val unnamed = asking.ask()
        asking.advance(10_000)
        assertEquals(listOf(null), unnamed.answers)
        assertEquals(emptyList<String>(), asking.transport.paths)
        assertEquals("nothing on the phone changed", INSTALL_ID, asking.savedId)

        val keeping = later(id = false, screen = false)
        keeping.device.stuck += "appInfo"
        keeping.relaunch()
        keeping.advance(10_000)
        keeping.onLine { core -> core.jobs.launch { core.install.registeredBefore() } }
        keeping.advance(10_000)
        val heard = keeping.ask()
        keeping.advance(10_000)
        assertEquals(answered, heard.answers.single()?.installId)
        assertNull(keeping.savedId)
    }

    @Test
    fun `the id of the answer does not replace one`() {
        val h = later()
        assertEquals(answered, h.answer()?.installId)
        assertEquals(INSTALL_ID, h.savedId)
    }

    @Test
    fun `the id of a registration that was faster stays`() {
        val h = installHarness()
        h.transport.answer(path, Fixtures.wire("attribution"))
        val registration = h.transport.hold(INSTALLS)
        val attribution = h.transport.hold(path)
        h.open()
        val heard = h.ask()
        h.settle()
        registration.release()
        h.settle()
        attribution.release()
        h.settle()
        assertEquals(1, heard.times)
        assertEquals(INSTALL_ID, h.savedId)
    }

    @Test
    fun `an answer without an id leaves none`() {
        for (body in listOf("""{"matched":false}""", """{"matched":false,"install_id":""}""")) {
            val h = later(id = false)
            h.transport.answer(path, body)
            assertEquals(false, h.answer()?.matched)
            assertNull(h.savedId)
        }
    }

    @Test
    fun `an id that was lost meanwhile does not come back`() {
        val h = later()
        h.transport.answer(path, """{"matched":false,"install_id":"$INSTALL_ID"}""")
        val attribution = h.transport.hold(path)
        h.transport.hold(INSTALLS)
        val heard = h.ask()
        h.settle()
        h.onLine { it.install.recover(INSTALL_ID) }
        attribution.release()
        h.settle()
        assertEquals(INSTALL_ID, heard.answers.single()?.installId)
        assertNull("no later report would find it", h.savedId)
    }

    // --- an install the server does not know ---

    @Test
    fun `an unknown install is null`() {
        // Asked by the device id, the server speaks of the phone, whatever the code is.
        for (body in listOf("""{"error":{"code":"not_found"}}""", lost)) {
            val h = later()
            h.transport.answer(path, 404, body)
            assertNull(h.answer())
            assertEquals(0, h.installs.size)
            assertEquals(INSTALL_ID, h.savedId)
        }
        val h = later(withoutDeviceId)
        h.transport.answer(path, 404, """{"error":{"code":"not_found"}}""")
        assertNull(h.answer())
        assertEquals(0, h.installs.size)
    }

    @Test
    fun `an install that the server lost is registered again, once`() {
        val h = later(withoutDeviceId)
        h.transport.answer(path, 404, lost)
        val answer = h.transport.hold(path)
        val heard = listOf(h.ask(), h.ask())
        h.settle()
        assertEquals(List(2) { "install_id=$INSTALL_ID" }, h.asked)
        answer.release()
        h.settle()
        assertEquals(List(2) { listOf(null) }, heard.map { it.answers })
        assertEquals(listOf(INSTALL_ID), h.installs.map { it["recovered_from"] })
        assertEquals("now there is an answer in memory", INSTALL_ID, h.answer()?.installId)
        assertEquals(2, h.asked.size)
    }

    @Test
    fun `a late answer about an old id does not lose the new one`() {
        val h = later(withoutDeviceId)
        h.transport.answer(path, 404, lost)
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic").replace(INSTALL_ID, "new-id"))
        val answer = h.transport.hold(path)
        val heard = h.ask()
        h.settle()
        h.onLine { it.install.recover(INSTALL_ID) }
        h.settle()
        answer.release()
        h.settle()
        assertEquals(listOf(null), heard.answers)
        assertEquals(1, h.installs.size)
        assertEquals("new-id", h.savedId)
    }

    @Test
    fun `an answer from before a no loses no install after the next yes`() {
        val h = later(withoutDeviceId)
        h.transport.answer(path, 404, lost)
        val answer = h.transport.hold(path)
        val heard = h.ask()
        h.settle()
        h.setEnabled(false)
        h.setEnabled(true)
        h.settle()
        val before = h.savedInstall
        answer.release()
        h.advance(60_000)
        assertEquals(listOf(null), heard.answers)
        assertEquals(before, h.savedInstall)
        assertEquals(INSTALL_ID, h.savedId)
        assertEquals(0, h.installs.size)
    }

    // --- failures ---

    @Test
    fun `a failure is an error that names nobody`() {
        val h = later()
        fun error() = h.ask().also { h.advance(30_000) }.errors.single()
        h.transport.fail(path, TransportFailure.DNS)
        val offline = error()
        assertEquals(AdtoError.Type.NETWORK, offline.type)
        assertEquals("Network error: the server's address was not found", offline.message)
        assertFalse(deviceId in "$offline" || path in "$offline")

        h.transport.answer(path, 503, """{"error":{"code":"unavailable","message":"Try later"}}""")
        val refused = error()
        assertEquals(listOf(AdtoError.Type.API, 503, "unavailable"), listOf(refused.type, refused.statusCode, refused.code))

        // It must not read as "no link led to this install".
        h.transport.answer(path, """{"ok":true}""")
        val unread = error()
        assertEquals("Failed to fetch attribution: the answer could not be read", unread.message)
        assertEquals(
            listOf(AdtoError.Type.UNKNOWN, 200, "r-${h.transport.sent.size}"),
            listOf(unread.type, unread.statusCode, unread.requestId),
        )

        h.transport.hold(path)
        assertEquals("Failed to fetch attribution: request timed out", error().message)
        assertEquals(INSTALL_ID, h.savedId)
        assertEquals(0, h.installs.size)
        assertEquals(emptyList<String>(), h.log.debugged.filter { deviceId in it || INSTALL_ID in it })
    }

    @Test
    fun `an answer from something in between says nothing about the install`() {
        for ((status, body) in listOf(200 to Fixtures.wire("attribution"), 404 to "<html>", 404 to lost)) {
            val h = later(withoutDeviceId)
            h.transport.answer = { if (it.path == path) FakeTransport.Answer(status, body, fromServer = false) else null }
            val error = h.ask().also { h.settle() }.errors.single()
            assertEquals(AdtoError.Type.NETWORK, error.type)
            assertEquals("Failed to fetch attribution: the answer is not from AdTo", error.message)
            assertEquals(0, h.installs.size)
        }
    }

    @Test
    fun `a caller that is cancelled gets nothing, and the rest goes on`() {
        val h = later(id = false)
        val answer = h.transport.hold(path)
        val call = h.call { Adto.getAttributionData() }
        h.settle()
        call.cancel()
        h.settle()
        assertTrue(call.error is CancellationException)
        answer.release()
        h.settle()
        assertEquals(answered, h.savedId)
    }

    @Test
    fun `a process that ends while it waits leaves nothing`() {
        val h = later(withoutDeviceId)
        h.transport.answer(path, 404, lost)
        val answer = h.transport.hold(path)
        val before = h.savedInstall
        h.ask()
        h.settle()
        h.end()
        answer.release()
        h.settle()
        assertEquals(before, h.savedInstall)
        h.transport.answer(path, Fixtures.wire("attribution"))
        h.start()
        assertEquals(true, h.answer()?.matched)
        assertEquals(listOf("install_id=$INSTALL_ID"), h.asked)
    }
}
