package app.adto

import app.adto.device.ReferrerStatus
import app.adto.device.StateFile
import app.adto.device.Store
import app.adto.device.StoreReferrer
import app.adto.internal.IsoTime
import app.adto.internal.NoClaims
import app.adto.internal.ReferrerAnswer
import app.adto.internal.TransportFailure
import app.adto.testing.EVENTS
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.INSTALL_ID
import app.adto.testing.OPENS
import app.adto.testing.claims
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import app.adto.testing.openWith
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

/** When the registration is sent, and when again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallRetryTests {
    private val h = installHarness()
    private val verdict = Fixtures.wire("install-verdict-organic")

    private fun fail(status: Int, body: String = "<html>busy</html>", retryAfter: String? = null) =
        h.transport.answer(INSTALLS, status, body, if (retryAfter == null) emptyMap() else mapOf("retry-after" to retryAfter))

    private fun succeed() = h.transport.answer(INSTALLS, verdict)

    /** The app is opened without a connection, and its two requests have failed. */
    private fun openOffline(kind: TransportFailure = TransportFailure.DNS) {
        h.transport.fail(INSTALLS, kind)
        h.open()
        h.advance(1000)
        assertEquals(2, h.installs.size)
    }

    private fun flush() {
        Adto.trackEvent("e")
        h.flush()
        h.settle()
    }

    // --- one try ---

    @Test
    fun `a registered install is saved, told to the app and never sent again`() {
        val heard = mutableListOf<String?>()
        Adto.addInstallListener { heard += it.installId }
        h.open()
        assertEquals(listOf(INSTALL_ID), heard)
        assertEquals(INSTALL_ID, Adto.currentInstall?.installId)
        assertEquals(INSTALL_ID, h.onLine { it.state.installId })
        assertTrue(h.onLine { it.install.registeredThisProcess })
        assertEquals("the log says it once", 1, h.log.debugged.count { it == "The install is registered" })
        assertEquals("and does not name it", emptyList<String>(), h.log.debugged.filter { INSTALL_ID in it })
        val saved = h.savedInstall!!
        assertEquals("tracked", saved["status"])
        assertEquals(INSTALL_ID, saved["install_id"])
        assertEquals("2026-12-25T10:00:00.000Z", saved["tracked_at"])
        assertEquals(listOf(true, "not_available", false), listOf("referrer_claimed", "referrer_status", "referrer_sent").map(saved::get))

        h.advance(3_600_000)
        h.starts.comeBack()
        h.onLine { it.install.retry(force = true) }
        h.reopen()
        h.advance(3_600_000)
        assertEquals(0, h.installs.size)
        assertFalse(h.onLine { it.install.registeredThisProcess })
        assertNull("a later start has no verdict", Adto.currentInstall)
        assertEquals("told once", 1, heard.size)
    }

    @Test
    fun `the registration is saved before the app hears of it, the install's own file first`() {
        val known = mutableListOf<Pair<String, String?>>()
        h.transport.answer = { sent ->
            if (sent.path == INSTALLS) h.storage.during = { if (it.startsWith("write")) known += it to Adto.currentInstall?.installId }
            null
        }
        h.open()
        assertEquals(listOf<Pair<String, String?>>("write INSTALL" to null, "write SDK_STATE" to null), known.take(2))
        assertEquals(INSTALL_ID, Adto.currentInstall?.installId)
    }

    @Test
    fun `the try is noted on the phone before it is sent`() {
        val gate = h.transport.holdBeforeSend(INSTALLS)
        h.open()
        assertEquals(1, gate.waiting)
        assertEquals("pending", h.savedInstall!!["status"])
        gate.release()
        h.settle()
        assertEquals(h.savedInstall!!["install_attempt_id"], h.installs.single()["install_attempt_id"])
    }

    @Test
    fun `a failed request is sent once more after a short pause, as the same try with a new time`() {
        var answers = 0
        h.transport.answer = { if (it.path == INSTALLS && answers++ == 0) Answer(503, "busy") else null }
        h.open()
        h.advance(499)
        assertEquals("the pause is half a second at least", 1, h.installs.size)
        h.advance(501)
        val (first, second) = h.installs
        val changed = setOf("sent_at_client", "metadata")
        assertEquals(first - changed, second - changed)
        assertNotEquals(first["sent_at_client"], second["sent_at_client"])
        assertEquals("tracked", h.savedInstall!!["status"])
        assertFalse("last_error" in h.savedInstall!!)
    }

    @Test
    fun `only a failure that may pass is worth a second request`() {
        for ((status, requests) in listOf(408 to 2, 429 to 2, 500 to 2, 503 to 2, 400 to 1, 401 to 1, 402 to 1, 403 to 1, 413 to 1)) {
            val h = installHarness()
            h.transport.answer(INSTALLS, status, "{}")
            h.open()
            h.advance(1000)
            assertEquals("$status", requests, h.installs.size)
            assertEquals("http_$status", h.savedInstall!!["last_error"])
        }
    }

    @Test
    fun `the server's own pause is kept, and one longer than ten seconds ends the try`() {
        fail(503, retryAfter = "10")
        h.open()
        h.advance(9999)
        assertEquals(1, h.installs.size)
        h.advance(1)
        assertEquals(2, h.installs.size)

        val other = installHarness()
        other.transport.answer(INSTALLS, 503, "{}", mapOf("retry-after" to "11"))
        other.open()
        assertEquals("failed", other.savedInstall!!["status"])
        other.advance(29_999)
        assertEquals(1, other.installs.size)
        other.advance(1)
        assertEquals(2, other.installs.size)
    }

    @Test
    fun `a request without an answer is given up after fifteen seconds`() {
        h.transport.hold(INSTALLS)
        h.open()
        h.advance(15_000 + 1000 + 14_000)
        assertEquals(2, h.installs.size)
        assertEquals("pending", h.savedInstall!!["status"])
        h.advance(1000)
        assertEquals("timeout", h.savedInstall!!["last_error"])
    }

    @Test
    fun `a phone clock that is wrong is learned from the refusal, and the registration sent again at once`() {
        h.transport.serverAheadMs = 7_200_000
        h.transport.answer = { sent ->
            val behind = h.clock.wallMs() + 7_200_000 - sent.header("x-adto-timestamp")!!.toLong() * 1000
            when {
                // No other answer tells the time first.
                sent.path != INSTALLS -> Answer(200, "{}", fromServer = false)
                behind > 1_800_000 -> Answer(401, """{"error":{"code":"stale_timestamp"}}""")
                else -> null
            }
        }
        h.open()
        assertEquals(2, h.installs.size)
        assertEquals("the same try", h.installs[0], h.installs[1])
        assertEquals("tracked", h.savedInstall!!["status"])
    }

    @Test
    fun `a second refusal for the clock waits for the next start`() {
        h.transport.answer = { if (it.path == INSTALLS) Answer(401, """{"error":{"code":"stale_timestamp"}}""") else null }
        h.open()
        h.advance(3_600_000)
        assertEquals(1, h.installs.size)
        assertEquals("http_401:stale_timestamp", h.savedInstall!!["last_error"])
    }

    @Test
    fun `an answer without an id is no registration`() {
        for (id in listOf("", ""","install_id":""""", ""","install_id":" """")) {
            val h = installHarness()
            h.transport.answer(INSTALLS, """{"matched":false,"type":"organic"$id}""")
            h.open()
            h.advance(3_600_000)
            assertEquals(id, 1, h.installs.size)
            assertEquals(id, "other", h.savedInstall!!["last_error"])
            assertNull(id, Adto.currentInstall)
            h.transport.answer(INSTALLS, verdict)
            h.reopen()
            assertEquals(id, "tracked", h.savedInstall!!["status"])
        }
    }

    @Test
    fun `the login page of a Wi-Fi network is a lost connection`() {
        for (page in listOf(
            Answer(200, "<html>Welcome</html>", fromServer = false),
            Answer(200, verdict, fromServer = false),
            Answer(403, "<html>Sign in</html>", fromServer = false),
            Answer(503, "<html>Down</html>", fromServer = false),
            Answer(302, "", mapOf("location" to "https://login.example.com"), fromServer = false),
            Answer(307, "", mapOf("location" to "https://login.example.com")),
        )) {
            val at = "${page.status} ${page.body.take(5)}"
            val h = installHarness()
            h.transport.answer = { if (it.path == INSTALLS) page else null }
            h.open()
            h.advance(29_999)
            assertEquals("$at: no second request", 1, h.installs.size)
            assertEquals(at, "failed", h.savedInstall!!["status"])
            assertEquals(at, "connection", h.savedInstall!!["last_error"])
            assertNull(at, Adto.currentInstall)
            h.transport.answer = null
            h.advance(1)
            assertEquals(at, "tracked", h.savedInstall!!["status"])
            assertEquals(at, "connection", h.installs.last()["previous_error"])
        }
    }

    @Test
    fun `an answer from elsewhere leaves the next try to the timer, or every phone would ask a server that is down at once`() {
        h.transport.answer = { if (it.path == INSTALLS) Answer(502, "Bad gateway", fromServer = false) else null }
        h.open()
        repeat(60) {
            h.advance(31_000)
            h.starts.comeBack()
            h.settle()
        }
        // After 30 seconds, 2, 5, 10 and 10 minutes.
        assertEquals(6, h.installs.size)
    }

    @Test
    fun `a replayed answer registers the install, and says that the server has no referrer of this try`() {
        h.transport.answer(INSTALLS, verdict.replaceFirst("{", """{"replayed":true,"""))
        h.open()
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals(true, Adto.currentInstall?.replayed)
    }

    @Test
    fun `the store's answer is noted with the registration, for a later claim`() {
        fun noted(status: ReferrerStatus, referrer: String?, replayed: Boolean = false): List<Any?> {
            val h = installHarness {
                object : NoClaims() {
                    override suspend fun referrers(timeoutMs: Long) =
                        ReferrerAnswer(status.wireName, Store.GOOGLE_PLAY, StoreReferrer(status, referrer = referrer))
                }
            }
            h.transport.answer(INSTALLS, verdict.replaceFirst("{", """{"replayed":$replayed,"""))
            h.open()
            return listOf("referrer_status", "referrer_claimed", "referrer_sent").map(h.savedInstall!!::get)
        }
        assertEquals(listOf("ok", true, true), noted(ReferrerStatus.OK, "utm_source=x"))
        assertEquals("the server did not look at it", listOf("ok", false, false), noted(ReferrerStatus.OK, "utm_source=x", replayed = true))
        assertEquals("ask again", listOf("timeout", false, false), noted(ReferrerStatus.TIMEOUT, null))
        assertEquals(listOf("service_unavailable", false, false), noted(ReferrerStatus.SERVICE_UNAVAILABLE, ""))
    }

    @Test
    fun `a bug in another part ends the try, and the events still go`() {
        val h = installHarness { error("a bug") }
        h.open()
        assertEquals("failed", h.savedInstall!!["status"])
        assertEquals("other", h.savedInstall!!["last_error"])
        h.advance(3_600_000)
        assertEquals("the next start tries again", 0, h.installs.size)
        Adto.trackEvent("e")
        h.flush()
        h.settle()
        assertEquals(1, h.transport.sentTo(EVENTS).size)
    }

    // --- the next try ---

    @Test
    fun `an install that failed at the start is tried again a little later, and says why the first try failed`() {
        openOffline()
        assertNull(Adto.currentInstall)
        succeed()
        h.advance(29_000)
        assertEquals(2, h.installs.size)
        h.advance(1000)
        assertEquals(3, h.installs.size)
        assertFalse("previous_error" in h.installs.first())
        assertEquals(listOf(1L, 1L, 2L), h.installs.map { it["attempt"] })
        assertEquals("dns", h.installs.last()["previous_error"])
        assertEquals("one install", 1, h.installs.map { it["install_attempt_id"] }.toSet().size)
        assertEquals("the first try", 1, h.installs.map { it["created_at_client"] }.toSet().size)
        assertEquals(INSTALL_ID, Adto.currentInstall?.installId)
    }

    @Test
    fun `the pauses grow to ten minutes and stay there`() {
        // One request for each try.
        h.transport.answer = { if (it.path == INSTALLS) Answer(503, "{}", mapOf("retry-after" to "11")) else null }
        h.open()
        var sent = 1
        for (pause in listOf(30_000L, 120_000L, 300_000L, 600_000L, 600_000L, 600_000L)) {
            h.advance(pause - 1)
            assertEquals("$pause", sent, h.installs.size)
            h.advance(1)
            assertEquals("$pause", ++sent, h.installs.size)
        }
    }

    @Test
    fun `a pause of the server that is longer than the next one is kept`() {
        fail(429, """{"error":{"code":"rate_limited","message":"slow down"}}""", retryAfter = "300")
        h.open()
        succeed()
        h.advance(299_999)
        assertEquals(1, h.installs.size)
        h.starts.comeBack()
        h.settle()
        assertEquals("also when the user comes back", 1, h.installs.size)
        h.advance(1)
        assertEquals("http_429:rate_limited", h.installs.last()["previous_error"])
    }

    @Test
    fun `a refusal that the same request would meet again waits for the next start`() {
        fail(400, """{"error":{"code":"invalid_request","message":"no"}}""")
        h.open()
        flush()
        h.advance(3_600_000)
        h.starts.comeBack()
        h.settle()
        assertEquals(1, h.installs.size)
        assertEquals("the events go without the install", 1, h.transport.sentTo(EVENTS).size)
        succeed()
        h.reopen()
        assertEquals("http_400:invalid_request", h.installs.single()["previous_error"])
        assertEquals(2L, h.installs.single()["attempt"])
    }

    @Test
    fun `coming back starts an install again that had no connection, but not within thirty seconds of its last try`() {
        for (kind in TransportFailure.entries) {
            val h = installHarness()
            h.transport.fail(INSTALLS, kind)
            h.open()
            h.advance(1000)
            h.advance(31_000)
            assertEquals("two tries", 4, h.installs.size)
            h.transport.answer(INSTALLS, verdict)
            h.advance(28_000)
            h.starts.comeBack()
            h.settle()
            assertEquals("$kind", 4, h.installs.size)
            h.advance(2000)
            h.starts.comeBack()
            h.settle()
            assertEquals("$kind", 5, h.installs.size)
        }
    }

    @Test
    fun `a batch that goes through starts an install again that had no connection`() {
        openOffline()
        h.advance(31_000)
        succeed()
        // The second try ended between 31 and 32 seconds after the first one began.
        h.advance(28_900)
        flush()
        assertEquals("too soon", 4, h.installs.size)
        h.advance(1200)
        flush()
        assertEquals(5, h.installs.size)
        assertEquals("dns", h.installs.last()["previous_error"])
        assertEquals(INSTALL_ID, Adto.currentInstall?.installId)
    }

    @Test
    fun `an install that the server refused keeps its pause when a batch goes through or the user comes back`() {
        fail(503)
        h.open()
        h.advance(32_000)
        assertEquals(4, h.installs.size)
        h.advance(60_000)
        flush()
        h.starts.comeBack()
        h.settle()
        assertEquals(1, h.transport.sentTo(EVENTS).size)
        assertEquals(4, h.installs.size)
    }

    @Test
    fun `coming back starts a try whose time came while the phone slept`() {
        fail(503)
        h.open()
        h.advance(1000)
        h.clock.sleptMs = 28_000
        h.starts.comeBack()
        h.settle()
        assertEquals("not yet", 2, h.installs.size)
        h.clock.sleptMs = 30_000
        succeed()
        h.starts.comeBack()
        h.settle()
        assertEquals(3, h.installs.size)
        h.advance(60_000)
        assertEquals("its timer is gone", 3, h.installs.size)
    }

    @Test
    fun `a batch starts a try whose time came while the phone slept, and waits for it`() {
        fail(503)
        h.open()
        h.advance(1000)
        h.clock.sleptMs = 30_000
        succeed()
        flush()
        assertEquals(3, h.installs.size)
        assertEquals(INSTALL_ID, h.transport.sentTo(EVENTS).single().json["install_id"])
    }

    @Test
    fun `a call to try again does nothing while a try runs`() {
        val answer = h.transport.hold(INSTALLS)
        h.open()
        h.onLine { it.install.retry(force = true) }
        h.starts.comeBack()
        h.settle()
        assertEquals(1, h.installs.size)
        answer.release()
        h.settle()
        assertEquals(1, h.installs.size)
    }

    // --- events ---

    @Test
    fun `a batch waits for the try that runs, and names the install`() {
        val answer = h.transport.hold(INSTALLS)
        h.open()
        flush()
        assertEquals(0, h.transport.sentTo(EVENTS).size)
        answer.release()
        h.settle()
        assertEquals(INSTALL_ID, h.transport.sentTo(EVENTS).single().json["install_id"])
    }

    @Test
    fun `a batch goes without the install when the try has failed`() {
        openOffline()
        flush()
        assertFalse("install_id" in h.transport.sentTo(EVENTS).single().json)
    }

    // --- the next process ---

    private fun save(status: String, attempt: Int, begunMsAgo: Long, more: String = "") {
        val begun = IsoTime.write(h.clock.wallMs() - begunMsAgo)
        h.storage.put(
            StateFile.INSTALL,
            """{"v":2,"status":"$status","install_attempt_id":"attempt-1","attempt":$attempt,"created_at":"$begun","attempted_at":"$begun"$more}""",
        )
    }

    @Test
    fun `a try the app was closed in is sent again as interrupted, with the same id`() {
        save("pending", 1, begunMsAgo = 120_000)
        h.open()
        val sent = h.installs.single()
        assertEquals(listOf(2L, "interrupted", "attempt-1"), listOf("attempt", "previous_error", "install_attempt_id").map(sent::get))
    }

    @Test
    fun `a try of the last process that may still run is waited for`() {
        save("pending", 1, begunMsAgo = 10_000)
        h.open()
        flush()
        assertEquals("events do not wait for that", 1, h.transport.sentTo(EVENTS).size)
        h.advance(60_000)
        h.starts.comeBack()
        h.settle()
        h.advance(20_999)
        assertEquals(0, h.installs.size)
        h.advance(1)
        assertEquals(1, h.installs.size)
    }

    @Test
    fun `whether an earlier process registered this install`() {
        fun before(): Boolean {
            val install = h.onLine { it.install }
            return h.call { install.registeredBefore() }.also { h.settle() }.result
        }
        h.start()
        assertEquals("a new install", false, before())
        h.starts.open()
        h.settle()
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals("this process did", false, before())
        h.relaunch()
        assertEquals(true, before())

        save("failed", 3, begunMsAgo = 1000)
        h.relaunch()
        assertEquals(false, before())
        save("abandoned", 10, begunMsAgo = 14 * 86_400_000L - 1000)
        h.relaunch()
        assertEquals("another version gave up, and this one tries again", false, before())
        save("failed", 3, begunMsAgo = 14 * 86_400_000L)
        h.relaunch()
        assertEquals("not given up yet", false, before())
        save("abandoned", 3, begunMsAgo = 14 * 86_400_000L)
        h.relaunch()
        assertEquals("nobody will register it, so nothing has to wait", true, before())
        save("tracked", 1, begunMsAgo = 1000, more = ""","package_first_install_ts":5""")
        h.relaunch()
        assertEquals("the file came from another phone", false, before())
        save("tracked", 1, begunMsAgo = 1000)
        h.storage.failReads += StateFile.INSTALL
        val file = h.storage.text(StateFile.INSTALL)
        h.relaunch()
        assertEquals("the phone is locked", false, before())
        assertEquals("and nothing is written", file, h.storage.text(StateFile.INSTALL))
    }

    /** What another phone left, which came here with a backup, and an event that is not sent yet. */
    private fun restore() {
        save("tracked", 1, begunMsAgo = 1000, more = ""","install_id":"other-phone","package_first_install_ts":5""")
        h.storage.put(StateFile.SDK_STATE, """{"install_id":"other-phone"}""")
        h.storage.put(StateFile.EVENT_QUEUE, """{"event_id":"e","name":"stored","client_timestamp":"2026-12-25T09:00:00.000Z"}""" + "\n")
    }

    @Test
    fun `no event names the install of the phone that a backup came from`() {
        for (background in listOf(true, false)) {
            restore()
            h.transport.answer(INSTALLS, 400, "{}")
            h.relaunch()
            if (background) {
                h.settle()
                assertEquals("this install is not registered, so nothing goes yet", emptyList<String>(), h.transport.paths)
                assertNull("$background", h.onLine { it.installId })
            }
            h.starts.open()
            h.settle()
            assertFalse("$background", "install_id" in h.transport.sentTo(EVENTS).single().json)
            assertNull("$background", h.onLine { it.installId })
            assertFalse("$background", "other-phone" in h.storage.text(StateFile.SDK_STATE)!!)
            assertEquals("$background", 1L, h.installs.first()["attempt"])
        }
    }

    @Test
    fun `events of a start in the background name the install of its own file, whatever the state says`() {
        for (state in listOf("""{"install_id":"old"}""", "{}")) {
            save("tracked", 1, begunMsAgo = 1000, more = ""","install_id":"new"""")
            h.storage.put(StateFile.SDK_STATE, state)
            h.storage.put(StateFile.EVENT_QUEUE, """{"event_id":"e","name":"stored","client_timestamp":"2026-12-25T09:00:00.000Z"}""" + "\n")
            h.relaunch()
            h.settle()
            assertEquals(state, "new", h.transport.sentTo(EVENTS).single().json["install_id"])
            assertTrue(state, "\"new\"" in h.storage.text(StateFile.SDK_STATE)!!)
            assertEquals(state, 0, h.installs.size)
        }
    }

    @Test
    fun `an event that is ready before the time of the install is known does not name another phone's install`() {
        restore()
        // Longer than the start waits for the account's settings.
        h.device.delays["appInfo"] = 2800
        h.start()
        h.starts.open()
        h.advance(2700)
        assertEquals("nobody knows yet", 0, h.transport.sentTo(EVENTS).size)
        h.advance(2000)
        assertEquals(h.onLine { it.installId }, h.transport.sentTo(EVENTS).single().json["install_id"])
        assertNotEquals("other-phone", h.onLine { it.installId })
    }

    @Test
    fun `the id of another phone also goes when only the try itself learns the time of the install`() {
        restore()
        // The first look gave up its wait for this read.
        h.device.delays["appInfo"] = 4000
        h.start()
        h.advance(3500)
        assertEquals("nobody knows yet", "other-phone", h.onLine { it.installId })
        h.transport.answer(INSTALLS, 400, "{}")
        h.starts.open()
        h.advance(3000)
        assertNull(h.onLine { it.installId })
        assertEquals(1, h.installs.size)
    }

    @Test
    fun `the install names no id before its file was compared with this phone`() {
        restore()
        // The start gives up its wait for this read, and the try is still at it.
        h.device.delays["appInfo"] = 5000
        h.start()
        h.starts.open()
        h.advance(4000)
        assertNull(h.onLine { it.install.installId })
        h.advance(4000)
        assertEquals(INSTALL_ID, h.onLine { it.install.installId })
        h.device.delays.clear()
        h.relaunch()
        assertNull(h.onLine { it.install.installId })
        h.settle()
        assertEquals("the look of a start in the background counts too", INSTALL_ID, h.onLine { it.install.installId })
    }

    @Test
    fun `under a no the files of another phone stay as they are`() {
        restore()
        h.device.hold("appInfo")
        h.start()
        h.settle()
        h.setEnabled(false)
        h.settle()
        val state = h.storage.text(StateFile.SDK_STATE)
        h.device.release("appInfo")
        h.advance(60_000)
        assertEquals(state, h.storage.text(StateFile.SDK_STATE))
        assertTrue(state!!, "other-phone" in state)
    }

    @Test
    fun `a file that names a time is kept, but not trusted, when the phone does not say its own`() {
        restore()
        h.device.appInfoValue = h.device.appInfoValue.copy(firstInstallTime = null)
        h.start()
        h.settle()
        assertEquals("nothing goes in the background", emptyList<String>(), h.transport.paths)
        assertEquals("other-phone", h.onLine { it.installId })
        h.starts.open()
        h.settle()
        assertEquals(0, h.installs.size)
        assertEquals("other-phone", h.transport.sentTo(EVENTS).single().json["install_id"])
    }

    @Test
    fun `without the phone's own time only events name what a backup may have brought`() {
        restore()
        val whole = h.device.appInfoValue
        h.device.appInfoValue = whole.copy(firstInstallTime = null)
        h.device.referrers += Store.GOOGLE_PLAY to StoreReferrer(ReferrerStatus.OK, referrer = "utm_source=x")
        fun launch() {
            h.start(Harness.config().collect(emptySet()).build())
            h.openWith("https://demo.adto.app/spring")
            h.settle()
        }
        launch()
        assertNull(h.now { Adto.getAttributionData() })
        assertEquals("nothing was asked", 0, h.transport.sentTo("/api/v1/attribution").size)
        assertEquals(listOf<Any?>(null), h.transport.sentTo(OPENS).map { it.json["install_id"] })
        assertEquals(emptyList<Any>(), h.claims)
        assertEquals(0, h.device.reads.count { it == "storeReferrers" })

        // The next start hears it, and this install is registered.
        h.relaunch()
        h.device.appInfoValue = whole
        launch()
        assertEquals(1, h.installs.size)
        assertEquals(INSTALL_ID, h.onLine { it.install.installId })
    }

    @Test
    fun `a no while the last process's try is waited for stops that too`() {
        save("pending", 1, begunMsAgo = 10_000)
        h.device.hold("appInfo")
        h.open()
        // The settings wait for that read as well, but only 2.5 s. Then the try begins.
        h.advance(2600)
        h.setEnabled(false)
        h.settle()
        h.advance(3_600_000)
        assertEquals("pending", h.savedInstall!!["status"])
        assertEquals(1L, h.savedInstall!!["attempt"])
    }

    @Test
    fun `an install that another version gave up on is tried again while it is young`() {
        save("abandoned", 10, begunMsAgo = 2 * 86_400_000L, more = ""","last_error":"AdtoError: Network error: ClientException with SocketException: Failed host lookup: 'api.adto.app'"""")
        h.open()
        assertEquals(11L, h.installs.single()["attempt"])
        assertEquals("dns", h.installs.single()["previous_error"])
    }

    @Test
    fun `an install that is given up stays so, whoever asks`() {
        save("failed", 3, begunMsAgo = 14 * 86_400_000L)
        h.open()
        assertEquals("abandoned", h.savedInstall!!["status"])
        h.advance(3_600_000)
        flush()
        h.starts.comeBack()
        h.onLine { it.install.retry(force = true) }
        h.setEnabled(false)
        h.setEnabled(true)
        h.advance(3_600_000)
        assertEquals(0, h.installs.size)
        assertEquals("the events go", 1, h.transport.sentTo(EVENTS).size)
    }

    @Test
    fun `a process that ends in any step on the disk registers one install, under one id`() {
        val whole = installHarness().also { it.open() }.storage.operations
        for (n in 1..whole) {
            val h = installHarness()
            val ids = mutableSetOf<Any?>()
            // What is sent after the cut comes from a process that is over.
            h.transport.answer = { sent -> if (sent.path == INSTALLS && h.storage.operations < n) ids += sent.json["install_attempt_id"]; null }
            h.storage.cutOperation = n
            h.open()
            h.clock.wallShiftMs = 100_000
            h.reopen()
            h.installs.mapTo(ids) { it["install_attempt_id"] }
            val at = "$n: ${h.storage.log[n - 1]}"
            assertEquals(at, 1, ids.size)
            assertEquals(at, "tracked", h.savedInstall!!["status"])
            assertEquals(at, INSTALL_ID, h.onLine { it.state.installId })
            h.reopen()
            assertEquals(at, 0, h.installs.size)
        }
    }

    @Test
    fun `a phone that saves nothing registers once in each process`() {
        h.storage.failWrites += StateFile.entries
        h.open()
        h.advance(3_600_000)
        h.starts.comeBack()
        h.settle()
        assertEquals(1, h.installs.size)
        assertEquals(INSTALL_ID, h.onLine { it.installId })
    }
}
