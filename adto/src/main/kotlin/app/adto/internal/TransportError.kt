package app.adto.internal

import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Why a request got no answer, from what the system's client threw. */
internal fun transportException(e: Throwable) = TransportException(
    when (e) {
        is InterruptedIOException -> TransportFailure.TIMEOUT
        is UnknownHostException -> TransportFailure.DNS
        is SSLException -> TransportFailure.TLS
        else -> TransportFailure.CONNECTION
    },
)
