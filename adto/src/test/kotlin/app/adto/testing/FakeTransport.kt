package app.adto.testing

import app.adto.internal.Clock
import app.adto.internal.HttpRequest
import app.adto.internal.HttpResponse
import app.adto.internal.HttpTransport
import app.adto.internal.Json
import app.adto.internal.SendPermit
import app.adto.internal.TransportException
import app.adto.internal.TransportFailure
import app.adto.internal.asObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The server, in memory. A path in a call here may end in `*` for all that
 * begin with it. The last answer set for a path counts.
 */
internal class FakeTransport(private val clock: Clock) : HttpTransport {
    /** A request that was sent: its permit was good, if it had one. */
    class Sent(val request: HttpRequest, val atMs: Long) {
        val method get() = request.method
        private val address = request.url.substringAfter("://").let { it.substring(it.indexOf('/').coerceAtLeast(0)) }
        val path = address.substringBefore('?')
        val query = address.substringAfter('?', "")
        val text get() = request.body?.toString(Charsets.UTF_8).orEmpty()
        val json: Map<String, Any?> get() = Json.read(text).asObject() ?: error("$this has no JSON object")

        fun header(name: String) = request.headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

        override fun toString() = "$method $path"
    }

    /** One that is not [fromServer] comes from something in between, and names no request. With a [failure] there is no answer. */
    class Answer(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
        val fromServer: Boolean = true,
        val delayMs: Long = 0,
        val failure: TransportFailure? = null,
    )

    /** Holds a request until [release]. */
    class Hold {
        private val gate = CompletableDeferred<Unit>()

        /** Requests that came to it and still wait. */
        var waiting = 0
            private set

        fun release() {
            gate.complete(Unit)
        }

        suspend fun pass() {
            waiting++
            try {
                gate.await()
            } finally {
                waiting--
            }
        }
    }

    val sent = mutableListOf<Sent>()

    /** Requests whose permit was revoked before they were sent. */
    var refused = 0
        private set

    /** The permits of all requests that came here, sent or not. */
    val permits = mutableListOf<SendPermit>()

    /** How far the server's clock is ahead of the phone's. Null: the answers have no `Date`. */
    var serverAheadMs: Long? = 0

    /** Asked before the answers by path; null passes on. */
    var answer: ((Sent) -> Answer?)? = null

    private val answers = mutableListOf<Pair<String, Answer>>()
    private val failures = mutableListOf<Pair<String, TransportFailure>>()
    private val holds = mutableListOf<Pair<String, Hold>>()
    private val earlyHolds = mutableListOf<Pair<String, Hold>>()

    /** The paths of [sent], as `POST /api/v1/events`. */
    val paths get() = sent.map { it.toString() }

    fun sentTo(path: String) = sent.filter { matches(path, it.path) }

    fun answer(path: String, status: Int, body: String, headers: Map<String, String> = emptyMap()) {
        failures.removeAll { it.first == path }
        answers += path to Answer(status, body, headers)
    }

    fun answer(path: String, body: String) = answer(path, 200, body)

    /** From now on, requests to [path] get no answer. */
    fun fail(path: String, kind: TransportFailure = TransportFailure.CONNECTION) {
        failures += path to kind
    }

    /** Requests to [path] are sent, and wait for their answer. */
    fun hold(path: String) = Hold().also { holds += path to it }

    /** Requests to [path] wait right before they are sent: the moment an opt-out has to stop them. */
    fun holdBeforeSend(path: String) = Hold().also { earlyHolds += path to it }

    /** Holds no new request. One that is held already stays so, as in a process that ended. */
    fun holdNoMore() {
        holds.clear()
        earlyHolds.clear()
    }

    override suspend fun send(request: HttpRequest, permit: SendPermit?): HttpResponse? {
        val path = Sent(request, clock.wallMs()).path
        permit?.let { permits += it }
        return withTimeoutOrNull(request.timeoutMs) {
            for ((pattern, hold) in earlyHolds.toList()) if (matches(pattern, path)) hold.pass()
            if (permit != null && !permit.begin()) {
                refused++
                return@withTimeoutOrNull Result(null)
            }
            val sent = Sent(request, clock.wallMs())
            this@FakeTransport.sent += sent
            val number = this@FakeTransport.sent.size
            for ((pattern, hold) in holds.toList()) if (matches(pattern, path)) hold.pass()
            Result(response(sent, number))
        }.let {
            if (permit?.isRevoked == true) return null
            it ?: throw TransportException(TransportFailure.TIMEOUT)
            it.response
        }
    }

    private class Result(val response: HttpResponse?)

    private suspend fun response(sent: Sent, number: Int): HttpResponse {
        val asked = answer?.invoke(sent)
        val failure = failures.lastOrNull { matches(it.first, sent.path) }?.second
        if (asked == null && failure != null) throw TransportException(failure)
        val answer = asked ?: answers.lastOrNull { matches(it.first, sent.path) }?.second ?: Answer(200, """{"ok":true}""")
        delay(answer.delayMs)
        answer.failure?.let { throw TransportException(it) }
        val own = buildMap {
            put("content-type", "application/json")
            if (answer.fromServer) put("x-request-id", "r-$number")
            serverAheadMs?.let { put("date", httpDate(clock.wallMs() + it)) }
        }
        return HttpResponse(answer.status, own + answer.headers, answer.body.toByteArray())
    }

    companion object {
        private fun matches(pattern: String, path: String) =
            if (pattern.endsWith('*')) path.startsWith(pattern.dropLast(1)) else path == pattern

        /** `Fri, 25 Dec 2026 10:00:00 GMT`: whole seconds, as every server writes it. */
        fun httpDate(ms: Long): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(Date(ms))
    }
}
