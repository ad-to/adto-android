package app.adto.internal

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 34])
class JsonTest {
    @Test
    fun `writes keys in the order of the map`() {
        val value = linkedMapOf("z" to 1, "a" to listOf(true, null, 2.5, "x"), "m" to linkedMapOf("k" to 9_007_199_254_740_993L))
        assertEquals("""{"z":1,"a":[true,null,2.5,"x"],"m":{"k":9007199254740993}}""", Json.write(value))
        assertEquals("{}", Json.write(emptyMap<String, Any>()))
        assertEquals("[]", Json.write(emptyList<Any>()))
    }

    @Test
    fun `escapes what Dart's jsonEncode escapes and nothing more`() {
        assertEquals(""""https://a.b/c?d=e&f=<g>'"""", Json.write("https://a.b/c?d=e&f=<g>'"))
        assertEquals("\"\\\"\\\\\\b\\t\\n\\f\\r\\u0000\\u001f\u007f\"", Json.write("\"\\\b\t\n\u000c\r\u0000\u001f\u007f"))
        assertEquals("\"مرحبا \u2028 😀\"", Json.write("مرحبا \u2028 😀"))
        assertEquals("half a pair", "\"\\ud83d\"", Json.write("\ud83d"))
        assertEquals("a pair the wrong way round", "\"a\\ude00\\ud83db\"", Json.write("a\ude00\ud83db"))
    }

    @Test
    fun `refuses what JSON does not have`() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Any(), mapOf(1 to 2), listOf(Double.NaN))) {
            assertThrows("$value", IllegalArgumentException::class.java) { Json.write(value) }
        }
    }

    @Test
    fun `reads what it wrote`() {
        val value = linkedMapOf(
            "text" to "a\"b\\c\n\u0001/é😀", "whole" to -5L, "big" to Long.MAX_VALUE, "half" to 0.5, "yes" to true, "nothing" to null,
            "list" to listOf(1L, listOf<Any>(), emptyMap<String, Any>()), "map" to mapOf("z" to 1L, "a" to 2L),
        )
        val read = Json.read(Json.write(value)).asObject()
        assertEquals(value, read)
        assertEquals("the order too", value.keys.toList(), read?.keys?.toList())
        assertEquals("ü", Json.read("\"\\u00fc\""))
        assertEquals(1e300, Json.read(" 1e300 "))
        assertEquals(12345678901234567890.0, Json.read("12345678901234567890"))
        assertNull(Json.read("null"))
    }

    @Test
    fun `refuses a text that is not JSON`() {
        for (text in listOf("", " ", "{", "[1", "{\"a\":}", "{a:1}", "{'a':1}", "[1],2", "{} x", "1 2", "[1]]", "nope", "NaN", "{\"a\":1;\"b\":2}", "[1,]")) {
            assertThrows("<$text>", IOException::class.java) { Json.read(text) }
            assertNull(Json.readObject(text))
        }
        assertNull("no object", Json.readObject("[1]"))
        assertThrows("too deep", IOException::class.java) { Json.read("[".repeat(100_000) + "]".repeat(100_000)) }
    }

    @Test
    fun `a value of another type counts as missing`() {
        val map = Json.readObject("""{"s":"x","n":3,"d":4.0,"b":false,"o":{"k":1},"l":["a",1,"b"],"t":"2026-12-25T10:00:00Z","z":null}""")!!
        assertEquals("x", map.string("s"))
        assertNull(map.string("n"))
        assertEquals(3L, map.long("n"))
        assertEquals(4L, map.long("d"))
        assertNull(map.long("s"))
        assertEquals(false, map.bool("b"))
        assertNull(map.bool("s"))
        assertEquals(mapOf("k" to 1L), map.obj("o"))
        assertNull(map.obj("l"))
        assertEquals(listOf("a", "b"), map.strings("l"))
        assertEquals(emptyList<String>(), map.strings("s"))
        assertEquals(1_798_192_800_000, map.time("t"))
        assertEquals(1_798_192_800_000, map.date("t")?.time)
        assertNull(map.time("s"))
        assertNull(map.string("z"))
        assertNull(map.string("missing"))
    }
}
