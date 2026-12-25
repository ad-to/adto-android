package app.adto.internal

import app.adto.device.StateFile
import app.adto.testing.FakeLogger
import app.adto.testing.FakeStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The state file by itself. What the choice does to the SDK is in ConsentStorageTests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SdkStateStoreTest {
    private val storage = FakeStorage()
    private val text get() = storage.text(StateFile.SDK_STATE)

    /** A new process. */
    private fun store(enabledByDefault: Boolean = true) = SdkStateStore(storage, FakeLogger(), enabledByDefault)

    @Test
    fun `everything outlives the process, in one order`() {
        store().run {
            setPingDay("2026-12-25")
            setLastOpen(LastOpen("spring", "click_12345", 1_798_192_800_000, clockGapMs = -5))
            setInstallId("install-1")
            setCustomer("customer-1", identifyKey = "[\"customer-1\"]")
            allow()
        }
        assertEquals(
            """{"enabled":true,"customer_id":"customer-1","install_id":"install-1","last_identify":"[\"customer-1\"]",""" +
                """"last_open":{"slug":"spring","click_id":"click_12345","opened_at":"2026-12-25T10:00:00.000Z","clock_gap_ms":-5},""" +
                """"ping_day":"2026-12-25"}""",
            text,
        )
        store().run {
            assertEquals("customer-1", customerId)
            assertEquals("[\"customer-1\"]", lastIdentify)
            assertEquals("install-1", installId)
            assertEquals("2026-12-25", pingDay)
            assertEquals(1_798_192_800_000, lastOpen!!.openedAtMs)
            assertEquals(-5L, lastOpen!!.clockGapMs)
        }
    }

    @Test
    fun `the choice of the app counts more than the default`() {
        assertTrue(store(enabledByDefault = true).enabled)
        val waits = store(enabledByDefault = false)
        assertFalse(waits.enabled)
        assertFalse("it only waits", waits.denied)
        waits.allow()
        assertTrue(store(enabledByDefault = false).enabled)
        waits.deny()
        store(enabledByDefault = true).run {
            assertFalse(enabled)
            assertTrue(denied)
        }
    }

    @Test
    fun `a no forgets the customer and the link, and keeps the install and the ping`() {
        val store = store()
        store.setInstallId("install-1")
        store.setPingDay("2026-12-25")
        store.setCustomer("customer-1", "key")
        store.setLastOpen(LastOpen("spring", null, 0, null))
        store.deny()
        assertEquals("""{"enabled":false,"install_id":"install-1","ping_day":"2026-12-25"}""", text)
        store.setCustomer("customer-2", "key")
        store.setLastOpen(LastOpen("autumn", null, 0, null))
        store.allow()
        assertNull(store.customerId)
        assertNull(store.lastIdentify)
        assertNull(store.lastOpen)
        assertEquals("""{"enabled":true,"install_id":"install-1","ping_day":"2026-12-25"}""", text)
    }

    @Test
    fun `a no whose file still names a customer is written again, once`() {
        for (left in listOf("\"customer_id\":\"1\"", "\"last_identify\":\"1\"", "\"last_open\":{}")) {
            storage.put(StateFile.SDK_STATE, """{"enabled":false,$left,"install_id":"install-1"}""")
            val store = store()
            assertNull(store.customerId)
            store.clearPersonal()
            assertEquals("""{"enabled":false,"install_id":"install-1"}""", text)
            storage.log.clear()
            store.clearPersonal()
            store().clearPersonal()
            assertFalse("write SDK_STATE" in storage.log)
        }
    }

    @Test
    fun `a value that does not change is not written`() {
        val store = store()
        store.setInstallId("install-1")
        store.setPingDay("2026-12-25")
        storage.log.clear()
        store.setInstallId("install-1")
        store.setPingDay("2026-12-25")
        assertEquals(emptyList<String>(), storage.log)
    }

    @Test
    fun `a link the server does not know gives way to the one before it, unless a newer one came`() {
        val store = store()
        val first = LastOpen("first", null, 1, null)
        val refused = LastOpen("refused", null, 2, null)
        store.setLastOpen(first)
        store.setLastOpen(refused)
        store.undoLastOpen(refused, first)
        assertEquals("first", store.lastOpen?.slug)
        assertTrue("first" in text!!)
        store.setLastOpen(LastOpen("newer", null, 3, null))
        store.undoLastOpen(refused, first)
        assertEquals("newer", store.lastOpen?.slug)
        store.undoLastOpen(store.lastOpen!!, null)
        assertNull(store.lastOpen)
    }

    @Test
    fun `values of the wrong kind are left out`() {
        storage.put(
            StateFile.SDK_STATE,
            """{"customer_id":1,"install_id":true,"last_identify":[],"ping_day":7,"later":{"x":1},""" +
                """"last_open":{"slug":"spring","click_id":"not a click id","opened_at":"2026-12-25T10:00:00Z","clock_gap_ms":1.5}}""",
        )
        store().run {
            assertNull(customerId)
            assertNull(installId)
            assertNull(lastIdentify)
            assertNull(pingDay)
            assertEquals("spring", lastOpen!!.slug)
            assertNull(lastOpen!!.clickId)
            assertNull(lastOpen!!.clockGapMs)
        }
        for (open in listOf("{}", "[]", """{"slug":"","opened_at":"2026-12-25T10:00:00Z"}""", """{"slug":"x","opened_at":"soon"}""")) {
            storage.put(StateFile.SDK_STATE, """{"last_open":$open}""")
            assertNull(open, store().lastOpen)
        }
    }

    @Test
    fun `a click id is eight to 32 letters, digits, dashes or underscores`() {
        for (good in listOf("a".repeat(8), "Az09_-Az", "a".repeat(32))) assertEquals(good, validClickId(good))
        for (bad in listOf(null, "", "a".repeat(7), "a".repeat(33), "abcdefg ", "abcdefgé", "abcdefg\n")) assertNull(bad, validClickId(bad))
    }

    @Test
    fun `a write that fails keeps the value for the next one`() {
        val store = store()
        storage.failWrites += StateFile.SDK_STATE
        store.setInstallId("install-1")
        assertEquals("install-1", store.installId)
        storage.failWrites.clear()
        store.setPingDay("2026-12-25")
        assertTrue("install-1" in text!!)
    }

    @Test
    fun `a logout that the disk did not take is noted at the next read`() {
        storage.put(StateFile.SDK_STATE, """{"enabled":true,"customer_id":"customer-1"}""")
        storage.failReads += StateFile.SDK_STATE
        storage.failWrites += StateFile.LOGOUT
        store().run {
            noteLogout()
            assertNull(storage.text(StateFile.LOGOUT))
            storage.failWrites.clear()
            assertFalse(read())
        }
        storage.failReads.clear()
        assertNull("the next process knows it", store().customerId)
    }

    @Test
    fun `a customer who signs in after a logout that the disk did not take is kept`() {
        store().run {
            setCustomer("customer-1", identifyKey = "1")
            storage.failWrites += StateFile.SDK_STATE
            setCustomer(null, identifyKey = null)
            storage.failWrites.clear()
            setCustomer("customer-2", identifyKey = "2")
        }
        assertNull(storage.text(StateFile.LOGOUT))
        assertEquals("customer-2", store().customerId)
    }

    @Test
    fun `an identify that the disk did not take is no logout`() {
        store().run {
            setCustomer("customer-1", identifyKey = "1")
            storage.failWrites += StateFile.SDK_STATE
            setCustomer("customer-1", identifyKey = "2")
        }
        storage.failWrites.clear()
        assertNull(storage.text(StateFile.LOGOUT))
        assertEquals("customer-1", store().customerId)
    }
}
