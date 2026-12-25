package app.adto.device

import app.adto.core.ReferrerStatus as CoreStatus
import app.adto.core.ReferrerStores as CoreStores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LooseMapsTest {
    private val fullEntry = mapOf(
        "status" to "ok",
        "referrer" to " adto_click=abc ",
        "clickTs" to 1_700_000_000_000L,
        "installBeginTs" to 1_700_000_001_000L,
        "clickServerTs" to 1_700_000_002_000L,
        "installBeginServerTs" to 1_700_000_003_000L,
        "installVersion" to "1.2.3",
        "instant" to true,
        "installer" to true,
        "attempts" to 2,
        "waitMs" to 345L,
        "error" to "it took a while",
    )

    private fun read(entry: Any?) = mapOf("google_play" to entry).toStoreReferrers()[Store.GOOGLE_PLAY]

    @Test
    fun `every field of a store's answer gets its type`() {
        assertEquals(
            StoreReferrer(
                status = ReferrerStatus.OK,
                referrer = "adto_click=abc",
                clickTime = 1_700_000_000_000L,
                installBeginTime = 1_700_000_001_000L,
                clickServerTime = 1_700_000_002_000L,
                installBeginServerTime = 1_700_000_003_000L,
                installVersion = "1.2.3",
                instant = true,
                isInstaller = true,
                attempts = 2,
                waitMs = 345,
                error = "it took a while",
            ),
            read(fullEntry),
        )
    }

    @Test
    fun `a value that is null, missing or of another type counts as absent`() {
        val absent = StoreReferrer(ReferrerStatus.ERROR)
        val wrong = listOf(null, 1, 1.5, "", "  ", "text", true, emptyList<Any>(), emptyMap<Any, Any>(), Any())
        // The types a key takes; anything else must read like a missing key.
        val taken = mapOf<String, (Any?) -> Boolean>(
            "status" to { it is String },
            "referrer" to { it is String },
            "clickTs" to { it is Number },
            "installBeginTs" to { it is Number },
            "clickServerTs" to { it is Number },
            "installBeginServerTs" to { it is Number },
            "installVersion" to { it is String },
            "instant" to { it is Boolean },
            "installer" to { it is Boolean },
            "attempts" to { it is Number },
            "waitMs" to { it is Number },
            "error" to { it is String },
        )
        assertEquals("a new key needs a line above", fullEntry.keys, taken.keys)
        for ((key, takes) in taken) {
            for (value in wrong.filterNot(takes)) assertEquals("$key = $value", absent, read(mapOf(key to value)))
        }
        for (entry in wrong) assertEquals("the entry is $entry", absent, read(entry))
    }

    @Test
    fun `blank text and times that were not recorded are absent`() {
        val entry = read(mapOf("status" to "organic", "referrer" to " ", "clickTs" to 0, "installBeginTs" to -1L))
        assertEquals(StoreReferrer(ReferrerStatus.ORGANIC), entry)
    }

    @Test
    fun `a status nobody knows is an error, and a store nobody knows is left out`() {
        val answers = mapOf("vivo" to mapOf("status" to "maybe"), "other_store" to fullEntry, 7 to fullEntry)
        assertEquals(mapOf(Store.VIVO to StoreReferrer(ReferrerStatus.ERROR)), answers.toStoreReferrers())
    }

    @Test
    fun `every store and status of the shared reader has a type`() {
        assertEquals(CoreStores.ALL.toSet(), Store.entries.map { it.wireName }.toSet())
        val statuses = CoreStatus::class.java.declaredFields
            .filter { it.type == String::class.java }
            .map { it.isAccessible = true; it.get(null) as String }
        assertEquals(statuses.toSet(), ReferrerStatus.entries.map { it.wireName }.toSet())
    }

    @Test
    fun `launch information gets its types`() {
        assertEquals(
            LaunchInfo("android-app://com.example", fromHistory = true, hasIntentData = true),
            mapOf("referrer" to "android-app://com.example", "fromHistory" to true, "hasIntentData" to true)
                .toLaunchInfo(),
        )
        assertEquals(
            LaunchInfo(null, fromHistory = false, hasIntentData = false),
            mapOf("referrer" to 5, "fromHistory" to "yes", "hasIntentData" to null).toLaunchInfo(),
        )
    }

    @Test
    fun `numbers of any kind are read, and nothing else is`() {
        val map = mapOf("int" to 5, "long" to 5L, "double" to 5.0, "text" to "5", "nan" to Double.NaN, "none" to null)
        for (key in listOf("int", "long", "double")) assertEquals(key, 5L, map.number(key))
        for (key in listOf("text", "none", "missing")) assertNull(key, map.number(key))
        assertNull(map.time("nan"))
    }
}
