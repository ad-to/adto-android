package app.adto.internal

import app.adto.device.ReferrerStatus
import app.adto.device.Store
import app.adto.device.StoreReferrer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which store's answer the server gets: the same rules, and tests, as in every AdTo SDK. */
class ReferrerPickerTest {
    private val organic = "utm_source=google-play&utm_medium=organic"
    private val otherStores = Store.entries - Store.GOOGLE_PLAY
    private val mayPass = listOf(ReferrerStatus.TIMEOUT, ReferrerStatus.SERVICE_UNAVAILABLE, ReferrerStatus.ERROR)

    private fun has(referrer: String?, begin: Long? = null, installer: Boolean = false, attempts: Int = 1) =
        StoreReferrer(ReferrerStatus.OK, referrer = referrer, installBeginTime = begin, isInstaller = installer, attempts = attempts)

    private fun failed(status: ReferrerStatus, installer: Boolean = false) = StoreReferrer(status, isInstaller = installer, attempts = 1)

    private fun pick(vararg all: Pair<Store, StoreReferrer>) = pickReferrer(mapOf(*all), waitMs = 7)

    @Test
    fun `the store whose install began last wins, and the attempts of all are counted`() {
        val picked = pick(
            Store.GOOGLE_PLAY to has("adto_click=a", begin = 1000, attempts = 2),
            Store.HUAWEI to has("adto_click=b", begin = 2000),
        )
        assertEquals("ok", picked.status)
        assertEquals(Store.HUAWEI, picked.store)
        assertEquals("adto_click=b", picked.answer?.referrer)
        assertEquals(3, picked.attempts)
        assertEquals(7L, picked.waitMs)
        assertEquals(setOf(Store.GOOGLE_PLAY, Store.HUAWEI), picked.all.keys)
        assertTrue(picked.hasReferrer && picked.isFinal)
    }

    @Test
    fun `a referrer that names the tap beats a later one that does not, from either side`() {
        for (other in otherStores) {
            for ((tapped, later) in listOf(Store.GOOGLE_PLAY to other, other to Store.GOOGLE_PLAY)) {
                val picked = pick(later to has("utm_source=(not set)", begin = 2000), tapped to has("adto_click=p", begin = 1000))
                assertEquals(tapped, picked.store)
            }
        }
    }

    @Test
    fun `a tag without a tap in it names none`() {
        assertEquals(Store.SAMSUNG, pick(Store.GOOGLE_PLAY to has("adto_click=&x=1", begin = 1), Store.SAMSUNG to has("a=b", begin = 2)).store)
    }

    @Test
    fun `where no referrer names a tap, the latest wins`() {
        assertEquals(Store.SAMSUNG, pick(Store.GOOGLE_PLAY to has("utm_source=a", begin = 1000), Store.SAMSUNG to has("utm_source=b", begin = 2000)).store)
    }

    @Test
    fun `Google Play wins when nobody knows which was later`() {
        assertEquals(Store.GOOGLE_PLAY, pick(Store.SAMSUNG to has("adto_click=s"), Store.GOOGLE_PLAY to has("adto_click=g")).store)
        assertEquals(Store.HUAWEI, pick(Store.VIVO to has("adto_click=s"), Store.HUAWEI to has("adto_click=g")).store)
    }

    @Test
    fun `the store that installed the app keeps the question open until it answers`() {
        for (store in otherStores) {
            for (status in mayPass) {
                val nothing = pick(Store.GOOGLE_PLAY to has(organic), store to failed(status, installer = true))
                assertEquals(status.wireName, nothing.status)
                assertEquals(store, nothing.store)
                assertFalse(nothing.hasReferrer || nothing.isFinal)

                val another = pick(Store.GOOGLE_PLAY to has("utm_source=x", begin = 1000), store to failed(status, installer = true))
                assertEquals(status.wireName, another.status)
                assertEquals(Store.GOOGLE_PLAY, another.store)
                assertEquals("utm_source=x", another.answer?.referrer)
                assertEquals(1000L, another.answer?.installBeginTime)
                assertFalse(another.isFinal)
            }
        }
    }

    @Test
    fun `a referrer that names the tap settles it all the same`() {
        val picked = pick(Store.GOOGLE_PLAY to has("adto_click=p"), Store.SAMSUNG to failed(ReferrerStatus.TIMEOUT, installer = true))
        assertEquals("ok", picked.status)
        assertEquals("adto_click=p", picked.answer?.referrer)
    }

    @Test
    fun `only the store that installed the app can keep the question open`() {
        for (store in otherStores) {
            for (status in mayPass) {
                assertEquals("organic", pick(Store.GOOGLE_PLAY to has(organic, installer = true), store to failed(status)).status)
            }
        }
    }

    @Test
    fun `an installer that answered, or never can, settles it`() {
        for (status in ReferrerStatus.entries - mayPass.toSet()) {
            assertTrue("$status", pick(Store.GOOGLE_PLAY to has(organic), Store.SAMSUNG to failed(status, installer = true)).isFinal)
        }
    }

    @Test
    fun `an answer with nothing in it is organic, and carries no referrer`() {
        for (referrer in listOf(organic, " $organic ", "", " ", null)) {
            val picked = pick(Store.GOOGLE_PLAY to has(referrer, begin = 5))
            assertEquals("organic", picked.status)
            assertNull(picked.answer?.referrer)
            assertEquals("its times are still known", 5L, picked.answer?.installBeginTime)
        }
    }

    @Test
    fun `a store that failed says why, and another one's referrer still wins`() {
        assertEquals("service_unavailable", pick(Store.GOOGLE_PLAY to failed(ReferrerStatus.SERVICE_UNAVAILABLE)).status)
        val picked = pick(Store.GOOGLE_PLAY to failed(ReferrerStatus.NOT_AVAILABLE), Store.VIVO to has(" adto_click=v ", begin = 5))
        assertEquals("ok", picked.status)
        assertEquals("adto_click=v", picked.answer?.referrer)
        assertEquals("feature_not_supported", pick(Store.HUAWEI to failed(ReferrerStatus.FEATURE_NOT_SUPPORTED)).status)
    }

    @Test
    fun `no store at all is not available`() {
        assertEquals("not_available", pick().status)
    }
}
