package app.adto

import app.adto.internal.MAX_LINK_BYTES
import app.adto.internal.TransportFailure
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import java.util.Date
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app's own calls about links. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkApiTests {
    private val links = "/api/v1/links"
    private val referrals = "/api/v1/referral-links"
    private val resolve = "/api/v1/resolve/demo/spring"

    private val thisApp = """"package_name":"com.example.app","platform":"android""""

    private fun request(slug: String = "spring") = AdtoLinkRequest.Builder(slug)

    /** A server that does what it is asked, and an SDK that has not started. */
    private fun harness() = Harness().apply {
        transport.answer(links, 201, Fixtures.wire("link"))
        transport.answer(referrals, 201, Fixtures.wire("link"))
        transport.answer("/api/v1/resolve/*", Fixtures.wire("resolution"))
    }

    private fun started() = harness().apply {
        start()
        settle()
    }

    private val calls: List<Pair<String, suspend () -> Any>> = listOf(
        links to { Adto.createLink(request().build()) },
        referrals to { Adto.createReferralLink("alice") },
        resolve to { Adto.resolveLink("demo", "spring") },
    )

    private fun Harness.errorOf(call: suspend () -> Any) = call(call).also { settle() }.error as AdtoError

    // --- what is sent ---

    @Test
    fun `every field of a new link`() {
        val h = started()
        val link = h.now {
            Adto.createLink(
                request()
                    .target("https://example.com/s")
                    .metadata(mapOf("screen" to "sale", "n" to 3, "price" to 9.5, "tags" to listOf("a", null, Double.NaN), "day" to Date(1_798_192_800_000), "none" to Double.NaN, "null" to null))
                    .appId("app")
                    .iosDeepLinkPath("products/42").androidDeepLinkPath("products/43")
                    .iosRedirectUrl("https://example.com/ios").androidRedirectUrl("https://example.com/android").fallbackUrl("https://example.com/web")
                    .ogTitle("Title").ogDescription("Text").ogImageUrl("https://example.com/i.png")
                    .label("l").campaign("c").adgroup("a").creative("v")
                    .build(),
            )
        }
        assertEquals("https://acme.adto.app/spring", link.url)
        assertEquals(mapOf("screen" to "sale"), link.metadata)
        val sent = h.transport.sent.single()
        assertEquals("POST $links", "$sent")
        assertEquals(
            mapOf(
                "slug" to "spring", "target" to "https://example.com/s", "app_id" to "app",
                "metadata" to mapOf("screen" to "sale", "n" to 3L, "price" to 9.5, "tags" to listOf("a", null, null), "day" to "2026-12-25T10:00:00.000Z", "null" to null),
                "ios_deep_link_path" to "products/42", "android_deep_link_path" to "products/43",
                "ios_redirect_url" to "https://example.com/ios", "android_redirect_url" to "https://example.com/android",
                "fallback_url" to "https://example.com/web",
                "og_title" to "Title", "og_description" to "Text", "og_image_url" to "https://example.com/i.png",
                "label" to "l", "campaign" to "c", "adgroup" to "a", "creative" to "v",
                "package_name" to "com.example.app", "platform" to "android",
            ),
            sent.json,
        )
        assertEquals("Bearer ${Harness.API_KEY}", sent.header("Authorization"))
        assertNotNull(sent.header("x-adto-signature"))
    }

    @Test
    fun `what the app does not set is not sent, and what it sets to nothing is`() {
        val h = started()
        h.now { Adto.createLink(request().build()) }
        h.now { Adto.createLink(request("summer").metadata(emptyMap()).label("").build()) }
        assertEquals(listOf("""{"slug":"spring",$thisApp}""", """{"slug":"summer","metadata":{},"label":"",$thisApp}"""), h.transport.sent.map { it.text })
    }

    @Test
    fun `createReferralLink accepts the existing link (200)`() {
        for ((status, campaign) in listOf(201 to null, 200 to "c")) {
            val h = started()
            h.transport.answer(referrals, status, Fixtures.wire("link"))
            assertEquals("spring", h.now { Adto.createReferralLink("alice", campaign) }.slug)
            assertEquals(listOf("POST $referrals"), h.transport.paths)
            val body = mapOf("customer_id" to "alice", "package_name" to "com.example.app", "platform" to "android")
            assertEquals(if (campaign == null) body else body + ("campaign" to campaign), h.transport.sent.single().json)
        }
    }

    @Test
    fun `a new link does not name the app when the phone does not say it in time`() {
        val bodies = mapOf(links to mapOf("slug" to "spring"), referrals to mapOf("customer_id" to "alice"))
        for ((path, call) in calls.filter { it.first in bodies }) for (breaks in listOf(false, true)) {
            val h = harness()
            if (breaks) h.device.failures["appInfo"] = SecurityException() else h.device.hold("appInfo")
            h.start()
            val running = h.call(call)
            h.settle()
            if (!breaks) {
                h.advance(1499)
                assertEquals(path, emptyList<String>(), h.transport.paths)
                h.advance(1)
            }
            assertNotNull(running.result)
            assertEquals("$path $breaks", bodies[path], h.transport.sent.single().json)
        }
    }

    @Test
    fun `resolving a link names nobody, and a name cannot leave its place in the address`() {
        val h = started()
        val resolution = h.now { Adto.resolveLink("a/b", "ä?&..") }
        assertEquals(mapOf("screen" to "sale"), resolution.metadata)
        val sent = h.transport.sent.single()
        assertEquals("GET /api/v1/resolve/a%2Fb/%C3%A4%3F%26..", "$sent")
        assertEquals(listOf("User-Agent"), sent.request.headers.map { it.first })
        assertNull(sent.request.body)
    }

    // --- when ---

    @Test
    fun `the calls need no screen and no consent`() {
        for (choice in listOf("on", "waiting", "no")) for ((path, call) in calls) {
            val h = harness()
            h.start(Harness.config().enabled(choice != "waiting").build())
            if (choice == "no") h.setEnabled(false)
            h.now(call)
            assertEquals(choice, listOf(path), h.transport.sent.map { it.path })
        }
    }

    @Test
    fun `a no does not stop them`() {
        for ((path, call) in calls) for (hasLeft in listOf(false, true)) {
            val h = started()
            val hold = if (hasLeft) h.transport.hold(path) else h.transport.holdBeforeSend(path)
            val running = h.call(call)
            h.settle()
            h.setEnabled(false)
            h.settle()
            assertFalse(running.isDone)
            hold.release()
            h.settle()
            assertNotNull(running.result)
            assertEquals(path, 1, h.transport.sentTo(path).size)
        }
    }

    @Test
    fun `a caller that is cancelled is let go, and the next call works`() {
        for ((path, call) in calls) {
            val h = started()
            val answer = h.transport.hold(path)
            val running = h.call(call)
            h.settle()
            running.cancel()
            h.settle()
            assertTrue(running.error is CancellationException)
            answer.release()
            assertNotNull(h.now(call))
        }
    }

    // --- errors ---

    @Test
    fun `the app gets the reason of the server, and the log does not`() {
        for ((path, call) in calls) {
            val h = harness()
            h.start(Harness.config().debugLogging(true).build())
            h.transport.answer(path, 403, """{"error":{"code":"insufficient_scope","message":"alice may not"}}""", mapOf("retry-after" to "2"))
            val error = h.errorOf(call)
            assertEquals(path, AdtoError.Type.API, error.type)
            assertEquals(path, 403, error.statusCode)
            assertEquals(path, "insufficient_scope", error.code)
            assertEquals(path, "alice may not", error.message)
            assertEquals(path, "r-1", error.requestId)
            assertEquals(path, 1, h.transport.sent.size)
            assertEquals(path, 1, h.log.debugged.count { "insufficient_scope" in it })
            for (line in h.log.debugged + h.log.warnings) for (word in listOf("alice", "spring")) assertFalse(line, word in line)
        }
    }

    @Test
    fun `every other end is an error too, with nothing of the call in it`() {
        for ((path, call) in calls) {
            val good = if (path == links) 201 else 200
            val link = Fixtures.wire(if (path == resolve) "resolution" else "link")
            val ends = listOf(
                Answer(0, "", failure = TransportFailure.CONNECTION) to AdtoError.Type.NETWORK,
                Answer(0, "", failure = TransportFailure.TIMEOUT) to AdtoError.Type.NETWORK,
                Answer(500, "{}") to AdtoError.Type.API,
                Answer(good, "{}") to AdtoError.Type.UNKNOWN,
                Answer(good, "<html>") to AdtoError.Type.UNKNOWN,
                Answer(good, link, fromServer = false) to AdtoError.Type.NETWORK,
                Answer(if (path == links) 200 else 202, link) to AdtoError.Type.API,
            )
            for ((answer, type) in ends) {
                val h = started()
                h.transport.answer = { answer }
                val error = h.errorOf(call)
                assertEquals("$path ${answer.status} ${answer.body}", type, error.type)
                for (word in listOf("alice", "spring", "adto.app")) assertFalse(error.message!!, word in error.message!!)
            }
        }
    }

    @Test
    fun `a call ends after thirty seconds`() {
        for ((path, call) in calls) {
            val h = started()
            h.transport.hold(path)
            val running = h.call(call)
            h.advance(29_999)
            assertFalse(running.isDone)
            h.advance(1)
            assertEquals(AdtoError.Type.NETWORK, (running.error as AdtoError).type)
        }
    }

    @Test
    fun `a call that was refused for the clock is sent once more`() {
        val h = started()
        h.transport.serverAheadMs = 5 * 3_600_000
        h.transport.answer = { sent ->
            val signedAt = sent.header("x-adto-timestamp")!!.toLong() * 1000
            if (abs(signedAt - h.clock.wallMs()) < 3_600_000) Answer(401, """{"error":{"code":"stale_timestamp"}}""") else null
        }
        assertEquals("spring", h.now { Adto.createLink(request().build()) }.slug)
        assertEquals(2, h.transport.sent.size)
    }

    // --- data that cannot be sent ---

    @Test
    fun `a link whose data cannot be sent whole is an error, and is not sent`() {
        val h = started()
        val self = mutableMapOf<String, Any?>("a" to 1).also { it["self"] = it }
        val requests = mapOf(
            "text" to request().metadata(mapOf("a" to "x".repeat(MAX_LINK_BYTES))),
            "another field" to request().ogDescription("x".repeat(MAX_LINK_BYTES)),
            "in itself" to request().metadata(self),
            "throws" to request().metadata(mapOf("ok" to 1, "a" to Iterable<Int> { error("bad value") })),
            "deep" to request().metadata(mapOf("a" to (1..40).fold<Int, Any>(1) { inner, _ -> listOf(inner) })),
        )
        for ((name, request) in requests) {
            val error = h.errorOf { Adto.createLink(request.build()) }
            assertEquals(name, AdtoError.Type.CONFIGURATION, error.type)
            assertEquals(name, "Failed to create link: its data could not be read, is too large or is nested too deep", error.message)
        }
        assertEquals(emptyList<String>(), h.transport.paths)
        // The app corrects it in the same builder.
        assertEquals("spring", h.now { Adto.createLink(requests["in itself"]!!.metadata(mapOf("a" to 1)).build()) }.slug)
        assertNotNull(h.now { Adto.createLink(requests["deep"]!!.metadata(null).build()) })
    }

    @Test
    fun `an error about the data comes at once, and does not wait for the phone`() {
        val h = harness()
        h.device.hold("appInfo")
        h.start()
        h.settle()
        val error = h.errorOf { Adto.createLink(request().metadata(mapOf("a" to "x".repeat(2 * MAX_LINK_BYTES), "b" to 1)).build()) }
        assertEquals(AdtoError.Type.CONFIGURATION, error.type)
    }

    @Test
    fun `the limit is that of the whole request, to the last byte`() {
        val h = started()
        val around = """{"slug":"spring","metadata":{"a":""},$thisApp}""".length
        fun of(text: String) = request().metadata(mapOf("a" to text)).build()
        h.now { Adto.createLink(of("x".repeat(MAX_LINK_BYTES - around))) }
        assertEquals(MAX_LINK_BYTES, h.transport.sent.single().text.length)
        h.errorOf { Adto.createLink(of("x".repeat(MAX_LINK_BYTES - around + 1))) }
        // Longer as JSON than in the memory of the app.
        h.errorOf { Adto.createLink(of("\u0001".repeat(MAX_LINK_BYTES / 2))) }
        h.errorOf { Adto.createLink(of("é".repeat(MAX_LINK_BYTES / 2))) }
        assertEquals(1, h.transport.sent.size)
    }
}
