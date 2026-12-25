package app.adto

import app.adto.internal.ApiRequest
import app.adto.internal.TransportException
import app.adto.internal.TransportFailure
import app.adto.internal.transportException
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Harness
import java.net.ConnectException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkErrorTests {
    private val h = Harness()
    private val deviceId = "a1b2c3d4e5f60718"

    @Test
    fun `without a connection the error names neither the phone, nor the address, nor the device id in it`() {
        h.start()
        h.transport.answer = {
            throw transportException(
                ConnectException("failed to connect to api.adto.app/1.2.3.4 (port 443) from /10.0.0.7 (port 51234): ${it.request.url}"),
            )
        }
        val request = ApiRequest("GET", "/api/v1/attribution?device_id=$deviceId", "Failed to read the attribution")
        val call = h.call { h.sdk.ask { core, reply -> core.answer(reply) { core.api.ask(request) } } }
        h.settle()

        assertEquals("device_id=$deviceId", h.transport.sent.single().query)
        val error = call.error as AdtoError
        assertEquals(AdtoError.Type.NETWORK, error.type)
        assertNull(error.statusCode)
        assertEquals("Network error: no connection, or it broke", error.message)
        // A crash reporter sends all of these.
        val texts = generateSequence<Throwable>(error) { it.cause }.flatMap { listOf(it.toString(), it.stackTraceToString()) }
        for (text in texts) {
            for (secret in listOf(deviceId, "device_id", "10.0.0.7", "51234", "1.2.3.4")) assertFalse(text, secret in text)
        }
        // The SDK itself still knows what it was.
        assertEquals(TransportFailure.CONNECTION, (error.cause as TransportException).kind)
    }

    @Test
    fun `a failed request is not the end of the next one`() {
        h.start()
        val request = ApiRequest("GET", "/x", "Failed")
        h.transport.fail("/x")
        val api = h.onLine { it.api }
        assertTrue(h.call { api.ask(request) }.also { h.settle() }.error is AdtoError)
        h.transport.answer = { Answer(200, "{}") }
        assertEquals(200, h.now { api.ask(request) }.status)
    }
}
