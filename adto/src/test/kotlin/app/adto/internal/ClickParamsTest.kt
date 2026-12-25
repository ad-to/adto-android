package app.adto.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClickParamsTest {
    private fun query(params: String) = clickParamsOf("https://demo.adto.app/shop?$params")?.query

    @Test
    fun `reads the adto parameters and the link's own`() {
        val params = clickParamsOf(
            "https://demo.adto.app/promo?adto_label=2323&adto_deeplink=myapp%3A%2F%2Fvoucher&label=x&adj_campaign=y&adto_tracker=+t1+&adto_creative=",
        )!!
        assertEquals("2323", params.label)
        assertEquals("myapp://voucher", params.deepLink)
        assertEquals("t1", params.tracker)
        assertNull(params.campaign)
        assertNull("empty is nothing", params.creative)
        assertEquals(mapOf("label" to "x", "adj_campaign" to "y"), params.query)
    }

    @Test
    fun `none of either is null`() {
        assertNull(clickParamsOf("https://demo.adto.app/promo?utm_source=x&UTM_x=1&_ch=1&_ref=y&_ipad=1&ADTO_click=1"))
        assertNull(clickParamsOf("https://demo.adto.app/promo"))
        assertNull(clickParamsOf("http://a:b/"))
    }

    @Test
    fun `keeps the server's limits`() {
        val many = (0 until 25).joinToString("&") { "k$it=v$it" }
        val kept = query("${"x".repeat(65)}=1&big=${"v".repeat(257)}&$many")!!
        assertEquals((0 until 20).map { "k$it" }, kept.keys.toList())
        assertEquals(mapOf("a" to "1", "empty" to ""), query("a=1&a=2&empty="))
        assertEquals("first valid value", mapOf("ref" to "good", "tab" to "ok"), query("ref=${"v".repeat(257)}&ref=good&tab=%01&tab=ok"))
        // {"k0":"256 letters"} and so on: 2 + 262 + 6 × 263 is 1842, and one more is too much.
        assertEquals(7, query((0 until 9).joinToString("&") { "k$it=${"v".repeat(256)}" })!!.size)
    }

    @Test
    fun `decodes as the server does`() {
        assertEquals(mapOf("q" to "a b c", "flag" to "", "pct" to "100%", "raw" to "%zz"), query("q=a+b%20c&flag&&pct=100%25&raw=%zz"))
    }
}
