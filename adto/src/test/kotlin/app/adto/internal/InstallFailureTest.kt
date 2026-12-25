package app.adto.internal

import app.adto.AdtoError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstallFailureTest {
    private fun network(kind: TransportFailure) = AdtoError(AdtoError.Type.NETWORK, "x", cause = TransportException(kind))

    private fun refused(status: Int, code: String? = null) = AdtoError(AdtoError.Type.API, "x", statusCode = status, code = code, requestId = "r-1")

    @Test
    fun `a request without an answer says what broke`() {
        assertEquals("timeout", installFailure(network(TransportFailure.TIMEOUT)))
        assertEquals("dns", installFailure(network(TransportFailure.DNS)))
        assertEquals("tls", installFailure(network(TransportFailure.TLS)))
        assertEquals("connection", installFailure(network(TransportFailure.CONNECTION)))
        assertEquals("a login page answered", "connection", installFailure(AdtoError(AdtoError.Type.NETWORK, "x")))
    }

    @Test
    fun `a refusal is its status and its code, when that is a plain word`() {
        assertEquals("http_401:stale_timestamp", installFailure(refused(401, "stale_timestamp")))
        assertEquals("http_503", installFailure(refused(503)))
        assertEquals("http_400", installFailure(refused(400, "Bad Request!")))
        assertEquals("http_400", installFailure(refused(400, "x".repeat(41))))
    }

    @Test
    fun `an answer that names no request, or sends the SDK elsewhere, is not from AdTo`() {
        for (status in listOf(302, 403, 404, 503)) {
            assertEquals("connection", installFailure(AdtoError(AdtoError.Type.API, "x", statusCode = status)))
        }
        assertEquals("connection", installFailure(refused(307)))
    }

    @Test
    fun `anything else is other`() {
        assertEquals("other", installFailure(IllegalStateException("the id 1234 is wrong")))
        assertEquals("other", installFailure(AdtoError(AdtoError.Type.UNKNOWN, "x", statusCode = 200)))
    }

    @Test
    fun `what may pass is tried again, and only a lost connection at once`() {
        val both = listOf("timeout", "dns", "tls", "connection", "interrupted")
        val passing = listOf("http_500", "http_503:internal_error", "http_408", "http_429:rate_limited")
        val lasting = listOf("http_400", "http_401:stale_timestamp", "http_402:plan_limit", "http_403", "http_413", "other")
        assertEquals(both + passing, (both + passing + lasting).filter(::mayPass))
        assertEquals(both, (both + passing + lasting).filter(::isConnectionFailure))
    }

    @Test
    fun `a saved word is sent as it is`() {
        for (word in listOf("timeout", "dns", "tls", "connection", "interrupted", "other", "http_503", "http_401:stale_timestamp")) {
            assertEquals(word, previousError(word))
        }
        assertNull(previousError(null))
        assertNull(previousError(""))
    }

    @Test
    fun `the text that old versions of flutter_adto saved is read, and never sent`() {
        for ((text, word) in listOf(
            "AdtoError: Failed to log app install: request timed out" to "timeout",
            "AdtoError: Network error: ClientException with SocketException: Failed host lookup: 'api.adto.app' (OS Error: No address associated with hostname, errno = 7)" to "dns",
            "AdtoError: Network error: HandshakeException: Handshake error in client (OS Error: CERTIFICATE_VERIFY_FAILED)" to "tls",
            "AdtoError: Network error: ClientException with SocketException: Connection refused, address = 10.0.0.7" to "connection",
            "AdtoError: SDK request timestamp is stale (Status: 401, stale_timestamp) [request r1]" to "http_401:stale_timestamp",
            "AdtoError: Bad gateway (Status: 502)" to "http_502",
            "FormatException: device 1234" to "other",
        )) {
            assertEquals(text, word, previousError(text))
        }
    }
}
