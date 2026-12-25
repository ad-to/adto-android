package app.adto.internal

import app.adto.device.StateFile
import java.util.concurrent.atomic.AtomicReference

// The SDK reaches everything outside its own logic through the interfaces in
// this file and through Device (app.adto.device). Tests replace each of them.

// --- network ---

internal class HttpRequest(
    val method: String,
    val url: String,
    val headers: List<Pair<String, String>>,
    val body: ByteArray?,
    /** For the whole call, from [HttpTransport.send] to the last byte of the answer. */
    val timeoutMs: Long,
)

internal class HttpResponse(
    val status: Int,
    /** Names in lower case. */
    val headers: Map<String, String>,
    val body: ByteArray,
)

internal enum class TransportFailure(val text: String) {
    TIMEOUT("no answer in time"),
    DNS("the server's address was not found"),
    TLS("no secure connection"),
    CONNECTION("no connection, or it broke"),
}

/**
 * The request got no answer. Crash reporters send the causes of an error too,
 * so this has our own text only: the system's can name the phone's address, or
 * the URL and the ids in it.
 */
internal class TransportException(val kind: TransportFailure) : Exception(kind.text)

/**
 * Leave to send one request of the SDK's own. An opt-out revokes every permit;
 * the transport asks [begin] right before it sends. Exactly one of the two
 * wins, so no request starts after an opt-out has returned.
 */
internal class SendPermit {
    private enum class State { OPEN, BEGUN, REVOKED }

    private val state = AtomicReference(State.OPEN)

    val isOpen: Boolean get() = state.get() == State.OPEN

    /** Nothing was sent with it, and nothing will be. */
    val isRevoked: Boolean get() = state.get() == State.REVOKED

    /** False: the permit was revoked (or already used). Do not send. */
    fun begin(): Boolean = state.compareAndSet(State.OPEN, State.BEGUN)

    fun revoke() {
        state.compareAndSet(State.OPEN, State.REVOKED)
    }
}

internal interface HttpTransport {
    /**
     * One request, one answer, whatever its status. Null when [permit] was
     * revoked: nothing was sent. Throws [TransportException] only, except that
     * a cancelled call ends like any cancelled coroutine.
     */
    suspend fun send(request: HttpRequest, permit: SendPermit?): HttpResponse?
}

// --- time ---

internal interface Clock {
    /** The phone's clock, in milliseconds since 1970. The user can change it. */
    fun wallMs(): Long

    /** Never goes back. For waits and timeouts. */
    fun monoMs(): Long

    /** How far the phone's time zone is from UTC now. */
    fun utcOffsetMin(): Int
}

internal interface Scheduler {
    /** Posts [run] to the line after [delayMs]. Once cancelled on the line, it never runs. */
    fun after(delayMs: Long, run: () -> Unit): Cancellable
}

internal fun interface Cancellable {
    fun cancel()
}

// --- disk: the SDK's own folder only ---

internal sealed interface ReadResult {
    class Found(val bytes: ByteArray) : ReadResult

    /** Only when the system says that there is no such file. */
    object Missing : ReadResult

    /** There may be a file. Never treat this as "nothing saved". */
    object Unreadable : ReadResult
}

/** Small files, read and written on the line. No function returns before its work is done. */
internal interface Storage {
    fun read(file: StateFile): ReadResult

    /** All of [bytes] or nothing. Throws when they could not be saved. */
    fun write(file: StateFile, bytes: ByteArray)

    /** A missing file is no error. Throws when the file may still be there. */
    fun delete(file: StateFile)
}

// --- the line ---

/**
 * The one ordered queue that all work on the SDK's state goes through. A
 * command never waits (it is no `suspend` function), so nothing can come
 * between its steps. What waits is a job beside the line, which holds no state
 * and reaches it through [run].
 */
internal interface Line {
    /**
     * From any thread; never blocks and never throws. Commands run in the order
     * they were posted. [failed] hears when the command threw or could not run:
     * it must not throw, and only hand the news on.
     */
    fun post(failed: (Throwable) -> Unit = {}, command: (Core) -> Unit)

    /**
     * For jobs: runs [block] in the same queue and waits for its result. A
     * cancelled job may not get to it, or not hear its result. A job that must
     * save something calls this in `withContext(NonCancellable)`.
     */
    suspend fun <T> run(block: (Core) -> T): T
}

// --- log ---

internal interface Logger {
    /** Only with debug logging on. */
    fun debug(text: () -> String)

    /** Always. For what the app's developer has to know. */
    fun warn(text: String)
}
