package app.adto.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkFilterTest {
    private fun isCallback(url: String) = isSignInCallback(LinkUrl.parse(url)!!)

    @Test
    fun `knows the way back from a sign-in`() {
        for (url in listOf(
            "fb123456://authorize/?code=abc",
            "FB123456://authorize/?code=abc",
            "li12345://callback",
            "pdk99://pinterest",
            "twitterkit-abc://authorize",
            "com.googleusercontent.apps.123-xyz:/oauth2redirect?code=4/abc",
            "myoauthscheme://done",
            "custom://x?access_token=AAA",
            "https://demo.adto.app/promo?ID_TOKEN=eyJ",
            "https://demo.adto.app/promo#access_token=AAA&state=1",
            "https://demo.adto.app/promo#state=1&id_token=AAA",
        )) {
            assertEquals(url, true, isCallback(url))
        }
    }

    @Test
    fun `a link and an ordinary route are none`() {
        for (url in listOf(
            "https://demo.adto.app/welcome?adto_click=abc&adto_deeplink=voucher%3Fcode%3DX",
            "example://demo/welcome/products/42?color=black",
            "http://localhost:8787/r/demo/e2e",
            "https://demo.adto.app/promo?token_hint=1#my_access_token=1",
        )) {
            assertEquals(url, false, isCallback(url))
        }
    }
}

class LinkDeduperTest {
    private val links = LinkDeduper()
    private val url = "https://demo.adto.app/welcome"

    @Test
    fun `the launch link counts once in a process, a later tap on it again`() {
        assertTrue(links.isNew(url, 0, launch = true))
        assertFalse("delivered again at once", links.isNew(url, 1000))
        assertFalse("asked for again much later", links.isNew(url, 1_800_000, launch = true))
        assertTrue("tapped again an hour later", links.isNew(url, 3_600_000))
    }

    @Test
    fun `the same link within ten seconds is one tap`() {
        assertTrue(links.isNew(url, 0))
        assertFalse(links.isNew(url, 10_000))
        assertTrue("ten seconds from the first, not from the last", links.isNew(url, 10_001))
        assertTrue("another link", links.isNew("$url/2", 10_001))
    }

    @Test
    fun `a link that already arrived is not the launch link too`() {
        assertTrue(links.isNew(url, 0))
        repeat(100) { links.isNew("$url/$it", 0) }
        assertFalse(links.isNew(url, 3_600_000, launch = true))
    }

    @Test
    fun `a tap inside the app does not use up the launch link`() {
        assertTrue(links.isNew(url, 0, inApp = true))
        assertTrue(links.isNew(url, 3_600_000, launch = true))
    }
}
