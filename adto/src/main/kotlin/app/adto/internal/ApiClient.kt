package app.adto.internal

import app.adto.AdtoConfig
import app.adto.AdtoError
import kotlin.math.abs

internal class ApiRequest(
    val method: String,
    /** From `/api/v1` on, with its query. */
    val path: String,
    /** For the message of an error: `Failed to create link`. */
    val failure: String,
    /** For the whole call, a second send included. */
    val timeoutMs: Long = 30_000,
    /** Any other status is an error. */
    val accept: Set<Int> = setOf(200),
    /** The public calls carry nothing that names the app. */
    val signed: Boolean = true,
    /** Whether to send it again at once when the phone's clock was wrong. */
    val resend: Boolean = true,
    /** Called once, on the line, in the step that signs the request. */
    val body: ((Core) -> Map<String, Any?>)? = null,
)

internal class ApiAnswer(
    val status: Int,
    /** Empty when the answer had none. */
    val body: Map<String, Any?>,
    /** The server's id of the request. */
    val requestId: String?,
) {
    /** False: it names no request, as every answer of AdTo does. The sign-in page of a Wi-Fi network can answer with JSON too. */
    val isFromAdto: Boolean get() = requestId != null
}

/** Every request to AdTo: signed on the line, sent beside it. Called from jobs. */
internal class ApiClient(
    private val line: Line,
    private val config: AdtoConfig,
    private val transport: HttpTransport,
    private val clock: Clock,
    private val sdkIdentity: String,
) {
    /**
     * Sends one of the SDK's own requests, for work that began under
     * [generation]. Null when an opt-out came first: then nothing (more) was
     * sent, and there is nothing left to do. Throws [AdtoError].
     */
    suspend fun report(request: ApiRequest, generation: Int): ApiAnswer? = exchange(request, generation)

    /** Sends a request the app asked for itself, whatever the choice about collection is. Throws [AdtoError]. */
    suspend fun ask(request: ApiRequest): ApiAnswer = checkNotNull(exchange(request, generation = null))

    /** A request that is ready to go, and the clock it was signed on. */
    private class Ready(val headers: List<Pair<String, String>>, val body: ByteArray?, val permit: SendPermit?, val offsetMs: Long)

    private suspend fun exchange(request: ApiRequest, generation: Int?): ApiAnswer? {
        val url = config.apiUrl + request.path
        val deadline = clock.monoMs() + request.timeoutMs

        /** On the line. Null when it may not be sent any more. */
        fun prepare(core: Core, body: ByteArray?): Ready? {
            val permit = if (generation == null) null else core.permit(generation) ?: return null
            return Ready(headers(request, body, core.serverClock.nowMs()), body, permit, core.serverClock.offsetMs)
        }

        suspend fun send(ready: Ready): HttpResponse? = try {
            val left = (deadline - clock.monoMs()).coerceAtLeast(1)
            transport.send(HttpRequest(request.method, url, ready.headers, ready.body, left), ready.permit)
        } catch (e: TransportException) {
            throw networkError(e, request)
        } finally {
            // One that was never used would stay in the core's list.
            ready.permit?.revoke()
        }

        val first = line.run { core ->
            // Before the body: what it reads may be gone after an opt-out.
            if (generation != null && !core.canSend(generation)) return@run null
            prepare(core, request.body?.let { Json.write(it(core)).toByteArray() })
        } ?: return null
        var answer = send(first) ?: return null
        val refused = request.signed && request.resend && answer.isClockRefusal()
        var stopped = false
        val second = line.run { core ->
            core.serverClock.observe(answer.headers)
            // The same time would be refused again.
            val learned = abs(core.serverClock.offsetMs - first.offsetMs) >= CLOCK_GAP_MIN_MS
            if (!refused || !learned || deadline <= clock.monoMs()) return@run null
            prepare(core, first.body).also { stopped = it == null }
        }
        if (stopped) return null
        if (second != null) {
            answer = send(second) ?: return null
            line.run { it.serverClock.observe(answer.headers) }
        }
        return read(answer, request)
    }

    private fun headers(request: ApiRequest, body: ByteArray?, nowMs: Long): List<Pair<String, String>> = buildList {
        if (body != null) add("Content-Type" to "application/json")
        add("User-Agent" to SDK_IDENTITY)
        if (!request.signed) return@buildList
        add("Authorization" to "Bearer ${config.apiKey}")
        add("x-adto-sdk" to sdkIdentity)
        addAll(signatureHeaders(config.apiKey, body ?: ByteArray(0), nowMs))
    }

    private suspend fun read(answer: HttpResponse, request: ApiRequest): ApiAnswer {
        val text = answer.text()
        if (answer.status !in request.accept) {
            val nowMs = line.run { it.serverClock.nowMs() }
            throw apiError(answer, "${request.failure} (HTTP ${answer.status})", nowMs)
        }
        val requestId = answer.headers["x-request-id"]
        Json.readObject(text)?.let { return ApiAnswer(answer.status, it, requestId) }
        if (requestId == null) throw notFromAdto(request)
        if (text.isBlank()) return ApiAnswer(answer.status, emptyMap(), requestId)
        throw unreadable(request, answer.status, requestId)
    }

    private fun networkError(e: TransportException, request: ApiRequest): AdtoError {
        val message = if (e.kind == TransportFailure.TIMEOUT) "${request.failure}: request timed out" else "Network error: ${e.kind.text}"
        return AdtoError(AdtoError.Type.NETWORK, message, cause = e)
    }
}

/** For an answer from something between the phone and AdTo, such as the login page of a Wi-Fi network. */
internal fun notFromAdto(request: ApiRequest) = AdtoError(AdtoError.Type.NETWORK, "${request.failure}: the answer is not from AdTo")

/** An answer of something in between, such as the login page of a Wi-Fi network, is none. */
internal fun ApiAnswer.fromAdto(request: ApiRequest): ApiAnswer = if (isFromAdto) this else throw notFromAdto(request)

/** For an answer of AdTo that is not JSON, or lacks what it is about. */
internal fun unreadable(request: ApiRequest, status: Int, requestId: String?) = AdtoError(
    AdtoError.Type.UNKNOWN,
    "${request.failure}: the answer could not be read",
    statusCode = status,
    requestId = requestId,
)

/** What the server says in an answer with an error. [fallback] is the message when it says nothing. */
internal fun apiError(answer: HttpResponse, fallback: String, nowMs: Long): AdtoError {
    val error = Json.readObject(answer.text())?.obj("error").orEmpty()
    // The answer's own clock wrote the date in it.
    val writtenAt = answer.headers["date"]?.let { HttpDate.read(it) } ?: nowMs
    val retryAfter = retryAfterMs(answer.headers["retry-after"], writtenAt)
    return AdtoError(
        AdtoError.Type.API,
        error.string("message") ?: fallback,
        statusCode = answer.status,
        code = error.string("code"),
        requestId = error.string("request_id") ?: answer.headers["x-request-id"],
        details = if (retryAfter == null) error else error + ("retry_after_ms" to retryAfter),
    )
}

private const val API_URL = "https://api.adto.app"
private const val LINK_ROOT = "adto.app"

/** Where the API is, without a slash at the end. */
internal val AdtoConfig.apiUrl: String get() = baseUrl?.trim()?.trimEnd('/')?.ifEmpty { null } ?: API_URL

/** Only for a server on the developer's own computer; the last one is that computer, seen from an emulator. */
private val hostsWithoutTls = setOf("localhost", "127.0.0.1", "[::1]", "10.0.2.2")

/** Whether the key and the ids would go through the network for all to read. */
internal val AdtoConfig.isUnprotected: Boolean
    get() = !apiUrl.startsWith("https://", ignoreCase = true) &&
        !(apiUrl.startsWith("http://", ignoreCase = true) && LinkUrl.parse(apiUrl)?.host in hostsWithoutTls)

/** The domain whose subdomains are the accounts' links. Null: the host of [apiUrl], which the app has set itself. */
internal val AdtoConfig.linkRoot: String?
    get() = linkRootDomain?.trim()?.trimEnd('.')?.ifEmpty { null } ?: LINK_ROOT.takeIf { baseUrl.isNullOrBlank() }

/** An answer that lacks what every one of its kind has. */
internal fun Map<String, Any?>.required(key: String): String =
    string(key) ?: throw AdtoError(AdtoError.Type.UNKNOWN, "The answer from AdTo has no \"$key\"")
