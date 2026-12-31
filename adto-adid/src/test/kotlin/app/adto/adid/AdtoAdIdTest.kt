package app.adto.adid

import android.content.pm.PackageManager
import com.google.android.gms.ads.identifier.AdvertisingIdClient.Info
import com.google.android.gms.common.GooglePlayServicesNotAvailableException
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the provider makes of Google's answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdtoAdIdTest {
    private val id = "38400000-8cf0-11bd-b23e-10b96e40000d"
    private val zeros = "00000000-0000-0000-0000-000000000000"
    private val context = RuntimeEnvironment.getApplication()

    /** Google makes these itself, so its constructor says that it is not for others. */
    @Suppress("DEPRECATION")
    private fun info(id: String?, isLimited: Boolean) = Info(id, isLimited)

    @Test
    fun `an id that the user did not limit`() {
        val answer = AdtoAdId.read { info(id, false) }!!
        assertEquals(id, answer.id)
        assertFalse(answer.limited)
        assertEquals(id, AdtoAdId.read { info(" $id\n", false) }?.id)
    }

    @Test
    fun `a limited, deleted or missing id is limited, and never given`() {
        for (given in listOf(info(id, true), info(zeros, true), info(zeros, false), info("", false), info(" ", false), info(null, false))) {
            val answer = AdtoAdId.read { given }!!
            assertNull("$given", answer.id)
            assertTrue("$given", answer.limited)
        }
    }

    @Test
    fun `whatever Google's code throws, there is no answer and no crash`() {
        for (failure in listOf(GooglePlayServicesNotAvailableException(9), IOException(), IllegalStateException(), NoClassDefFoundError())) {
            assertNull("$failure", AdtoAdId.read { throw failure })
        }
        assertNull(AdtoAdId.read { null })
    }

    /** Google's own code, on a phone that has no Google Play services. */
    @Test
    @Config(sdk = [24, 34])
    fun `a phone without Google Play services gives nothing`() {
        val provider = AdtoAdId.provider(context)
        val answer = CompletableFuture<Any?>()
        thread { answer.complete(runCatching { provider.read() }) }
        assertEquals(Result.success(null), answer.get(30, TimeUnit.SECONDS))
        assertNull("on the main thread, where Google's code throws", provider.read())
    }

    /** The manifest that the tests run with is merged from the library's own and those of all its dependencies. */
    @Test
    fun `it brings the permission that Android 13 asks for`() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue("com.google.android.gms.permission.AD_ID" in info.requestedPermissions!!)
    }
}
