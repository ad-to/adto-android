package app.adto.testing

import app.adto.Adto
import app.adto.device.StateFile
import app.adto.internal.Cancellable
import app.adto.internal.Core
import app.adto.internal.HttpRequest
import app.adto.internal.NoTelemetry
import app.adto.internal.ReadResult
import app.adto.internal.Reply
import app.adto.internal.TransportException
import app.adto.internal.TransportFailure
import app.adto.internal.Wiring
import java.io.IOException
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tests of everything else stand on this. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HarnessTest {
    private val steps = mutableListOf<String>()
    private val h = Harness()

    private fun request(path: String, timeoutMs: Long = 30_000) =
        HttpRequest("GET", "https://api.adto.app$path", emptyList(), null, timeoutMs)

    @Test
    fun `settle runs all that can run, and stops at a held request and at a timer`() {
        h.wiring = Wiring(telemetry = { core ->
            object : NoTelemetry() {
                override fun flush(reply: Reply<Unit>) {
                    steps += "line"
                    core.scheduler.after(5000) { steps += "timer" }
                    core.jobs.launch {
                        val answer = h.transport.send(request("/held"), null)
                        // Back and forth, as real work goes.
                        core.line.run { steps += "answer ${answer?.status}" }
                        core.line.run { reply.success(Unit) }
                    }
                }
            }
        })
        h.start()
        val held = h.transport.hold("/held")
        val call = h.call { Adto.flush().also { steps += "caller" } }

        assertEquals("nothing runs by itself", emptyList<String>(), steps)
        h.settle()
        assertEquals(listOf("line"), steps)
        assertEquals(1, held.waiting)
        assertFalse(call.isDone)
        h.settle()
        assertEquals("a second one finds nothing to do", listOf("line"), steps)

        held.release()
        h.settle()
        assertEquals("one is enough", listOf("line", "answer 200", "caller"), steps)
        assertTrue(call.isDone)

        h.advance(4999)
        assertEquals(3, steps.size)
        h.advance(1)
        assertEquals("timer", steps.last())
    }

    @Test
    fun `timers run in the order of their time, and a cancelled one never`() {
        h.start()
        h.sdk.post { core ->
            core.scheduler.after(300) { steps += "300" }
            core.scheduler.after(100) { steps += "100 at ${h.clock.monoMs()}" }
            val late = core.scheduler.after(200) { steps += "cancelled" }
            core.scheduler.after(150) { late.cancel() }
        }
        h.settle()
        val began = h.clock.monoMs()
        h.advance(1000)
        assertEquals(listOf("100 at ${began + 100}", "300"), steps)
    }

    @Test
    fun `a timer that is due and waits for its turn can still be cancelled on the line`() {
        h.start()
        lateinit var timer: Cancellable
        h.sdk.post { core ->
            // Both are due at once. The first cancels while the second is in the line's queue.
            core.scheduler.after(100) {
                steps += "first"
                timer.cancel()
            }
            timer = core.scheduler.after(100) { steps += "second" }
        }
        h.settle()
        h.advance(100)
        assertEquals(listOf("first"), steps)
    }

    @Test
    fun `the transport answers, fails and keeps the time limit`() {
        h.start()
        val server = h.transport
        server.serverAheadMs = 60_000
        server.answer("/api/v1/resolve/*", 404, "{}")
        server.answer("/a", "[1]")
        val answer = h.now { server.send(request("/a?x=1"), null) }!!
        assertEquals("[1]", answer.body.toString(Charsets.UTF_8))
        assertEquals("Fri, 25 Dec 2026 10:01:00 GMT", answer.headers["date"])
        assertEquals("r-1", answer.headers["x-request-id"])
        assertEquals("x=1", server.sentTo("/a").single().query)
        assertEquals(404, h.now { server.send(request("/api/v1/resolve/demo/x"), null) }?.status)

        server.fail("/a", TransportFailure.DNS)
        val failed = h.call { server.send(request("/a"), null) }
        h.settle()
        assertEquals(TransportFailure.DNS, (failed.error as TransportException).kind)

        server.hold("/slow")
        val slow = h.call { server.send(request("/slow", timeoutMs = 1000), null) }
        h.advance(999)
        assertFalse(slow.isDone)
        h.advance(1)
        assertEquals(TransportFailure.TIMEOUT, (slow.error as TransportException).kind)
        assertEquals("it was sent all the same", 1, server.sentTo("/slow").size)
    }

    @Test
    fun `the storage fails where the test says`() {
        val storage = h.storage
        val file = StateFile.SDK_STATE
        assertTrue(storage.read(file) is ReadResult.Missing)
        storage.write(file, "one".toByteArray())
        storage.failOperation = 3
        assertThrows(IOException::class.java) { storage.write(file, "two".toByteArray()) }
        assertEquals("one", storage.text(file))

        storage.cutOperation = 4
        assertThrows(IOException::class.java) { storage.write(file, "three!".toByteArray()) }
        assertEquals("thr", storage.leftovers[file]?.toString(Charsets.UTF_8))
        assertTrue("the process is over", storage.read(file) is ReadResult.Unreadable)
        storage.relaunch()
        assertEquals("one", (storage.read(file) as ReadResult.Found).bytes.toString(Charsets.UTF_8))
        storage.delete(file)
        assertNull(storage.text(file))
    }

    @Test
    fun `a held read of the phone waits`() {
        h.start()
        h.settle()
        h.device.reads.clear()
        h.device.hold("deviceId")
        val read = h.call { h.device.deviceId() }
        h.settle()
        assertFalse(read.isDone)
        assertEquals(listOf("deviceId"), h.device.reads)
        h.device.release("deviceId")
        h.settle()
        assertEquals("0123456789abcdef", read.result)
    }

    @Test
    fun `a relaunch is a new SDK on the same files`() {
        h.start()
        lateinit var first: Core
        h.sdk.post { first = it }
        h.settle()
        h.storage.put(StateFile.INSTALL, "{}")
        h.relaunch()
        h.sdk.post { core -> steps += if (core === first) "same" else "new" }
        h.settle()
        assertEquals(listOf("new"), steps)
        assertEquals("{}", h.storage.text(StateFile.INSTALL))
    }
}
