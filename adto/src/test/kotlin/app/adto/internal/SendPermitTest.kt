package app.adto.internal

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendPermitTest {
    @Test
    fun `is good for one request`() {
        val permit = SendPermit()
        assertTrue(permit.isOpen)
        assertTrue(permit.begin())
        assertFalse(permit.isOpen)
        assertFalse(permit.begin())
    }

    @Test
    fun `is no good once revoked`() {
        val permit = SendPermit()
        permit.revoke()
        permit.revoke()
        assertFalse(permit.isOpen)
        assertFalse(permit.begin())
    }

    @Test
    fun `of many who begin and revoke at once exactly one wins`() {
        val threads = 4
        val rounds = 5000
        val permits = List(rounds) { SendPermit() }
        val begun = List(rounds) { AtomicInteger() }
        val start = CyclicBarrier(threads)
        List(threads) { n ->
            thread {
                start.await()
                for (i in 0 until rounds) if (n == 0) permits[i].revoke() else if (permits[i].begin()) begun[i].incrementAndGet()
            }
        }.forEach { it.join() }
        assertTrue(begun.all { it.get() <= 1 })
        assertTrue(permits.none { it.isOpen || it.begin() })
    }
}
