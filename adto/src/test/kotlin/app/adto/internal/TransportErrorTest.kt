package app.adto.internal

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransportErrorTest {
    @Test
    fun `says what kind of failure it was, in our own words`() {
        fun check(kind: TransportFailure, text: String, e: Throwable) {
            val failure = transportException(e)
            assertEquals(kind, failure.kind)
            assertEquals(text, failure.message)
            assertNull("which would have the system's words", failure.cause)
        }
        check(TransportFailure.DNS, "the server's address was not found", UnknownHostException("Unable to resolve host \"api.adto.app\""))
        check(TransportFailure.TIMEOUT, "no answer in time", SocketTimeoutException())
        check(TransportFailure.TLS, "no secure connection", SSLHandshakeException("Chain validation failed"))
        check(TransportFailure.CONNECTION, "no connection, or it broke", IllegalArgumentException("Unexpected char in Authorization: Bearer key"))
        // As Android writes it, with the phone's own address.
        check(
            TransportFailure.CONNECTION,
            "no connection, or it broke",
            ConnectException("failed to connect to api.adto.app/1.2.3.4 (port 443) from /10.0.0.7 (port 51234) after 30000ms"),
        )
    }
}
