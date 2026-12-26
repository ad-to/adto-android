package app.adto.example

import org.junit.Assert.assertEquals
import org.junit.Test

class UsernameTest {
    @Test
    fun `only a host under AdTo's own domain names an account`() {
        assertEquals("demo", usernameOf("demo.adto.app"))
        assertEquals("demo", usernameOf("Demo.ADTO.app"))
        for (host in listOf(null, "go.yourbrand.com", "adto.app", ".adto.app", "demoadto.app", "demo.adto.app.example.com")) {
            assertEquals(host, null, usernameOf(host))
        }
    }
}
