package app.adto

import app.adto.device.StateFile
import app.adto.internal.FileStorage
import app.adto.internal.IsoTime
import app.adto.internal.Json
import app.adto.internal.LinkSource
import app.adto.internal.asObject
import app.adto.testing.FakeClock
import app.adto.testing.Harness
import app.adto.testing.WorkingSlots
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The saved choice about collection, when the disk or its files do not do what they should. The same cases as in flutter_adto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConsentStorageTests {
    @get:Rule
    val temporary = TemporaryFolder()

    private val h = Harness(WorkingSlots.wiring)
    private val config = Harness.config().build()
    private val waiting = Harness.config().enabled(false).build()

    private val state get() = h.storage.text(StateFile.SDK_STATE)
    private val saved: Map<String, Any?> get() = Json.read(state!!).asObject()!!
    private val queue get() = h.storage.text(StateFile.EVENT_QUEUE).orEmpty()
    private val marker get() = h.storage.text(StateFile.LOGOUT)

    /** The bodies of all event batches. */
    private val sentEvents get() = h.transport.sentTo("/api/v1/events").joinToString { it.text }
    private val opens get() = h.transport.sentTo("/api/v1/app-opens")
    private val customerId get() = h.onLine { it.state.customerId }
    private val unreadable get() = h.onLine { it.state.unreadable }

    /** The app starts and shows its first screen. */
    private fun launch(config: AdtoConfig = this.config) {
        h.relaunch(config)
        h.starts.open()
        h.settle()
    }

    /** What `setEnabled` failed with; null when it did not. */
    private fun answer(enabled: Boolean): String? {
        val call = h.setEnabled(enabled)
        h.settle()
        return call.error?.let {
            assertEquals(AdtoError.Type.CONFIGURATION, it.type)
            it.message
        }
    }

    private fun enabled() = h.now { Adto.isEnabled() }

    private fun send(event: String) {
        Adto.trackEvent(event)
        h.now { Adto.flush() }
    }

    private fun link(slug: String) {
        h.sdk.post { it.links.arrive("https://demo.adto.app/$slug", LinkSource.SYSTEM, 0, null) }
        h.settle()
    }

    private fun assertSilent() {
        assertFalse(enabled())
        send("denied")
        h.advance(60_000)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertFalse("denied" in queue)
    }

    private fun assertRestartDenied() {
        launch()
        assertSilent()
        assertEquals("", queue)
        assertNull(customerId)
        assertNull(answer(true))
        assertEquals("", sentEvents)
    }

    // --- a no that the disk does not take ---

    @Test
    fun `a no that cannot be saved is tried twice, reported, and stops everything`() {
        launch()
        h.transport.fail("/api/v1/events")
        send("before")
        assertTrue("before" in queue)
        h.transport.sent.clear()
        h.storage.failWrites += StateFile.SDK_STATE
        h.storage.log.clear()

        assertEquals("Could not save the collection opt-out", answer(false))
        assertEquals(2, h.storage.log.count { it == "write SDK_STATE" })
        assertEquals("the queue is cleared all the same", "", queue)
        assertEquals("Could not save the collection opt-out", answer(true))
        assertSilent()

        h.storage.failWrites.clear()
        assertEquals("a yes alone does not finish it", "Could not save the collection opt-out", answer(true))
        assertNull(answer(false))
        assertNull(answer(true))
        assertTrue(enabled())
    }

    @Test
    fun `a no that could not be saved is saved when the user comes back`() {
        leave(savedCustomer)
        launch()
        h.storage.failWrites += StateFile.SDK_STATE
        assertEquals("Could not save the collection opt-out", answer(false))
        comeBack()
        assertTrue("the disk still does not take it", "old-customer" in state!!)
        assertEquals("Could not save the collection opt-out", answer(true))

        h.storage.failWrites.clear()
        h.transport.sent.clear()
        comeBack()
        assertEquals("""{"enabled":false,"install_id":"kept"}""", state)
        assertNull(marker)
        assertSilent()
        h.storage.log.clear()
        comeBack()
        assertEquals("once is enough", emptyList<String>(), h.storage.log)
        assertRestartDenied()
    }

    @Test
    fun `a no that is saved when the user comes back lets a later yes through, once the events are gone`() {
        leave(savedCustomer)
        h.transport.fail("/api/v1/events")
        launch()
        h.storage.failWrites += StateFile.SDK_STATE
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        assertEquals("Could not save the collection opt-out", answer(false))
        h.storage.failWrites.clear()
        comeBack()
        assertEquals("Opt-out saved but could not clear queued events", answer(true))
        assertFalse(enabled())

        h.storage.failWrites += StateFile.SDK_STATE
        assertEquals("Could not save the collection opt-out", answer(false))
        h.storage.failWrites.clear()
        h.storage.failDeletes.clear()
        comeBack()
        assertFalse(enabled())
        h.transport.answer("/api/v1/events", "{}")
        h.transport.sent.clear()
        assertNull(answer(true))
        send("new_event")
        assertTrue("new_event" in sentEvents)
        assertFalse("old" in sentEvents)
    }

    @Test
    fun `after a no that could not be saved, the next start does not go on with the old customer`() {
        launch()
        Adto.identify(AdtoUser.Builder("old-customer").build())
        h.transport.fail("/api/v1/events")
        send("before")
        h.storage.failWrites += StateFile.SDK_STATE
        assertEquals("Could not save the collection opt-out", answer(false))
        assertTrue("old-customer" in state!!)

        h.storage.failWrites.clear()
        h.transport.answer("/api/v1/events", "{}")
        launch()
        assertTrue("the disk has the yes from before", enabled())
        assertNull(customerId)
        assertFalse("old-customer" in state!!)
        assertNull(marker)
        send("after")
        assertTrue("after" in sentEvents)
        assertFalse("before" in sentEvents)
        assertFalse("old-customer" in sentEvents)
    }

    @Test
    fun `a write that fails once is made good before the yes that follows`() {
        launch(waiting)
        Adto.trackEvent("before")
        h.settle()
        h.storage.log.clear()
        h.storage.failOperation = 1
        val no = h.setEnabled(false)
        val yes = h.setEnabled(true)
        h.settle()
        assertNull(no.error)
        assertNull(yes.error)
        assertEquals("the no was saved before the queue was cleared", listOf("write SDK_STATE", "write SDK_STATE", "delete EVENT_QUEUE"), h.storage.log.take(3))
        assertTrue(enabled())
        h.now { Adto.flush() }
        assertEquals("", sentEvents)
    }

    @Test
    fun `a process that ends when the queue is cleared leaves a no`() {
        launch(waiting)
        Adto.identify(AdtoUser.Builder("before").build())
        h.settle()
        h.storage.cutAt = "delete EVENT_QUEUE"
        answer(false)
        assertEquals(false, saved["enabled"])
        assertTrue("before" in queue)
        assertRestartDenied()
    }

    @Test
    fun `a queue that cannot be cleared is reported, and the next start clears it`() {
        launch(waiting)
        Adto.trackEvent("before")
        h.settle()
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        assertEquals("Opt-out saved but could not clear queued events", answer(false))
        assertEquals(false, saved["enabled"])
        assertEquals("Opt-out saved but could not clear queued events", answer(true))
        assertSilent()
        assertTrue("before" in queue)

        launch()
        assertEquals(listOf("Could not clear activity saved before the opt-out"), h.now { Adto.diagnostics() }.startErrors)
        assertEquals("the first screen tried again", "Opt-out saved but could not clear queued events", answer(true))
        assertSilent()
        h.storage.failDeletes.clear()
        h.storage.leftovers[StateFile.EVENT_QUEUE] = "{\"partial\":".toByteArray()
        assertRestartDenied()
        assertNull(h.storage.leftovers[StateFile.EVENT_QUEUE])
    }

    @Test
    fun `events that could not be deleted are deleted when the user comes back, and then a yes counts`() {
        for (fromEarlierLaunch in listOf(true, false)) {
            h.transport.fail("/api/v1/events")
            h.storage.failDeletes += StateFile.EVENT_QUEUE
            leave(if (fromEarlierLaunch) savedNo else savedCustomer)
            launch()
            if (!fromEarlierLaunch) assertEquals("Opt-out saved but could not clear queued events", answer(false))
            comeBack()
            assertEquals("it still cannot", "Opt-out saved but could not clear queued events", answer(true))
            assertTrue("old_event" in queue)

            h.storage.failDeletes.clear()
            h.transport.sent.clear()
            comeBack()
            assertEquals("", queue)
            assertEquals(savedNo, state)
            assertSilent()
            h.transport.answer("/api/v1/events", "{}")
            assertNull(answer(true))
            send("new_event")
            assertTrue("new_event" in sentEvents)
            assertFalse("old" in sentEvents)
        }
    }

    // --- a saved choice that cannot be read ---

    private val savedNo = """{"enabled":false,"install_id":"kept"}"""
    private val savedCustomer =
        """{"enabled":true,"customer_id":"old-customer","last_identify":"old-key","install_id":"kept"}"""
    private val leftover =
        """{"type":"custom","event_name":"old_event","client_event_id":"old-1","client_timestamp":"${iso()}"}""" + "\n"

    private fun iso() = IsoTime.write(FakeClock.START_MS)

    /** What an earlier process left: its choice and one event. */
    private fun leave(state: String) = leave(state.toByteArray())

    private fun leave(state: ByteArray) {
        h.storage.files[StateFile.SDK_STATE] = state
        h.storage.put(StateFile.EVENT_QUEUE, leftover)
    }

    private fun lock() {
        h.storage.failReads += StateFile.SDK_STATE
    }

    private fun unlock() {
        h.storage.failReads.clear()
    }

    private fun comeBack() {
        h.starts.comeBack()
        h.settle()
    }

    /** A process that sends nothing and leaves the disk as it was. */
    private fun assertClosedSession(before: ByteArray) {
        val clicks = mutableListOf<String>()
        h.relaunch(config)
        Adto.addLinkClickListener { clicks += it.slug }
        h.sdk.post { it.links.arrive("https://demo.adto.app/spring", LinkSource.LAUNCH, 0, null) }
        h.starts.open()
        h.settle()
        assertEquals(1, h.log.warnings.count { it.startsWith("Warning:") })
        assertFalse(enabled())
        Adto.identify(AdtoUser.Builder("during").build())
        Adto.trackEvent("during")
        Adto.trackScreenView("during")
        Adto.trackConversion(AdtoConversion.Builder(1.0).build())
        assertEquals("summer", h.now { Adto.handleUrl("https://demo.adto.app/summer") }?.slug)
        h.now { Adto.logout() }
        h.now { Adto.flush() }
        // Nor does another part of the SDK write over the file.
        h.onLine {
            it.state.setInstallId("other")
            it.state.setPingDay("2026-12-20")
        }
        h.advance(60_000)

        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals(listOf("spring"), clicks)
        assertEquals(leftover, queue)
        assertTrue(before.contentEquals(h.storage.files[StateFile.SDK_STATE]))
    }

    @Test
    fun `a file that cannot be read sends nothing and stays as it was`() {
        leave(savedNo)
        lock()
        assertClosedSession(savedNo.toByteArray())
    }

    @Test
    fun `a damaged file sends nothing and stays as it was`() {
        val damaged = listOf("", """{"enabled":fal""", "[false]", """{"enabled":"false","customer_id":"old"}""", """{"enabled":null}""")
        for (text in damaged) {
            h.log.warnings.clear()
            h.storage.files.clear()
            leave(text)
            assertClosedSession(text.toByteArray())
        }
    }

    @Test
    fun `the next start reads again and keeps to the no`() {
        leave(savedNo)
        lock()
        assertClosedSession(savedNo.toByteArray())
        unlock()
        launch()
        assertSilent()
        assertEquals(false, saved["enabled"])
        assertEquals("", queue)
    }

    @Test
    fun `a yes over a choice that cannot be read sends what comes after it, and nothing from before`() {
        leave(savedNo)
        lock()
        h.relaunch(config)
        h.sdk.post { it.links.arrive("https://demo.adto.app/spring", LinkSource.LAUNCH, 0, null) }
        h.starts.open()
        Adto.trackEvent("during")
        h.now { Adto.handleUrl("https://demo.adto.app/summer") }
        assertEquals(emptyList<String>(), h.transport.paths)

        assertNull(answer(true))
        assertTrue(enabled())
        send("new_event")
        assertTrue("new_event" in sentEvents)
        assertFalse("old_event" in sentEvents)
        assertFalse("during" in sentEvents)
        assertEquals("links from before the answer are not reported", 0, opens.size)
        assertEquals(true, saved["enabled"])
    }

    @Test
    fun `a no over a damaged file is saved and clears the queue`() {
        leave("{")
        launch()
        assertNull(answer(false))
        assertEquals(false, saved["enabled"])
        assertEquals("", queue)
        assertSilent()
    }

    @Test
    fun `a yes stays off while the old queue cannot be deleted`() {
        leave("{")
        launch()
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        assertEquals("Could not clear queued events", answer(true))
        assertTrue(unreadable)
        assertSilent()
        assertEquals("{", state)
        h.storage.failDeletes.clear()
        assertNull(answer(true))
        assertTrue(enabled())
        h.now { Adto.flush() }
        assertEquals("", sentEvents)
    }

    @Test
    fun `a first start, with nothing saved, collects`() {
        launch()
        send("first")
        assertTrue(enabled())
        assertEquals(1, h.transport.sentTo("/api/v1/app-installs").size)
        assertTrue("first" in sentEvents)
        assertEquals(emptyList<String>(), h.log.warnings)
    }

    @Test
    fun `a file that was cut short after its no is a no`() {
        val cutInALetter = """{"enabled":false,"customer_id":"René""".toByteArray().dropLast(1).toByteArray()
        for (bytes in listOf("""{"enabled":false,"customer_id":"old","install_""".toByteArray(), cutInALetter)) {
            leave(bytes)
            launch()
            assertEquals(emptyList<String>(), h.log.warnings)
            assertSilent()
            assertEquals("", queue)
            assertEquals("without the customer that the damaged file still had", mapOf("enabled" to false), saved)
            assertNull(answer(true))
            h.now { Adto.flush() }
            assertEquals("", sentEvents)
        }
    }

    @Test
    fun `a file that was cut short after its yes is a yes`() {
        leave("""{ "enabled" : true,"customer_id":"old","install_""")
        launch(waiting)
        assertTrue(enabled())
        h.now { Adto.flush() }
        assertTrue("old_event" in sentEvents)
    }

    @Test
    fun `an empty file stays off, and says so at every start`() {
        leave("")
        repeat(2) {
            h.log.warnings.clear()
            launch()
            assertEquals(
                listOf("Warning: the saved AdTo collection choice is corrupt. Collection is off until setEnabled is called."),
                h.log.warnings,
            )
            assertSilent()
            assertEquals("", state)
            assertEquals(leftover, queue)
        }
    }

    @Test
    fun `a file that cannot be read is warned about without debug logging`() {
        leave(savedNo)
        lock()
        launch()
        assertEquals(
            listOf(
                "Warning: the saved AdTo collection choice could not be read. " +
                    "Collection is off until it can be read or setEnabled is called.",
            ),
            h.log.warnings,
        )
    }

    // --- a logout while it cannot be read ---

    @Test
    fun `a logout while the file cannot be read counts at the next start that can`() {
        h.storage.put(StateFile.SDK_STATE, savedCustomer)
        lock()
        launch()
        h.now { Adto.logout() }
        Adto.identify(AdtoUser.Builder("ignored").build())
        h.settle()
        assertEquals(savedCustomer, state)
        assertEquals("{}", marker)

        unlock()
        launch()
        assertNull(customerId)
        assertNull(h.onLine { it.state.lastIdentify })
        assertEquals(mapOf("enabled" to true, "install_id" to "kept"), saved)
        assertNull(marker)
        send("after")
        assertTrue("after" in sentEvents)
        assertFalse("old-customer" in sentEvents)
    }

    @Test
    fun `a logout that the disk does not take still counts at the next start`() {
        leave(savedCustomer)
        launch()
        h.storage.failWrites += StateFile.SDK_STATE
        h.now { Adto.logout() }
        assertNull(customerId)
        assertTrue("old-customer" in state!!)
        h.storage.failWrites.clear()
        launch()
        assertTrue(enabled())
        assertNull(customerId)
        assertFalse("old-customer" in state!!)
        assertNull(marker)
    }

    @Test
    fun `a customer who signs in after a new answer is kept`() {
        h.storage.put(StateFile.SDK_STATE, savedCustomer)
        lock()
        launch()
        h.now { Adto.logout() }
        assertNull(answer(true))
        Adto.identify(AdtoUser.Builder("new-customer").build())
        h.settle()
        assertNull(marker)
        unlock()
        launch()
        assertEquals("new-customer", customerId)
    }

    @Test
    fun `a note about a logout counts also when it cannot be read itself`() {
        for (readable in listOf(true, false)) {
            h.storage.files.clear()
            h.storage.put(StateFile.SDK_STATE, savedCustomer)
            h.storage.put(StateFile.LOGOUT, "{}")
            if (!readable) h.storage.failReads += StateFile.LOGOUT
            launch()
            send("after")
            assertTrue("after" in sentEvents)
            assertFalse("old-customer" in sentEvents)
            assertFalse("old-customer" in state!!)
            unlock()
        }
    }

    // --- coming back to the app reads it again ---

    /** A start that could not read the choice, with the app on the screen. */
    private fun lockedStart(state: String) {
        leave(state)
        lock()
        launch()
        assertEquals(emptyList<String>(), h.transport.paths)
    }

    @Test
    fun `coming back finds a no and clears what is left`() {
        lockedStart(savedNo)
        comeBack()
        assertEquals("still locked", leftover, queue)
        unlock()
        comeBack()
        assertEquals("", queue)
        assertSilent()
        assertFalse(unreadable)
    }

    @Test
    fun `coming back finds a yes and starts to collect`() {
        lockedStart(savedCustomer.replace(""","install_id":"kept"""", ""))
        unlock()
        comeBack()
        assertTrue(enabled())
        assertEquals("old-customer", customerId)
        send("new_event")
        assertEquals(1, h.transport.sentTo("/api/v1/app-installs").size)
        assertTrue("old_event" in sentEvents)
        assertTrue("new_event" in sentEvents)
    }

    @Test
    fun `a logout in the moment of coming back wins over the saved customer`() {
        for (logoutFirst in listOf(true, false)) {
            lockedStart(savedCustomer)
            unlock()
            if (logoutFirst) Adto.logout(null)
            h.starts.comeBack()
            if (!logoutFirst) Adto.logout(null)
            h.settle()
            assertFalse(unreadable)
            assertNull(customerId)
            assertFalse("old-customer" in state!!)
            assertNull(marker)
        }
    }

    @Test
    fun `the first screen reads a choice that could not be read before it`() {
        // The system can start the app before the user has unlocked the phone.
        for (choice in listOf(savedCustomer, savedNo)) {
            leave(choice)
            lock()
            val clicks = mutableListOf<String>()
            h.relaunch(config)
            Adto.addLinkClickListener { clicks += it.slug }
            link("spring")
            assertFalse(enabled())
            unlock()
            h.starts.open()
            h.settle()
            assertEquals("the link goes to the app all the same", listOf("spring"), clicks)
            assertEquals("and is not reported", 0, opens.size)
            if (choice == savedNo) {
                assertEquals("", queue)
                assertSilent()
            } else {
                assertTrue(enabled())
                assertTrue("old_event" in sentEvents)
            }
        }
    }

    @Test
    fun `each return reads once, until one can`() {
        lockedStart(savedCustomer)
        h.storage.log.clear()
        repeat(3) { comeBack() }
        assertEquals(3, h.storage.log.count { it == "read SDK_STATE" })
        assertFalse(enabled())
        unlock()
        comeBack()
        assertTrue(enabled())
        h.storage.log.clear()
        comeBack()
        assertEquals("it is known", 0, h.storage.log.count { it == "read SDK_STATE" })
    }

    @Test
    fun `after a yes whose clearing failed, a return does not bring back what is saved`() {
        for (choice in listOf(savedCustomer, savedNo)) for (returnFirst in listOf(true, false)) {
            lockedStart(choice)
            h.storage.failDeletes += StateFile.EVENT_QUEUE
            // Still locked for the first return, so that it cannot answer.
            if (returnFirst) comeBack()
            assertEquals("Could not clear queued events", answer(true))
            unlock()
            comeBack()
            assertFalse(enabled())
            assertTrue(unreadable)
            h.now { Adto.flush() }
            assertEquals(choice, state)
            assertEquals(leftover, queue)
            assertEquals(emptyList<String>(), h.transport.paths)

            h.storage.failDeletes.clear()
            assertNull(answer(true))
            h.now { Adto.flush() }
            assertTrue(enabled())
            assertFalse("old_event" in sentEvents)
        }
    }

    @Test
    fun `a yes whose clearing failed counts at the return that can clear`() {
        for (choice in listOf(savedCustomer, savedNo)) {
            lockedStart(choice)
            h.storage.failDeletes += StateFile.EVENT_QUEUE
            assertEquals("Could not clear queued events", answer(true))
            comeBack()
            assertFalse(enabled())

            unlock()
            h.storage.failDeletes.clear()
            comeBack()
            assertTrue(enabled())
            assertEquals(true, saved["enabled"])
            send("new_event")
            assertTrue("new_event" in sentEvents)
            assertFalse("old_event" in sentEvents)
        }
    }

    @Test
    fun `a yes that failed before the first screen counts there`() {
        leave(savedNo)
        lock()
        h.relaunch(config)
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        assertEquals("Could not clear queued events", answer(true))
        unlock()
        h.storage.failDeletes.clear()
        h.starts.open()
        h.settle()
        assertTrue(enabled())
        assertEquals("one start of the work", 1, h.transport.sentTo("/api/v1/app-installs").size)
        send("new_event")
        assertFalse("old_event" in sentEvents)
    }

    @Test
    fun `a no after a yes that failed is not undone by a return`() {
        lockedStart(savedCustomer)
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        assertEquals("Could not clear queued events", answer(true))
        unlock()
        h.storage.failDeletes.clear()
        assertNull(answer(false))
        comeBack()
        assertFalse(enabled())
        assertEquals(false, saved["enabled"])
        assertSilent()
    }

    @Test
    fun `a yes deletes what was stored, unless a return found a yes first`() {
        for (returnFirst in listOf(true, false)) {
            lockedStart(savedCustomer)
            unlock()
            if (returnFirst) h.starts.comeBack()
            Adto.setEnabled(true, null)
            if (!returnFirst) h.starts.comeBack()
            send("new_event")
            assertTrue(enabled())
            assertTrue("new_event" in sentEvents)
            assertEquals(returnFirst, "old_event" in sentEvents)
        }
    }

    @Test
    fun `a second yes does not clear again`() {
        leave("{")
        launch()
        h.storage.log.clear()
        val answers = List(2) { h.setEnabled(true) }
        h.settle()
        assertEquals(listOf(null, null), answers.map { it.error })
        assertEquals(1, h.storage.log.count { it == "delete EVENT_QUEUE" })
        assertTrue(enabled())
    }

    @Test
    fun `links from while the choice was unknown are not reported once a yes is read`() {
        leave(savedCustomer)
        lock()
        val clicks = mutableListOf<String>()
        h.start(config)
        Adto.addLinkClickListener { clicks += it.slug }
        h.starts.open()
        h.settle()
        link("spring")
        unlock()
        comeBack()
        assertTrue(enabled())
        assertEquals(listOf("spring"), clicks)
        assertEquals(0, opens.size)
        link("autumn")
        assertEquals("one from now on is", listOf("autumn"), opens.map { it.json["slug"] })
    }

    @Test
    fun `a link that comes right before a yes over a damaged file is not reported`() {
        leave("")
        launch()
        h.sdk.post { it.links.arrive("https://demo.adto.app/summer", LinkSource.SYSTEM, 0, null) }
        assertNull(answer(true))
        assertTrue(enabled())
        assertEquals(0, opens.size)
        link("autumn")
        assertEquals(1, opens.size)
    }

    @Test
    fun `the last of several answers counts, whatever a return reads`() {
        for (first in listOf(true, false)) {
            lockedStart(savedCustomer)
            unlock()
            h.starts.comeBack()
            val answers = listOf(first, false, true).map { h.setEnabled(it) }
            h.settle()
            assertEquals(listOf(null, null, null), answers.map { it.error })
            assertTrue(enabled())
            assertEquals(true, saved["enabled"])
        }
    }

    @Test
    fun `a no in the moment of coming back wins over a saved yes`() {
        for (noFirst in listOf(true, false)) {
            lockedStart(savedCustomer)
            unlock()
            if (noFirst) Adto.setEnabled(false, null)
            h.starts.comeBack()
            if (!noFirst) Adto.setEnabled(false, null)
            h.settle()
            assertSilent()
            assertEquals(false, saved["enabled"])
        }
    }

    @Test
    fun `a return that finds a no and cannot clear blocks a yes`() {
        lockedStart(savedNo)
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        unlock()
        comeBack()
        assertEquals("Could not clear activity saved before the opt-out", answer(true))
        assertSilent()
        h.storage.failDeletes.clear()
        assertNull(answer(false))
        assertEquals("", queue)
        assertNull(answer(true))
    }

    // --- strange files ---

    @Test
    fun `only the no at the top of a strange file is taken`() {
        val files = listOf(
            "\uFEFF{\"nested\":{\"enabled\":true},\"enabled\":false}",
            "\uFEFF{\"enabled\":false}",
            "\uFEFF\uFEFF{\"enabled\":false}",
            "\n\uFEFF{\"nested\":{\"enabled\":true},\"enabled\":false}",
            " \r\n\t{\"enabled\":false}",
            """{"nested":{"enabled":true},"enabled":false}x""",
            """{"was":"a } \" \"enabled\":true","enabled":false,"cus""",
            """{"customer_id":"old","enabled":false,"las""",
            """{"enabled":false}{"enabled":true}""",
            "{\"enabled\":false}\u0000\u0000",
        )
        for (file in files) {
            leave(file)
            launch()
            assertEquals(file, emptyList<String>(), h.log.warnings)
            assertSilent()
            assertEquals(file, "", queue)
        }
    }

    @Test
    fun `no choice is taken from a file that has none at the top`() {
        val texts = listOf(
            "\uFEFF[{\"enabled\":true}]",
            "\uFEFF\"enabled\":true",
            """[{"enabled":true}]x""",
            """{"nested":{"enabled":true},"cus""",
            """{"nested":[{"enabled":true""",
            """{"was":"a } b","of":{"enabled":true}""",
            """{"enabled":1,"was":{"enabled":true}}x""",
            """{"was":"\"enabled\":true""",
            """{"x":1}{"enabled":true}""",
            """"{\"enabled\":true""",
        ).map { it.toByteArray() }
        val utf16 = listOf(Charsets.UTF_16LE, Charsets.UTF_16BE).map { "\uFEFF{\"enabled\":true}".toByteArray(it) }
        val badByte = """[{"enabled":true,"customer_id":"""".toByteArray() + 0xff.toByte() + """"}]""".toByteArray()
        // Deep enough to end a reader that calls itself for each level.
        val deep = ("[".repeat(200_000)).toByteArray()
        for (file in texts + utf16 + listOf(badByte, deep)) {
            val name = file.toString(Charsets.UTF_8).take(60)
            h.log.warnings.clear()
            leave(file)
            launch()
            assertTrue(name, "corrupt" in h.log.warnings.single())
            assertSilent()
            assertTrue(name, file.contentEquals(h.storage.files[StateFile.SDK_STATE]))
            assertEquals(name, leftover, queue)
        }
    }

    @Test
    fun `a yes behind a byte-order mark is a yes`() {
        leave("\uFEFF{\"enabled\":true,\"customer_id\":\"old\"}")
        launch()
        assertEquals(emptyList<String>(), h.log.warnings)
        assertTrue(enabled())
        assertEquals("old", customerId)
    }

    // --- the folder ---

    /** Null: Android does not say where it is. */
    private var folder: File? = null

    private fun real(file: StateFile) = File(temporary.root, file.fileName)

    private fun realFolder(state: String) {
        real(StateFile.SDK_STATE).writeText(state)
        real(StateFile.EVENT_QUEUE).writeText(leftover)
        h.disk = FileStorage { folder }
    }

    @Test
    fun `a folder that is not known does not read as nothing saved`() {
        realFolder("""{"enabled":false,"customer_id":"old"}""")
        launch()
        assertTrue(unreadable)
        assertSilent()
        assertEquals(leftover, real(StateFile.EVENT_QUEUE).readText())
        folder = temporary.root
        comeBack()
        assertFalse(unreadable)
        assertSilent()
        assertEquals("""{"enabled":false}""", real(StateFile.SDK_STATE).readText())
        assertFalse(real(StateFile.EVENT_QUEUE).exists())
    }

    @Test
    fun `once the folder is known, a logout from before counts`() {
        realFolder("""{"enabled":true,"customer_id":"old"}""")
        launch()
        // Held in memory: there is no place for it yet.
        h.now { Adto.logout() }
        folder = temporary.root
        comeBack()
        assertTrue(enabled())
        assertNull(customerId)
        h.transport.answer("/api/v1/events", 503, "{}")
        send("kept")
        assertTrue("kept" in real(StateFile.EVENT_QUEUE).readText())
        assertFalse(real(StateFile.LOGOUT).exists())
    }

    @Test
    fun `without a folder a yes is refused, and counts once the folder is known`() {
        realFolder("""{"enabled":true,"customer_id":"old"}""")
        launch()
        assertEquals("Could not clear queued events", answer(true))
        comeBack()
        assertFalse(enabled())
        assertEquals(emptyList<String>(), h.transport.paths)
        folder = temporary.root
        comeBack()
        assertTrue(enabled())
        assertNull("the yes counts, not what was saved before it", customerId)
    }

    @Test
    fun `the choice is written first`() {
        launch()
        Adto.identify(AdtoUser.Builder("user-1").build())
        assertNull(answer(false))
        assertNull(answer(true))
        Adto.identify(AdtoUser.Builder("user-2").build())
        h.settle()
        assertTrue(state!!, state!!.startsWith("""{"enabled":true,"customer_id":"user-2""""))
    }
}
