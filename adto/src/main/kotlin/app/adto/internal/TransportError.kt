package app.adto.internal

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Why a request got no answer, from what Android's client threw. */
internal fun transportException(e: Throwable): TransportException {
    val kind = when (e) {
        is InterruptedIOException -> TransportFailure.TIMEOUT
        is UnknownHostException -> TransportFailure.DNS
        is SSLException -> TransportFailure.TLS
        else -> TransportFailure.CONNECTION
    }
    // Only a network error may speak for itself: others repeat the header they
    // do not like, and the key is in one.
    val text = e.message?.takeIf { e is IOException }
    return TransportException(kind, listOfNotNull(e.javaClass.simpleName, text).joinToString(": "))
}

/** Shorter values, such as a page size, are no ids. */
private const val SHORTEST_ID = 8

/**
 * [text] without the address of the request and the ids in it: apps send the
 * message of an error on to their crash reporters.
 */
internal fun transportErrorText(text: String, url: String): String {
    val path = "/" + url.substringAfter("://").substringBefore('?').substringAfter('/', "")
    var clean = text.replace(url, path)
    val values = url.substringAfter('?', "").split('&').map { it.substringAfter('=', "") }
    for (value in values) {
        val decoded = LinkUrl.decode(value.replace('+', ' '))
        if (decoded.length >= SHORTEST_ID) clean = clean.replace(decoded, "…").replace(value, "…")
    }
    return clean
}
