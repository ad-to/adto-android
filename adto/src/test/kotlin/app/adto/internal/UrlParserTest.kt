package app.adto.internal

import app.adto.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UrlParserTest {
    @Test
    fun `reads every shared case as the other SDKs do`() {
        val cases = (Json.readObject(Fixtures.text("url-cases.json"))!!["cases"] as List<*>).map { it.asObject()!! }
        assertTrue("${cases.size}", cases.size >= 34)
        for (case in cases) {
            val unknown = case.keys - setOf("name", "url", "baseUrl", "linkRootDomain", "linkDomains", "username", "expect")
            assertEquals(emptySet<String>(), unknown)
            val link = parseAdtoUrl(
                case.string("url")!!,
                apiUrl = case.string("baseUrl")!!,
                linkRoot = case.string("linkRootDomain"),
                linkDomains = case.strings("linkDomains"),
                username = case.string("username"),
            )
            val expected = case.obj("expect")?.let { LinkName(it.string("username")!!, it.string("slug")!!) }
            assertEquals(case.string("name"), expected, link)
        }
    }

    @Test
    fun `what is no address is no link`() {
        for (url in listOf("", "hello", "http://demo.adto.app:x/y", "mailto:a@b.c", "https://", "/r/demo/x")) {
            assertNull(url, parseAdtoUrl(url, "https://api.adto.app", "adto.app"))
        }
    }
}
