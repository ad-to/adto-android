package app.adto.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstallClassifierTest {
    private val day = 24 * 3_600_000L
    private val installed = 1_760_000_000_000

    @Test
    fun `an app that was never updated is an install`() = assertEquals("install", installKind(installed, installed))

    @Test
    fun `an update within a day still belongs to the install`() = assertEquals("install", installKind(installed, installed + day))

    @Test
    fun `an app that was updated later has a user of before`() = assertEquals("update", installKind(installed, installed + day + 1))

    @Test
    fun `without both times nobody knows`() {
        assertNull(installKind(installed, null))
        assertNull(installKind(null, installed))
    }
}
