package app.adto

import android.content.pm.PackageManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The library alone brings an app neither the permission for the advertising id
 * nor Google's code that reads it: an app for children may not have them, and
 * every other one has to declare them. They are in `adto-android-adid` only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoAdvertisingIdTest {
    /** The manifest that the tests run with is merged from the library's own and those of all its dependencies. */
    @Test
    fun `the merged manifest does not ask for it`() {
        val app = RuntimeEnvironment.getApplication()
        @Suppress("DEPRECATION")
        val asked = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toList()
        assertTrue("$asked", "android.permission.INTERNET" in asked)
        assertFalse("$asked", asked.any { "AD_ID" in it || "ADID" in it })
    }

    @Test
    fun `no dependency brings Google's reader or Play services`() {
        for (name in listOf("ads.identifier.AdvertisingIdClient", "common.GoogleApiAvailabilityLight", "tasks.Task")) {
            assertThrows(name, ClassNotFoundException::class.java) { Class.forName("com.google.android.gms.$name") }
        }
    }
}
