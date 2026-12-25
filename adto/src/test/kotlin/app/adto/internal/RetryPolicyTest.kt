package app.adto.internal

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {
    @Test
    fun `an install is tried again now, later or not at all`() {
        for (status in listOf(null, 408, 429, 500, 502, 503)) assertEquals("$status", RetryDecision.RETRY_NOW, installRetryDecision(status))
        for (status in listOf(302, 400, 401, 403, 404, 413, 422)) assertEquals("$status", RetryDecision.RETRY_LATER, installRetryDecision(status))
        assertEquals(RetryDecision.DONE, installRetryDecision(200))
    }

    @Test
    fun `only a batch the server will never take is dropped`() {
        for (status in listOf(400, 403, 404, 413, 422)) assertTrue("$status", shouldDropEventBatch(status))
        for (status in listOf(200, 302, 401, 408, 429, 500, 503)) assertFalse("$status", shouldDropEventBatch(status))
    }

    @Test
    fun `the pause doubles, with up to half of it off, and has a limit`() {
        val random = Random(42)
        for (attempt in 1..4) {
            val full = 1000L shl (attempt - 1)
            repeat(50) {
                val pause = backoffDelayMs(attempt, random = random)
                assertTrue("attempt $attempt: $pause", pause in full / 2..full)
            }
        }
        assertEquals(5000, backoffDelayMs(30, maxMs = 5000))
        assertEquals(60_000, backoffDelayMs(Int.MAX_VALUE))
        assertTrue(backoffDelayMs(0) in 500..1000)
    }

    @Test
    fun `reads Retry-After as seconds or as a date`() {
        val now = 784_111_777_000 // Sun, 06 Nov 1994 08:49:37 GMT
        assertEquals(7000L, retryAfterMs("7", now))
        assertEquals(0L, retryAfterMs(" 0 ", now))
        assertEquals(30_000L, retryAfterMs("Sun, 06 Nov 1994 08:50:07 GMT", now))
        assertEquals("in the past", 0L, retryAfterMs("Sun, 06 Nov 1994 08:00:00 GMT", now))
        for (text in listOf(null, "", "soon", "-3", "1.5", "Sun, 06 Foo 1994 08:50:07 GMT", "Sunday, 06-Nov-94 08:49:37 GMT")) assertNull(text, retryAfterMs(text, now))
        val day = 86_400_000L
        for (text in listOf("86400", "86401", "${Long.MAX_VALUE}", "99999999999999999999", "Fri, 31 Dec 9999 23:59:59 GMT")) {
            assertEquals(text, day, retryAfterMs(text, now))
        }
    }
}
