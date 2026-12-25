package app.adto.device

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.Settings
import app.adto.core.AdtoDevice
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * The real reads against Robolectric's Android: the oldest version the SDK
 * runs on, whose calls differ most, and a recent one. The tests run on the
 * main thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 34])
class AndroidDeviceTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val device = AndroidDevice(context)

    /** A context whose every read runs [onRead] first. */
    private fun context(onRead: () -> Unit) = object : ContextWrapper(context) {
        override fun getApplicationContext() = this
        override fun getPackageManager(): PackageManager = onRead().let { super.getPackageManager() }
        override fun getContentResolver() = onRead().let { super.getContentResolver() }
        override fun getNoBackupFilesDir(): File = onRead().let { super.getNoBackupFilesDir() }
        override fun getSystemService(name: String): Any? = onRead().let { super.getSystemService(name) }
    }

    /** Every read that suspends, but for the clipboard's. */
    private val reads: Map<String, suspend (Device) -> Any?> = mapOf(
        "deviceId" to { it.deviceId() },
        "appInfo" to { it.appInfo() },
        "storeReferrers" to { it.storeReferrers(listOf(Store.VIVO)) },
        "connectionType" to { it.connectionType() },
        "stateFolder" to { it.stateFolder() },
    )

    @Test
    fun `reads the device id`() = runBlocking {
        assertNull(device.deviceId())
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        assertEquals("0123456789abcdef", device.deviceId())
    }

    @Test
    fun `reads the app's version, install times and store`() = runBlocking {
        @Suppress("DEPRECATION")
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).apply {
            versionName = "1.2.3"
            versionCode = 45
            firstInstallTime = 1_700_000_000_000L
            lastUpdateTime = 1_700_000_001_000L
        }
        val recent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        if (recent) {
            shadowOf(context.packageManager)
                .setInstallSourceInfo(context.packageName, "com.example.initiator", "com.android.vending")
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.setInstallerPackageName(context.packageName, "com.android.vending")
        }

        val info = device.appInfo()

        assertEquals(context.packageName, info.packageName)
        assertEquals(context.applicationInfo.loadLabel(context.packageManager).toString(), info.appName)
        assertEquals("1.2.3", info.versionName)
        assertEquals(45L, info.versionCode)
        assertEquals(1_700_000_000_000L, info.firstInstallTime)
        assertEquals(1_700_000_001_000L, info.lastUpdateTime)
        assertEquals("com.android.vending", info.installer)
        assertEquals(if (recent) "com.example.initiator" else "com.android.vending", info.installInitiator)
    }

    @Test
    fun `an app without a version name or a store has none`() = runBlocking {
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).versionName = null
        val info = device.appInfo()
        assertNull(info.versionName)
        assertNull(info.installer)
        assertNull(info.installInitiator)
    }

    @Test
    fun `every store that was asked for answers`() = runBlocking {
        // This phone has none of them.
        val stores = listOf(Store.GOOGLE_PLAY, Store.HUAWEI, Store.VIVO)
        val read = device.storeReferrers(stores, timeoutMs = 1000)
        assertEquals(stores.toSet(), read.keys)
        for ((store, answer) in read) assertEquals("$store", ReferrerStatus.NOT_AVAILABLE, answer.status)
        assertTrue("no stores is not all of them", device.storeReferrers(emptyList()).isEmpty())
    }

    @Test
    fun `names the connection as flutter_adto does`() = runBlocking {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        fun connect(vararg transports: Int, internet: Boolean = true) {
            val network = ShadowNetworkCapabilities.newInstance()
            transports.forEach { shadowOf(network).addTransportType(it) }
            if (internet) shadowOf(network).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, network)
        }
        for ((transport, expected) in mapOf(
            NetworkCapabilities.TRANSPORT_CELLULAR to ConnectionType.CELLULAR,
            NetworkCapabilities.TRANSPORT_WIFI to ConnectionType.WIFI,
            NetworkCapabilities.TRANSPORT_ETHERNET to ConnectionType.ETHERNET,
            NetworkCapabilities.TRANSPORT_VPN to ConnectionType.VPN,
            NetworkCapabilities.TRANSPORT_BLUETOOTH to ConnectionType.BLUETOOTH,
        )) {
            connect(transport)
            assertEquals(expected, device.connectionType())
        }
        connect(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI)
        assertEquals("a VPN over Wi-Fi", ConnectionType.WIFI, device.connectionType())
        connect(NetworkCapabilities.TRANSPORT_WIFI, internet = false)
        assertEquals("Wi-Fi without internet", ConnectionType.NONE, device.connectionType())
        connect()
        assertNull("a kind nobody knows", device.connectionType())
        shadowOf(manager).setDefaultNetworkActive(false)
        shadowOf(manager).setActiveNetworkInfo(null)
        assertEquals("no network", ConnectionType.NONE, device.connectionType())
    }

    @Test
    fun `the state folder is the one that Flutter and React Native use`() = runBlocking {
        val folder = device.stateFolder()!!
        assertEquals(File(context.noBackupFilesDir, "adto"), folder)
        assertTrue(folder.isDirectory)
        File(folder, StateFile.INSTALL.fileName).writeText("{}")
        val files = device.stateFolder()?.list()?.toList()
        assertEquals("a second call keeps what is there", listOf(".adto_install.json"), files)
    }

    @Test
    fun `there is no state folder when it cannot be made`() = runBlocking {
        File(context.noBackupFilesDir, "adto").writeText("a file is in the way")
        assertNull(device.stateFolder())
    }

    @Test
    fun `knows how the activity was opened`() {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.adto.app/x"))
            .putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://com.example"))
        fun launchInfo(intent: Intent) =
            Robolectric.buildActivity(Activity::class.java, intent).use { device.launchInfo(it.get()) }

        assertEquals(
            LaunchInfo("android-app://com.example", fromHistory = false, hasIntentData = true),
            launchInfo(link),
        )
        assertEquals(true, launchInfo(link.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))?.fromHistory)
        assertEquals(false, launchInfo(Intent(Intent.ACTION_MAIN))?.hasIntentData)
    }

    @Test
    fun `reads, marks and clears the clipboard`() = runBlocking {
        val clipboard = device.clipboard
        assertFalse(clipboard.hasText())
        assertNull(clipboard.readUrl())
        assertNull(clipboard.changeMarker())

        val manager = context.getSystemService(ClipboardManager::class.java)
        manager.setPrimaryClip(ClipData.newPlainText("", "https://example.adto.app/x"))
        assertTrue(clipboard.hasText())
        assertEquals("https://example.adto.app/x", clipboard.readUrl())

        manager.setPrimaryClip(ClipData.newPlainText("", "not a link"))
        assertTrue(clipboard.hasText())
        assertNull(clipboard.readUrl())

        assertTrue(clipboard.clear())
        assertNull(clipboard.readUrl())
    }

    @Test
    fun `the clipboard is read on the main thread, whoever asks`() {
        val threads = mutableSetOf<Thread>()
        val clipboard = AndroidDevice(context { threads += Thread.currentThread() }).clipboard
        val answer = CoroutineScope(Dispatchers.Default).async {
            listOf(clipboard.hasText(), clipboard.readUrl(), clipboard.changeMarker(), clipboard.clear())
        }
        val giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!answer.isCompleted && System.nanoTime() < giveUp) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("it answered", answer.isCompleted)
        assertEquals(setOf(Looper.getMainLooper().thread), threads)
    }

    @Test
    fun `no other read runs on the main thread`() = runBlocking {
        for ((name, read) in reads) {
            val threads = mutableSetOf<Thread>()
            read(AndroidDevice(context { synchronized(threads) { threads += Thread.currentThread() } }))
            assertNotEquals("$name read nothing", emptySet<Thread>(), threads)
            assertFalse("$name ran on the main thread", Looper.getMainLooper().thread in threads)
        }
    }

    @Test
    fun `a read that throws answers with nothing`() = runBlocking {
        val broken = AndroidDevice(context { throw SecurityException("not for you") })
        assertNull(broken.deviceId())
        assertEquals(AppInfo(context.packageName), broken.appInfo())
        assertNull(broken.connectionType())
        assertNull(broken.stateFolder())
        assertEquals(setOf(Store.VIVO), broken.storeReferrers(listOf(Store.VIVO)).keys)
        assertFalse(broken.clipboard.hasText())
        assertNull(broken.clipboard.readUrl())
        assertNull(broken.clipboard.changeMarker())
        assertFalse(broken.clipboard.clear())
    }

    @Test
    fun `a phone without a thread left answers with nothing`() = runBlocking {
        val noThreads = Executors.newCachedThreadPool { throw OutOfMemoryError("unable to create native thread") }
        val device = AndroidDevice(context, noThreads)
        assertNull(device.deviceId())
        assertEquals(AppInfo(context.packageName), device.appInfo())
        assertNull(device.connectionType())
        assertNull(device.stateFolder())
        assertEquals(ReferrerStatus.ERROR, device.storeReferrers(listOf(Store.VIVO))[Store.VIVO]?.status)
    }

    @Test
    fun `a timeout ends the wait for a read that is stuck`() = runBlocking {
        val release = CountDownLatch(1)
        val stuck = AndroidDevice(
            context {
                // Like a call into another app, this does not end when interrupted.
                while (release.count > 0) {
                    try {
                        release.await()
                    } catch (_: InterruptedException) {
                    }
                }
            },
        )
        try {
            for ((name, read) in reads) {
                val started = System.nanoTime()
                val answer = withTimeoutOrNull(50) { read(stuck) ?: "an answer" }
                val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                assertNull("$name answered", answer)
                assertTrue("$name held the caller for $tookMs ms", tookMs < 2000)
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a cancelled referrer read still stops its stores at its own deadline`() = runBlocking {
        val release = CountDownLatch(1)
        val end = CompletableFuture<String>()
        val slow = AndroidDevice(
            context {
                try {
                    release.await()
                    end.complete("went on")
                } catch (_: InterruptedException) {
                    end.complete("interrupted")
                }
            },
        )
        assertNull(withTimeoutOrNull(50) { slow.storeReferrers(listOf(Store.VIVO)) })
        // Time for an interrupt to arrive.
        Thread.sleep(100)
        release.countDown()
        assertEquals("went on", end.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun `its threads never keep the process alive`() = runBlocking {
        var thread: Thread? = null
        AndroidDevice(context { thread = Thread.currentThread() }).deviceId()
        assertTrue(thread!!.isDaemon)
    }
}
