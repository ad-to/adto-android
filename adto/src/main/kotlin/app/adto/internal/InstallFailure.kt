package app.adto.internal

import app.adto.AdtoError

// Why a try to register the install failed, in one short word. It is saved with
// the install, and the next try sends it as `previous_error`: `timeout`, `dns`,
// `tls`, `connection`, `interrupted`, `other`, `http_503` or
// `http_401:stale_timestamp`. Never the text of an error.

/** The app was closed or the user said no before the try had ended. */
internal const val INTERRUPTED = "interrupted"

/** Nothing that a better connection would fix. */
internal const val OTHER_FAILURE = "other"

/** No answer came. */
private val connectionFailures = setOf("timeout", "dns", "tls", "connection", INTERRUPTED)

private val httpFailure = Regex("""http_(\d{3})(?::[a-z0-9_.-]{1,40})?""")
private val errorCode = Regex("[a-z0-9_.-]{1,40}")

internal fun installFailure(e: Throwable): String {
    if (e !is AdtoError) return OTHER_FAILURE
    if (isFromElsewhere(e)) return "connection"
    (e.cause as? TransportException)?.let {
        return when (it.kind) {
            TransportFailure.TIMEOUT -> "timeout"
            TransportFailure.DNS -> "dns"
            TransportFailure.TLS -> "tls"
            TransportFailure.CONNECTION -> "connection"
        }
    }
    return if (e.type == AdtoError.Type.API) httpFailure("${e.statusCode}", e.code) else OTHER_FAILURE
}

/**
 * Whether something between the phone and AdTo answered, such as a gateway whose
 * server is down. AdTo names the request in every answer and never sends the SDK
 * elsewhere.
 */
internal fun isFromElsewhere(e: AdtoError): Boolean = when (e.type) {
    AdtoError.Type.API -> e.requestId == null || e.statusCode in 300..399
    AdtoError.Type.NETWORK -> e.cause !is TransportException
    else -> false
}

private fun httpFailure(status: String, code: String?): String =
    if (code != null && errorCode.matches(code)) "http_$status:$code" else "http_$status"

/** Whether the same request may work in a minute. One that the server refused for what it is waits for the next start of the app. */
internal fun mayPass(failure: String): Boolean {
    val status = httpFailure.matchEntire(failure)?.groupValues?.get(1)?.toInt()
    return if (status == null) failure != OTHER_FAILURE else installRetryDecision(status) == RetryDecision.RETRY_NOW
}

/** Whether a connection that works again may be all it takes. A server that answered keeps its own pause, or every waiting phone would come back at once. */
internal fun isConnectionFailure(failure: String): Boolean = failure in connectionFailures

/** What to send for a saved failure. Old versions of flutter_adto saved the text of the error, which can hold an address. */
internal fun previousError(saved: String?): String? {
    if (saved.isNullOrEmpty()) return null
    if (saved in connectionFailures || saved == OTHER_FAILURE || httpFailure.matches(saved)) return saved
    oldStatus.find(saved)?.let { return httpFailure(it.groupValues[1], it.groupValues[2].ifEmpty { null }) }
    return oldTexts.firstOrNull { (_, texts) -> texts.any { it in saved } }?.first ?: OTHER_FAILURE
}

private val oldStatus = Regex("""\(Status: (\d{3})(?:, ([^)\s]+))?\)""")

/** In this order: the text of a more exact failure also has that of a broken connection. */
private val oldTexts = listOf(
    "timeout" to listOf("timed out", "TimeoutException"),
    "dns" to listOf("Failed host lookup", "No address associated with hostname", "nodename nor servname"),
    "tls" to listOf("HandshakeException", "TlsException", "CertificateException", "CERTIFICATE_VERIFY_FAILED"),
    "connection" to listOf("SocketException", "ClientException", "HttpException", "Network error"),
)
