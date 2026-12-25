package app.adto.internal

import app.adto.AdtoCallback
import app.adto.AdtoError
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi

/**
 * Where the answer to one of the app's calls goes, from the line or from a job.
 * Only the first answer counts. It never runs the app's code in place.
 */
internal abstract class Reply<T> {
    private val answered = AtomicBoolean()

    /** [lost] is called, on any thread, when nobody gets [value]: the caller was cancelled, or gave no callback. */
    fun success(value: T, lost: () -> Unit = {}) {
        if (answered.compareAndSet(false, true)) deliver(value, null, lost)
    }

    fun failure(error: AdtoError) {
        if (answered.compareAndSet(false, true)) deliver(null, error) { }
    }

    /** [value] counts when [error] is null. */
    protected abstract fun deliver(value: T?, error: AdtoError?, lost: () -> Unit)
}

/** Tells a callback, on the app's main thread. */
internal class CallbackReply<T>(private val main: Executor, private val callback: AdtoCallback<T>?) : Reply<T>() {
    override fun deliver(value: T?, error: AdtoError?, lost: () -> Unit) {
        if (callback == null) return lost()
        main.execute {
            @Suppress("UNCHECKED_CAST")
            if (error == null) callback.onSuccess(value as T) else callback.onError(error)
        }
    }
}

/**
 * Resumes a coroutine of the app, from a thread of [dispatcher]: a coroutine
 * that is not bound to a thread goes on where it is resumed, which must not be
 * the line.
 */
internal class WaitingReply<T>(private val dispatcher: CoroutineDispatcher) : Reply<T>() {
    private class Given<T>(val value: T, val lost: () -> Unit)

    private val answer = CompletableDeferred<Given<T>>()

    @OptIn(ExperimentalCoroutinesApi::class) // `getCompleted`, of an answer that is complete.
    suspend fun await(): T {
        try {
            return answer.await().value
        } catch (cancelled: CancellationException) {
            // The answer may be here already, or still come.
            answer.invokeOnCompletion { broken -> if (broken == null) answer.getCompleted().lost() }
            throw cancelled
        }
    }

    override fun deliver(value: T?, error: AdtoError?, lost: () -> Unit) {
        dispatcher.dispatch(EmptyCoroutineContext) {
            @Suppress("UNCHECKED_CAST")
            if (error == null) answer.complete(Given(value as T, lost)) else answer.completeExceptionally(error)
        }
    }
}
