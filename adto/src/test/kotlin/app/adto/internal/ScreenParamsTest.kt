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
    fun `an emoji is not cut in half`() {
        fun param(text: String) = screenParams(mapOf("q" to text))!!["q"]
        for ((max, cut) in listOf<Pair<Int, (String) -> Any?>>(256 to ::param, 200 to ::screenName)) {
            val before = "x".repeat(max - 1)
            assertEquals(before, cut("$before😀 and more"))
            assertEquals("${before.drop(1)}😀", cut("${before.drop(1)}😀 and more"))
            // Half of one that the app gave is not the SDK's to repair.
            assertEquals("$before\ud83d", cut("$before\ud83dx"))
        }
    }

    @Test
    fun `a name is trimmed as on every other platform`() {
        val spaces = "\t\n\u000b\u000c\r \u0085\u00a0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"
        for (space in spaces) {
            assertEquals("U+%04x".format(space.code), "my$space home", screenName("$space${space}my$space home$space"))
        }
        assertEquals("", screenName(spaces))
        for (other in "\u001c\u001d\u001e\u001f\u0000\u180e\u200b") {
            assertEquals("U+%04x".format(other.code), "$other", screenName("$other"))
        }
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
