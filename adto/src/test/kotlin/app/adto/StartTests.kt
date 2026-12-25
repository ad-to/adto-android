package app.adto

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import app.adto.device.StateFile
import app.adto.internal.NoInstall
import app.adto.internal.NoLinkEntry
import app.adto.internal.Wiring
import app.adto.testing.FakeAppStarts
import app.adto.testing.Harness
import app.adto.testing.RecordingSlots
import app.adto.testing.SmallInstall
import app.adto.testing.WorkingSlots
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the SDK does before, at and after the first screen of a process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartTests {
    private val slots = RecordingSlots()
    private val h = Harness(slots.wiring)

    private val stored = """{"type":"custom","event_name":"old","client_event_id":"old-1"}""" + "\n"

    private fun calls(): List<String> {
        h.settle()
        return slots.calls.toList().also { slots.calls.clear() }
    }

    private val whole = listOf("links ready", "install on SCREEN", "links on SCREEN")

    // --- without a screen ---

    @Test
    fun `a process without a screen registers, reports and asks nothing`() {
        h.wiring = WorkingSlots.wiring
        h.start()
        Adto.trackEvent("push_received")
        h.now { Adto.flush() }
        h.advance(120_000)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertTrue("push_received" in h.storage.text(StateFile.EVENT_QUEUE)!!)

        h.starts.open()
        h.settle()
        assertEquals(
            listOf("GET /api/v1/sdk-config", "POST /api/v1/app-installs", "POST /api/v1/events"),
            h.transport.paths,
        )
    }

    @Test
    fun `a process without a screen sends the events of an install that is registered, and nothing else`() {
        h.wiring = WorkingSlots.wiring
        h.storage.put(StateFile.SDK_STATE, """{"install_id":"install-1"}""")
        h.storage.put(StateFile.EVENT_QUEUE, stored)
        h.start()
        h.settle()
        assertEquals(listOf("POST /api/v1/events"), h.transport.paths)
        assertEquals("install-1", h.transport.sent.single().json["install_id"])
        Adto.trackEvent("push_received")
        h.advance(30_000)
        assertEquals("on its timer", List(2) { "POST /api/v1/events" }, h.transport.paths)
        assertFalse(h.onLine { it.collecting })
    }

    @Test
    fun `the first screen reads events again that could not be read before it`() {
        h.wiring = WorkingSlots.wiring
        h.storage.put(StateFile.SDK_STATE, """{"install_id":"install-1"}""")
        h.storage.put(StateFile.EVENT_QUEUE, stored)
        h.storage.failReads += StateFile.EVENT_QUEUE
        h.start()
        h.settle()
        assertEquals(emptyList<String>(), h.transport.paths)
        h.storage.failReads.clear()
        h.starts.open()
        h.settle()
        assertEquals(1, h.transport.sentTo("/api/v1/events").size)
    }

    @Test
    fun `an answer to events in the background starts no registration`() {
        for (answer in listOf("""{"action":"reregister"}""", "{}")) {
            val asked = mutableListOf<String>()
            h.wiring = Wiring(
                install = {
                    object : NoInstall() {
                        override suspend fun registeredBefore() = true
                        override fun retry(force: Boolean) {
                            asked += "retry"
                        }
                        override fun recover(lostInstallId: String) {
                            asked += "recover"
                        }
                        override suspend fun awaitBeforeEvents(generation: Int) {
                            asked += "wait"
                        }
                    }
                },
            )
            h.transport.answer("/api/v1/events", answer)
            h.storage.put(StateFile.EVENT_QUEUE, stored)
            h.relaunch()
            h.settle()
            assertEquals(listOf("POST /api/v1/events"), h.transport.paths)
            assertEquals(emptyList<String>(), asked)
        }
    }

    @Test
    fun `a no, or no choice yet, sends nothing in the background either`() {
        h.wiring = WorkingSlots.wiring
        for (state in listOf("""{"enabled":false,"install_id":"install-1"}""", """{"install_id":"install-1"}""", "")) {
            h.storage.put(StateFile.SDK_STATE, state)
            h.storage.put(StateFile.EVENT_QUEUE, stored)
            h.relaunch(Harness.config().enabled(false).build())
            h.advance(60_000)
            assertEquals(state, emptyList<String>(), h.transport.paths)
        }
    }

    @Test
    fun `a no while the SDK looks for an earlier install keeps the events back`() {
        val looks = kotlinx.coroutines.CompletableDeferred<Unit>()
        h.wiring = Wiring(
            install = {
                object : NoInstall() {
                    override suspend fun registeredBefore() = true.also { looks.await() }
                }
            },
        )
        h.storage.put(StateFile.EVENT_QUEUE, stored)
        h.start()
        Adto.setEnabled(false, null)
        Adto.setEnabled(true, null)
        h.settle()
        looks.complete(Unit)
        h.advance(60_000)
        assertEquals(emptyList<String>(), h.transport.paths)
    }

    @Test
    fun `a screen that comes while the SDK looks for an earlier install makes its events wait for the settings`() {
        val events = WorkingSlots.wiring.telemetry
        h.wiring = Wiring(
            install = {
                object : NoInstall() {
                    override suspend fun registeredBefore(): Boolean {
                        delay(100)
                        return true
                    }
                }
            },
            telemetry = events,
        )
        h.storage.put(StateFile.EVENT_QUEUE, stored)
        val settings = h.transport.hold("/api/v1/sdk-config")
        h.start()
        h.starts.open()
        h.advance(200)
        assertEquals(listOf("GET /api/v1/sdk-config"), h.transport.paths)
        settings.release()
        h.settle()
        assertEquals(listOf("GET /api/v1/sdk-config", "POST /api/v1/events"), h.transport.paths)
    }

    @Test
    fun `a yes before the first screen is saved, and its work waits for the screen`() {
        h.start(Harness.config().enabled(false).build())
        Adto.setEnabled(true, null)
        h.settle()
        assertEquals("""{"enabled":true}""", h.storage.text(StateFile.SDK_STATE))
        assertEquals(emptyList<String>(), calls())
        h.starts.open()
        assertEquals(whole, calls())
    }

    // --- the first screen ---

    @Test
    fun `the first screen starts the work once, and a return is told`() {
        h.start()
        h.starts.open()
        assertEquals(whole, calls())
        val second = h.starts.activityCreated()
        h.starts.started(second)
        h.starts.stopped(second)
        assertEquals("a second screen on top", emptyList<String>(), calls())
        h.starts.comeBack()
        assertEquals(listOf("install foreground"), calls())
    }

    @Test
    fun `the first screen counts once, however often it is told`() {
        h.start()
        h.starts.open()
        assertEquals(whole, calls())
        h.sdk.post { it.onScreenShown() }
        assertEquals(emptyList<String>(), calls())
    }

    @Test
    fun `a return is not told while collection is off`() {
        h.start()
        h.starts.open()
        assertEquals(whole, calls())
        h.now { Adto.setEnabled(false) }
        calls()
        h.starts.comeBack()
        assertEquals(emptyList<String>(), calls())
        h.now { Adto.setEnabled(true) }
        calls()
        h.starts.comeBack()
        assertEquals(listOf("install foreground"), calls())
    }

    @Test
    fun `an activity that is made again is no return`() {
        h.start()
        h.starts.open()
        calls()
        h.starts.stopped(remade = true)
        h.starts.started(h.starts.activityCreated(restored = true))
        assertEquals(emptyList<String>(), calls())
        h.starts.comeBack()
        assertEquals("the next one is", listOf("install foreground"), calls())
    }

    @Test
    fun `a start while the app is on the screen begins at once`() {
        h.device.onScreen = true
        h.start()
        assertEquals(whole, calls())
        val second = h.starts.activityCreated()
        h.starts.started(second)
        assertEquals("a second screen on top is no return", emptyList<String>(), calls())
        h.device.onScreen = false
        h.starts.stopped(second)
        h.starts.started(second)
        assertEquals(listOf("install foreground"), calls())
    }

    @Test
    fun `an activity that starts right after the SDK is the first screen, not one from before`() {
        // Android says so already while the application object is made.
        h.device.onScreen = true
        // Off, so that nothing waits for the settings.
        h.start(Harness.config().enabled(false).build())
        h.starts.started(h.starts.activityCreated(FakeAppStarts.link("https://demo.adto.app/x")))
        assertEquals("the link comes first", listOf("arrive LAUNCH https://demo.adto.app/x", "links ready"), calls())
        h.now { Adto.setEnabled(true) }
        calls()
        h.starts.comeBack()
        assertEquals("and no other activity is looked for", listOf("install foreground"), calls())
    }

    @Test
    fun `two activities from before a late start make no false return`() {
        h.device.onScreen = true
        h.start()
        calls()
        // One of the two goes, the other stays on the screen.
        h.sdk.appStarts!!.onActivityStopped(Robolectric.buildActivity(Activity::class.java).get())
        val third = h.starts.activityCreated()
        h.starts.started(third)
        h.starts.stopped(third)
        h.starts.started(third)
        assertEquals(emptyList<String>(), calls())
        h.device.onScreen = false
        h.starts.stopped(third)
        h.starts.started(third)
        assertEquals("the user left and came back", listOf("install foreground"), calls())
    }

    @Test
    fun `after a late start, the first return is a return`() {
        h.device.onScreen = true
        h.start()
        calls()
        val unknown = Robolectric.buildActivity(Activity::class.java).get()
        h.device.onScreen = false
        h.sdk.appStarts!!.onActivityStopped(unknown)
        h.starts.started(unknown)
        assertEquals(listOf("install foreground"), calls())
    }

    @Test
    fun `the first screen waits for the settings, but not longer than two and a half seconds`() {
        val settings = h.transport.hold("/api/v1/sdk-config")
        h.start()
        h.starts.open()
        h.settle()
        h.advance(2499)
        assertEquals(emptyList<String>(), calls())
        h.advance(1)
        assertEquals(whole, calls())
        settings.release()
        assertEquals("not twice", emptyList<String>(), calls())
    }

    // --- what the platform tells ---

    @Test
    fun `the SDK sees the app's own activities from the moment it starts`() {
        h.start()
        val activity = Robolectric.buildActivity(Activity::class.java, FakeAppStarts.link("https://demo.adto.app/x"))
        activity.create()
        assertEquals("not only when they show", listOf("arrive LAUNCH https://demo.adto.app/x"), calls())
        activity.start()
        assertEquals(whole, calls())
        assertEquals(listOf(activity.get()), h.device.startedActivities)
        activity.stop()
        activity.start()
        assertEquals(listOf("install foreground"), calls())
        activity.recreate()
        assertEquals("a rotation is no return and brings no link", emptyList<String>(), calls())
    }

    @Test
    fun `an application inside wrappers is found, and without one the app is told`() {
        /** Some apps and libraries wrap even the application. */
        class Wrapper(base: Context) : ContextWrapper(base) {
            override fun getApplicationContext() = this
        }
        Adto.initialize(Wrapper(Wrapper(RuntimeEnvironment.getApplication())), Harness.config().build())
        assertEquals(emptyList<String>(), h.now { Adto.diagnostics() }.startErrors)
        h.starts.open()
        assertEquals(whole, calls() - "diagnostics")

        h.end()
        Adto.initialize(Wrapper(ContextWrapper(null)), Harness.config().build())
        assertEquals(null, h.sdk.appStarts)
        assertEquals(1, h.now { Adto.diagnostics() }.startErrors.count { it.startsWith("AdTo cannot see the app's screens") })
    }

    @Test
    fun `a problem with an activity does not reach the app`() {
        h.wiring = Wiring(
            linkEntry = { _, _ ->
                object : NoLinkEntry() {
                    override fun activityCreated(activity: Activity, savedInstanceState: Bundle?) = error("customer-77")
                }
            },
        )
        h.start()
        h.starts.open()
        h.settle()
        assertEquals(listOf("The SDK could not follow a screen of the app: IllegalStateException"), h.log.warnings)
        assertTrue("and the start goes on", h.onLine { it.screenShown })
    }

    @Test
    fun `another process than the main one watches no screen and touches no file`() {
        h.device.mainProcess = false
        h.start()
        Robolectric.buildActivity(Activity::class.java, Intent()).setup()
        h.settle()
        assertEquals(null, h.sdk.appStarts)
        assertEquals(emptyList<String>(), calls())
        assertEquals(emptyList<String>(), h.storage.log)
    }

    // --- the first command ---

    @Test
    fun `the saved choice counts from the first call on`() {
        h.wiring = WorkingSlots.wiring
        h.storage.put(StateFile.SDK_STATE, """{"enabled":false}""")
        h.storage.put(StateFile.EVENT_QUEUE, stored)
        h.start()
        Adto.trackEvent("early")
        val enabled = h.call { Adto.isEnabled() }
        h.starts.open()
        h.settle()
        assertFalse(enabled.result)
        assertEquals(null, h.storage.text(StateFile.EVENT_QUEUE))
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals("before anything else", "read LOGOUT, read SDK_STATE", h.storage.log.take(2).joinToString())
    }

    @Test
    fun `a call that comes before the start's own first step finds the choice too`() {
        h.wiring = Wiring(
            install = ::SmallInstall,
            linkEntry = { line, _ ->
                // Another thread is that quick.
                line.post { slots.calls += "enabled ${it.enabled}, ${it.events.size} events" }
                NoLinkEntry()
            },
        )
        h.storage.put(StateFile.SDK_STATE, """{"enabled":false}""")
        h.storage.put(StateFile.EVENT_QUEUE, stored)
        h.start()
        assertEquals(listOf("enabled false, 0 events"), calls())
    }

    @Test
    fun `a disk that throws anything at all turns collection off, and every call still answers`() {
        h.disk = object : app.adto.internal.Storage {
            override fun read(file: StateFile) = throw StackOverflowError()
            override fun write(file: StateFile, bytes: ByteArray) = throw StackOverflowError()
            override fun delete(file: StateFile) = throw StackOverflowError()
        }
        h.start()
        h.starts.open()
        h.settle()
        assertFalse(h.now { Adto.isEnabled() })
        h.now { Adto.flush() }
        h.now { Adto.logout() }
        val yes = h.setEnabled(true)
        h.settle()
        assertEquals("Could not clear queued events", yes.error?.message)
        val no = h.setEnabled(false)
        h.settle()
        assertEquals("Could not save the collection opt-out", no.error?.message)
    }
}
