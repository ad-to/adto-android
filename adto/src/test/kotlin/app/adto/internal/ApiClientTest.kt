package app.adto.internal

import app.adto.Adto
import app.adto.AdtoConfig
import app.adto.AdtoError
import app.adto.testing.FakeClock
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.FakeTransport.Hold
import app.adto.testing.Harness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApiClientTest {
    private val h = Harness()
    private val api by lazy {
        h.start()
        h.onLine { it.api }
    }

    private val post = ApiRequest("POST", "/api/v1/links", "Failed to create link", accept = setOf(200, 201), body = { mapOf("slug" to "x/é") })
    private val report = ApiRequest("POST", "/api/v1/clicks", "Failed to report", body = { mapOf("slug" to "x") })

    private fun errorOf(block: suspend () -> Any?): AdtoError {
        val call = h.call(block)
        h.settle()
        return call.error as AdtoError
    }

    @Test
    fun `a request says who sends it and is signed`() {
        h.transport.answer(post.path, 201, """{"id":"1"}""")
        assertEquals(mapOf("id" to "1"), h.now { api.ask(post) }.body)
        val sent = h.transport.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("https://api.adto.app/api/v1/links", sent.request.url)
        assertEquals("""{"slug":"x/é"}""", sent.text)
        assertEquals("application/json", sent.header("Content-Type"))
        assertEquals("Bearer ${Harness.API_KEY}", sent.header("Authorization"))
        assertEquals("adto-android/$SDK_VERSION", sent.header("x-adto-sdk"))
        assertEquals("adto-android/$SDK_VERSION", sent.header("User-Agent"))
        val expected = signatureHeaders(Harness.API_KEY, sent.request.body!!, h.clock.wallMs()).toMap()
        assertEquals(expected["x-adto-signature"], sent.header("x-adto-signature"))
        assertEquals(expected["x-adto-timestamp"], sent.header("x-adto-timestamp"))
        assertEquals(30_000L, sent.request.timeoutMs)
    }

    @Test
    fun `without a body it signs an empty one and names no type`() {
        h.now { api.ask(ApiRequest("GET", "/api/v1/attribution?device_id=1", "Failed")) }
        val sent = h.transport.sent.single()
        assertNull(sent.request.body)
        assertNull(sent.header("Content-Type"))
        assertEquals(signatureHeaders(Harness.API_KEY, ByteArray(0), h.clock.wallMs()).toMap()["x-adto-signature"], sent.header("x-adto-signature"))
    }

    @Test
    fun `a public request names neither the app nor the SDK's key`() {
        h.now { api.ask(ApiRequest("GET", "/api/v1/resolve/demo/x", "Failed", signed = false)) }
        assertEquals(listOf("User-Agent" to "adto-android/$SDK_VERSION"), h.transport.sent.single().request.headers)
    }

    @Test
    fun `goes to the address the app set, and to AdTo without one`() {
        fun url(base: String?) = AdtoConfig.Builder("k").baseUrl(base).build().apiUrl
        fun root(base: String?, root: String?) = AdtoConfig.Builder("k").baseUrl(base).linkRootDomain(root).build().linkRoot
        assertEquals("https://api.adto.app", url(null))
        assertEquals("https://api.adto.app", url("  "))
        assertEquals("https://x.example.com/a", url(" https://x.example.com/a// "))
        assertEquals("adto.app", root(null, null))
        assertEquals("the host of the address", null, root("https://x.example.com", " "))
        assertEquals("example.com", root("https://x.example.com", "example.com."))
    }

    @Test
    fun `an answer with an error becomes one, with the pause the server asks for`() {
        h.transport.serverAheadMs = 3_600_000
        // On the server's clock, one minute from now.
        h.transport.answer(post.path, 429, """{"error":{"code":"rate_limited","message":"Slow down"}}""", mapOf("retry-after" to "Fri, 25 Dec 2026 11:01:00 GMT"))
        val error = errorOf { api.ask(post) }
        assertEquals(AdtoError.Type.API, error.type)
        assertEquals("Slow down", error.message)
        assertEquals(429, error.statusCode)
        assertEquals("rate_limited", error.code)
        assertEquals("r-1", error.requestId)
        assertEquals(60_000L, error.details?.get("retry_after_ms"))

        h.transport.answer(post.path, 503, "<html>")
        assertEquals("Failed to create link (HTTP 503)", errorOf { api.ask(post) }.message)
    }

    @Test
    fun `the date of a pause counts from the date of the answer it is in`() {
        fun pause(vararg headers: Pair<String, String>) =
            apiError(HttpResponse(503, mapOf("retry-after" to "Fri, 25 Dec 2026 11:01:00 GMT", *headers), ByteArray(0)), "Failed", FakeClock.START_MS)
                .details?.get("retry_after_ms")
        // From a proxy, whose clock the SDK does not learn from.
        assertEquals(60_000L, pause("date" to "Fri, 25 Dec 2026 11:00:00 GMT"))
        assertEquals("without a date, from now", 3_660_000L, pause())
        assertEquals("nor from one that is none", 3_660_000L, pause("date" to "today"))
    }

    @Test
    fun `an answer that is no JSON is an error, of the server or of something in between`() {
        // Java does not say when an answer is shorter than it should be.
        for (text in listOf("<html>", """{"id":"1","slug":""", "[]")) {
            h.transport.answer = { Answer(200, text) }
            val unread = errorOf { api.ask(post) }
            assertEquals(AdtoError.Type.UNKNOWN, unread.type)
            assertEquals("Failed to create link: the answer could not be read", unread.message)
            assertEquals(200, unread.statusCode)
            assertEquals("r-${h.transport.sent.size}", unread.requestId)

            h.transport.answer = { Answer(200, text, fromServer = false) }
            val portal = errorOf { api.ask(post) }
            assertEquals(AdtoError.Type.NETWORK, portal.type)
            assertEquals("Failed to create link: the answer is not from AdTo", portal.message)
            assertNull(portal.statusCode)
        }
        h.transport.answer = null
        h.transport.answer(post.path, "")
        assertEquals(emptyMap<String, Any?>(), h.now { api.ask(post) }.body)
        // Not even an empty one says that the request arrived.
        h.transport.answer = { Answer(200, "", fromServer = false) }
        assertEquals("Failed to create link: the answer is not from AdTo", errorOf { api.ask(post) }.message)
    }

    @Test
    fun `an answer says whether it is from AdTo`() {
        for (fromServer in listOf(true, false)) {
            h.transport.answer = { Answer(200, """{"id":"1"}""", fromServer = fromServer) }
            assertEquals(fromServer, h.now { api.ask(post) }.isFromAdto)
        }
    }

    @Test
    fun `the time limit ends the call`() {
        h.transport.hold(post.path)
        val call = h.call { api.ask(ApiRequest("POST", post.path, "Failed to create link", timeoutMs = 4000)) }
        h.advance(3999)
        assertTrue(!call.isDone)
        h.advance(1)
        val error = call.error as AdtoError
        assertEquals("Failed to create link: request timed out", error.message)
        assertEquals(AdtoError.Type.NETWORK, error.type)
    }

    @Test
    fun `the permit of a request that never left is closed`() {
        api
        h.transport.holdBeforeSend(report.path)
        val call = h.call { api.report(report, generation = 0) }
        h.settle()
        assertTrue(h.transport.permits.single().isOpen)
        h.advance(report.timeoutMs)
        assertEquals(AdtoError.Type.NETWORK, (call.error as AdtoError).type)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertTrue(h.transport.permits.single().isRevoked)
    }

    // --- after an opt-out ---

    @Test
    fun `an opt-out between the permit and the request stops it`() {
        api
        val hold = h.transport.holdBeforeSend(report.path)
        val call = h.call { api.report(report, generation = 0) }
        h.settle()
        assertEquals("it is about to be sent", 1, hold.waiting)
        h.now { Adto.setEnabled(false) }
        hold.release()
        h.settle()
        assertNull(call.result)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals(1, h.transport.refused)
    }

    @Test
    fun `an opt-out after the request left does not lose its answer`() {
        api
        val hold = h.transport.hold(report.path)
        val call = h.call { api.report(report, generation = 0) }
        h.settle()
        h.now { Adto.setEnabled(false) }
        hold.release()
        h.settle()
        assertNotNull(call.result)
        assertEquals(1, h.transport.sent.size)
    }

    @Test
    fun `work from before an opt-out sends nothing and builds nothing`() {
        api
        h.now { Adto.setEnabled(false) }
        h.now { Adto.setEnabled(true) }
        val old = ApiRequest("POST", report.path, "Failed", body = { throw AssertionError("built") })
        assertNull(h.now { api.report(old, generation = 0) })
        assertNotNull(h.now { api.report(report, generation = 1) })
        assertEquals(1, h.transport.sent.size)
    }

    @Test
    fun `what the app asks for is sent also when collection is off`() {
        api
        h.now { Adto.setEnabled(false) }
        h.now { api.ask(post) }
        assertEquals(1, h.transport.sent.size)
    }

    // --- a second send for the clock ---

    private val refused = Answer(401, """{"error":{"code":"stale_timestamp","message":"old"}}""")

    @Test
    fun `an opt-out while the clock refusal is on its way stops the second send`() {
        api
        h.transport.serverAheadMs = 3 * 3_600_000
        h.transport.answer = { refused }
        val hold = h.transport.hold(report.path)
        val call = h.call { api.report(report, generation = 0) }
        h.settle()
        h.now { Adto.setEnabled(false) }
        hold.release()
        h.settle()
        assertNull(call.result)
        assertEquals(1, h.transport.sent.size)
    }

    @Test
    fun `an opt-out right before the second send stops it`() {
        api
        h.transport.serverAheadMs = 3 * 3_600_000
        // The first one passes; the second one is held.
        lateinit var hold: Hold
        h.transport.answer = {
            hold = h.transport.holdBeforeSend(report.path)
            refused
        }
        val call = h.call { api.report(report, generation = 0) }
        h.settle()
        assertEquals(1, hold.waiting)
        h.now { Adto.setEnabled(false) }
        hold.release()
        h.settle()
        assertNull(call.result)
        assertEquals(1, h.transport.sent.size)
    }

    @Test
    fun `the second send has only the time that is left`() {
        api
        h.transport.serverAheadMs = 3 * 3_600_000
        h.transport.answer = { refused }
        val hold = h.transport.hold(report.path)
        val call = h.call { api.report(report, generation = 0) }
        h.advance(29_000)
        hold.release()
        h.settle()
        assertEquals(listOf(30_000L, 1000L), h.transport.sent.map { it.request.timeoutMs })
        assertEquals(401, (call.error as AdtoError).statusCode)
    }

    @Test
    fun `a request that may not be sent twice at once is not`() {
        api
        h.transport.serverAheadMs = 3 * 3_600_000
        h.transport.answer = { refused }
        val once = ApiRequest("POST", "/api/v1/events", "Failed", resend = false, body = { emptyMap() })
        assertEquals(401, errorOf { api.report(once, generation = 0) }.statusCode)
        assertEquals(1, h.transport.sent.size)
        assertEquals("but the time was learned", 3 * 3_600_000L, h.onLine { it.serverClock.offsetMs })
    }
}
