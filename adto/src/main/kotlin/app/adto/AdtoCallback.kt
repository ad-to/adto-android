package app.adto

/** Gets the answer of one call, on the main thread. One of the two functions is called, once. */
public interface AdtoCallback<T> {
    public fun onSuccess(value: T)

    public fun onError(error: AdtoError)
}

/** Gets every value of its kind, on the main thread. */
public fun interface AdtoListener<T> {
    public fun onEvent(value: T)
}

/** Stops a listener. */
public fun interface AdtoCancellable {
    public fun cancel()
}
