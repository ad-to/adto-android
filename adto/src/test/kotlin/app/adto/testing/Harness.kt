package app.adto.testing

import app.adto.Adto
import app.adto.AdtoCompletion
import app.adto.AdtoConfig
import app.adto.AdtoError
import app.adto.internal.Core
import app.adto.internal.Parts
import app.adto.internal.SDK_MARK
import app.adto.internal.Sdk
import app.adto.internal.Storage
import app.adto.internal.Wiring
import java.util.concurrent.Executor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.robolectric.RuntimeEnvironment

/**
 * The whole SDK behind `Adto`, on fakes and on time that only the test moves.
 * The line, the jobs, the app's coroutines and its main thread share one queue,
 * so after [settle] there is nothing left to do but wait for time, or for what
 * the test holds. Needs Robolectric.
 *
 *     val h = Harness()
 *     h.start()
 *     h.starts.open()
 *     h.settle()
 *     assertEquals(listOf("POST /api/v1/…"), h.transport.paths)
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class Harness(var wiring: Wiring = Wiring()) {
    val scheduler = TestCoroutineScheduler()
    val clock = FakeClock(scheduler)
    val transport = FakeTransport(clock)
    val storage = FakeStorage()

    /** In place of [storage], for a test of a real folder. From the next start on. */
    var disk: Storage? = null
    val device = FakeDevice()
    val log = FakeLogger()
    val starts = FakeAppStarts(this)

    // One dispatcher for each: work that goes from one to the other has to queue
    // up, as it does between real threads.
    private val app = CoroutineScope(StandardTestDispatcher(scheduler, "app"))
    private val mainThread = StandardTestDispatcher(scheduler, "main")
    val main = Executor { task ->
        mainThread.dispatch(EmptyCoroutineContext) {
            isOnMain = true
            try {
                task.run()
            } finally {
                isOnMain = false
            }
        }
    }

    /** Whether what runs now is on the app's main thread. */
    var isOnMain = false
        private set

    var sdk: Sdk = newSdk()
        private set

    private var lastConfig: AdtoConfig = config().build()

    /** What work of a process waits for, a timer or an answer, never comes back to its line once it has ended. */
    private class Process(private val line: CoroutineDispatcher) : CoroutineDispatcher() {
        var ended = false

        override fun dispatch(context: CoroutineContext, block: Runnable) =
            line.dispatch(context) { if (!ended) block.run() }
    }

    private lateinit var process: Process

    /** An SDK that has not started, behind `Adto` from now on. */
    private fun newSdk(): Sdk {
        // It ends with the process.
        System.clearProperty(SDK_MARK)
        return Sdk(main, log, whenMainIdle = { main.execute(it) }) { _, config ->
            process = Process(StandardTestDispatcher(scheduler, "line"))
            Parts(
                device = device,
                clock = clock,
                log = log,
                storage = disk ?: storage,
                transport = transport,
                lineDispatcher = process,
                jobDispatcher = StandardTestDispatcher(scheduler, "jobs"),
                wiring = wiring,
            ).also { lastConfig = config }
        }.also { Adto.sdk = it }
    }

    fun start(config: AdtoConfig = lastConfig) = Adto.initialize(RuntimeEnvironment.getApplication(), config)

    /** The app's process ended and a new one started, on the same files. Nobody has opened the app in it. */
    fun relaunch(config: AdtoConfig = lastConfig) {
        end()
        start(config)
    }

    /** The app's process ended. Another one can [start], on the same files. */
    fun end() {
        if (::process.isInitialized) process.ended = true
        storage.relaunch()
        starts.relaunch()
        transport.sent.clear()
        sdk = newSdk()
    }

    /** Something the test asks [Core] on the line, after everything posted so far. */
    fun <T> onLine(read: (Core) -> T): T = now { sdk.ask { core, reply -> reply.success(read(core)) } }

    /** The same, but [steps] turns later: each time the line, the jobs and the app do what they have to do now. A test tries every number. */
    fun onLineAfter(steps: Int, work: (Core) -> Unit) = sdk.ask<Unit>(null) { core, reply ->
        fun turn(left: Int): Unit = if (left == 0) work(core) else core.line.post { turn(left - 1) }
        turn(steps)
        reply.success(Unit)
    }

    /** Runs everything that can run now. */
    fun settle() = scheduler.runCurrent()

    /** Lets [ms] pass, with every timer in its turn. */
    fun advance(ms: Long) {
        scheduler.advanceTimeBy(ms)
        scheduler.runCurrent()
    }

    /** Lets time pass, for a minute at most, until [done]. */
    fun until(done: () -> Boolean) {
        settle()
        repeat(6000) {
            if (done()) return
            advance(10)
        }
        throw AssertionError("still not true after a minute")
    }

    /** A call in a coroutine of the app. It begins in the next [settle]. */
    fun <T> call(block: suspend () -> T): Call<T> = Call(app, block)

    /** What the app is told about a call with a completion. */
    class Answer : AdtoCompletion {
        var isDone = false
            private set
        var error: AdtoError? = null
            private set

        override fun onComplete() {
            isDone = true
        }

        override fun onError(error: AdtoError) {
            isDone = true
            this.error = error
        }
    }

    /** The app's answer about collection. Unlike [call], in line at once: before whatever the test does next. */
    fun setEnabled(enabled: Boolean) = Answer().also { Adto.setEnabled(enabled, it) }

    /** In line at once, as [setEnabled]. */
    fun flush() = Answer().also { Adto.flush(it) }

    /** The result of [block], which must need no time to pass. */
    fun <T> now(block: suspend () -> T): T = call(block).also { settle() }.result

    class Call<T>(scope: CoroutineScope, block: suspend () -> T) {
        private val end = CompletableDeferred<Result<T>>()
        private val job: Job = scope.launch {
            end.complete(runCatching { block() })
        }

        val isDone get() = end.isCompleted

        /** Throws what the call threw. */
        val result: T get() = if (isDone) end.getCompleted().getOrThrow() else throw AssertionError("the call still waits")
        val error: Throwable? get() = if (isDone) end.getCompleted().exceptionOrNull() else null

        fun cancel() = job.cancel()
    }

    companion object {
        const val API_KEY = "adto_0123456789abcdef0123456789abcdef"

        fun config(): AdtoConfig.Builder =
            AdtoConfig.Builder(API_KEY).baseUrl("https://api.adto.app").linkRootDomain("adto.app")
    }
}
