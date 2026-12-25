package app.adto.internal

import app.adto.AdtoEnvironment
import app.adto.AdtoError
import app.adto.testing.Fixtures
import java.io.File
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The server's own answers, read by the code that reads them in an app. No field may get lost. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WireTest {
    /** Answers of a link that the SDK leaves out on purpose: for the dashboard only. */
    private val notForApps = setOf("name", "group_ids", "redirect_url", "routing_rules", "desktop_qr")

    private val otherNames = mapOf("custom_params" to "customParameters")

    /** Every field of [json] is in the public object [value], under its name. */
    private fun assertNothingLost(json: Map<String, Any?>, value: Any, path: String = "") {
        for ((key, expected) in json) {
            if (key in notForApps) continue
            val name = otherNames[key] ?: key.split('_').let { words -> words[0] + words.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercase) } }
            val getters = setOf("get" + name.replaceFirstChar(Char::uppercase), name.takeIf { it.startsWith("is") })
            val getter = value.javaClass.methods.singleOrNull { it.name in getters && it.parameterCount == 0 }
                ?: throw AssertionError("$path$key has no field in ${value.javaClass.simpleName}")
            val actual = getter.invoke(value)
            when {
                actual is Date -> assertEquals("$path$key", IsoTime.read(expected as String), actual.time)
                expected is Map<*, *> && actual !is Map<*, *> -> assertNothingLost(expected.asObject()!!, actual!!, "$path$key.")
                else -> assertEquals("$path$key", expected, actual)
            }
        }
    }

    /** With a value for every field that is null in the fixture: null alone proves nothing. */
    private fun filled(json: Map<String, Any?>): Map<String, Any?> {
        val flags = setOf("ios_tap_to_store", "mobile_interstitial", "append_click_id", "forward_query")
        return json.mapValues { (key, value) ->
            value ?: when {
                key in flags -> key.length % 2 == 0
                key.endsWith("_at") -> IsoTime.write(1_798_192_800_000 + key.hashCode() % 1000)
                key == "ttl_seconds" -> 600L
                key == "metadata" || key == "custom_params" -> mapOf("a" to 1L, "b" to 1.5)
                key == "click_params" -> listOf("deep_link", "label", "campaign", "adgroup", "creative", "tracker").associateWith { "c-$it" } +
                    ("query" to mapOf("product" to "camera"))
                key == "last_open" -> mapOf("username" to "u", "slug" to "s", "click_id" to "c", "opened_at" to "2026-10-12T09:00:00.000Z")
                key == "network" || key == "apple_search_ads" -> Fixtures.wireObject("attribution-network")[key]
                key == "routing" || key == "link" -> Fixtures.wireObject("attribution").obj(key)?.let(::filled)
                else -> "v-$key"
            }
        }
    }

    @Test
    fun `every fixture is read by a test here`() {
        val files = File(javaClass.getResource("/fixtures/wire")!!.toURI()).list()!!.map { it.removeSuffix(".json") }
        assertEquals(Fixtures.wireNames.sorted(), files.sorted())
    }

    @Test
    fun `installs and attribution`() {
        for (name in listOf("install-verdict-matched", "install-verdict-organic", "attribution", "attribution-network")) {
            val json = Fixtures.wireObject(name)
            assertNothingLost(json, json.toInstall())
            assertNothingLost(filled(json), filled(json).toInstall())
        }
        val more = mapOf("matched" to true, "replayed" to true, "claim" to "rejected", "claim_reason" to "late", "fraud_flags" to listOf("emulator"))
        assertNothingLost(more, more.toInstall())
        assertEquals("non-organic", more.toInstall().type)
        assertEquals("organic", emptyMap<String, Any?>().toInstall().type)
        assertEquals("pending", mapOf("network" to emptyMap<String, Any?>()).toInstall().network?.status)
    }

    @Test
    fun `a part of an install that is not whole does not cost the rest`() {
        val broken = mapOf("matched" to true, "slug" to "promo", "link" to mapOf("slug" to "promo"), "last_open" to mapOf("slug" to 1L), "routing" to "x", "clicked_at" to "soon")
        val install = broken.toInstall()
        assertEquals("promo", install.slug)
        assertNull(install.link)
        assertNull(install.lastOpen)
        assertNull(install.routing)
        assertNull(install.clickedAt)
    }

    @Test
    fun `links, one, a page and a temporary one`() {
        val page = Fixtures.wireObject("link-page")
        val links = listOf(Fixtures.wireObject("link"), (page["data"] as List<*>).single().asObject()!!)
        for (json in links) {
            assertNothingLost(json, json.toLink())
            assertNothingLost(filled(json), filled(json).toLink())
        }
        assertTrue(page.string("next_cursor")!!.isNotEmpty())
        // The SDK creates none, but can be asked what one leads to.
        val temporary = Fixtures.wireObject("temp-link")
        assertNothingLost(temporary - "ttl_seconds", temporary.toLink())
        val resolved = temporary + ("type" to "temporary")
        assertEquals(600L, resolved.toLinkResolution().ttlSeconds)
        assertTrue(resolved.toLinkResolution().isTemporary)
    }

    @Test
    fun `a resolution`() {
        val json = Fixtures.wireObject("resolution")
        assertNothingLost(json, json.toLinkResolution())
        assertNothingLost(filled(json), filled(json).toLinkResolution())
        assertEquals("v-android_deep_link_path", filled(json).toLinkResolution().deepLinkPath)
        assertEquals("ios", (json + ("ios_deep_link_path" to "ios")).toLinkResolution().deepLinkPath)
    }

    @Test
    fun `a link without an address is an error`() {
        for ((name, read) in listOf<Pair<String, (Map<String, Any?>) -> Any>>("link" to { it.toLink() }, "resolution" to { it.toLinkResolution() })) {
            for (key in listOf("slug", "url", "created_at")) {
                val error = assertThrows(AdtoError::class.java) { read(Fixtures.wireObject(name) - key) }
                assertTrue(error.message, key in error.message)
            }
        }
    }

    @Test
    fun `an error`() {
        val answer = HttpResponse(404, mapOf("x-request-id" to "from the header", "retry-after" to "7"), Fixtures.wire("error").toByteArray())
        val error = apiError(answer, "Request failed", nowMs = 0)
        assertEquals(AdtoError.Type.API, error.type)
        assertEquals(404, error.statusCode)
        assertEquals("not_found", error.code)
        assertEquals("Link not found", error.message)
        assertEquals("00000006-0000-4000-8000-000000000000", error.requestId)
        assertEquals(Fixtures.wireObject("error").obj("error")!! + ("retry_after_ms" to 7000L), error.details)

        val page = apiError(HttpResponse(502, mapOf("x-request-id" to "r-1"), "<html>".toByteArray()), "Request failed", nowMs = 0)
        assertEquals("Request failed", page.message)
        assertEquals("r-1", page.requestId)
        assertNull(page.code)
        assertEquals(emptyMap<String, Any?>(), page.details)
    }

    @Test
    fun `the app settings`() {
        val json = Fixtures.wireObject("sdk-config")
        assertEquals(json, json.toSdkSettings().toJson())
        assertEquals("in the same order", json.keys.toList(), json.toSdkSettings().toJson().keys.toList())
        assertEquals(AdtoEnvironment.TEST, mapOf("environment" to "test").toSdkSettings().environment)
        assertEquals("test", mapOf("environment" to "test").toSdkSettings().toJson()["environment"])
    }

    @Test
    fun `settings that the server leaves out have their defaults`() {
        val expected = mapOf(
            "app_id" to "", "fb_app_id" to null, "oem_store_referrers" to true, "read_clipboard_on_install" to null, "ios_tap_to_store" to false,
            "ios_app_scheme" to null, "android_app_scheme" to null, "ios_bundle_id" to null, "android_package" to null,
            "link_hosts" to emptyList<String>(), "username" to null, "environment" to "live", "cache_seconds" to 3600L,
        )
        assertEquals(expected, emptyMap<String, Any?>().toSdkSettings().toJson())
    }
}
