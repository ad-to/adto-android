package app.adto.device

import android.content.Context
import android.content.pm.PackageInfo
import app.adto.core.InstallReferrerOrchestrator
import app.adto.core.PlayReferrerReader
import app.adto.core.ReferrerStatus
import app.adto.core.ReferrerStores
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.android.installreferrer.api.ReferrerDetails
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a store that never answers can hold, with real threads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoreReadLimitTest {
    private class SilentStore : InstallReferrerClient() {
        val connected = CountDownLatch(1)
        val letGo = CountDownLatch(1)
        override fun isReady() = false
        override fun startConnection(listener: InstallReferrerStateListener) = connected.countDown()
        override fun endConnection() = letGo.countDown()
        override fun getInstallReferrer(): ReferrerDetails = error("it never answered")
    }

    @Test
    fun `the app does not stay connected to a store after the limit`() {
        val context: Context = RuntimeEnvironment.getApplication()
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = "com.android.vending" })
        val store = SilentStore()
        val threads = Executors.newCachedThreadPool()
        try {
            val stores = InstallReferrerOrchestrator(context, threads) { PlayReferrerReader(context, { store }, watchdogMs = 60_000) }
            val answer = stores.read(300, listOf(ReferrerStores.GOOGLE_PLAY))[ReferrerStores.GOOGLE_PLAY] as Map<*, *>
            assertEquals(ReferrerStatus.TIMEOUT, answer["status"])
            assertTrue("connected", store.connected.await(5, TimeUnit.SECONDS))
            assertTrue("let go", store.letGo.await(5, TimeUnit.SECONDS))
        } finally {
            threads.shutdownNow()
        }
    }
}
