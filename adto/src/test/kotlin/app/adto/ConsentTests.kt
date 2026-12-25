package app.adto

import app.adto.device.AppInfo
import app.adto.device.StateFile
import app.adto.internal.ApiRequest
import app.adto.internal.Cause
import app.adto.internal.Core
import app.adto.internal.LinkSource
import app.adto.internal.NoClaims
import app.adto.internal.NoInstall
import app.adto.internal.NoLinks
import app.adto.internal.NoTelemetry
import app.adto.internal.SDK_IDENTITY
import app.adto.internal.Wiring
import app.adto.testing.Harness
import app.adto.testing.RecordingSlots
import app.adto.testing.WorkingSlots
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a yes and a no do with the work that is under way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConsentTests {
    private val h = Harness(WorkingSlots.wiring)
    private val steps = mutableListOf<String>()
    private val slots = RecordingSlots()

    private fun launch(config: AdtoConfig = Harness.config().build()) {
        h.start(config)
        h.starts.open()
        h.settle()
    }

    private fun setEnabled(enabled: Boolean) {
        Adto.setEnabled(enabled, null)
        h.settle()
    }

    /** Work beside the line, with the generation of now. */
    private fun work(block: suspend (Core, Int) -> Unit) {
        h.sdk.post { core ->
            val generation = core.generation
            core.jobs.launch { block(core, generation) }
        }
        h.settle()
    }

    // --- a no ---

    @Test
    fun `a no ends a sleep and a read of the phone, but not the job around them`() {
        launch()
        work { core, generation ->
            val slept = core.untilOptOut(generation) { delay(60_000).let { "slept" } }
            core.line.run { steps += "sleep: $slept" }
        }
        work { core, generation ->
            val read = core.untilOptOut(generation) { h.device.also { it.hold("hardware") }.hardware() }
            core.line.run { steps += "read: $read" }
        }
        assertEquals(emptyList<String>(), steps)
        setEnabled(false)
        assertEquals(listOf("sleep: null", "read: null"), steps)
        // Of a later yes, it is a new one.
        setEnabled(true)
        work { core, generation -> steps += "${core.untilOptOut(generation) { "new" }}" }
        assertEquals("new", steps.last())
    }

    @Test
    fun `work from before a no starts no wait after it`() {
        launch()
        work { core, generation ->
            core.line.run { Adto.setEnabled(false, null) }
            core.line.run { Adto.setEnabled(true, null) }
            core.line.run { }
            steps += "${core.untilOptOut(generation) { "waited" }}"
        }
        assertEquals(listOf("null"), steps)
    }

    @Test
    fun `a link from before a no, or from before the yes after it, may never be reported`() {
        launch()
        work { core, _ ->
            suspend fun mayReport(link: Long) = core.line.run { it.mayReport(link) }
            val before = core.line.run { it.nextLinkArrival() }
            steps += "before, still on: ${mayReport(before)}"
            core.line.run { Adto.setEnabled(false, null) }
            steps += "before, off: ${mayReport(before)}"
            val during = core.line.run { it.nextLinkArrival() }
            core.line.run { Adto.setEnabled(true, null) }
            steps += "during, on again: ${mayReport(during)}"
            steps += "after: ${mayReport(core.line.run { it.nextLinkArrival() })}"
        }
        assertEquals(listOf("before, still on: true", "before, off: false", "during, on again: false", "after: true"), steps)
    }

    @Test
    fun `a link from before the choice could be read may never be reported`() {
        h.storage.put(StateFile.SDK_STATE, """{"enabled":true}""")
        h.storage.failReads += StateFile.SDK_STATE
        launch()
        var link = 0L
        work { core, _ -> link = core.line.run { it.nextLinkArrival() } }
        h.storage.failReads.clear()
        h.starts.comeBack()
        h.settle()
        work { core, _ ->
            steps += "on: ${core.line.run { it.enabled }}, reported: ${core.line.run { it.mayReport(link) }}"
        }
        assertEquals(listOf("on: true, reported: false"), steps)
    }

    @Test
    fun `a wait whose own caller gives up ends as cancelled, not as a no`() {
        launch()
        var ended = false
        work { core, generation ->
            val answer = withTimeoutOrNull(1000) {
                core.untilOptOut(generation) {
                    try {
                        awaitCancellation()
                    } finally {
                        ended = true
                    }
                }
                "went on"
            }
            steps += "$answer"
        }
        h.advance(1000)
        assertEquals(listOf("null"), steps)
        assertTrue("the read behind it was stopped too", ended)
    }

    @Test
    fun `the answer to a registration that was sent before a no is still saved`() {
        val answer = h.transport.hold("/api/v1/app-installs")
        h.transport.answer("/api/v1/app-installs", """{"install_id":"install-7"}""")
        launch()
        assertEquals(1, answer.waiting)
        setEnabled(false)
        answer.release()
        h.settle()
        assertEquals("install-7", h.onLine { it.installId })
        assertEquals("""{"enabled":false,"install_id":"install-7"}""", h.storage.text(StateFile.SDK_STATE))
        assertEquals("and nothing follows it", listOf("GET /api/v1/sdk-config", "POST /api/v1/app-installs"), h.transport.paths)
    }

    @Test
    fun `what has to be saved is saved, also when its job was cancelled`() {
        launch()
        h.sdk.post { core ->
            val job = core.jobs.launch {
                try {
                    awaitCancellation()
                } finally {
                    core.save { it.state.setInstallId("saved") }
                }
            }
            core.jobs.launch { job.cancel() }
        }
        h.settle()
        assertEquals("saved", h.onLine { it.installId })
    }

    @Test
    fun `one part of a no that fails does not keep the others from their work`() {
        h.wiring = Wiring(
            install = {
                object : NoInstall() {
                    override fun collectionOff() = error("install")
                }
            },
            claims = {
                object : NoClaims() {
                    override fun collectionOff() {
                        steps += "claims off"
                        error("claims")
                    }
                }
            },
            links = {
                object : NoLinks() {
                    override fun collectionOff() {
                        steps += "links off"
                        error("links")
                    }
                }
            },
            telemetry = {
                object : NoTelemetry() {
                    override fun collectionOff() {
                        steps += "telemetry off"
                        error("telemetry")
                    }
                }
            },
        )
        h.storage.put(StateFile.EVENT_QUEUE, "{}\n")
        launch()
        h.storage.failWrites += StateFile.SDK_STATE
        val call = h.setEnabled(false)
        h.settle()
        assertEquals("Could not save the collection opt-out", call.error?.message)
        assertEquals(listOf("claims off", "links off", "telemetry off"), steps)
        assertNull(h.storage.text(StateFile.EVENT_QUEUE))
        assertEquals("{}", h.storage.text(StateFile.LOGOUT))
    }

    @Test
    fun `a no while the settings are read stops the start, and the links go on to the app`() {
        h.wiring = slots.wiring
        val settings = h.transport.hold("/api/v1/sdk-config")
        launch()
        assertEquals(emptyList<String>(), slots.calls)
        setEnabled(false)
        assertEquals(listOf("install off", "claims off", "links off", "telemetry off", "links ready"), slots.calls)
        settings.release()
        h.advance(5000)
        assertEquals(5, slots.calls.size)
    }

    // --- a yes ---

    @Test
    fun `a yes is on at once, and the work starts when the settings are there`() {
        h.wiring = slots.wiring
        h.transport.hold("/api/v1/sdk-config")
        launch(Harness.config().enabled(false).build())
        slots.calls.clear()
        setEnabled(true)
        assertTrue(h.now { Adto.isEnabled() })
        h.sdk.post { it.links.arrive("https://demo.adto.app/x", LinkSource.SYSTEM, 0, null) }
        Adto.trackEvent("x")
        h.starts.comeBack()
        h.advance(2499)
        assertFalse(h.onLine { it.collecting })
        assertEquals("a return is nothing for an install that has not begun", listOf("arrive SYSTEM https://demo.adto.app/x", "event x null"), slots.calls)
        h.advance(1)
        assertEquals(listOf("install on YES", "links on YES"), slots.calls.drop(2))
        assertTrue(h.onLine { it.collecting })
        h.starts.comeBack()
        h.settle()
        assertEquals("install foreground", slots.calls.last())
    }

    @Test
    fun `stored events wait for the settings too`() {
        val settings = h.transport.hold("/api/v1/sdk-config")
        launch(Harness.config().enabled(false).build())
        Adto.trackEvent("x")
        setEnabled(true)
        h.now { Adto.flush() }
        assertEquals(listOf("GET /api/v1/sdk-config"), h.transport.paths)
        settings.release()
        h.settle()
        assertEquals(1, h.transport.sentTo("/api/v1/events").size)
    }

    @Test
    fun `a choice that is read on a return starts the work the same way`() {
        h.wiring = slots.wiring
        h.storage.put(StateFile.SDK_STATE, """{"enabled":true}""")
        h.storage.failReads += StateFile.SDK_STATE
        launch()
        slots.calls.clear()
        h.transport.hold("/api/v1/sdk-config")
        h.storage.failReads.clear()
        h.starts.comeBack()
        h.settle()
        assertEquals("it waits for the settings", emptyList<String>(), slots.calls)
        h.advance(2500)
        assertEquals(listOf("install on REREAD", "links on REREAD"), slots.calls)
    }

    @Test
    fun `a choice that is read at the first screen starts the work once, as every first screen does`() {
        h.wiring = slots.wiring
        h.storage.put(StateFile.SDK_STATE, """{"enabled":true}""")
        h.storage.failReads += StateFile.SDK_STATE
        h.start()
        h.settle()
        h.storage.failReads.clear()
        h.starts.open()
        h.settle()
        assertEquals(listOf("links ready", "install on SCREEN", "links on SCREEN"), slots.calls)
    }

    @Test
    fun `without a choice, collection off by default keeps the events and sends nothing`() {
        launch(Harness.config().enabled(false).build())
        Adto.trackEvent("x")
        h.advance(60_000)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertTrue("\"x\"" in h.storage.text(StateFile.EVENT_QUEUE)!!)
        assertNull("nothing was chosen", h.storage.text(StateFile.SDK_STATE)?.takeIf { "enabled" in it })
        setEnabled(true)
        assertTrue("\"x\"" in h.transport.sentTo("/api/v1/events").single().text)
        assertEquals("""{"enabled":true}""", h.storage.text(StateFile.SDK_STATE))
    }

    @Test
    fun `a yes that cannot be saved is no error, and holds until the process ends`() {
        launch(Harness.config().enabled(false).build())
        h.storage.failWrites += StateFile.SDK_STATE
        val call = h.setEnabled(true)
        h.settle()
        assertNull(call.error)
        assertTrue(h.now { Adto.isEnabled() })
        h.relaunch()
        assertFalse(h.now { Adto.isEnabled() })
    }

    // --- after the start ---

    @Test
    fun `an earlier install claims what is late once the first try has ended`() {
        var ends: (() -> Unit)? = null
        var registered = false
        h.wiring = Wiring(
            install = {
                object : NoInstall() {
                    override val registeredThisProcess get() = registered
                    override suspend fun awaitBeforeEvents(generation: Int) =
                        kotlinx.coroutines.CompletableDeferred<Unit>().also { done -> ends = { done.complete(Unit) } }.await()
                }
            },
            claims = {
                object : app.adto.internal.NoClaims() {
                    override fun lateClaimAtStart(generation: Int) {
                        steps += "claim"
                    }
                }
            },
        )
        launch()
        assertEquals(emptyList<String>(), steps)
        ends!!()
        h.settle()
        assertEquals(listOf("claim"), steps)

        registered = true
        h.relaunch()
        h.starts.open()
        h.settle()
        ends!!()
        h.settle()
        assertEquals("this process registered it itself", listOf("claim"), steps)

        registered = false
        h.relaunch()
        h.starts.open()
        h.settle()
        setEnabled(false)
        ends!!()
        h.settle()
        assertEquals("not after a no", listOf("claim"), steps)
        setEnabled(true)
        ends!!()
        h.settle()
        assertEquals("a yes has nothing from before", listOf("claim"), steps)
    }

    // --- values of the phone ---

    @Test
    fun `the device id is read once for all who ask`() {
        launch()
        h.device.hold("deviceId")
        repeat(2) { work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" } }
        assertEquals(1, h.device.reads.count { it == "deviceId" })
        h.device.release("deviceId")
        h.settle()
        work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" }
        assertEquals(List(3) { "0123456789abcdef" }, steps)
        assertEquals(1, h.device.reads.count { it == "deviceId" })
    }

    @Test
    fun `a phone that gave no device id is asked again`() {
        launch()
        h.device.deviceIdValue = null
        work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" }
        h.device.deviceIdValue = "late"
        work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" }
        assertEquals(listOf("null", "late"), steps)
    }

    @Test
    fun `a no ends the read of the device id, and a later yes reads anew`() {
        launch()
        h.device.hold("deviceId")
        work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" }
        setEnabled(false)
        assertEquals(listOf("null"), steps)
        work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" }
        assertEquals("nothing is read under a no", 1, h.device.reads.count { it == "deviceId" })
        h.device.release("deviceId")
        setEnabled(true)
        work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" }
        assertEquals(listOf("null", "null", "0123456789abcdef"), steps)
    }

    @Test
    fun `an app that does not collect the device id never reads it`() {
        launch(Harness.config().collect(setOf(AdtoCollection.OEM_REFERRERS)).build())
        work { core, generation -> steps += "${core.deviceValues.deviceId(generation)}" }
        assertEquals(listOf("null"), steps)
        assertFalse("deviceId" in h.device.reads)
    }

    @Test
    fun `the app's own values are read once, and again after a read that gave only the name`() {
        val whole = h.device.appInfoValue
        h.device.appInfoValue = AppInfo(whole.packageName)
        launch()
        assertEquals("package=com.example.app", h.transport.sentTo("/api/v1/sdk-config").single().query)
        h.device.appInfoValue = whole
        repeat(2) { work { core, _ -> steps += "${core.deviceValues.appInfo().versionName}" } }
        assertEquals(listOf("1.2.3", "1.2.3"), steps)
        assertEquals(2, h.device.reads.count { it == "appInfo" })
    }

    // --- an SDK on top of this one ---

    @Test
    fun `an SDK on top of this one can name itself to the server`() {
        h.sdk.initialize(RuntimeEnvironment.getApplication(), Harness.config().build(), sdkIdentity = "wrapper_sdk/2.0.0")
        h.starts.open()
        h.settle()
        val request = h.transport.sentTo("/api/v1/sdk-config").single()
        assertEquals("wrapper_sdk/2.0.0", request.header("x-adto-sdk"))
        assertEquals(SDK_IDENTITY, request.header("User-Agent"))
    }

    // --- what a request carries ---

    @Test
    fun `a body names what is known when the request is signed`() {
        launch()
        work { core, generation ->
            core.save { it.state.setCustomer("first", null) }
            core.line.run { it.state.setCustomer("second", null) }
            core.api.report(ApiRequest("POST", "/api/v1/x", "Failed", body = { mapOf("customer" to it.state.customerId) }), generation)
        }
        assertEquals("second", h.transport.sentTo("/api/v1/x").single().json["customer"])
    }

    @Test
    fun `nothing the SDK prints names a key, an id, a customer or a link`() {
        val secrets = listOf(Harness.API_KEY, "customer-77", "install-77", "0123456789abcdef", "secret-slug", "secret_event")
        h.transport.answer("/api/v1/app-installs", """{"install_id":"install-77"}""")
        h.transport.answer("/api/v1/events", """{"rejected":[{"index":0,"error":"customer-77"}]}""")
        val errors = mutableListOf<String>()
        fun answer(enabled: Boolean) {
            h.setEnabled(enabled).also { h.settle() }.error?.let { errors += "$it ${it.message}" }
        }
        launch()
        Adto.identify(AdtoUser.Builder("customer-77").build())
        Adto.trackEvent("secret_event")
        h.sdk.post { it.links.arrive("https://demo.adto.app/secret-slug", LinkSource.SYSTEM, 0, null) }
        h.now { Adto.flush() }
        for (status in listOf(400, 500)) {
            h.transport.answer("/api/v1/events", status, """{"error":{"code":"bad","message":"customer-77 is bad"}}""")
            Adto.trackEvent("secret_event")
            h.now { Adto.flush() }
        }
        h.transport.answer("/api/v1/links", 400, """{"error":{"code":"bad","message":"secret-slug is taken"}}""")
        val request = ApiRequest("POST", "/api/v1/links", "Failed to create the link", body = { mapOf("slug" to "secret-slug") })
        h.call<Any> { h.sdk.ask { core, reply -> core.answer(reply) { core.api.ask(request) } } }
        h.settle()
        assertTrue(h.log.debugged.any { "A call failed" in it })
        Adto.trackEvent("secret_event" + "x".repeat(40_000))
        h.storage.failWrites += StateFile.entries
        h.storage.failDeletes += StateFile.entries
        Adto.trackEvent("secret_event")
        answer(false)
        answer(true)
        h.storage.failReads += StateFile.entries
        h.relaunch()
        h.starts.open()
        answer(true)
        val printed = h.log.warnings + h.log.debugged + errors
        assertTrue("there is something to look at: $printed", printed.size >= 8)
        for (secret in secrets) assertEquals(emptyList<String>(), printed.filter { secret in it })
    }
}
