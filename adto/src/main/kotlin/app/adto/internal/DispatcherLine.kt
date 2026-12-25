package app.adto.internal

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The line on [dispatcher], which must run one task at a time, in the order
 * they came: a single thread, or the one queue of a test.
 */
internal class DispatcherLine(
    private val dispatcher: CoroutineDispatcher,
    private val log: Logger,
    makeCore: (Line) -> Core,
) : Line {
    /** Made by the first command and touched on the line only. */
    private val core by lazy(LazyThreadSafetyMode.NONE) { makeCore(this) }

    override fun post(failed: (Throwable) -> Unit, command: (Core) -> Unit) {
        val task = Runnable {
            // What gets out of a thread ends the app.
            try {
                command(core)
            } catch (e: Throwable) {
                log.warn("A step inside the SDK failed: ${e.javaClass.simpleName}")
                failed(e)
            }
        }
        try {
            dispatcher.dispatch(EmptyCoroutineContext, task)
        } catch (e: Throwable) {
            // The phone has no thread left for the line.
            log.warn("The SDK could not start its work: ${e.javaClass.simpleName}")
            failed(e)
        }
    }

    override suspend fun <T> run(block: (Core) -> T): T = withContext(dispatcher) { block(core) }

    companion object {
        /** One daemon thread, which must not keep the app's process alive. */
        fun thread(): CoroutineDispatcher =
            Executors.newSingleThreadExecutor { Thread(it, "adto-line").apply { isDaemon = true } }
                .asCoroutineDispatcher()
    }
}

/** Waits in a job of [jobs], then posts to [line]. */
internal class JobScheduler(private val jobs: CoroutineScope, private val line: Line) : Scheduler {
    override fun after(delayMs: Long, run: () -> Unit): Cancellable {
        val cancelled = AtomicBoolean()
        val waiting = jobs.launch {
            delay(delayMs)
            // It can still be cancelled while it waits for its turn on the line.
            line.post { if (!cancelled.get()) run() }
        }
        return Cancellable {
            cancelled.set(true)
            waiting.cancel()
        }
    }
}
