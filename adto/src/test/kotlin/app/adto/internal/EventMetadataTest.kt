package app.adto.internal

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventMetadataTest {
    private enum class Tier { GOLD }

    private class Opaque

    @Test
    fun `null stays null`() = assertNull(jsonSafeMetadata(null))

    @Test
    fun `cycles are left out`() {
        val map = mutableMapOf<String, Any?>("key" to "value")
        map["self"] = map
        assertEquals(mapOf("a" to mapOf("key" to "value"), "b" to mapOf("key" to "value")), jsonSafeMetadata(mapOf("a" to map, "b" to map)))
        assertEquals(mapOf("key" to "value"), jsonSafeMetadata(map))
    }

    @Test
    fun `a list that throws cannot lose the rest of an event`() {
        val bad = Iterable<Int> { error("bad value") }
        assertEquals(mapOf("ok" to 1L), jsonSafeMetadata(mapOf("ok" to 1, "bad" to bad)))
    }

    @Test
    fun `a list without an end is not read for ever`() {
        var reads = 0
        val endless = generateSequence { ++reads }.asIterable()
        assertEquals(emptyMap<String, Any>(), jsonSafeMetadata(mapOf("values" to endless)))
        assertTrue("$reads", reads < 20_000)
    }

    @Test
    fun `what JSON has passes unchanged`() {
        val input = mapOf("s" to "x", "i" to 3L, "d" to 1.5, "b" to true, "n" to null, "list" to listOf(1L, "a"), "map" to mapOf("k" to "v"), "p" to BigDecimal("9.99"))
        assertEquals(input, jsonSafeMetadata(input))
    }

    @Test
    fun `the rest is converted or left out, and never throws`() {
        val safe = jsonSafeMetadata(
            mapOf(
                "at" to Date(1_798_192_800_000),
                "tier" to Tier.GOLD,
                "float" to 0.1f,
                "char" to 'c',
                "array" to arrayOf<Any>("a", 1),
                "nan" to Double.NaN,
                "inf" to Float.POSITIVE_INFINITY,
                "opaque" to Opaque(),
                "list" to listOf(Double.NaN, 1, Opaque(), Date(0)),
                1 to "number key",
                Opaque() to "object key",
            ),
        )
        val expected = mapOf(
            "at" to "2026-12-25T10:00:00.000Z",
            "tier" to "GOLD",
            "float" to 0.1,
            "char" to "c",
            "array" to listOf("a", 1L),
            "list" to listOf(null, 1L, null, "1970-01-01T00:00:00.000Z"),
            "1" to "number key",
        )
        assertEquals(expected, safe)
        Json.write(safe)
    }

    @Test
    fun `a number that cannot be read back is left out`() {
        val large = mapOf("d" to BigDecimal("1E+400"), "i" to BigInteger.TEN.pow(400), "ok" to BigInteger.TEN.pow(30))
        assertEquals(mapOf("ok" to BigInteger.TEN.pow(30)), jsonSafeMetadata(large))
    }

    @Test
    fun `it is a copy`() {
        val list = mutableListOf(1L)
        val safe = jsonSafeMetadata(mapOf("list" to list))
        list += 2L
        assertEquals(mapOf("list" to listOf(1L)), safe)
    }

    @Test
    fun `depth has a limit`() {
        var deep: Any = "end"
        repeat(1000) { deep = listOf(deep) }
        Json.write(jsonSafeMetadata(mapOf("deep" to deep)))
    }
}
