package app.adto.internal

import app.adto.Adto
import app.adto.AdtoCallback
import app.adto.AdtoError
import app.adto.AdtoUser
import app.adto.testing.FakeClock
import app.adto.testing.FakeDevice
import app.adto.testing.FakeLogger
import app.adto.testing.Harness
import app.adto.testing.RecordingSlots
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The real line, on its real thread. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LineTest {
    private val log = FakeLogger()

    /** Answers in place, on the thread that has the answer. */
    private fun start(wiring: Wiring = Wiring()): Sdk {
        val sdk = Sdk(Executor { it.run() }, log) { _, _ ->
            Parts(FakeDevice(), FakeClock(TestCoroutineScheduler()), log, DispatcherLine.thread(), Dispatchers.IO, wiring)
        }
        Adto.sdk = sdk
        Adto.initialize(RuntimeEnvironment.getApplication(), Harness.config().build())
        return sdk
    }

    /** What [read] says on the line, after everything posted so far. */
    private fun <T> onLine(sdk: Sdk, read: (Core) -> T): T =
        runBlocking { withTimeout(30_000) { sdk.ask { core, reply -> reply.success(read(core)) } } }

    @Test
    fun `calls from many threads run in each thread's order, and the last consent call counts`() {
        val slots = RecordingSlots()
        val sdk = start(slots.wiring)
        val threads = 8
        val callsEach = 1250
        val barrier = CyclicBarrier(threads)
        val answers = CountDownLatch(threads * callsEach)
        val consent = Any()
        var lastConsent = true
        var consents = 0
        val answered = object : AdtoCallback<Unit> {
            override fun onSuccess(value: Unit) = answers.countDown()
            override fun onError(error: AdtoError) = Unit
        }

        List(threads) { t ->
            thread {
                val random = Random(t.toLong())
                barrier.await()
                repeat(callsEach) { i ->
                    when (random.nextInt(5)) {
                        0 -> Adto.trackEvent("$t:$i").also { answers.countDown() }
                        1 -> Adto.identify(AdtoUser.Builder("$t:$i").build()).also { answers.countDown() }
                        2 -> Adto.trackScreenView("$t:$i").also { answers.countDown() }
                        3 -> {
                            Adto.trackEvent("$t:$i")
                            Adto.flush(answered)
                        }
                        else -> {
                            Adto.trackEvent("$t:$i")
                            // One at a time, so that the test knows which one was the last.
                            synchronized(consent) {
                                lastConsent = random.nextBoolean()
                                consents++
                                Adto.setEnabled(lastConsent, answered)
                            }
                        }
                    }
                }
            }
        }.forEach { it.join() }

        assertTrue("${answers.count} calls got no answer", answers.await(30, TimeUnit.SECONDS))
        assertEquals("$consents consent calls", lastConsent, onLine(sdk) { it.enabled })
        val order = Regex("""(\d+):(\d+)""")
        val byThread = onLine(sdk) { slots.calls.toList() }.mapNotNull { order.find(it)?.destructured }
            .groupBy({ (t, _) -> t.toInt() }, { (_, i) -> i.toInt() })
        assertEquals((0 until threads).toSet(), byThread.keys)
        for ((t, ran) in byThread) assertEquals("thread $t", (0 until callsEach).toList(), ran)
        assertEquals("no step failed", emptyList<String>(), log.warnings)
    }

    @Test
    fun `a job's step and a posted command stand in one queue`() {
        val sdk = start()
        val order = mutableListOf<Int>()
        runBlocking {
            val line = sdk.ask<Line> { core, reply -> reply.success(core.line) }
            repeat(200) { i ->
                if (i % 2 == 0) line.post { order += i } else line.run { order += i }
            }
        }
        assertEquals((0 until 200).toList(), onLine(sdk) { order })
    }

    @Test
    fun `a command that throws ends neither the line nor the wait for its answer`() {
        val sdk = start()
        sdk.post { error("broken") }
        val failed = runBlocking { runCatching { sdk.ask<Unit> { _, _ -> throw OutOfMemoryError("full") } } }
        assertEquals(AdtoError.Type.UNKNOWN, (failed.exceptionOrNull() as AdtoError).type)
        assertTrue(onLine(sdk) { it.enabled })
        assertEquals(2, log.warnings.size)
    }

    @Test
    fun `all work is on one daemon thread, and the app's code is never on it`() {
        val sdk = start()
        val line = onLine(sdk) { Thread.currentThread() }
        assertEquals(line, onLine(sdk) { Thread.currentThread() })
        assertTrue(line.isDaemon)
        val resumedOn = runBlocking(Dispatchers.Unconfined) {
            Adto.isEnabled()
            Thread.currentThread()
        }
        assertNotNull(resumedOn)
        assertFalse(resumedOn == line)
    }
}
