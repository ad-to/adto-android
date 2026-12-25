package app.adto.internal

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Test

class TransportErrorTest {
    private val url = "https://api.adto.app/api/v1/attribution?device_id=a1b2c3d4e5f60718&n=20&name=some+one%2Felse"

    @Test
    fun `says what kind of failure it was`() {
        fun check(kind: TransportFailure, text: String, e: Throwable) {
            val failure = transportException(e)
            assertEquals(kind, failure.kind)
            assertEquals(text, failure.text)
        }
        check(TransportFailure.DNS, "UnknownHostException: Unable to resolve host \"api.adto.app\"", UnknownHostException("Unable to resolve host \"api.adto.app\""))
        check(TransportFailure.TIMEOUT, "SocketTimeoutException", SocketTimeoutException())
        check(TransportFailure.TLS, "SSLHandshakeException: Chain validation failed", SSLHandshakeException("Chain validation failed"))
        check(TransportFailure.CONNECTION, "ConnectException: refused", ConnectException("refused"))
        check(TransportFailure.CONNECTION, "IllegalArgumentException", IllegalArgumentException("Unexpected char in Authorization: Bearer key"))
    }

    @Test
    fun `leaves out the address and every id in it`() {
        fun clean(text: String) = transportErrorText(text, url)
        assertEquals("no answer from /api/v1/attribution", clean("no answer from $url"))
        assertEquals("ftp://example.com/?device_id=…", clean("ftp://example.com/?device_id=a1b2c3d4e5f60718"))
        assertEquals("decoded or not", "… and …", clean("some one/else and some+one%2Felse"))
        assertEquals("a short value is no id", "after 20 s", clean("after 20 s"))
        assertEquals("no query", "x /", transportErrorText("x https://a.b", "https://a.b"))
    }
}
