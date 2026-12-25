package app.adto

import app.adto.device.StateFile
import app.adto.internal.IsoTime
import app.adto.internal.Json
import app.adto.internal.LinkName
import app.adto.internal.ServerSettings
import app.adto.internal.asObject
import app.adto.internal.linkName
import app.adto.internal.settingsOwner
import app.adto.testing.FakeClock
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.RecordingSlots
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** When the app's settings are read, and what waits for them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsTests {
    private val path = "/api/v1/sdk-config"
    private val slots = RecordingSlots()
    private val h = Harness(slots.wiring).apply { transport.answer(path, Fixtures.wire("sdk-config")) }
    private val begun = listOf("links ready", "install on SCREEN", "links on SCREEN")

    private val current get() = h.onLine { it.settings.current }

    private fun open() {
        h.start()
        h.starts.open()
        h.settle()
    }

    private fun save(fetchedAt: String, vararg more: Pair<String, Any?>) = h.storage.put(
        StateFile.SERVER_CONFIG,
        Json.write(
            mapOf(
                "fetched_at" to fetchedAt,
                "owner" to settingsOwner(Harness.config().build()),
                "config" to Fixtures.wireObject("sdk-config") + ("username" to "old") + more,
            ),
        ),
    )

    @Test
    fun `the server's own words do not get into the log`() {
        h.transport.answer(path, 503, """{"error":{"code":"busy","message":"device 0123456789abcdef"}}""")
        open()
        assertEquals("The app settings were not read: API 503 busy", h.log.debugged.single { "settings" in it }.substringBefore(" r-"))
    }

    @Test
    fun `the first start reads the settings before the work begins, a later one uses the saved ones`() {
        val hold = h.transport.hold(path)
        open()
        assertEquals("package=com.example.app", h.transport.sent.single().query)
        assertEquals("the work waits", emptyList<String>(), slots.calls)
        hold.release()
        h.settle()
        assertEquals(begun, slots.calls)
        assertEquals("1234567890", current?.fbAppId)
        assertEquals("acme", current?.username)

        slots.calls.clear()
        h.relaunch()
        h.starts.open()
        h.settle()
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals(begun, slots.calls)
        assertEquals("1234567890", current?.fbAppId)
    }

    @Test
    fun `a slow answer does not hold the start, and is still kept`() {
        val hold = h.transport.hold(path)
        open()
        h.advance(ServerSettings.START_WAIT_MS - 1)
        assertEquals(emptyList<String>(), slots.calls)
        h.advance(1)
        assertEquals(begun, slots.calls)
        assertNull(current)

        hold.release()
        h.settle()
        assertEquals("acme", current?.username)
        assertEquals("one request, and the work began once", 1, h.transport.sent.size)
        assertEquals(begun, slots.calls)
        assertTrue(h.storage.text(StateFile.SERVER_CONFIG)!!.contains("\"config\":{\"app_id\":"))
    }

    @Test
    fun `an answer as slow as a cold connection is waited for`() {
        val hold = h.transport.hold(path)
        open()
        h.advance(2000)
        hold.release()
        h.settle()
        assertEquals(begun, slots.calls)
        assertEquals("acme", current?.username)
        h.advance(5000)
        assertEquals("and the timer is gone", begun, slots.calls)
    }

    @Test
    fun `without an answer the work begins all the same`() {
        h.transport.answer(path, 500, "")
        open()
        assertEquals(begun, slots.calls)
        assertNull(current)
        assertNull(h.storage.text(StateFile.SERVER_CONFIG))
    }

    @Test
    fun `an answer that names no app is no settings`() {
        for (body in listOf("", "{}", """{"ok":true}""", """{"app_id":""}""", """{"app_id":7}""")) {
            h.transport.answer(path, body)
            h.relaunch(Harness.config().build())
            slots.calls.clear()
            h.starts.open()
            h.settle()
            assertEquals(body, 1, h.transport.sent.size)
            assertEquals("the work begins", begun, slots.calls)
            assertNull(body, h.storage.text(StateFile.SERVER_CONFIG))
            assertNull(body, current)
        }
    }

    @Test
    fun `an answer that comes after an opt-out is not kept`() {
        val hold = h.transport.hold(path)
        open()
        assertEquals("on its way", 1, h.transport.sent.size)
        Adto.setEnabled(false, null)
        h.settle()
        hold.release()
        h.settle()
        assertNull(h.storage.text(StateFile.SERVER_CONFIG))
        assertNull(current)
    }

    @Test
    fun `old settings do not hold the start and are read again beside it`() {
        save(IsoTime.write(FakeClock.START_MS - 3_600_000))
        val hold = h.transport.hold(path)
        open()
        assertEquals(begun, slots.calls)
        assertEquals("old", current?.username)
        hold.release()
        h.settle()
        assertEquals("acme", current?.username)
    }

    @Test
    fun `settings are good for as long as the server said`() {
        save(IsoTime.write(FakeClock.START_MS - 3_599_000))
        open()
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals("old", current?.username)
    }

    @Test
    fun `settings from a clock that was ahead are read again`() {
        save(IsoTime.write(FakeClock.START_MS + 86_400_000))
        open()
        assertEquals(listOf("GET $path"), h.transport.paths)
    }

    @Test
    fun `reads a time as other SDKs write it`() {
        val config = Json.write(Fixtures.wireObject("sdk-config"))
        // Flutter writes the phone's own time, without a zone and with six digits.
        val local = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT).format(Date(FakeClock.START_MS - 60_000)) + "123"
        h.storage.put(StateFile.SERVER_CONFIG, "\uFEFF{\"fetched_at\":\"$local\",\"owner\":\"${settingsOwner(Harness.config().build())}\",\"config\":$config}")
        open()
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals("acme", current?.username)
    }

    @Test
    fun `settings that do not say whose they are count as none`() {
        h.storage.put(StateFile.SERVER_CONFIG, Json.write(mapOf("fetched_at" to IsoTime.write(FakeClock.START_MS), "config" to Fixtures.wireObject("sdk-config"))))
        h.transport.hold(path)
        open()
        assertEquals(listOf("GET $path"), h.transport.paths)
        assertNull(current)
    }

    @Test
    fun `a damaged or unreadable file counts as none`() {
        for (text in listOf("", "{", "[]", "{\"fetched_at\":\"2026-12-25T10:00:00Z\"}", "{\"config\":1}")) {
            h.storage.put(StateFile.SERVER_CONFIG, text)
            h.relaunch()
            h.starts.open()
            h.settle()
            assertEquals(text, listOf("GET $path"), h.transport.paths)
            assertEquals("acme", current?.username)
        }
        h.storage.failReads += StateFile.SERVER_CONFIG
        h.storage.failWrites += StateFile.SERVER_CONFIG
        h.relaunch()
        h.starts.open()
        h.settle()
        assertEquals("for this process", "acme", current?.username)
        assertEquals("no reason to bother anybody", emptyList<String>(), h.log.warnings)
    }

    // --- consent ---

    @Test
    fun `nothing is read before a screen, or without consent`() {
        h.start(Harness.config().enabled(false).build())
        h.settle()
        h.starts.open()
        h.settle()
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals(listOf("links ready"), slots.calls)
        slots.calls.clear()
        val hold = h.transport.hold(path)
        h.now { Adto.setEnabled(true) }
        assertEquals("the app does not wait, the work does", emptyList<String>(), slots.calls)
        assertEquals(1, h.transport.sent.size)
        hold.release()
        h.settle()
        assertEquals(listOf("install on YES", "links on YES"), slots.calls)
        assertEquals("acme", current?.username)
    }

    @Test
    fun `a yes waits no longer for the settings than a start does, and not for old ones`() {
        h.start(Harness.config().enabled(false).build())
        h.starts.open()
        h.settle()
        slots.calls.clear()
        val hold = h.transport.hold(path)
        Adto.setEnabled(true, null)
        h.advance(ServerSettings.START_WAIT_MS - 1)
        assertEquals(emptyList<String>(), slots.calls)
        h.advance(1)
        val begun = listOf("install on YES", "links on YES")
        assertEquals(begun, slots.calls)
        hold.release()
        h.advance(10_000)
        assertEquals("once", begun, slots.calls)

        h.advance(4_000_000)
        h.transport.hold(path)
        Adto.setEnabled(false, null)
        h.settle()
        slots.calls.clear()
        Adto.setEnabled(true, null)
        h.settle()
        assertEquals("old ones will do", begun, slots.calls)
        assertEquals("and new ones are on their way", 2, h.transport.sent.size)
    }

    @Test
    fun `a no while a yes waits stops it`() {
        h.start(Harness.config().enabled(false).build())
        h.starts.open()
        h.settle()
        slots.calls.clear()
        val hold = h.transport.hold(path)
        Adto.setEnabled(true, null)
        h.settle()
        Adto.setEnabled(false, null)
        h.settle()
        hold.release()
        h.advance(10_000)
        assertEquals(listOf("install off", "claims off", "links off", "telemetry off"), slots.calls)
        assertNull(current)
    }

    @Test
    fun `the owner in the file`() {
        // Made with Python's `hashlib`. The other AdTo SDKs write the same.
        assertEquals("36fd5fe13f24bad6", settingsOwner(AdtoConfig.Builder("adto_pub_abc").build()))
        assertEquals("94d18ce0566742f3", settingsOwner(AdtoConfig.Builder("adto_pub_abc").baseUrl("http://localhost:3000/").build()))
    }

    @Test
    fun `saved settings belong to one key and one server`() {
        open()
        assertFalse("the key is not in the file", Harness.API_KEY in h.storage.text(StateFile.SERVER_CONFIG)!!)
        fun requestsWith(config: AdtoConfig): Int {
            h.relaunch(config)
            h.starts.open()
            h.settle()
            return h.transport.paths.size
        }
        assertEquals("the same", 0, requestsWith(Harness.config().build()))
        assertEquals("the same, written another way", 0, requestsWith(Harness.config().baseUrl("https://api.adto.app/").build()))
        h.transport.hold(path)
        val otherKey = AdtoConfig.Builder("adto_other").baseUrl("https://api.adto.app").build()
        for (other in listOf(otherKey, Harness.config().baseUrl("https://x.example.com").build())) {
            assertEquals(1, requestsWith(other))
            assertNull(current)
        }
    }

    @Test
    fun `settings can be good for any time without an end`() {
        save(IsoTime.write(FakeClock.START_MS - 1000), "cache_seconds" to Long.MAX_VALUE)
        open()
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals("old", current?.username)
    }

    @Test
    fun `an opt-out while the start waits stops it, and lets the links through`() {
        h.transport.hold(path)
        open()
        Adto.setEnabled(false, null)
        h.settle()
        assertEquals(listOf("install off", "claims off", "links off", "telemetry off", "links ready"), slots.calls)
        h.advance(10_000)
        assertEquals(5, slots.calls.size)
        assertNull(current)
    }

    @Test
    fun `a no and a yes while the start waits begin the work once`() {
        val hold = h.transport.hold(path)
        open()
        Adto.setEnabled(false, null)
        Adto.setEnabled(true, null)
        h.settle()
        hold.release()
        h.advance(10_000)
        assertEquals(listOf("install on YES", "links on YES"), slots.calls.takeLast(2))
        assertEquals(1, slots.calls.count { it.startsWith("install on") })
        assertEquals("one for each yes", 2, h.transport.sent.size)
        assertEquals("acme", current?.username)
    }

    @Test
    fun `an opt-out before the request is sent stops it`() {
        val hold = h.transport.holdBeforeSend(path)
        open()
        Adto.setEnabled(false, null)
        h.settle()
        hold.release()
        h.settle()
        assertEquals(emptyList<String>(), h.transport.paths)
    }

    @Test
    fun `a phone that does not say which app this is still gets settings`() {
        h.device.hold("appInfo")
        open()
        assertEquals(emptyList<String>(), h.transport.paths)
        h.advance(3000)
        assertEquals("", h.transport.sent.single().query)
        assertEquals("acme", current?.username)
    }

    // --- the account of a link on an own domain ---

    @Test
    fun `the account's name is waited for a second and a half`() {
        h.start()
        val settings = h.onLine { it.settings }
        val hold = h.transport.hold(path)
        val slow = h.call { settings.accountName(0) }
        h.advance(ServerSettings.ACCOUNT_WAIT_MS - 1)
        assertFalse(slow.isDone)
        h.advance(1)
        assertNull(slow.result)

        val second = h.call { settings.accountName(0) }
        h.settle()
        assertEquals("it joins the request under way", 1, h.transport.sent.size)
        hold.release()
        h.settle()
        assertEquals("acme", second.result)
        assertEquals("known now", "acme", h.now { settings.accountName(0) })
        assertEquals(1, h.transport.sent.size)
    }

    @Test
    fun `a link on the domain that the server names is one of ours`() {
        h.start()
        val url = "https://go.acme.app/sale"
        assertNull(h.onLine { it.linkName(url) })
        h.now { h.onLine { it.settings }.fetch(0) }
        assertEquals(LinkName("acme", "sale"), h.onLine { it.linkName(url) })
        assertEquals(LinkName("demo", "x"), h.onLine { it.linkName("https://demo.adto.app/x") })
    }

    @Test
    fun `asking the server again takes its new answer`() {
        open()
        h.transport.answer(path, Json.write(Json.read(Fixtures.wire("sdk-config")).asObject()!! + ("username" to "new")))
        assertEquals("new", h.now { h.onLine { it.settings }.fetch(0) }?.username)
        assertEquals("new", current?.username)
        h.transport.fail(path)
        assertNull(h.now { h.onLine { it.settings }.fetch(0) })
        assertEquals("the last ones stay", "new", current?.username)
    }
}
