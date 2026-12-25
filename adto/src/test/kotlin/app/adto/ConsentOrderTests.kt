package app.adto

import app.adto.device.StateFile
import app.adto.internal.ApiRequest
import app.adto.internal.Json
import app.adto.internal.LinkSource
import app.adto.internal.asObject
import app.adto.testing.Harness
import app.adto.testing.WorkingSlots
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Two things that happen close together, in every order, and with every single
 * operation on the disk failing once. One step on the line cannot be
 * interrupted, so the order in which the steps are posted is all there is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConsentOrderTests {
    private val savedNo = """{"enabled":false,"customer_id":"old-customer","install_id":"kept"}"""
    private val savedYes = """{"enabled":true,"customer_id":"old-customer","install_id":"kept"}"""
    private val oldEvent = """{"type":"custom","event_name":"old_event","client_event_id":"old-1"}""" + "\n"

    /** One process on files that were left, in one position of the sweep. */
    private class Run {
        val h = Harness(WorkingSlots.wiring)
        val clicks = mutableListOf<String>()
        val sent get() = h.transport.sentTo("/api/v1/events").joinToString { it.text }
        val opened get() = h.transport.sentTo("/api/v1/app-opens").map { it.json["slug"] }
        val saved get() = Json.read(h.storage.text(StateFile.SDK_STATE)!!).asObject()!!

        fun launch(config: AdtoConfig = Harness.config().build()) {
            h.start(config)
            Adto.addLinkClickListener { clicks += it.slug }
            h.starts.open()
            h.settle()
        }

        fun lock() {
            h.storage.failReads += StateFile.SDK_STATE
        }

        fun unlock() {
            h.storage.failReads.clear()
        }

        fun link(slug: String) = h.sdk.post { it.links.arrive("https://demo.adto.app/$slug", LinkSource.SYSTEM, 0, null) }

        fun answer(enabled: Boolean) = h.setEnabled(enabled)

        /** What the answer failed with; null when it did not. */
        fun answered(enabled: Boolean): String? = answer(enabled).also { h.settle() }.error?.message

        fun enabled() = h.now { Adto.isEnabled() }

        fun send(event: String) {
            Adto.trackEvent(event)
            h.now { Adto.flush() }
        }
    }

    private fun leave(run: Run, state: String, loggedOut: Boolean = false) {
        run.h.storage.put(StateFile.SDK_STATE, state)
        run.h.storage.put(StateFile.EVENT_QUEUE, oldEvent)
        if (loggedOut) run.h.storage.put(StateFile.LOGOUT, "{}")
    }

    /**
     * [body] once for each operation on the disk that [act] leads to, with that one
     * failing, and once with none. [check] gets the name of the one that failed, and
     * whether [act] did the same again after it.
     */
    private fun eachFailing(scene: (Run) -> Unit, act: (Run) -> Unit, check: (Run, String?, Boolean) -> Unit) {
        var number = 0
        while (true) {
            val run = Run()
            scene(run)
            run.h.storage.log.clear()
            run.h.storage.failOperation = number.takeIf { it > 0 }
            act(run)
            run.h.settle()
            run.h.storage.failOperation = null
            val failed = run.h.storage.log.getOrNull(number - 1)
            try {
                check(run, failed, failed in run.h.storage.log.drop(number))
            } catch (e: Throwable) {
                throw AssertionError("operation $number ($failed) failed; ${run.h.storage.log}", e)
            }
            if (number > 0 && failed == null) break
            number++
        }
        assertTrue("something was tried", number > 2)
    }

    @Test
    fun `a yes around a return that finds a no`() {
        for (loggedOut in listOf(false, true)) for (yesFirst in listOf(true, false)) for (clearFails in listOf(false, true)) {
            val run = Run()
            leave(run, savedNo, loggedOut)
            run.lock()
            run.launch()
            run.unlock()
            if (clearFails) run.h.storage.failDeletes += StateFile.EVENT_QUEUE
            val early = if (yesFirst) run.answer(true) else null
            run.h.starts.comeBack()
            val yes = early ?: run.answer(true)
            run.h.settle()
            if (clearFails) {
                assertTrue(yes.error is AdtoError)
                assertTrue(run.answered(true) != null)
                assertFalse(run.enabled())
                run.send("while_off")
                assertEquals(emptyList<String>(), run.h.transport.paths)
                run.h.storage.failDeletes.clear()
                if (!yesFirst) {
                    assertEquals("a yes alone does not clear", "Could not clear activity saved before the opt-out", run.answered(true))
                    assertNull(run.answered(false))
                }
                assertNull(run.answered(true))
            } else {
                assertNull(yes.error)
            }
            assertTrue(run.enabled())
            run.send("new_event")
            assertTrue("new_event" in run.sent)
            for (old in listOf("old_event", "old-customer", "while_off")) assertFalse(old, old in run.sent)
        }
    }

    @Test
    fun `a no whose writes fail around a return that finds a yes`() {
        for (loggedOut in listOf(false, true)) for (noFirst in listOf(true, false)) {
            val run = Run()
            leave(run, savedYes, loggedOut)
            run.lock()
            run.launch()
            run.unlock()
            // The return itself needs no write that matters.
            run.h.storage.failWrites += StateFile.entries
            if (!noFirst) run.h.starts.comeBack()
            val no = run.answer(false)
            val yes = run.answer(true)
            if (noFirst) run.h.starts.comeBack()
            run.h.settle()
            assertEquals("Could not save the collection opt-out", no.error?.message)
            assertEquals("Could not save the collection opt-out", yes.error?.message)
            assertFalse(run.enabled())
            run.send("while_off")
            run.h.storage.failWrites.clear()
            assertEquals("the no has to be made good first", "Could not save the collection opt-out", run.answered(true))
            assertNull(run.answered(false))
            assertNull(run.answered(true))
            run.send("new_event")
            assertTrue("new_event" in run.sent)
            assertFalse("while_off" in run.sent)
            assertFalse("a no came before it could go", "old_event" in run.sent)
        }
    }

    @Test
    fun `a no, with each operation on the disk failing once`() = eachFailing(
        scene = { run ->
            run.launch(Harness.config().enabled(false).build())
            Adto.identify(AdtoUser.Builder("old-customer").build())
            Adto.trackEvent("old_event")
            run.link("early")
            run.h.settle()
        },
        act = { run ->
            run.answer(false)
            run.answer(true)
        },
        check = { run, failed, again ->
            if (failed == "delete EVENT_QUEUE") {
                assertFalse(run.enabled())
                assertEquals(false, run.saved["enabled"])
                assertNull(run.answered(false))
                assertNull(run.answered(true))
            }
            assertTrue(run.enabled())
            // The write of a yes is not tried again. Then the next start finds the no.
            assertEquals(failed != "write SDK_STATE" || again, run.saved["enabled"])
            run.send("new_event")
            assertTrue("new_event" in run.sent)
            for (old in listOf("old_event", "old-customer")) assertFalse(old, old in run.sent)
            assertEquals("a link from before the no", emptyList<Any?>(), run.opened)
        },
    )

    @Test
    fun `a start on a saved no, with each operation on the disk failing once`() = eachFailing(
        scene = { run -> leave(run, savedNo, loggedOut = true) },
        act = { run -> run.launch() },
        check = { run, _, _ ->
            assertFalse(run.enabled())
            run.send("while_off")
            run.h.advance(60_000)
            assertEquals(emptyList<String>(), run.h.transport.paths)
            // The next start has all it needs to finish.
            run.h.relaunch()
            run.h.starts.open()
            run.h.settle()
            assertFalse(run.enabled())
            assertNull(run.h.storage.text(StateFile.EVENT_QUEUE))
            assertEquals(mapOf("enabled" to false, "install_id" to "kept"), run.saved)
        },
    )

    @Test
    fun `a yes over a damaged file, with each operation on the disk failing once`() = eachFailing(
        scene = { run ->
            leave(run, "")
            run.launch()
        },
        act = { run ->
            run.link("early")
            run.answer(true)
            run.link("late")
        },
        check = { run, failed, _ ->
            if (failed == "delete EVENT_QUEUE") {
                assertFalse(run.enabled())
                assertEquals(emptyList<String>(), run.h.transport.paths)
                assertNull(run.answered(true))
            } else {
                assertEquals("only what came after it", listOf("late"), run.opened)
            }
            assertTrue(run.enabled())
            assertEquals(listOf("early", "late"), run.clicks)
            run.send("new_event")
            assertTrue("new_event" in run.sent)
            assertFalse("old_event" in run.sent)
        },
    )

    @Test
    fun `a return that finds a yes, with each operation on the disk failing once`() = eachFailing(
        scene = { run ->
            leave(run, savedYes, loggedOut = true)
            run.lock()
            run.launch()
            run.link("early")
            run.h.settle()
            run.unlock()
        },
        act = { run ->
            run.h.starts.comeBack()
            run.link("late")
        },
        check = { run, failed, _ ->
            if (failed == "read SDK_STATE") {
                assertFalse(run.enabled())
                run.h.starts.comeBack()
                run.h.settle()
            } else {
                assertEquals(listOf("late"), run.opened)
            }
            assertTrue(run.enabled())
            assertFalse("early" in run.opened)
            assertEquals(listOf("early", "late"), run.clicks)
            run.send("new_event")
            val events = failed != "read EVENT_QUEUE"
            assertEquals("without the file there are none in this process", events, "new_event" in run.sent)
            assertEquals(events, "old_event" in run.sent)
            assertFalse("the customer had logged out", "old-customer" in run.sent)
        },
    )

    @Test
    fun `any three answers in a row end as the last one says, whichever write fails`() {
        val both = listOf(true, false)
        for (first in both) for (second in both) for (third in both) {
            val answers = listOf(first, second, third)
            eachFailing(
                scene = { run ->
                    run.launch(Harness.config().enabled(false).build())
                    Adto.trackEvent("before")
                    run.link("early")
                    run.h.settle()
                },
                act = { run ->
                    answers.forEach { run.answer(it) }
                    Adto.trackEvent("after")
                },
                check = { run, failed, again ->
                    // The last no did not go through, so no yes after it counts.
                    val unfinished = failed == "delete EVENT_QUEUE" && !again
                    val isOn = answers.last() && !unfinished
                    assertEquals("$answers", isOn, run.enabled())
                    if (isOn) assertTrue("$answers", "after" in run.sent || "after" in run.h.storage.text(StateFile.EVENT_QUEUE)!!)
                    if (false in answers) {
                        // An answer before the first no may have sent them.
                        if (!first) assertFalse("$answers", "\"before\"" in run.sent)
                        if (!first) assertFalse("$answers", "early" in run.opened)
                    } else {
                        assertTrue("$answers", "\"before\"" in run.sent)
                        assertEquals(listOf("early"), run.opened)
                    }
                    if (!isOn) {
                        val before = run.h.transport.paths.size
                        run.send("while_off")
                        run.h.advance(60_000)
                        assertEquals("$answers", before, run.h.transport.paths.size)
                    }
                },
            )
        }
    }

    // --- a request between its last check and the network ---

    /** The kinds of request that go out for the SDK itself, and what makes one. */
    private val requests: Map<String, (Run) -> Unit> = mapOf(
        "/api/v1/sdk-config" to { run -> run.launch() },
        "/api/v1/app-installs" to { run -> run.launch() },
        "/api/v1/events" to { run ->
            run.h.storage.put(StateFile.SDK_STATE, """{"install_id":"kept"}""")
            run.h.storage.put(StateFile.EVENT_QUEUE, oldEvent)
            run.launch()
        },
        // Any request that a job sends for work of its generation.
        "/api/v1/any" to { run ->
            run.h.start()
            run.h.sdk.post { core ->
                val generation = core.generation
                core.jobs.launch { core.api.report(ApiRequest("POST", "/api/v1/any", "Failed", body = { emptyMap() }), generation) }
            }
            run.h.settle()
        },
    )

    @Test
    fun `a no right before a request leaves stops it`() {
        for ((path, make) in requests) {
            val run = Run()
            val gate = run.h.transport.holdBeforeSend(path)
            make(run)
            assertEquals(path, 1, gate.waiting)
            assertNull(run.answered(false))
            gate.release()
            run.h.advance(60_000)
            assertEquals(path, 0, run.h.transport.sentTo(path).size)
            assertEquals(path, 1, run.h.transport.refused)
        }
    }

    @Test
    fun `a no right after a request left lets it end, and nothing follows it`() {
        for ((path, make) in requests) {
            val run = Run()
            val answer = run.h.transport.hold(path)
            make(run)
            assertEquals(path, 1, answer.waiting)
            val before = run.h.transport.paths
            assertNull(run.answered(false))
            answer.release()
            run.h.advance(60_000)
            assertEquals(path, before, run.h.transport.paths)
        }
    }

    @Test
    fun `a batch on its way that is not over when the user says no removes nothing and is not sent again`() {
        val run = Run()
        val answer = run.h.transport.hold("/api/v1/events")
        requests.getValue("/api/v1/events")(run)
        run.answer(false)
        run.answer(true)
        Adto.trackEvent("new_event")
        run.h.settle()
        run.h.transport.answer("/api/v1/events", 503, "{}")
        answer.release()
        run.h.settle()
        assertEquals("the old one failed, and is gone", 1, run.sent.split("old_event").size - 1)
        assertTrue("new_event" in run.h.storage.text(StateFile.EVENT_QUEUE)!!)
    }
}
