package app.adto.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class SignatureTest {
    private fun sign(key: String, body: String, nowMs: Long = 1_798_192_800_000) = signatureHeaders(key, body.toByteArray(), nowMs).toMap()

    /** The values come from Python's hmac and hashlib. */
    @Test
    fun `signs the time and the body with the key`() {
        val post = sign("adto_testkey", """{"device_id":"d1"}""")
        assertEquals("1798192800", post["x-adto-timestamp"])
        assertEquals("v1=b992523b8dc9d7965346a9a433395024e5f9452e502c8ae8406522a0bde6d4f4", post["x-adto-signature"])
        assertEquals("without a body", "v1=fe52b7b7bbaa49bf09081fad4b192d173954d1e9b21d418b9a5238ef14fe333f", sign("adto_testkey", "")["x-adto-signature"])
        assertEquals("UTF-8", "v1=1a836a7ed68e49e93de0c9145c740d106cf3230f05bb261cc1d6aac02e8ac7ee", sign("adto_مفتاح", """{"n":"é"}""")["x-adto-signature"])
    }

    @Test
    fun `the time is in whole seconds`() = assertEquals("1798192800", sign("k", "", 1_798_192_800_999)["x-adto-timestamp"])
}
