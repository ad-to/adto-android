package app.adto

import app.adto.internal.Core
import app.adto.testing.FakeAppStarts
import app.adto.testing.Harness
import app.adto.testing.RecordingSlots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdtoTest {
    private val slots = RecordingSlots()
    private val h = Harness(slots.wiring)

    private fun onLine(command: (Core) -> Unit) {
        h.sdk.post(command)
        h.settle()
    }

    // --- before the start ---

    @Test
    fun `before the start nothing breaks, and one warning says why nothing happens`() {
        Adto.trackEvent("x")
        Adto.identify(AdtoUser.Builder("1").build())
        Adto.trackConversion(AdtoConversion.Builder(1.0).build())
        Adto.trackScreenView("home")
        Adto.onNewIntent(FakeAppStarts.link("https://demo.adto.app/x"))
        Adto.onNewIntent(null)
        assertEquals(1, h.log.warnings.size)
        assertEquals(false, h.now { Adto.isEnabled() })
        assertNull(h.now { Adto.getInitialLink() })
        assertNull(h.now { Adto.handleUrl("https://demo.adto.app/x") })
        h.now { Adto.logout() }
        h.now { Adto.flush() }
        assertEquals(AdtoDiagnostics(listOf("Adto is not initialized. Call initialize() first."), emptyList()), h.now { Adto.diagnostics() })
        assertNull(Adto.currentInstall)
        assertEquals("those are no mistakes", 1, h.log.warnings.size)
    }

    @Test
    fun `before the start a call that must answer fails`() {
        val calls = listOf<suspend () -> Any?>(
            { Adto.setEnabled(false) },
            { Adto.getAttributionData() },
            { Adto.createLink(AdtoLinkRequest.Builder("x").build()) },
            { Adto.createReferralLink("1") },
            { Adto.resolveLink("demo", "x") },
        )
        for (call in calls) {
            val error = h.call(call).also { h.settle() }.error as AdtoError
            assertEquals(AdtoError.Type.CONFIGURATION, error.type)
            assertEquals("Adto is not initialized", error.message)
        }
    }

    @Test
    fun `an empty key does not start, and a second try with a key does`() {
        h.start(AdtoConfig.Builder(" ").build())
        assertEquals(1, h.log.warnings.size)
        assertFalse(h.now { Adto.isEnabled() })
        assertEquals(1, h.now { Adto.diagnostics() }.startErrors.size)
        h.start(Harness.config().build())
        assertTrue(h.now { Adto.isEnabled() })
    }

    @Test
    fun `a key that was copied with a line end is good`() {
        h.start(AdtoConfig.Builder(" ${Harness.API_KEY}\n").build())
        assertEquals(Harness.API_KEY, h.now { h.sdk.ask { core, reply -> reply.success(core.config.apiKey) } })
    }

    @Test
    fun `an address without TLS does not start, except on the developer's own computer`() {
        val refused = listOf(
            "http://api.adto.app", " HTTP://x.example.com/a", "http://localhost.example.com", "http://127.0.0.1@example.com", "http://192.168.1.2",
            // Not an address at all, or not of the web.
            "api.example.com", "localhost:8787", "//api.example.com", "http:/api.example.com", "http:api.example.com", "htp://api.example.com", "ftp://localhost",
        )
        for (url in refused) {
            h.relaunch(Harness.config().baseUrl(url).build())
            assertFalse(url, h.now { Adto.isEnabled() })
            val error = h.now { Adto.diagnostics() }.startErrors.single()
            assertEquals("The base URL has to begin with https://, except for a server on your own computer. AdTo did not start.", error)
        }
        for (url in listOf("http://localhost:8787", "http://127.0.0.1:8787/", "http://[::1]:8787", "http://10.0.2.2:8787", "https://x.example.com", "HTTPS://x.example.com", null)) {
            h.relaunch(Harness.config().baseUrl(url).build())
            assertTrue("$url", h.now { Adto.isEnabled() })
        }
    }

    @Test
    fun `a second start changes nothing and is reported`() {
        h.start()
        h.start(Harness.config().enabled(false).build())
        h.start()
        assertTrue(h.now { Adto.isEnabled() })
        val found = h.now { Adto.diagnostics() }
        assertEquals("said once", 1, found.startErrors.size)
        assertEquals(listOf("a warning"), found.warnings)
        assertFalse(found.isOk)
        assertEquals(found.startErrors, h.log.warnings)
    }

    @Test
    fun `another process than the main one stays off`() {
        h.device.mainProcess = false
        h.start()
        Adto.trackEvent("x")
        assertFalse(h.now { Adto.isEnabled() })
        assertEquals(1, h.now { Adto.diagnostics() }.startErrors.size)
        assertEquals(emptyList<String>(), slots.calls)
        assertEquals(0, h.storage.operations)
    }

    // --- consent ---

    @Test
    fun `a cancelled caller does not take an opt-out back`() {
        h.start()
        lateinit var call: Harness.Call<Unit>
        call = h.call {
            // The line cancels the caller before it comes to the call itself.
            h.sdk.post { call.cancel() }
            Adto.setEnabled(false)
        }
        h.settle()
        assertTrue("${call.error}", call.error is CancellationException)
        assertFalse(h.now { Adto.isEnabled() })
        assertEquals(listOf("install off", "claims off", "links off", "telemetry off"), slots.calls)
    }

    @Test
    fun `an opt-out revokes what may be sent, and a later yes does not give it back`() {
        h.start()
        onLine { core ->
            val before = core.generation
            val open = core.permit(before)!!
            val begun = core.permit(before)!!
            assertTrue(begun.begin())
            Adto.setEnabled(false, null)
            Adto.setEnabled(true, null)
            core.line.post {
                assertFalse(open.begin())
                assertNull("work from before the opt-out", core.permit(before))
                assertFalse(core.canSend(before))
                assertTrue(core.permit(core.generation)!!.begin())
                slots.calls += "checked"
            }
        }
        assertEquals("checked", slots.calls.last())
        assertEquals(emptyList<String>(), h.log.warnings)
    }

    @Test
    fun `the work starts at the first screen, once, and at a yes after it`() {
        h.start(Harness.config().enabled(false).build())
        h.settle()
        Adto.setEnabled(true, null)
        h.settle()
        assertEquals("no screen yet", emptyList<String>(), slots.calls)
        assertEquals(emptyList<String>(), h.transport.paths)

        h.starts.open()
        h.settle()
        assertEquals(listOf("links ready", "install on SCREEN", "links on SCREEN"), slots.calls)
        slots.calls.clear()
        h.starts.stopped()
        h.starts.open()
        Adto.setEnabled(true, null)
        h.settle()
        assertEquals("it was on already", listOf("install foreground"), slots.calls)
        slots.calls.clear()
        Adto.setEnabled(false, null)
        Adto.setEnabled(true, null)
        h.settle()
        assertEquals(listOf("install off", "claims off", "links off", "telemetry off", "install on YES", "links on YES"), slots.calls)
    }

    @Test
    fun `without consent the first screen only lets the links through`() {
        h.start(Harness.config().enabled(false).build())
        h.starts.started(h.starts.activityCreated(FakeAppStarts.link("https://demo.adto.app/x")))
        h.settle()
        assertEquals(listOf("arrive LAUNCH https://demo.adto.app/x", "links ready"), slots.calls)
    }

    // --- values the app keeps changing ---

    @Test
    fun `an event keeps the values it was called with`() {
        h.start()
        val list = mutableListOf(1)
        val data = mutableMapOf<String, Any?>("list" to list, "bad" to Any())
        val params = mutableMapOf<String, Any?>("id" to 1)
        Adto.trackEvent("x", data)
        Adto.trackScreenView("home", params)
        list += 2
        data["late"] = true
        params["late"] = true
        h.settle()
        assertEquals(listOf("event x {list=[1]}", "screen home {id=1}"), slots.calls)
    }

    @Test
    fun `a map that fails while it is read does not reach the app`() {
        h.start()
        val failing = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>>
                get() = throw ConcurrentModificationException()
        }
        Adto.trackEvent("x", failing)
        Adto.trackScreenView("home", failing)
        Adto.trackConversion(AdtoConversion.Builder(1.0).metadata(failing).build())
        h.settle()
        assertEquals(listOf("event x {}", "screen home null", "conversion 1.0"), slots.calls)
    }

    // --- listeners ---

    private val organic = AdtoInstall(matched = false, type = "organic")
    private val matched = AdtoInstall(matched = true, type = "non-organic")

    @Test
    fun `a listener from before the start hears everything, on the main thread, until it is cancelled`() {
        val heard = mutableListOf<AdtoInstall>()
        val listener = Adto.addInstallListener { heard += it }
        h.start()
        onLine { it.deliver(organic) }
        assertEquals(listOf(organic), heard)
        assertEquals(organic, Adto.currentInstall)

        h.sdk.post { it.deliver(matched) }
        listener.cancel()
        h.settle()
        assertEquals("cancelled while one was on its way", listOf(organic), heard)
        assertEquals(matched, Adto.currentInstall)
    }

    @Test
    fun `a new listener first gets the current install, once`() {
        h.start()
        onLine { it.deliver(organic) }
        val heard = mutableListOf<AdtoInstall>()
        Adto.addInstallListener { heard += it }
        val collected = h.call { Adto.installs.first() }
        h.settle()
        assertEquals(listOf(organic), heard)
        assertEquals(organic, collected.result)

        // Added, then a new answer before the line hears of the listener.
        val late = mutableListOf<AdtoInstall>()
        h.sdk.post { it.deliver(matched) }
        Adto.addInstallListener { late += it }
        h.settle()
        assertEquals("not twice", listOf(matched), late)
    }

    @Test
    fun `a slow collector misses nothing`() {
        h.start()
        val collected = h.call { Adto.installs.take(3).toList() }
        h.settle()
        h.sdk.post { core -> listOf(organic, matched, organic).forEach { core.deliver(it) } }
        h.settle()
        assertEquals(listOf(organic, matched, organic), collected.result)
        onLine { assertTrue("the collector is gone", h.sdk.audience.installs.isEmpty) }
        assertEquals(emptyList<String>(), h.log.warnings)
    }

    @Test
    fun `the links slot hears of every listener`() {
        Adto.addLinkClickListener { }
        h.start()
        Adto.addLinkClickListener { }
        val collector = h.call { Adto.linkClicks.first() }
        h.settle()
        assertEquals("also of the one from before the start", List(3) { "listenerAdded" }, slots.calls)
        onLine { it.linkListeners.tell(slots.click) }
        assertEquals(slots.click, collector.result)
    }

    @Test
    fun `a listener that is added while the SDK starts is announced once`() {
        // Another thread can add it between two steps of the start: then the start finds it, and it speaks for itself too.
        Adto.addLinkClickListener { }
        h.start()
        val listener = h.sdk.audience.links.now.single()
        onLine { it.linkListenerAdded(listener) }
        assertEquals(listOf("listenerAdded"), slots.calls)
    }

    // --- answers ---

    @Test
    fun `the attribution comes from memory when it is there`() {
        h.start()
        assertEquals(slots.install, h.now { Adto.getAttributionData() })
        assertEquals(listOf("attribution"), slots.calls)
        onLine { it.deliver(matched) }
        assertEquals(matched, h.now { Adto.getAttributionData() })
        assertEquals(listOf("attribution"), slots.calls)
    }

    @Test
    fun `work beside the line answers the call, whatever happens to it`() {
        h.start()
        assertEquals("ok", h.now { h.sdk.ask { core, reply -> core.answer(reply) { "ok" } } })
        val own = AdtoError(AdtoError.Type.API, "no", statusCode = 403)
        val refused = h.call<Unit> { h.sdk.ask { core, reply -> core.answer(reply) { throw own } } }
        val broken = h.call<Unit> { h.sdk.ask { core, reply -> core.answer(reply) { error("oops") } } }
        h.settle()
        assertEquals(403, (refused.error as AdtoError).statusCode)
        assertEquals(AdtoError.Type.UNKNOWN, (broken.error as AdtoError).type)
    }

    @Test
    fun `a value can be compared and printed, and an object does not print a customer`() {
        assertEquals(AdtoInstall(matched = false, type = "organic"), organic)
        assertEquals(organic.hashCode(), AdtoInstall(matched = false, type = "organic").hashCode())
        assertFalse(organic == matched)
        assertEquals("AdtoInstall(matched=true, type=non-organic, fraudFlags=[], replayed=false, isReinstall=false)", matched.toString())
        val user = AdtoUser.Builder("4711").email("someone@example.com").build()
        assertFalse("$user", "4711" in "$user" || "someone" in "$user")
        val config = Harness.config().build()
        assertFalse("$config", Harness.API_KEY in "$config")
    }
}
