package app.adto.internal

import app.adto.AdtoLinkRequest
import java.math.BigDecimal
import java.math.BigInteger
import java.util.AbstractMap.SimpleEntry
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Test
    fun `the copy of an event's data ends when it is too large`() {
        // Small in memory, because all of its lists are the same few, and longer as text than any phone can hold.
        val endlessList = (1..30).fold(listOf<Any>(1)) { list, _ -> listOf(list, list, list) }
        val endlessMap = (1..30).fold(mapOf<Any, Any>("a" to 1)) { map, _ -> mapOf("a" to map, 2 to map) }
        for (endless in listOf(endlessList, endlessMap)) {
            val size = Json.write(eventMetadata(mapOf("x" to endless))).length
            assertTrue("$size", size in EventQueue.MAX_EVENT_BYTES + 1..3 * EventQueue.MAX_EVENT_BYTES)
        }
    }

    @Test
    fun `data that is small as text but takes too long to read is given up`() {
        // Each list has the one below it twice, and a value that throws at its end: so all of them are left out, after all the work.
        var reads = 0
        val throwing = object : CharSequence by "" {
            override fun toString(): String {
                reads++
                error("bad value")
            }
        }
        val counted = Iterable { reads++; listOf<Any?>(1).iterator() }
        val lists = (1..22).fold(counted as Any) { list, _ -> listOf(list, list, throwing) }
        val maps = (1..22).fold(counted as Any) { map, _ -> mapOf("a" to map, "b" to map, "c" to throwing) }
        // One list that is too long, read again and again.
        val tooLong = Iterable { reads++; List(20_000) { 1 }.iterator() }
        // One map without a key that can be sent, read again and again. Nothing in it throws.
        val noKeys = (1..1000).associateBy { Opaque() }
        for (data in listOf(lists, maps, List(16_000) { tooLong }, List(8_000) { noKeys })) {
            reads = 0
            assertSame(TOO_MUCH_DATA, eventMetadata(mapOf("ok" to 1, "x" to data)))
            assertTrue("$reads", reads < 1_000_000)
        }
        assertNotSame("an app's own empty map", TOO_MUCH_DATA, eventMetadata(emptyMap<String, Any>()))
    }

    @Test
    fun `a collection that throws counts as many values`() {
        // Each failure takes as long as hundreds of values.
        var failures = 0
        val throwing = Iterable<Any> { failures++; error("bad value") }
        assertSame(TOO_MUCH_DATA, eventMetadata(mapOf("ok" to 1, "x" to List(16_000) { throwing })))
        assertTrue("$failures", failures in 1000..3000)
        assertEquals("some of them lose nothing", mapOf("ok" to 1L), eventMetadata((1..1000).associate { "$it" to throwing } + ("ok" to 1)))
    }

    @Test
    fun `data that fits is copied whole, to the last byte`() {
        val throwing = Iterable<Any> { sequence { yield("x".repeat(40_000)); error("bad value") }.iterator() }
        val failsLate = listOf("x".repeat(20_000), object : CharSequence by "" {
            override fun toString(): String = error("bad value")
        })
        fun filled(text: String) = mapOf(
            "text" to text,
            "short texts" to List(100) { "a" },
            "short keys" to (1..100).associate { "k$it" to 1 },
            "fails late" to failsLate,
            "é😀\n\"" to listOf(null, true, 7, 0.5, emptyList<Any>(), emptyMap<String, Any>(), listOf(1), mapOf("a" to 1, "b" to 2)),
            "left out" to throwing,
            "left out too" to List(20_000) { "x" },
            "nulls" to listOf(Opaque(), Double.NaN, throwing),
            1 to "x".repeat(20_000),
            "1" to "x".repeat(20_000 - 1),
            // A count that is too high would leave this one out.
            "z" to 1,
        )
        val room = EventQueue.MAX_EVENT_BYTES - Json.write(jsonSafeMetadata(filled(""))).toByteArray().size
        for (text in listOf("x".repeat(room), "é".repeat(room / 2), "😀".repeat(room / 4), "\n".repeat(room / 2))) {
            val data = filled(text)
            assertEquals(jsonSafeMetadata(data), eventMetadata(data))
        }
        // Nothing but short values, where the marks between them are most of the text.
        val list = mapOf("k" to List((EventQueue.MAX_EVENT_BYTES - 7) / 2) { 1 })
        assertEquals(EventQueue.MAX_EVENT_BYTES - 1, Json.write(list).length)
        assertEquals(jsonSafeMetadata(list), eventMetadata(list))
    }

    @Test
    fun `the data of a link is copied whole, or not at all when it is far too large`() {
        val large = mapOf("a" to "x".repeat(500_000), "b" to List(200_000) { 1L }, "none" to Double.NaN)
        assertEquals(large - "none", linkMetadata(large))
        assertEquals(large - "none", AdtoLinkRequest.Builder("spring").metadata(large).build().metadata)
        for (tooLarge in listOf(large + ("c" to "x".repeat(200_000)) + ("d" to 1), mapOf("a" to generateSequence(1) { 1 }.asIterable()))) {
            assertNull(linkMetadata(tooLarge))
            val request = AdtoLinkRequest.Builder("spring").metadata(tooLarge).build()
            assertNull(request.metadata)
            assertTrue(request.hasBadMetadata)
        }
    }

    @Test
    fun `the copy of a link's data ends when it is too large or contains itself`() {
        for (leaf in listOf(1, "", Double.NaN, emptyList<Any>(), emptyMap<String, Any>())) {
            // Few in memory, and more than any phone can hold as a copy.
            val lists = (1..30).fold<Int, Any>(leaf) { inner, _ -> List(10) { inner } }
            val maps = (1..30).fold<Int, Any>(leaf) { inner, _ -> (1..10).associate { "$it" to inner } }
            assertNull("$leaf", linkMetadata(mapOf("a" to lists)))
            assertNull("$leaf", linkMetadata(mapOf("a" to maps)))
        }
        val self = mutableListOf<Any>(1).also { it.add(it) }
        assertNull(linkMetadata(mapOf("a" to self)))
        // The same value in two places is no reason.
        val shared = listOf(1L)
        assertEquals(mapOf("a" to shared, "b" to shared), linkMetadata(mapOf("a" to shared, "b" to shared)))
    }

    /** A map or list of [size] values, or without an end, that says how many of them were read. */
    private class Counted(private val size: Int = Int.MAX_VALUE, private val value: (Int) -> Any?) {
        var reads = 0
        private fun values(): Sequence<Any?> = generateSequence(0) { it + 1 }.take(size).map { value(it) }.onEach {
            // Without a limit the test would not end either.
            check(++reads < 10_000_000) { "read too far" }
        }
        val list = values().asIterable()
        val map = object : AbstractMap<Any?, Any?>() {
            override val entries: Set<Map.Entry<Any?, Any?>> = object : AbstractSet<Map.Entry<Any?, Any?>>() {
                override val size get() = this@Counted.size
                override fun iterator(): Iterator<Map.Entry<Any?, Any?>> =
                    this@Counted.values().mapIndexed { i, value -> SimpleEntry<Any?, Any?>("k$i", value) }.iterator()
            }
        }
    }

    @Test
    fun `data of a link that is small as text but takes too long to read is no data`() {
        for (isMap in listOf(false, true)) {
            // One map or list of values that JSON does not have, again and again. As a list it is too large as text too.
            val opaque = Opaque()
            val inner = Counted(16_000) { opaque }
            val same: Any = if (isMap) inner.map else Iterable { inner.map.values.iterator() }
            assertNull(linkMetadata((1..16_000).associate { "$it" to same }))
            assertTrue("${inner.reads}", inner.reads in 500_000..4 * MAX_LINK_BYTES)
        }
        // Each entry of a map without text is one step, and none of them is held longer than its map.
        val some = Counted(16_000) { Opaque() }
        assertEquals(emptyMap<String, Any>(), linkMetadata(mapOf("a" to some.map))?.get("a"))
        assertEquals(200, linkMetadata((1..200).associate { "$it" to some.map })?.size)
    }

    @Test
    fun `a map or list without an end is not read to more than fits`() {
        for (isMap in listOf(false, true)) {
            fun Counted.data(): Any = if (isMap) map else list
            val endless = Counted { null }
            assertNull(linkMetadata(mapOf("a" to endless.data())))
            assertTrue("${endless.reads}", endless.reads <= MAX_LINK_BYTES / 2 + 1)
            // What waits in all of them together counts, and not in each one.
            val all = mutableListOf<Counted>()
            val nested = (1..30).fold<Int, Any>(1) { inner, _ -> Counted(500_000) { if (it == 499_999) inner else null }.also { all += it }.data() }
            assertNull(linkMetadata(mapOf("a" to nested)))
            assertTrue("${all.map { it.reads }}", all.sumOf { it.reads } <= MAX_LINK_BYTES / 2 + 1)
        }
        val endless = Counted { null }
        assertSame(TOO_MUCH_DATA, eventMetadata(mapOf("a" to endless.map)))
        assertTrue("${endless.reads}", endless.reads <= 16 * EventQueue.MAX_EVENT_BYTES + 1)
    }

    @Test
    fun `ordinary data of a link works up to its limit`() {
        // Short names, so that as many as can be sent are in it.
        val names = (0 until 36 * 36 * 36).map { it.toString(36).padStart(3, '_') }
        val signs = ('0'..'9') + ('a'..'z') + ('A'..'Z') + "!#$%&()*+,-./:;<=>?@[]^_`{|}~".toList()
        val shortest = signs.asSequence().flatMap { a -> signs.asSequence().flatMap { b -> signs.asSequence().map { c -> "$a$b$c" } } }
        for (data in listOf(
            mapOf("numbers" to List(500_000) { 1L }),
            mapOf("text" to "x".repeat(MAX_LINK_BYTES - 100)),
            shortest.take(130_000).associateWith { 1L },
            mapOf("lists" to List(100_000) { listOf(1L, null) }),
            names.associateWith { mapOf("a" to true) },
        )) {
            assertEquals(data, linkMetadata(data))
            assertTrue(Json.write(data).length in MAX_LINK_BYTES / 2..MAX_LINK_BYTES)
        }
        // The copy counts two characters for each, and leaves the exact size to the whole link.
        val nulls = mapOf("nulls" to List(500_000) { null })
        assertEquals(nulls, linkMetadata(nulls))
        val halfUnknown = (1..150_000).associate { "k$it" to if (it % 2 == 0) 1L else Opaque() }
        assertEquals(halfUnknown.filterValues { it is Long }, linkMetadata(halfUnknown))
    }

    @Test
    fun `a map or list that throws while it is read is no data for a link, wherever it is`() {
        val list = Iterable<Int> { error("bad value") }
        val late = Iterable<Any> { sequence { yield(1); throw ConcurrentModificationException() }.iterator() }
        val map = object : AbstractMap<String, Any>() {
            override val entries: Set<Map.Entry<String, Any>> get() = error("bad value")
        }
        for (bad in listOf(list, late, map)) {
            assertNull(linkMetadata(mapOf("ok" to 1, "bad" to bad)))
            assertNull(linkMetadata(mapOf("ok" to 1, "in" to listOf(mapOf("bad" to bad)))))
            assertEquals("an event goes without it", mapOf("ok" to 1L), eventMetadata(mapOf("ok" to 1, "bad" to bad)))
        }
        assertNull(linkMetadata(map))
    }

    @Test
    fun `the data of a link may have thirty-two maps and lists inside each other`() {
        fun nested(count: Int) = mapOf("a" to (1..count).fold<Int, Any>(1L) { inner, _ -> listOf(inner) })
        assertEquals(nested(31), linkMetadata(nested(31)))
        assertNull(linkMetadata(nested(32)))
    }
}
