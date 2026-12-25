package app.adto

/** Gets the answer of one call, on the main thread. One of the two functions is called, once. */
public interface AdtoCallback<in T> {
    public fun onSuccess(value: T)

    public fun onError(error: AdtoError)
}

/** Hears that a call without an answer has ended, on the main thread. One of the two functions is called, once. */
public interface AdtoCompletion {
    public fun onComplete()

    public fun onError(error: AdtoError)
}

internal fun AdtoCompletion.asCallback(): AdtoCallback<Unit> = object : AdtoCallback<Unit> {
    override fun onSuccess(value: Unit) = onComplete()

    override fun onError(error: AdtoError) = this@asCallback.onError(error)
}

/** Gets every value of its kind, on the main thread. */
public fun interface AdtoListener<T> {
    public fun onEvent(value: T)
}

/** Stops a listener. */
public fun interface AdtoCancellable {
    public fun cancel()
}
