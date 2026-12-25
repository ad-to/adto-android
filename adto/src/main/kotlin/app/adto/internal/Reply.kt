package app.adto.internal

import app.adto.AdtoCallback
import app.adto.AdtoError
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher

/**
 * Where the answer to one of the app's calls goes, from the line or from a job.
 * Only the first answer counts. It never runs the app's code in place.
 */
internal abstract class Reply<T> {
    private val answered = AtomicBoolean()

    /**
     * [taken] is called once the app really has [value], and never when its
     * caller was cancelled before: on the caller's thread, before any code of
     * the app that comes after the call.
     */
    fun success(value: T, taken: () -> Unit = {}) {
        if (answered.compareAndSet(false, true)) deliver(value, null, taken)
    }

    fun failure(error: AdtoError) {
        if (answered.compareAndSet(false, true)) deliver(null, error) { }
    }

    /** [value] counts when [error] is null. */
    protected abstract fun deliver(value: T?, error: AdtoError?, taken: () -> Unit)
}

/** Tells a callback, on the app's main thread. */
internal class CallbackReply<T>(private val main: Executor, private val callback: AdtoCallback<T>?) : Reply<T>() {
    override fun deliver(value: T?, error: AdtoError?, taken: () -> Unit) {
        if (callback == null) return
        main.execute {
            taken()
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
    private class Taken<T>(val value: T, val tell: () -> Unit)

    private val answer = CompletableDeferred<Taken<T>>()

    /** A caller that is cancelled does not get past the wait, also when the answer is there already. */
    suspend fun await(): T = answer.await().also { it.tell() }.value

    override fun deliver(value: T?, error: AdtoError?, taken: () -> Unit) {
        dispatcher.dispatch(EmptyCoroutineContext) {
            @Suppress("UNCHECKED_CAST")
            if (error == null) answer.complete(Taken(value as T, taken)) else answer.completeExceptionally(error)
        }
    }
}
