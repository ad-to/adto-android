package app.adto

import app.adto.device.StateFile
import app.adto.internal.IsoTime
import app.adto.internal.LastOpen
import app.adto.internal.LinkSource
import app.adto.internal.obj
import app.adto.internal.string
import app.adto.internal.time
import app.adto.testing.Harness
import app.adto.testing.SmallLinks
import app.adto.testing.installHarness
import app.adto.testing.sentEvents
import app.adto.testing.storedEvents
import java.math.BigDecimal
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the app reports: events, purchases and screens, and what each of them carries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EventTests {
    private var h = newHarness()

    private fun newHarness() = installHarness(links = ::SmallLinks)

    private val events = "/api/v1/events"
    private val installs = "/api/v1/app-installs"
    private val always = setOf("client_timestamp", "client_event_id", "session_id")

    private fun open(config: AdtoConfig = Harness.config().build()) {
        h.start(config)
        h.starts.open()
        h.settle()
    }

    private fun flush() = h.flush().also { h.settle() }

    private fun setEnabled(enabled: Boolean) = h.setEnabled(enabled).also { h.settle() }

    private fun names() = h.sentEvents.map { it["event_name"] }

    private fun purchase(revenue: Double) = AdtoConversion.Builder(revenue)

    // --- the shapes ---

    @Test
    fun `a refund is a conversion with its transaction at the top`() {
        open()
        Adto.trackConversion(
            purchase(4.99).currency("EUR").productId("pro_monthly").transactionId("2000000123").originalTransactionId("2000000100")
                .store(AdtoStore.APP_STORE).purchaseType(AdtoPurchaseType.SUBSCRIPTION).transactionType(AdtoTransactionType.REFUND).build(),
        )
        flush()
        val event = h.sentEvents.single()
        assertEquals(
            mapOf(
                "type" to "conversion",
                "event_name" to "refund",
                "revenue" to 4.99,
                "currency" to "EUR",
                "product_id" to "pro_monthly",
                "transaction_id" to "2000000123",
                "original_transaction_id" to "2000000100",
                "store" to "app_store",
                "purchase_type" to "subscription",
                "transaction_type" to "refund",
            ),
            event - always,
        )
        for (field in always) assertTrue(field, event[field] is String)
    }

    @Test
    fun `a conversion is named after its type, unless the app names it`() {
        open()
        AdtoTransactionType.entries.forEach { Adto.trackConversion(purchase(1.0).transactionType(it).build()) }
        Adto.trackConversion(purchase(2.0).eventName("upgrade").store(AdtoStore.PLAY).purchaseType(AdtoPurchaseType.ONE_TIME).quantity(3).metadata(mapOf("a" to 1)).build())
        flush()
        assertEquals(listOf("purchase", "refund", "cancel", "upgrade"), names())
        val own = h.sentEvents.last()
        assertEquals(listOf("play", "one_time", 3L, mapOf("a" to 1L), "purchase"), listOf("store", "purchase_type", "quantity", "metadata", "transaction_type").map { own[it] })
    }

    @Test
    fun `a revenue that is no number is dropped, and any other goes to the server as it is`() {
        open()
        for (revenue in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) Adto.trackConversion(purchase(revenue).build())
        h.settle()
        assertEquals(emptyList<Any>(), h.storedEvents)
        assertEquals(3, h.log.debugged.count { "revenue is not a number" in it })
        // The server says no to these, one by one, and takes the rest.
        Adto.trackConversion(purchase(-1.0).currency("nonsense").build())
        Adto.trackConversion(purchase(0.0).build())
        flush()
        assertEquals(listOf(-1.0 to "nonsense", 0.0 to null), h.sentEvents.map { it["revenue"] to it["currency"] })
    }

    @Test
    fun `an event carries its data as JSON can hold it`() {
        open()
        val at = Date(1_798_192_800_000)
        Adto.trackEvent("booked", mapOf("at" to at, "bad" to Double.NaN, "list" to listOf(1, Any())))
        Adto.trackConversion(purchase(9.99).metadata(mapOf("at" to at)).build())
        Adto.trackEvent("plain")
        Adto.trackEvent("empty", emptyMap())
        Adto.trackEvent("")
        flush()
        assertEquals(
            listOf(mapOf("at" to "2026-12-25T10:00:00.000Z", "list" to listOf(1L, null)), mapOf("at" to "2026-12-25T10:00:00.000Z"), null, emptyMap<String, Any>(), null),
            h.sentEvents.map { it["metadata"] },
        )
        assertEquals("the server decides about an empty name", listOf("booked", "purchase", "plain", "empty", ""), names())
        assertEquals(setOf("type", "event_name") + always, h.sentEvents[2].keys)
    }

    @Test
    fun `a number that is larger than any double holds up no other event`() {
        open()
        Adto.trackEvent("large", mapOf("n" to BigDecimal("1E+400"), "ok" to 1))
        Adto.trackEvent("next")
        flush()
        assertEquals(listOf("large", "next"), names())
        assertEquals(mapOf("ok" to 1L), h.sentEvents.first()["metadata"])
    }

    @Test
    fun `an event keeps the values of the moment it was reported`() {
        open()
        val list = mutableListOf(1)
        val data = mutableMapOf<String, Any?>("list" to list)
        val params = mutableMapOf<String, Any?>("id" to 1)
        Adto.trackEvent("x", data)
        Adto.trackScreenView("home", params)
        val conversion = purchase(1.0).metadata(data).build()
        list += 2
        data["late"] = true
        params["late"] = true
        Adto.trackConversion(conversion)
        flush()
        val once = mapOf("list" to listOf(1L))
        assertEquals(listOf(once, mapOf("params" to mapOf("id" to 1L)), once), h.sentEvents.map { it["metadata"] })
    }

    @Test
    fun `an event that is too large is dropped, and the log says why without its values`() {
        open()
        Adto.trackEvent("secret-name", mapOf("secret-key" to "secret-value".repeat(4000)))
        // Small in memory, because all of its lists are the same few, and longer as text than any phone can hold.
        val endless = mapOf("secret-key" to (1..30).fold(listOf<Any>("secret-value")) { list, _ -> listOf(list, list, list) })
        Adto.trackEvent("secret-name", endless)
        Adto.trackConversion(purchase(1.0).eventName("secret-name").metadata(endless).build())
        Adto.trackEvent("next")
        flush()
        assertEquals(listOf("next"), names())
        assertEquals(3, h.log.debugged.count { "larger than 32 KB" in it })
        assertEquals(emptyList<String>(), (h.log.debugged + h.log.warnings).filter { "secret" in it })
    }

    @Test
    fun `an event whose data takes too long to read is dropped whole`() {
        open()
        val throwing = object : CharSequence by "" {
            override fun toString(): String = error("secret-value")
        }
        // Small as text, because every list that ends with a value that throws is left out, but only after all the work.
        val slow = mapOf("ok" to 1, "secret-key" to (1..22).fold(listOf<Any>(1)) { list, _ -> listOf(list, list, throwing) })
        Adto.trackEvent("secret-name", slow)
        Adto.trackConversion(purchase(1.0).metadata(slow).build())
        Adto.trackEvent("next")
        flush()
        assertEquals(listOf("next"), names())
        assertEquals(2, h.log.debugged.count { "its data takes too long to read" in it })
        assertEquals(emptyList<String>(), (h.log.debugged + h.log.warnings).filter { "secret" in it })
    }

    // --- screens ---

    @Test
    fun `a screen names the one before, and keeps simple params only`() {
        open()
        Adto.trackScreenView("home")
        Adto.trackScreenView("  ")
        Adto.trackScreenView("product", mapOf("id" to 42, "promo" to true, "label" to "x".repeat(300), "nested" to mapOf("a" to 1), "ratio" to Double.NaN))
        flush()
        val (home, product) = h.sentEvents
        assertEquals(mapOf("type" to "screen_view", "event_name" to "home"), home - always)
        assertEquals("product", product["event_name"])
        assertEquals(mapOf("previous_screen" to "home", "params" to mapOf("id" to 42L, "promo" to true, "label" to "x".repeat(256))), product["metadata"])
        assertEquals("the empty one", 1, h.log.debugged.count { "it has no name" in it })
    }

    @Test
    fun `a screen that is shown twice is reported twice`() {
        open()
        repeat(2) { Adto.trackScreenView("home") }
        flush()
        assertEquals(listOf(null, mapOf("previous_screen" to "home")), h.sentEvents.map { it["metadata"] })
    }

    @Test
    fun `the name of a screen is trimmed and cut to 200 characters`() {
        open()
        Adto.trackScreenView("  " + "x".repeat(300))
        Adto.trackScreenView("\ufeff home\n")
        flush()
        assertEquals(listOf("x".repeat(200), "home"), names())
        assertEquals("x".repeat(200), h.sentEvents.last().obj("metadata")!!["previous_screen"])
    }

    @Test
    fun `a no forgets the last screen, and one under a no is not remembered`() {
        open()
        Adto.trackScreenView("before")
        setEnabled(false)
        Adto.trackScreenView("during")
        setEnabled(true)
        Adto.trackScreenView("after")
        flush()
        assertEquals(listOf("after"), names())
        assertNull(h.sentEvents.single()["metadata"])
    }

    @Test
    fun `a logout forgets the last screen`() {
        open()
        Adto.trackScreenView("account")
        Adto.logout(null)
        Adto.trackScreenView("welcome")
        flush()
        // The first one was the logout's.
        flush()
        assertEquals(listOf("account", "welcome"), names())
        assertNull(h.sentEvents.last()["metadata"])
    }

    // --- what every event names ---

    @Test
    fun `an event names the link that opened the app last when it was reported`() {
        open()
        Adto.trackEvent("none")
        fun opened(slug: String, click: String?, gap: Long?) = h.sdk.post { it.state.setLastOpen(LastOpen(slug, click, h.clock.wallMs() - 5000, gap)) }
        opened("spring", "click_12345", 3_600_000)
        Adto.trackEvent("one")
        opened("summer", null, null)
        Adto.trackEvent("two")
        h.settle()
        val at = IsoTime.write(h.clock.wallMs() - 5000)
        assertEquals(3_600_000L, h.storedEvents[1]["_adto_open_clock_gap_ms"])
        flush()
        val (none, one, two) = h.sentEvents
        assertEquals(emptyList<String>(), none.keys.filter { it.startsWith("open_") })
        assertEquals(listOf("spring", "click_12345"), listOf("open_slug", "open_click_id").map { one[it] })
        assertEquals("on the server's clock", h.clock.wallMs() - 5000 + 3_600_000, one.time("open_at"))
        assertEquals(mapOf("open_slug" to "summer", "open_at" to at), two.filterKeys { it.startsWith("open_") })
        assertEquals("the notes stay on the phone", emptyList<String>(), h.sentEvents.flatMap { it.keys }.filter { it.startsWith("_") })
    }

    @Test
    fun `all events of a process have one session, and a stored one keeps its own`() {
        open()
        h.transport.fail(events)
        Adto.trackEvent("a")
        Adto.trackEvent("b")
        flush()
        h.end()
        h.transport.answer(events, "{}")
        open()
        Adto.trackEvent("c")
        flush()
        val (a, b, c) = h.sentEvents.map { it.string("session_id")!! }
        assertEquals(a, b)
        assertNotEquals(a, c)
    }

    // --- when it is stored, sent and dropped ---

    @Test
    fun `an event from before the first screen, or while the settings are read, waits`() {
        val settings = h.transport.hold("/api/v1/sdk-config")
        h.start()
        Adto.trackEvent("no screen")
        h.settle()
        h.starts.open()
        Adto.trackEvent("no settings")
        val flush = flush()
        assertTrue("there is nothing to wait for", flush.isDone)
        assertEquals(0, h.sentEvents.size)
        assertEquals(listOf("no screen", "no settings"), h.storedEvents.map { it["event_name"] })
        settings.release()
        h.settle()
        assertEquals(listOf("no screen", "no settings"), names())
    }

    @Test
    fun `an event under a no, or while the choice cannot be read, is gone`() {
        for (state in listOf("""{"enabled":false}""", "")) {
            h = newHarness()
            h.storage.put(StateFile.SDK_STATE, state)
            open()
            Adto.trackEvent("custom")
            Adto.trackScreenView("screen")
            Adto.trackConversion(purchase(1.0).build())
            h.settle()
            assertEquals(emptyList<Any>(), h.storedEvents)
            setEnabled(true)
            Adto.trackEvent("after")
            flush()
            assertEquals(listOf("after"), names())
        }
    }

    @Test
    fun `an event that was stored is sent once, whenever the process ends`() {
        open()
        h.transport.answer(events, 503, "{}")
        Adto.trackEvent("kept")
        flush()
        val id = h.sentEvents.single()["client_event_id"]
        h.transport.answer(events, "{}")
        h.end()
        open()
        assertEquals(listOf(id), h.sentEvents.map { it["client_event_id"] })
        h.end()
        open()
        flush()
        assertEquals(0, h.sentEvents.size)

        // The process ends in the write itself: the events from before it are still there.
        h.transport.fail(events)
        Adto.trackEvent("first")
        h.settle()
        h.storage.cutAt = "write EVENT_QUEUE"
        Adto.trackEvent("cut")
        h.settle()
        h.end()
        h.transport.answer(events, "{}")
        open()
        assertEquals(listOf("first"), names())
    }

    @Test
    fun `flush and logout answer, whatever happens`() {
        fun answersAt(why: String, prepare: () -> Unit) {
            h = newHarness()
            prepare()
            val answers = listOf(Harness.Answer().also { Adto.logout(it) }, h.flush())
            h.advance(120_000)
            for (answer in answers) {
                assertTrue(why, answer.isDone)
                assertNull(why, answer.error)
            }
        }
        answersAt("nothing is stored") { open() }
        answersAt("no screen") {
            h.start()
            Adto.trackEvent("x")
        }
        answersAt("a no") {
            open()
            setEnabled(false)
        }
        answersAt("a choice that cannot be read") {
            h.storage.put(StateFile.SDK_STATE, "")
            open()
        }
        answersAt("no network") {
            open()
            h.transport.fail("*")
            Adto.trackEvent("x")
        }
        answersAt("a server that never answers") {
            open()
            h.transport.hold(events)
            Adto.trackEvent("x")
        }
        answersAt("a disk that fails") {
            open()
            h.storage.failWrites += StateFile.entries
            h.storage.failReads += StateFile.entries
            Adto.trackEvent("x")
        }
    }

    @Test
    fun `a no stops what is stored at each step of its way, and a yes does not bring it back`() {
        // Where the batch waits as the no comes, how to let it go on, and whether it was sent already.
        class Wait(val name: String, val sent: Boolean, val begin: () -> () -> Unit)
        val waits = listOf(
            Wait("the install", false) { h.transport.hold(installs).let { hold -> { hold.release() } } },
            Wait("the device id", false) { h.device.hold("deviceId").let { { h.device.release("deviceId") } } },
            Wait("right before it is sent", false) { h.transport.holdBeforeSend(events).let { hold -> { hold.release() } } },
            Wait("its answer", true) { h.transport.hold(events).let { hold -> { hold.release() } } },
        )
        for (wait in waits) {
            for (yes in listOf(false, true)) {
                val why = "${wait.name}, a yes after it: $yes"
                h = newHarness()
                val goOn = wait.begin()
                open()
                Adto.identify(AdtoUser.Builder("old").build())
                Adto.trackEvent("old")
                val done = Harness.Answer().also { Adto.logout(it) }
                h.settle()
                assertFalse(why, done.isDone)
                h.setEnabled(false)
                if (yes) h.setEnabled(true)
                h.settle()
                goOn()
                h.advance(60_000)
                assertTrue(why, done.isDone)
                assertNull(why, done.error)
                assertEquals(why, if (wait.sent) 1 else 0, h.transport.sentTo(events).size)
                assertEquals(why, emptyList<Any>(), h.storedEvents)
                Adto.trackEvent("new")
                flush()
                val after = h.sentEvents.drop(if (wait.sent) 2 else 0)
                assertEquals(why, if (yes) listOf("new" to null) else emptyList<Any>(), after.map { it["event_name"] to it["customer_id"] })
            }
        }
    }

    // --- a phone clock that is wrong ---

    private val ahead = 3 * 3_600_000L

    @Test
    fun `times are sent on the server's clock once an answer said the time`() {
        h.transport.serverAheadMs = ahead
        open()
        h.sdk.post { it.links.arrive("https://demo.adto.app/spring", LinkSource.SYSTEM, 0, null) }
        Adto.trackEvent("x")
        flush()
        val event = h.sentEvents.single()
        assertEquals(h.clock.wallMs() + ahead, event.time("client_timestamp"))
        assertEquals(h.clock.wallMs() + ahead, event.time("open_at"))
    }

    @Test
    fun `an event that is sent again is moved once`() {
        h.transport.serverAheadMs = ahead
        open()
        h.transport.answer(events, 503, "{}")
        Adto.trackEvent("x")
        flush()
        flush()
        assertEquals(List(2) { h.clock.wallMs() + ahead }, h.sentEvents.map { it.time("client_timestamp") })
    }

    @Test
    fun `times stay on the phone's clock while no answer says another`() {
        for (serverAhead in listOf(null, 30_000L)) {
            h = newHarness()
            h.transport.serverAheadMs = serverAhead
            open()
            Adto.trackEvent("x")
            flush()
            assertEquals(h.clock.wallMs(), h.sentEvents.single().time("client_timestamp"))
        }
    }

    @Test
    fun `an event keeps the clock it was reported on when the phone's clock is changed before it is sent`() {
        h.transport.serverAheadMs = 0
        open()
        val reported = h.clock.wallMs()
        Adto.trackEvent("x")
        h.settle()
        // The user sets the phone three hours back, and an answer tells it.
        h.clock.wallShiftMs = -ahead
        h.transport.serverAheadMs = ahead
        h.transport.answer(events, 503, "{}")
        flush()
        h.transport.answer(events, "{}")
        flush()
        assertEquals(List(2) { reported }, h.sentEvents.map { it.time("client_timestamp") })
    }
}
