package app.adto.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkUrlTest {
    private fun parse(url: String) = LinkUrl.parse(url)!!

    @Test
    fun `takes an address apart`() {
        val url = parse("HTTPS://user:pw@Demo.AdTo.app:8443/a//b%2Fc/?x=1&x=2&&flag&y=a+b%20c=d#top=1")
        assertEquals("https", url.scheme)
        assertEquals("demo.adto.app", url.host)
        assertEquals(listOf("a", "b/c"), url.segments)
        assertEquals(listOf("x" to "1", "x" to "2", "flag" to "", "y" to "a b c=d"), url.pairs)
        assertEquals("2", url.parameter("x"))
        assertNull(url.parameter("z"))
        assertEquals("top=1", url.fragment)
    }

    @Test
    fun `an app's own scheme has a host too`() {
        val url = parse("my.app+x://products/42?color=black")
        assertEquals("my.app+x", url.scheme)
        assertEquals("products", url.host)
        assertEquals(listOf("42"), url.segments)
        assertEquals("", parse("fb123:authorize?a=b").host)
        assertEquals("[::1]", parse("http://[::1]:8787/x").host)
    }

    @Test
    fun `a bad code stays as it is`() {
        assertEquals("%zz 100% é", LinkUrl.decode("%zz 100% %C3%A9"))
        assertEquals("not UTF-8", "a%FFb", LinkUrl.decode("a%FFb"))
        assertEquals("%", LinkUrl.decode("%"))
        assertEquals("😀é%4", LinkUrl.decode("😀%C3%A9%4"))
    }

    @Test
    fun `not every text is an address`() {
        assertNull(LinkUrl.parse("http://demo.adto.app:port/x"))
        assertNull(LinkUrl.parse("1a:b"))
        assertEquals("a path alone is one", listOf("some", "path"), LinkUrl.parse("some/path")?.segments)
    }
}
