package app.adto.internal

import org.junit.Assert.assertEquals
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
