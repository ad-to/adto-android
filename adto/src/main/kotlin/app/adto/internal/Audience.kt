package app.adto.internal

import app.adto.AdtoCancellable
import app.adto.AdtoInstall
import app.adto.AdtoLinkClick
import app.adto.AdtoListener
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Who listens to the SDK, and what it answers at once. The app can listen before the SDK has started. */
internal class Audience(main: Executor) {
    val links = Listeners<AdtoLinkClick>(main)
    val installs = Listeners<AdtoInstall>(main)

    /** A copy for calls that answer at once. Only the line changes it. */
    @Volatile
    var currentInstall: AdtoInstall? = null
}

/**
 * The listeners of one kind. The one structure beside the line: the app adds
 * and removes a listener at the moment of its call, from any thread.
 */
internal class Listeners<T>(private val main: Executor) {
    /** One listener or one collector. */
    internal class Listener<T>(private val hand: (T) -> Unit) {
        /** Touched on the line only. */
        var heardAny: Boolean = false
            private set

        fun tell(value: T) {
            heardAny = true
            hand(value)
        }
    }

    private val all = CopyOnWriteArrayList<Listener<T>>()

    val isEmpty: Boolean get() = all.isEmpty()

    operator fun contains(listener: Listener<T>): Boolean = listener in all

    /** On the line: [value] to everybody. */
    fun tell(value: T) {
        for (listener in all) listener.tell(value)
    }

    /**
     * Calls [listener] on the main thread, and not once more after `cancel()`
     * was called there. [added] tells the line about it.
     */
    fun add(listener: AdtoListener<T>, added: (Listener<T>) -> Unit): AdtoCancellable {
        lateinit var entry: Listener<T>
        entry = Listener { value -> main.execute { if (entry in all) listener.onEvent(value) } }
        all += entry
        added(entry)
        return AdtoCancellable { all -= entry }
    }

    /** Each collector is one listener, for as long as it collects. It misses nothing, however slow it is. */
    fun asFlow(added: (Listener<T>) -> Unit): Flow<T> = flow {
        val values = Channel<T>(Channel.UNLIMITED)
        val entry = Listener<T> { values.trySend(it) }
        all += entry
        try {
            added(entry)
            for (value in values) emit(value)
        } finally {
            all -= entry
        }
    }
}
