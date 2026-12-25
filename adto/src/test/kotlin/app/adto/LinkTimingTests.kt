package app.adto

import android.content.Intent
import app.adto.device.Hardware
import app.adto.internal.CallbackReply
import app.adto.internal.SDK_VERSION
import app.adto.internal.TransportFailure
import app.adto.internal.asObject
import app.adto.testing.CLICKS
import app.adto.testing.FakeAppStarts
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.OPENS
import app.adto.testing.PING
import app.adto.testing.linkHarness
import app.adto.testing.listen
import app.adto.testing.open
import app.adto.testing.openWith
import app.adto.testing.reported
import app.adto.testing.slugs
import app.adto.testing.tap
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the click of a link says, what the server is asked about it, and when each of them is sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkTimingTests {
    private val spring = "https://demo.adto.app/spring"
    private val both = listOf("clicks spring", "app-opens spring")
    private val settingsPath = "/api/v1/sdk-config"
    private val resolvePath = "/api/v1/resolve/demo/spring"

    private val Harness.clicks get() = transport.sentTo(CLICKS).map { it.json }

    // --- the click ---

    @Test
    fun `every field of a click, with the device tier and without it`() {
        for (hasTier in listOf(true, false)) {
            val h = linkHarness()
            h.start(Harness.config().collect(if (hasTier) null else emptySet()).build())
            val intent = FakeAppStarts.link("$spring?adto_click=abcdefgh1234&utm_source=mail")
                .putExtra(Intent.EXTRA_REFERRER_NAME, "android-app://com.example.mail")
            val activity = h.starts.activityCreated(intent)
            h.advance(3000)
            h.starts.started(activity)
            h.settle()
            val click = h.clicks.single()
            val session = click["session_id"] as String
            assertTrue(session, Regex("1798192803000_[0-9]{1,4}").matches(session))
            val device = if (hasTier) mapOf("device_id" to "0123456789abcdef", "device_model" to "Pixel 9") else emptyMap()
            assertEquals(
                mapOf(
                    "slug" to "spring",
                    "click_id" to "abcdefgh1234",
                    "device_type" to "mobile",
                    "platform" to "android",
                    "is_mobile_app" to true,
                    "language" to "en_US",
                    "os_version" to "15",
                    "client_click_time" to "2026-12-25T10:00:00.000Z",
                    "launch_referrer" to "android-app://com.example.mail",
                    "metadata" to mapOf("sdk_version" to SDK_VERSION, "timestamp" to "2026-12-25T10:00:03.000Z"),
                    "link_params" to mapOf("adto_click" to "abcdefgh1234"),
                    "utm_source" to "mail",
                ) + device,
                click - "session_id",
            )
            if (!hasTier) assertEquals(emptyList<String>(), h.device.reads.filter { it == "deviceId" || it == "hardware" })
        }
    }

    @Test
    fun `a click with nothing but the link`() {
        val h = linkHarness()
        h.device.deviceIdValue = null
        h.device.hardwareValue = Hardware(null, null, null, null, isPhysical = null)
        h.device.osVersionValue = null
        h.device.languageValue = null
        h.start()
        h.tap(spring)
        h.starts.open()
        h.settle()
        assertEquals(
            setOf("slug", "device_type", "platform", "is_mobile_app", "session_id", "client_click_time", "metadata"),
            h.clicks.single().keys,
        )
    }

    @Test
    fun `the click report carries the adto and utm values, never the rest of the URL`() {
        val h = linkHarness()
        h.open()
        h.tap(
            "$spring?adto_campaign=chat&utm_source=mail&email=ana%40example.com&utm_term=a%2Bb+c%2520d&utm_own=1" +
                "&adto_label=%C3%A4&adto_label=last&UTM_medium=x#top",
        )
        h.settle()
        val click = h.clicks.single()
        assertEquals(mapOf("adto_campaign" to "chat", "adto_label" to "last"), click["link_params"])
        assertEquals("decoded once", "a+b c%20d", click["utm_term"])
        assertEquals(setOf("utm_source", "utm_term", "utm_own"), click.keys.filter { it.startsWith("utm", ignoreCase = true) }.toSet())
        val text = h.transport.sentTo(CLICKS).single().text
        for (word in listOf("email", "example.com", "top", "https", "UTM")) assertFalse(word, word in text)
    }

    @Test
    fun `a click is still sent when a read of the phone hangs or breaks`() {
        for ((read, field) in listOf("deviceId" to "device_id", "hardware" to "device_model")) for (breaks in listOf(false, true)) {
            val h = linkHarness()
            if (breaks) h.device.failures[read] = SecurityException() else h.device.hold(read)
            h.start()
            h.openWith(spring)
            h.settle()
            if (!breaks) {
                h.advance(1499)
                assertEquals(emptyList<Any>(), h.clicks)
                h.advance(1)
            }
            assertEquals("$read $breaks", setOf("device_id", "device_model") - field, h.clicks.single().keys.filter { it.startsWith("device_") }.toSet() - "device_type")
        }
    }

    @Test
    fun `the log names no link when a report is refused`() {
        val h = linkHarness()
        h.transport.answer = {
            if (it.path == CLICKS || it.path == OPENS) Answer(410, """{"error":{"code":"link_paused","message":"spring of demo"}}""") else null
        }
        h.start(Harness.config().debugLogging(true).build())
        h.openWith(spring)
        h.settle()
        assertEquals(2, h.log.debugged.count { "410 link_paused" in it })
        for (line in h.log.debugged + h.log.warnings) {
            for (word in listOf("spring", "demo", "adto.app", "0123456789abcdef")) assertFalse(line, word in line)
        }
    }

    // --- where it leads ---

    @Test
    fun `the question where a link leads names nobody`() {
        val h = linkHarness()
        val heard = h.listen()
        h.start()
        h.openWith("https://demo.adto.app/a%20b%3Fc?utm_source=x")
        h.settle()
        val request = h.transport.sent.single { "/resolve/" in it.path }
        assertEquals("GET /api/v1/resolve/demo/a%20b%3Fc", "$request")
        assertEquals("", request.query)
        assertEquals(listOf("User-Agent"), request.request.headers.map { it.first })
        assertNull(request.request.body)
        assertEquals("https://example.com/s", heard.single().linkResolution?.target)
    }

    @Test
    fun `a link that the server does not explain reaches the app without a resolution, and at once`() {
        val answers = listOf(
            Answer(404, "{}"), Answer(200, "{}"), Answer(200, ""), Answer(200, "<html>"),
            Answer(0, "", failure = TransportFailure.DNS),
            Answer(200, Fixtures.wire("resolution"), fromServer = false),
        )
        for (answer in answers) {
            val h = linkHarness()
            val heard = h.listen()
            h.transport.answer = { if (it.path == resolvePath) answer else null }
            h.start()
            h.openWith(spring)
            h.settle()
            val at = "${answer.status} ${answer.body} ${answer.fromServer}"
            assertEquals(at, listOf("spring"), heard.slugs)
            assertNull(at, heard.single().linkResolution)
            assertNull(at, heard.single().error)
            assertEquals(at, both, h.reported)
        }
    }

    @Test
    fun `the app waits for no report`() {
        val h = linkHarness()
        val heard = h.listen()
        for (path in listOf(CLICKS, OPENS)) h.transport.hold(path)
        for (read in listOf("deviceId", "hardware")) h.device.hold(read)
        h.start()
        h.openWith(spring)
        h.settle()
        assertEquals(listOf("spring"), heard.slugs)
        assertNotNull(heard.single().linkResolution)
    }

    @Test
    fun `a link that is no text as it should be is reported as it came`() {
        val h = linkHarness()
        h.open()
        h.tap("https://demo.adto.app/bad?utm_source=%FF&adto_label=%")
        h.tap("https://demo.adto.app/good")
        h.settle()
        assertEquals(listOf("bad", "good"), h.reported.filter { "clicks" in it }.map { it.substringAfter(' ') })
        assertEquals("%FF", h.clicks.first()["utm_source"])
    }

    // --- the account's own domain ---

    private val own = Harness.config().linkDomains(listOf("go.acme.app"))

    @Test
    fun `a link from before the yes and one that arrives while the yes waits are reported in the order they came`() {
        for (settings in listOf("arrive", "fail", "never")) {
            val h = linkHarness()
            when (settings) {
                "arrive" -> h.transport.answer(settingsPath, Fixtures.wire("sdk-config"))
                "fail" -> h.transport.answer(settingsPath, 503, "{}")
            }
            val hold = h.transport.hold(settingsPath)
            h.start(own.enabled(false).build())
            h.starts.open()
            h.tap("https://go.acme.app/older")
            h.settle()
            h.setEnabled(true)
            h.settle()
            // Its name is known at once. That of the older one is not.
            h.tap("https://demo.adto.app/newer")
            h.settle()
            assertEquals(settings, emptyList<String>(), h.reported)
            if (settings != "never") hold.release()
            h.advance(10_000)
            assertEquals(settings, listOf("clicks older", "app-opens older", "clicks newer", "app-opens newer"), h.reported)
            assertEquals(settings, "newer", h.onLine { it.state.lastOpen }?.slug)
            val account = if (settings == "arrive") "acme" else ""
            assertEquals(settings, listOf(account, "demo"), h.transport.sentTo(OPENS).map { it.json["username"] })
        }
    }

    // --- a wrong clock ---

    /** The server refuses a signature that is too old or too new, and no other answer tells the time first. */
    private fun wrongClock(aheadMs: Long) = linkHarness().also { h ->
        h.transport.serverAheadMs = aheadMs
        h.transport.answer = { sent ->
            val signedAt = sent.header("x-adto-timestamp")?.toLong()?.times(1000)
            if (signedAt != null && abs(signedAt - h.clock.wallMs() - aheadMs) > 1_800_000) Answer(401, """{"error":{"code":"stale_timestamp"}}""") else null
        }
        for (path in listOf(INSTALLS, PING, resolvePath, settingsPath)) h.transport.hold(path)
    }

    @Test
    fun `reports that the server refused for the clock are sent once more, as they were`() {
        for (aheadMs in listOf(-5 * 3_600_000L, 5 * 3_600_000L)) {
            val h = wrongClock(aheadMs)
            h.start()
            h.openWith(spring)
            h.advance(2500)
            for (path in listOf(CLICKS, OPENS)) {
                val sent = h.transport.sentTo(path)
                assertEquals(path, 2, sent.size)
                assertEquals(path, sent[0].text, sent[1].text)
                assertEquals(path, listOf(0L, aheadMs / 1000), sent.map { it.header("x-adto-timestamp")!!.toLong() - it.atMs / 1000 })
            }
        }
    }

    @Test
    fun `another refusal is not sent again`() {
        val h = linkHarness()
        h.transport.answer = { if (it.path == CLICKS || it.path == OPENS) Answer(401, """{"error":{"code":"invalid_signature"}}""") else null }
        h.start()
        h.openWith(spring)
        h.advance(600_000)
        assertEquals(both, h.reported)
    }

    @Test
    fun `a report that the server refused for the clock is not sent again after a no`() {
        for (thenYes in listOf(false, true)) for (path in listOf(CLICKS, OPENS)) {
            val h = wrongClock(5 * 3_600_000)
            val answer = h.transport.hold(path)
            h.start()
            h.openWith(spring)
            h.advance(2500)
            assertEquals(1, answer.waiting)
            h.setEnabled(false)
            if (thenYes) h.setEnabled(true)
            h.settle()
            answer.release()
            h.settle()
            assertEquals("$path $thenYes", 1, h.transport.sentTo(path).size)
        }
    }

    // --- a no ---

    @Test
    fun `nothing is reported after a no at any moment, also not after a yes or two`() {
        for (answers in listOf(listOf(false), listOf(false, true), listOf(false, true, true))) {
            var atTheNo = 0
            var steps = 0
            // Until the no comes after all of them: the click, the open and the question where the link leads.
            while (atTheNo < 3) {
                val h = linkHarness()
                h.open()
                h.transport.sent.clear()
                val heard = h.listen()
                h.tap(spring)
                h.onLineAfter(steps) { core ->
                    answers.forEach { core.setEnabled(it, CallbackReply(h.main, null)) }
                    atTheNo = h.transport.sent.size
                }
                h.advance(10_000)
                val at = "$answers after $steps turns"
                val late = h.transport.sent.drop(atTheNo).map { it.path }
                assertEquals(at, emptyList<String>(), late.filter { it == CLICKS || it == OPENS || it == resolvePath })
                assertEquals(at, listOf("spring"), heard.slugs)
                assertNull(at, h.onLine { it.state.lastOpen })
                steps++
                assertTrue("the work never ended", steps < 100)
            }
            assertTrue("$steps", steps > 5)
        }
    }

    @Test
    fun `a no during a read of the phone ends the reports`() {
        for (read in listOf("deviceId", "hardware", "appInfo")) for (thenYes in listOf(false, true)) {
            val h = linkHarness()
            h.open()
            h.end()
            h.device.hold(read)
            h.start()
            h.openWith(spring)
            h.advance(1000)
            val before = h.reported
            h.setEnabled(false)
            if (thenYes) h.setEnabled(true)
            h.settle()
            h.device.release(read)
            h.advance(10_000)
            assertEquals("$read $thenYes", before, h.reported)
            assertTrue("$read $thenYes", before.size < 2)
        }
    }
}
