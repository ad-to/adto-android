package app.adto.internal

import java.util.Date
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenParamsTest {
    @Test
    fun `texts, finite numbers and booleans stay, and nothing else`() {
        val params = mapOf(
            "id" to 7,
            "price" to 9.5,
            "ratio" to 0.1f,
            "ok" to false,
            "name" to "shoes",
            "inf" to Double.POSITIVE_INFINITY,
            "nan" to Float.NaN,
            "list" to listOf(1),
            "map" to mapOf("a" to 1),
            "date" to Date(0),
            "none" to null,
            3 to "a key that is no text",
        )
        assertEquals(mapOf("id" to 7L, "price" to 9.5, "ratio" to 0.1, "ok" to false, "name" to "shoes"), screenParams(params))
    }

    @Test
    fun `a text is cut to 256 characters`() {
        assertEquals("é".repeat(256), screenParams(mapOf("q" to "é".repeat(400)))!!["q"])
        assertEquals("é".repeat(256), screenParams(mapOf("q" to "é".repeat(256)))!!["q"])
    }

    @Test
    fun `nothing left is null`() {
        assertNull(screenParams(null))
        assertNull(screenParams(emptyMap<String, Any>()))
        assertNull(screenParams(mapOf("x" to null)))
        assertNull(screenParams(mapOf("x" to Double.NaN)))
    }

    @Test
    fun `it is a copy, also of a number that can change`() {
        val number = AtomicInteger(1)
        val params = mutableMapOf<String, Any?>("n" to number)
        val copy = screenParams(params)
        number.set(2)
        params["late"] = true
        assertEquals(mapOf("n" to 1.0), copy)
    }

    @Test
    fun `a map that fails keeps what was read before`() {
        assertEquals(mapOf("a" to 1L), screenParams(FailingMap()))
    }

    /** Has one entry, and then fails as a map does that another thread changes. */
    private class FailingMap : java.util.AbstractMap<String, Any?>() {
        override val entries = object : java.util.AbstractSet<MutableMap.MutableEntry<String, Any?>>() {
            override val size = 2
            override fun iterator() = object : MutableIterator<MutableMap.MutableEntry<String, Any?>> {
                private var read = false
                override fun hasNext() = true
                override fun remove() = Unit
                override fun next(): MutableMap.MutableEntry<String, Any?> {
                    if (read) throw ConcurrentModificationException()
                    read = true
                    return SimpleEntry("a", 1)
                }
            }
        }
    }
}
