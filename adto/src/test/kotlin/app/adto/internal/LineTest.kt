package app.adto.internal

import app.adto.Adto
import app.adto.AdtoCallback
import app.adto.AdtoCompletion
import app.adto.AdtoError
import app.adto.AdtoInstall
import app.adto.AdtoLinkClick
import app.adto.AdtoUser
import app.adto.testing.FakeClock
import app.adto.testing.FakeDevice
import app.adto.testing.FakeLogger
import app.adto.testing.FakeStorage
import app.adto.testing.FakeTransport
import app.adto.testing.Harness
import app.adto.testing.RecordingSlots
import java.util.Date
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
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
    private fun start(
        wiring: Wiring = Wiring(),
        line: CoroutineDispatcher = DispatcherLine.thread(),
        jobs: CoroutineDispatcher = Dispatchers.IO,
        main: Executor = Executor { it.run() },
    ): Sdk {
        val sdk = Sdk(main, log) { _, _ ->
            val clock = FakeClock(TestCoroutineScheduler())
            Parts(FakeDevice(), clock, log, FakeStorage(), FakeTransport(clock), line, jobs, wiring)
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
        val answered = object : AdtoCompletion {
            override fun onComplete() = answers.countDown()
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
        val failed = runBlocking { withTimeout(5000) { runCatching { sdk.ask<Unit> { _, _ -> throw OutOfMemoryError("id 42") } } } }
        val error = failed.exceptionOrNull() as AdtoError
        assertEquals(AdtoError.Type.UNKNOWN, error.type)
        assertEquals("without the text of what was thrown", "Something went wrong inside the SDK: OutOfMemoryError", error.message)
        assertTrue(onLine(sdk) { it.enabled })
        onLine(sdk) { core -> core.jobs.launch { error("id 42") } }.let { runBlocking { it.join() } }
        assertEquals(
            "without it in the log too",
            listOf(
                "A step inside the SDK failed: IllegalStateException", "A step inside the SDK failed: OutOfMemoryError",
                "Work inside the SDK failed: IllegalStateException",
            ),
            log.warnings.toList(),
        )
    }

    @Test
    fun `a call is answered also when the SDK cannot be built, or gets no thread`() {
        val full = OutOfMemoryError("full")
        val refuses = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = throw full
        }
        val breaksCore = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Dispatchers.IO.dispatch(context, block)
            override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R): R = throw full
        }
        for ((line, jobs) in listOf(refuses to Dispatchers.IO, DispatcherLine.thread() to breaksCore)) {
            start(line = line, jobs = jobs)
            val failed = runBlocking { withTimeout(5000) { runCatching { Adto.setEnabled(false) } } }
            assertEquals(AdtoError.Type.UNKNOWN, (failed.exceptionOrNull() as AdtoError).type)
            val told = CountDownLatch(1)
            Adto.setEnabled(false, object : AdtoCompletion {
                override fun onComplete() = Unit
                override fun onError(error: AdtoError) = told.countDown()
            })
            assertTrue(told.await(5, TimeUnit.SECONDS))
        }
        assertEquals(
            "without the text of what was thrown",
            setOf("The SDK could not start its work: OutOfMemoryError", "A step inside the SDK failed: OutOfMemoryError"),
            log.warnings.toSet(),
        )
    }

    @Test
    fun `a collector that is bound to no thread is not on the line, gets all in order, and can wait for the SDK`() {
        val sdk = start()
        val line = onLine(sdk) { Thread.currentThread() }
        val threads = CopyOnWriteArraySet<Thread>()
        val heard = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(2 * 200)
        val collectors = CoroutineScope(Dispatchers.Unconfined)
        fun <T> collect(flow: Flow<T>, name: (T) -> String) = collectors.launch {
            flow.collect {
                threads += Thread.currentThread()
                runBlocking { withTimeout(5000) { Adto.isEnabled() } }
                heard += name(it)
                done.countDown()
            }
        }
        collect(Adto.installs) { it.type }
        collect(Adto.linkClicks) { it.slug }
        repeat(200) { i ->
            sdk.post { it.deliver(AdtoInstall(matched = false, type = "$i")) }
            sdk.post { it.linkListeners.tell(AdtoLinkClick("https://demo.adto.app/$i", "link $i", "demo", Date(0))) }
        }
        assertTrue("${done.count} did not arrive", done.await(20, TimeUnit.SECONDS))
        collectors.cancel()
        assertEquals((0 until 200).map { "$it" }, heard.filter { "link" !in it })
        assertEquals((0 until 200).map { "link $it" }, heard.filter { "link" in it })
        assertFalse("the app's code was on the line", line in threads)
    }

    @Test
    fun `listeners and callbacks are called on the main thread`() {
        val main = Executors.newSingleThreadExecutor()
        val mainThread = main.submit<Thread> { Thread.currentThread() }.get()
        val sdk = start(main = main)
        val threads = CopyOnWriteArrayList<Pair<String, Thread>>()
        val done = CountDownLatch(4)
        fun heard(what: String) {
            threads += what to Thread.currentThread()
            done.countDown()
        }
        Adto.addInstallListener { heard("install") }
        Adto.addLinkClickListener { heard("link") }
        sdk.post {
            it.deliver(AdtoInstall(matched = false, type = "organic"))
            it.linkListeners.tell(AdtoLinkClick("https://demo.adto.app/x", "x", "demo", Date(0)))
        }
        Adto.setEnabled(false, object : AdtoCompletion {
            override fun onComplete() = heard("completion")
            override fun onError(error: AdtoError) = Unit
        })
        Adto.isEnabled(object : AdtoCallback<Any> {
            override fun onSuccess(value: Any) = heard("callback")
            override fun onError(error: AdtoError) = Unit
        })
        assertTrue(done.await(5, TimeUnit.SECONDS))
        main.shutdown()
        assertEquals(listOf("callback", "completion", "install", "link"), threads.map { it.first }.sorted())
        assertEquals(listOf(mainThread), threads.map { it.second }.distinct())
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
