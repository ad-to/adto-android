package app.adto.testing

import app.adto.Adto
import app.adto.AdtoConfig
import app.adto.internal.Core
import app.adto.internal.Parts
import app.adto.internal.Sdk
import app.adto.internal.Wiring
import java.util.concurrent.Executor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
    val device = FakeDevice()
    val log = FakeLogger()
    val starts = FakeAppStarts(this)

    // One dispatcher for each: work that goes from one to the other has to queue
    // up, as it does between real threads.
    private val app = CoroutineScope(StandardTestDispatcher(scheduler, "app"))
    private val mainThread = StandardTestDispatcher(scheduler, "main")
    val main = Executor { mainThread.dispatch(EmptyCoroutineContext, it) }

    var sdk: Sdk = newSdk()
        private set

    private var lastConfig: AdtoConfig = config().build()

    /** An SDK that has not started, behind `Adto` from now on. */
    private fun newSdk() = Sdk(main, log) { _, config ->
        Parts(
            device = device,
            clock = clock,
            log = log,
            storage = storage,
            transport = transport,
            lineDispatcher = StandardTestDispatcher(scheduler, "line"),
            jobDispatcher = StandardTestDispatcher(scheduler, "jobs"),
            wiring = wiring,
        ).also { lastConfig = config }
    }.also { Adto.sdk = it }

    fun start(config: AdtoConfig = lastConfig) = Adto.initialize(RuntimeEnvironment.getApplication(), config)

    /** The app's process ended and a new one started, on the same files. */
    fun relaunch(config: AdtoConfig = lastConfig) {
        storage.relaunch()
        starts.relaunch()
        transport.sent.clear()
        sdk = newSdk()
        start(config)
    }

    /** Something the test asks [Core] on the line, after everything posted so far. */
    fun <T> onLine(read: (Core) -> T): T = now { sdk.ask { core, reply -> reply.success(read(core)) } }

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
