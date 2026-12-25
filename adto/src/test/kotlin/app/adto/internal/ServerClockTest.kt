package app.adto.internal

import app.adto.testing.FakeClock
import app.adto.testing.FakeTransport.Companion.httpDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerClockTest {
    private val hour = 3_600_000L
    private val phone = FakeClock(TestCoroutineScheduler())
    private val clock = ServerClock(phone)

    /** An answer from a server that is [aheadMs] ahead of the phone. */
    private fun answer(aheadMs: Long) = mapOf("date" to httpDate(phone.wallMs() + aheadMs), "x-request-id" to "r-1")

    @Test
    fun `learns the gap and adds it to the phone's clock`() {
        assertEquals(phone.wallMs(), clock.nowMs())
        assertNull(clock.gapToRecordMs())
        clock.observe(answer(hour))
        assertEquals(hour, clock.offsetMs)
        phone.wallShiftMs += 5000
        assertEquals(phone.wallMs() + hour, clock.nowMs())
        assertEquals(hour, clock.gapToRecordMs())
        clock.observe(answer(-3 * hour))
        assertEquals("behind", -3 * hour, clock.offsetMs)
    }

    @Test
    fun `less than a minute is no gap`() {
        clock.observe(answer(59_000))
        assertEquals(0, clock.offsetMs)
        assertEquals("but the time is known", 0L, clock.gapToRecordMs())
        clock.observe(answer(60_000))
        assertEquals(60_000, clock.offsetMs)
        clock.observe(answer(0))
        assertEquals("the phone's clock is right again", 0, clock.offsetMs)
    }

    @Test
    fun `learns nothing from an answer that is not the server's`() {
        clock.observe(answer(hour) - "x-request-id")
        clock.observe(mapOf("date" to "not a date", "x-request-id" to "r-1"))
        clock.observe(emptyMap())
        assertEquals(0, clock.offsetMs)
        assertFalse(clock.known)
    }

    @Test
    fun `moves a time and leaves anything else`() {
        assertEquals("2026-12-01T22:00:00.000Z", shiftIso("2026-12-01T21:00:00.000Z", hour))
        assertEquals("by nothing: as it was written", "2026-12-01T21:00:00Z", shiftIso("2026-12-01T21:00:00Z", 0))
        assertEquals("soon", shiftIso("soon", hour))
        assertNull(shiftIso(null, hour))
    }

    private val at = "2026-12-01T21:00:00.000Z"

    @Test
    fun `an event's times move by the gap known when each was recorded`() {
        clock.observe(answer(3 * hour))
        val event = mapOf("name" to "x", "client_timestamp" to at, EVENT_CLOCK_GAP to 0L, "open_at" to at, OPEN_CLOCK_GAP to hour)
        assertEquals(mapOf("name" to "x", "client_timestamp" to at, "open_at" to "2026-12-01T22:00:00.000Z"), clock.eventToSend(event))
        assertEquals("the queued one is unchanged", 0L, event[EVENT_CLOCK_GAP])
    }

    @Test
    fun `without a note an event's times move by today's gap`() {
        clock.observe(answer(3 * hour))
        assertEquals(mapOf("client_timestamp" to "2026-12-02T00:00:00.000Z"), clock.eventToSend(mapOf("client_timestamp" to at)))
    }

    @Test
    fun `a note that cannot be true counts as none`() {
        clock.observe(answer(3 * hour))
        for (gap in listOf(Long.MAX_VALUE, Long.MIN_VALUE, 1_000_000_000_000_000)) {
            assertEquals(mapOf("client_timestamp" to "2026-12-02T00:00:00.000Z"), clock.eventToSend(mapOf("client_timestamp" to at, EVENT_CLOCK_GAP to gap)))
        }
        val since1970 = 57 * 365 * 24 * hour
        assertEquals(shiftIso(at, since1970), clock.eventToSend(mapOf("client_timestamp" to at, EVENT_CLOCK_GAP to since1970))["client_timestamp"])
    }

    @Test
    fun `while the time is unknown an event only loses its notes`() {
        val event = mapOf("client_timestamp" to at, EVENT_CLOCK_GAP to hour)
        assertEquals(mapOf("client_timestamp" to at), clock.eventToSend(event))
    }

    @Test
    fun `knows a refusal for the clock`() {
        fun refusal(status: Int, body: String) = HttpResponse(status, emptyMap(), body.toByteArray()).isClockRefusal()
        val stale = """{"error":{"code":"stale_timestamp"}}"""
        assertEquals(true, refusal(401, stale))
        assertEquals(false, refusal(400, stale))
        assertEquals(false, refusal(401, """{"error":{"code":"invalid_signature"}}"""))
        for (text in listOf("", "[]", "<html>", """{"error":"stale_timestamp"}""")) assertEquals(false, refusal(401, text))
    }
}
