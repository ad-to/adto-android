package app.adto.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class PercentEncodingTest {
    /** The values come from Dart. */
    @Test
    fun `encodes as Dart does`() {
        val text = "aZ9-_.!~*'() /?&=+%é😀"
        assertEquals("aZ9-_.!~*'()%20%2F%3F%26%3D%2B%25%C3%A9%F0%9F%98%80", encodePathPart(text))
        assertEquals("aZ9-_.%21~%2A%27%28%29+%2F%3F%26%3D%2B%25%C3%A9%F0%9F%98%80", encodeQueryPart(text))
        assertEquals(text, LinkUrl.decode(encodePathPart(text)))
    }
}
