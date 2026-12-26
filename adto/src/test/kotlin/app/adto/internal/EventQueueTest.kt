package app.adto.internal

import app.adto.Adto
import app.adto.device.StateFile
import app.adto.testing.FakeClock
import app.adto.testing.Harness
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EventQueueTest {
    /** The names in each batch that was sent. */
    private val batches = mutableListOf<List<Any?>>()
    private val sentEvents = mutableListOf<Map<String, Any?>>()
    private var outcome = BatchOutcome.SENT

    /** While set, a batch waits for it before it has an end. */
    private var hold: CompletableDeferred<Unit>? = null
    private var ended = 0

    private val h = Harness(
        Wiring(
            telemetry = {
                object : NoTelemetry() {
                    override suspend fun sendBatch(batch: List<Map<String, Any?>>, generation: Int): BatchOutcome {
                        batches += batch.map { it["event_name"] }
                        sentEvents += batch
                        val end = outcome
                        hold?.await()
                        return end
                    }
                }
            },
        ),
    )

    private val file get() = h.storage.text(StateFile.EVENT_QUEUE)
    private val stored get() = file.orEmpty().lines().filter { it.isNotEmpty() }.map { Json.readObject(it)!!["event_name"] }

    private fun event(name: String, atMs: Long = h.clock.wallMs()) =
        mapOf("type" to "custom", "event_name" to name, "client_timestamp" to IsoTime.write(atMs))

    private fun queue(use: (EventQueue) -> Unit) = h.onLine { use(it.events) }

    private fun flush() = queue { events -> events.flush { ended++ } }

    private fun started() {
        h.start()
        queue { it.start() }
    }

    @Test
    fun `each event is one line, in order, and outlives the process`() {
        h.start()
        queue { events -> listOf("a", "b", "c").forEach { events.add(event(it)) } }
        assertEquals(listOf("a", "b", "c"), stored)
        assertTrue(file!!.endsWith("}\n"))
        h.relaunch()
        queue { it.start() }
        flush()
        assertEquals(listOf(listOf("a", "b", "c")), batches)
    }

    @Test
    fun `a batch leaves the queue when it was sent or refused, and stays otherwise`() {
        started()
        for ((end, left) in listOf(BatchOutcome.KEEP to listOf("a"), BatchOutcome.REFUSED to emptyList(), BatchOutcome.SENT to emptyList())) {
            queue { it.clear() }
            queue { it.add(event("a")) }
            outcome = end
            flush()
            h.settle()
            assertEquals("$end", left, stored)
        }
        assertEquals(3, ended)
    }

    @Test
    fun `a batch that ends with an error stays, and the queue goes on`() {
        started()
        queue { it.add(event("a")) }
        hold = CompletableDeferred<Unit>().also { it.completeExceptionally(IllegalStateException()) }
        flush()
        h.settle()
        assertEquals(listOf("a"), stored)
        hold = null
        flush()
        h.settle()
        assertEquals(emptyList<Any?>(), stored)
        assertEquals(2, ended)
    }

    @Test
    fun `a kept batch goes out again after half a minute, unchanged`() {
        started()
        outcome = BatchOutcome.KEEP
        queue { it.add(event("a")) }
        h.advance(29_999)
        assertEquals(0, batches.size)
        h.advance(1)
        h.advance(30_000)
        assertEquals(2, sentEvents.size)
        assertEquals(sentEvents[0], sentEvents[1])
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(sentEvents[0].string("client_event_id")!!))
    }

    @Test
    fun `an id from the caller is kept`() {
        h.start()
        queue { it.add(event("a") + ("client_event_id" to "own")) }
        assertTrue("\"client_event_id\":\"own\"" in file!!)
    }

    @Test
    fun `twenty waiting events go out at once`() {
        started()
        queue { events -> repeat(19) { events.add(event("$it")) } }
        h.settle()
        assertEquals(0, batches.size)
        queue { it.add(event("19")) }
        h.settle()
        assertEquals(20, batches.single().size)
    }

    /** Adds one after the other, so that each finds what became of the batch before. */
    private fun addEach(count: Int) = repeat(count) {
        queue { events -> events.add(event("e")) }
        h.settle()
    }

    @Test
    fun `after a kept batch new events wait for the next tick, or a login page would get a request for each`() {
        started()
        outcome = BatchOutcome.KEEP
        addEach(60)
        assertEquals(listOf(20), batches.map { it.size })
        h.advance(EventQueue.TICK_MS)
        assertEquals(2, batches.size)
        addEach(1)
        assertEquals("that one was kept too", 2, batches.size)

        // The app's own call does not wait.
        outcome = BatchOutcome.SENT
        flush()
        h.settle()
        assertEquals(listOf(20, 60, 61), batches.map { it.size })
        addEach(20)
        assertEquals("a success ends the wait", listOf(20, 60, 61, 20), batches.map { it.size })
    }

    @Test
    fun `a start ends the wait after a kept batch`() {
        for (endsAfterTheStart in listOf(false, true)) {
            h.relaunch()
            batches.clear()
            queue { it.start() }
            outcome = BatchOutcome.KEEP
            val answer = CompletableDeferred<Unit>().also { hold = it }
            addEach(20)
            if (!endsAfterTheStart) answer.complete(Unit)
            h.settle()
            queue { events ->
                events.stop()
                events.clear()
                events.start()
            }
            answer.complete(Unit)
            h.settle()
            addEach(20)
            assertEquals("$endsAfterTheStart", listOf(20, 20), batches.map { it.size })
            queue { it.clear() }
        }
    }

    @Test
    fun `one batch has a hundred events at most`() {
        h.start()
        queue { events -> repeat(150) { events.add(event("$it")) } }
        queue { it.start() }
        flush()
        h.settle()
        assertEquals((0 until 100).map { "$it" }, batches.single())
        assertEquals((100 until 150).map { "$it" }, stored)
    }

    @Test
    fun `at a thousand events the oldest goes`() {
        h.start()
        queue { events -> repeat(1002) { events.add(event("$it")) } }
        assertEquals((2 until 1002).map { "$it" }, stored)
    }

    @Test
    fun `a full queue keeps what came during a batch`() {
        h.start()
        queue { events -> repeat(1000) { events.add(event("$it")) } }
        hold = CompletableDeferred()
        queue { it.start() }
        flush()
        // Fifty of the hundred that are on their way fall out of the queue.
        queue { events -> repeat(50) { events.add(event("new $it")) } }
        hold!!.complete(Unit)
        h.settle()
        assertEquals((100 until 1000).map { "$it" } + (0 until 50).map { "new $it" }, stored)
    }

    @Test
    fun `an event that is too large, or that JSON does not have, is dropped`() {
        h.start()
        queue { events ->
            events.add(event("large") + ("metadata" to "x".repeat(32 * 1024)))
            events.add(event("letters") + ("metadata" to "é".repeat(20 * 1024)))
            events.add(event("strange") + ("metadata" to Any()))
            events.add(event("number") + ("metadata" to Double.NaN))
            events.add(event("fits") + ("metadata" to "x".repeat(32 * 1024 - 200)))
        }
        assertEquals(listOf("fits"), stored)
    }

    @Test
    fun `an event older than seven days is never sent`() {
        started()
        val now = FakeClock.START_MS
        queue {
            it.add(event("old", now - 7 * 86_400_000L - 1))
            it.add(event("young", now - 7 * 86_400_000L))
            it.add(mapOf("event_name" to "timeless"))
        }
        flush()
        assertEquals(listOf(listOf("young", "timeless")), batches)
        h.settle()
        assertEquals(emptyList<Any?>(), stored)
    }

    // --- start and stop ---

    @Test
    fun `a stopped queue stores events and sends none`() {
        h.start()
        queue { events -> repeat(25) { events.add(event("$it")) } }
        flush()
        h.advance(60_000)
        assertEquals("a flush has nothing to wait for", 1, ended)
        assertEquals(0, batches.size)
        queue { it.start() }
        queue { it.stop() }
        h.advance(60_000)
        assertEquals(0, batches.size)
        assertEquals(25, stored.size)
    }

    @Test
    fun `the half minute counts from the last start`() {
        started()
        h.advance(20_000)
        queue { it.stop() }
        queue { it.start() }
        queue { it.add(event("a")) }
        h.advance(29_000)
        assertEquals(emptyList<Any>(), batches)
        h.advance(1_000)
        assertEquals(listOf(listOf("a")), batches)
    }

    @Test
    fun `a flush during another one waits for the same batch`() {
        started()
        hold = CompletableDeferred()
        queue { it.add(event("a")) }
        flush()
        flush()
        h.settle()
        assertEquals(0, ended)
        hold!!.complete(Unit)
        h.settle()
        assertEquals(1, batches.size)
        assertEquals(2, ended)
    }

    @Test
    fun `a batch from before a stop is followed by a new one after the start`() {
        started()
        val old = CompletableDeferred<Unit>()
        hold = old
        outcome = BatchOutcome.KEEP
        queue { it.add(event("a")) }
        flush()
        queue { it.stop() }
        queue { it.start() }
        flush()
        assertEquals("one at a time", 1, batches.size)
        hold = null
        outcome = BatchOutcome.SENT
        old.complete(Unit)
        h.settle()
        assertEquals(2, batches.size)
        assertEquals(emptyList<Any?>(), stored)
        assertEquals("both flushes end with the new one", 2, ended)
    }

    @Test
    fun `a batch on its way when the queue is cleared removes nothing newer`() {
        started()
        hold = CompletableDeferred()
        queue { it.add(event("a")) }
        flush()
        queue { it.clear() }
        assertNull(file)
        queue { it.add(event("b")) }
        hold!!.complete(Unit)
        h.settle()
        assertEquals(listOf("b"), stored)
    }

    // --- the file ---

    @Test
    fun `clear forgets what an earlier process left, without reading it`() {
        h.storage.put(StateFile.EVENT_QUEUE, "{\"event_name\":\"old\"}\n")
        h.storage.leftovers[StateFile.EVENT_QUEUE] = "{\"event".toByteArray()
        started()
        queue { it.clear() }
        assertNull(file)
        assertNull("half a write holds events too", h.storage.leftovers[StateFile.EVENT_QUEUE])
        assertFalse("read EVENT_QUEUE" in h.storage.log)
        flush()
        assertEquals(0, batches.size)
    }

    @Test
    fun `a clear that fails says so, and none of the old events is ever sent`() {
        h.storage.put(StateFile.EVENT_QUEUE, "{\"event_name\":\"old\"}\n")
        started()
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        queue { events -> assertThrows(java.io.IOException::class.java) { events.clear() } }
        queue { it.add(event("new")) }
        flush()
        assertEquals(0, batches.size)
        assertEquals("the file is as it was", listOf("old"), stored)
        h.storage.failDeletes.clear()
        queue { it.clear() }
        queue { it.add(event("new")) }
        assertEquals(listOf("new"), stored)
    }

    @Test
    fun `a write that was cut off leaves the last whole file`() {
        h.start()
        queue { it.add(event("a")) }
        h.storage.cutAt = "write EVENT_QUEUE"
        queue { it.add(event("b")) }
        h.relaunch()
        queue { it.add(event("c")) }
        assertEquals(listOf("a", "c"), stored)
    }

    @Test
    fun `bad lines are skipped and the others kept as the text they were`() {
        val known = """{ "event_name":"a" , "client_event_id":"1","later_version":{"x":[1.0,2]},"url":"https:\/\/x" }"""
        h.storage.put(StateFile.EVENT_QUEUE, "\uFEFF$known\n\nnot json\n[1]\n{\"event_name\":\"endless\",\"n\":1e999}\n{\"event_name\":\"cut\",\"cli")
        started()
        queue { it.add(event("b")) }
        assertEquals(known, file!!.lines().first())
        assertEquals(listOf("a", "b"), stored)
        flush()
        assertEquals(mapOf("x" to listOf(1.0, 2L)), sentEvents.first()["later_version"])
    }

    @Test
    fun `a file that cannot be read is left alone, and events are dropped until it was cleared`() {
        h.storage.put(StateFile.EVENT_QUEUE, "{\"event_name\":\"old\"}\n")
        h.storage.failReads += StateFile.EVENT_QUEUE
        started()
        queue { it.add(event("new")) }
        flush()
        assertEquals("the flush ends all the same", 1, ended)
        assertEquals(0, batches.size)
        assertEquals(listOf("old"), stored)
        h.storage.failReads.clear()
        queue { it.add(event("new")) }
        assertEquals("not in this process", listOf("old"), stored)
        queue { it.clear() }
        queue { it.add(event("new")) }
        assertEquals(listOf("new"), stored)
    }

    @Test
    fun `a file that could not be read is read again when the user comes back`() {
        h.storage.put(StateFile.EVENT_QUEUE, "{\"event_name\":\"old\"}\n")
        h.storage.failReads += StateFile.EVENT_QUEUE
        started()
        h.starts.open()
        h.starts.comeBack()
        h.settle()
        assertEquals("still not", emptyList<Any>(), batches)
        assertTrue(h.log.debugged.any { it.startsWith("The stored events cannot be read") })
        h.storage.failReads.clear()
        h.starts.comeBack()
        h.settle()
        assertEquals(listOf(listOf("old")), batches)
        queue { it.add(event("new")) }
        assertEquals(listOf("new"), stored)
    }

    @Test
    fun `a return does not open a queue that could not be deleted`() {
        h.storage.put(StateFile.EVENT_QUEUE, "{\"event_name\":\"old\"}\n")
        started()
        h.starts.open()
        h.settle()
        batches.clear()
        h.storage.put(StateFile.EVENT_QUEUE, "{\"event_name\":\"old\"}\n")
        h.storage.failDeletes += StateFile.EVENT_QUEUE
        queue { events -> assertThrows(java.io.IOException::class.java) { events.clear() } }
        h.starts.comeBack()
        h.settle()
        queue { it.add(event("new")) }
        flush()
        assertEquals(emptyList<Any>(), batches)
        assertEquals("nor is the file touched", listOf("old"), stored)
    }

    @Test
    fun `events that the disk does not take are sent all the same`() {
        started()
        h.storage.failWrites += StateFile.EVENT_QUEUE
        queue { it.add(event("a")) }
        flush()
        assertEquals(listOf(listOf("a")), batches)
    }

    @Test
    fun `nothing is stored under a no`() {
        started()
        Adto.setEnabled(false, null)
        queue { it.add(event("a")) }
        assertNull(file)
    }

    @Test
    fun `the last event of a type is found, also in the file of an earlier process`() {
        h.storage.put(StateFile.EVENT_QUEUE, """{"type":"identify","customer_id":"1"}""" + "\n" + """{"type":"custom","event_name":"identify"}""" + "\n")
        h.start()
        assertEquals("1", h.onLine { it.events.last("identify") }?.get("customer_id"))
        queue { it.add(mapOf("type" to "identify", "customer_id" to "2")) }
        assertEquals("2", h.onLine { it.events.last("identify") }?.get("customer_id"))
        assertNull(h.onLine { it.events.last("conversion") })
        assertEquals(3, h.onLine { it.events.size })
    }
}
