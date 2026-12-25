package app.adto.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionTest {
    @Test
    fun `the SDK reports the version it is published as`() = assertEquals(System.getProperty("adto.version"), SDK_VERSION)
}
