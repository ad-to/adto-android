package app.adto

import app.adto.internal.ApiClient
import app.adto.internal.ApiRequest
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.FakeTransport.Sent
import app.adto.testing.Harness
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A phone whose clock is wrong: three hours behind the server's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClockTests {
    private val h = Harness()
    private val gapMs = 3 * 3_600_000L
    private val click = ApiRequest("POST", "/api/v1/clicks", "Failed to report", body = { mapOf("slug" to "spring") })

    @Before
    fun start() = h.start()

    private fun signedAtMs(sent: Sent) = sent.header("x-adto-timestamp")!!.toLong() * 1000

    /** How far the signature is from the server's time. */
    private fun offMs(sent: Sent) = abs(signedAtMs(sent) - (sent.atMs + (h.transport.serverAheadMs ?: 0)))

    private fun send() = h.call { h.onApi { report(click, 0) } }.also { h.settle() }

    private suspend fun <T> Harness.onApi(block: suspend ApiClient.() -> T): T =
        sdk.ask { core, reply -> reply.success(core.api) }.block()

    /** Refuses as the server does: what is signed more than half an hour off. */
    private fun refuseOutsideWindow(code: String = "stale_timestamp") {
        h.transport.answer = { if (offMs(it) > 30 * 60_000) Answer(401, """{"error":{"code":"$code","message":"no"}}""") else null }
    }

    @Test
    fun `signs on the server's clock once an answer said the time`() {
        h.transport.serverAheadMs = gapMs
        send()
        assertEquals("the first is on the phone's", h.clock.wallMs(), signedAtMs(h.transport.sent[0]))
        h.advance(60_000)
        send()
        assertEquals(0, offMs(h.transport.sent[1]))
    }

    @Test
    fun `stays on the phone's clock while no answer says the time`() {
        h.transport.serverAheadMs = null
        repeat(2) { send() }
        for (sent in h.transport.sent) assertEquals(sent.atMs, signedAtMs(sent))
    }

    @Test
    fun `a phone less than a minute off keeps its own clock`() {
        h.transport.serverAheadMs = 30_000
        repeat(2) { send() }
        assertEquals(h.clock.wallMs(), signedAtMs(h.transport.sent[1]))
    }

    @Test
    fun `what was refused for the clock is sent once more, on the server's`() {
        h.transport.serverAheadMs = gapMs
        refuseOutsideWindow()
        assertEquals(200, send().result?.status)
        val (first, second) = h.transport.sent
        assertEquals(gapMs, offMs(first))
        assertEquals(0, offMs(second))
        assertEquals("the same bytes", first.text, second.text)
        send()
        assertEquals("the next one is right at once", 3, h.transport.sent.size)
    }

    @Test
    fun `another 401 is not sent again`() {
        h.transport.serverAheadMs = gapMs
        refuseOutsideWindow("invalid_signature")
        assertEquals("invalid_signature", (send().error as AdtoError).code)
        assertEquals(1, h.transport.sent.size)
    }

    @Test
    fun `a refusal that tells no new time is not sent again`() {
        h.transport.serverAheadMs = null
        h.transport.answer = { Answer(401, """{"error":{"code":"stale_timestamp","message":"no"}}""") }
        assertEquals(401, (send().error as AdtoError).statusCode)
        assertEquals(1, h.transport.sent.size)
        h.transport.serverAheadMs = gapMs
        send()
        assertEquals("twice at most", 3, h.transport.sent.size)
        send()
        assertEquals("known already", 4, h.transport.sent.size)
    }

    @Test
    fun `the user sets the clock right`() {
        h.transport.serverAheadMs = gapMs
        send()
        h.clock.wallShiftMs += gapMs
        h.transport.serverAheadMs = 0
        refuseOutsideWindow()
        assertEquals("signed too far ahead, refused, and right again", 200, send().result?.status)
        assertTrue(offMs(h.transport.sent.last()) < 1000)
    }
}
