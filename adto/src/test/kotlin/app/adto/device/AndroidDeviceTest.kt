package app.adto.device

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
import android.app.ActivityManager.RunningAppProcessInfo.REASON_PROVIDER_IN_USE
import android.app.ActivityManager.RunningAppProcessInfo.REASON_SERVICE_IN_USE
import android.app.ActivityManager.RunningAppProcessInfo.REASON_UNKNOWN
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.content.res.Configuration
import android.database.Cursor
import android.database.MatrixCursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager
import app.adto.AdtoAdvertisingId
import app.adto.core.AdtoDevice
import app.adto.internal.whenMainIsIdle
import java.io.File
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers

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

    /** Whether [condition] is true soon. A slow machine gets ten seconds. */
    private fun comesTrue(condition: () -> Boolean): Boolean {
        val giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            if (System.nanoTime() > giveUp) return false
            Thread.sleep(5)
        }
        return true
    }

    /** Starts [read] on another thread, and stops waiting for it once it [hasBegun]. */
    private fun giveUpOn(name: String, hasBegun: () -> Boolean, read: suspend () -> Any?) {
        val waiting = CoroutineScope(Dispatchers.Default).async { read() }
        assertTrue("$name began", comesTrue(hasBegun))
        assertFalse("$name answered", waiting.isCompleted)
        waiting.cancel()
        assertTrue("$name holds the caller", comesTrue { waiting.isCompleted })
    }

    /** Every read that suspends, but for the clipboard's. */
    private val reads: Map<String, suspend (Device) -> Any?> = mapOf(
        "deviceId" to { it.deviceId() },
        "appInfo" to { it.appInfo() },
        "storeReferrers" to { it.storeReferrers(listOf(Store.VIVO)) },
        "connectionType" to { it.connectionType() },
        "carrier" to { it.carrier() },
        "metaReferrer" to { it.metaReferrer("123") },
        "signingCertificate" to { it.signingCertificate() },
        "displaySettings" to { it.displaySettings() },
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
    fun `the state folder is the one that Flutter and React Native use`() {
        val folder = device.stateFolder()!!
        assertEquals(File(context.noBackupFilesDir, "adto"), folder)
        assertTrue(folder.isDirectory)
        File(folder, StateFile.INSTALL.fileName).writeText("{}")
        val files = device.stateFolder()?.list()?.toList()
        assertEquals("a second call keeps what is there", listOf(".adto_install.json"), files)
    }

    @Test
    fun `there is no state folder when it cannot be made`() {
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
    fun `knows the language in today's codes`() {
        for ((tag, code) in mapOf(
            "en-US" to "en_US",
            "zh-Hans-CN" to "zh_Hans_CN",
            "ar" to "ar",
            "iw-IL" to "he_IL",
            "he" to "he",
            "in-ID" to "id_ID",
            "ji" to "yi",
            "jw" to "jv",
            "mo-MD" to "ro_MD",
            "sr-Latn" to "sr_Latn",
            "de-DD" to "de_DE",
        )) {
            assertEquals(tag, code, languageCode(Locale.forLanguageTag(tag)))
        }
        assertNull(languageCode(Locale.ROOT))
        RuntimeEnvironment.setQualifiers("ar-rEG")
        assertEquals("ar_EG", device.language())
    }

    @Test
    fun `asks the last started activity for its language, window and night mode`() = runBlocking {
        RuntimeEnvironment.setQualifiers("en-rUS-w411dp-h914dp-notnight-xxhdpi")
        assertEquals("en_US", device.language())
        assertEquals(Screen(1233, 2742, 3f), device.screen())
        assertEquals(false, device.displaySettings().darkMode)

        val activity = Robolectric.buildActivity(FrenchAtNight::class.java).setup().get()
        device.activityStarted(activity)
        assertEquals("fr_FR", device.language())
        assertEquals(true, device.displaySettings().darkMode)
        activity.window.decorView.layout(0, 0, 500, 700)
        assertEquals(Screen(500, 700, 3f), device.screen())
    }

    class FrenchAtNight : Activity() {
        override fun attachBaseContext(base: Context) {
            val own = Configuration(base.resources.configuration)
            own.setLocale(Locale.FRANCE)
            own.uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL
            super.attachBaseContext(base.createConfigurationContext(own))
        }
    }

    @Test
    fun `600 dp on the short side is a tablet`() {
        assertFalse(Screen(1080, 2424, 2.625f).isTablet)
        assertTrue(Screen(2560, 1600, 2f).isTablet)
        assertFalse(Screen(2560, 1199, 2f).isTablet)
        assertFalse(Screen(2560, 1600, 0f).isTablet)
    }

    @Test
    fun `sees that animations are off`() = runBlocking {
        assertEquals(false, device.displaySettings().reduceMotion)
        Settings.Global.putFloat(context.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        assertEquals(true, device.displaySettings().reduceMotion)
    }

    @Test
    fun `reads the hardware, and knows an emulator`() = runBlocking {
        fun build(field: String, value: Any) = ReflectionHelpers.setStaticField(Build::class.java, field, value)
        for (field in listOf("BRAND", "DEVICE", "PRODUCT", "HARDWARE")) build(field, "tokay")
        build("FINGERPRINT", "google/tokay/tokay:15/AP4A")
        build("MODEL", " Pixel 9 ")
        build("MANUFACTURER", "Google")
        build("ID", "AP4A.250105.002")
        build("SUPPORTED_ABIS", arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals(Hardware("Pixel 9", "Google", "arm64-v8a", "AP4A.250105.002", isPhysical = true), device.hardware())
        for ((field, value) in listOf("HARDWARE" to "ranchu", "PRODUCT" to "sdk_gphone64_arm64", "MODEL" to "Android SDK built for x86")) {
            val real = ReflectionHelpers.getStaticField<Any>(Build::class.java, field)
            build(field, value)
            assertEquals("$field $value", false, device.hardware().isPhysical)
            build(field, real)
        }
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "RELEASE", "15")
        assertEquals("15", device.osVersion())
    }

    @Test
    fun `reads the carrier`() = runBlocking {
        assertNull(device.carrier())
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setNetworkOperator("60202")
        assertEquals(Carrier("602", "02"), device.carrier())
    }

    @Test
    fun `hashes the certificate the app is signed with`() = runBlocking {
        val certificate = "a certificate".toByteArray()
        val packageInfo = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.signingInfo = SigningInfo().also {
                shadowOf(it).setSignatures(arrayOf(Signature(certificate)))
            }
        } else {
            @Suppress("DEPRECATION")
            packageInfo.signatures = arrayOf(Signature(certificate))
        }
        // echo -n 'a certificate' | shasum -a 256
        assertEquals("81ACD762140FA692A142822D2FBE4DC6F54BCAA501F68AB37E5AEED0BAFE4D99", device.signingCertificate())
    }

    @Test
    fun `knows the app's main process`() {
        val main = context.applicationInfo.processName
        fun isMain(name: String?) = AndroidDevice(context, processName = { name }).isMainProcess()
        assertTrue(isMain(main))
        assertFalse(isMain("$main:push"))
        assertTrue("no answer", isMain(null))
        assertTrue("no such call", AndroidDevice(context, processName = { throw NoSuchMethodException() }).isMainProcess())
    }

    @Test
    fun `asks Android itself for the process's name`() {
        ShadowApplication.setProcessName("app:push")
        assertFalse(device.isMainProcess())
        ShadowApplication.setProcessName(context.applicationInfo.processName)
        assertTrue(device.isMainProcess())
    }

    @Test
    fun `reads what Meta's apps know`() = runBlocking {
        assertNull(device.metaReferrer("123"))
        MetaProvider.asked.clear()
        Robolectric.buildContentProvider(MetaProvider::class.java).create("com.facebook.katana.provider.InstallReferrerProvider")
        assertEquals(MetaReferrer("utm_source=x", 1_798_192_800_000, isClickThrough = true), device.metaReferrer("123"))
        assertEquals(listOf("/123"), MetaProvider.asked)
        assertNull("no app id", device.metaReferrer("abc"))
    }

    class MetaProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor {
            asked += uri.path!!
            return MatrixCursor(arrayOf("install_referrer", "is_ct", "actual_timestamp")).apply {
                addRow(arrayOf<Any>("utm_source=x", 1, 1_798_192_800))
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0

        companion object {
            val asked = mutableListOf<String>()
        }
    }

    @Test
    fun `a build that can be debugged is no release`() {
        val app = context.applicationInfo
        app.flags = app.flags or ApplicationInfo.FLAG_DEBUGGABLE
        assertFalse(device.isReleaseBuild())
        app.flags = app.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        assertTrue(device.isReleaseBuild())
    }

    @Test
    fun `the other reads answer on any phone`() = runBlocking {
        device.webViewUserAgent()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) assertNull(device.domainVerification())
    }

    @Test
    fun `the screen is read on the main thread, and a caller that gave up does not wait for it`() {
        val threads = mutableSetOf<Thread>()
        val watched = AndroidDevice(object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getResources() = super.getResources().also { threads += Thread.currentThread() }
        })
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        // The main thread, this one, is busy: what waits for it does not get to run.
        giveUpOn("screen", hasBegun = { !main.isIdle }) { watched.screen() }
        main.idle()
        assertEquals("the read was taken back", emptySet<Thread>(), threads)

        val answer = CoroutineScope(Dispatchers.Default).async { watched.screen() }
        assertTrue("it answered", comesTrue { main.idle().let { answer.isCompleted } })
        assertEquals(setOf(Looper.getMainLooper().thread), threads)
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
        assertTrue("it answered", comesTrue { shadowOf(Looper.getMainLooper()).idle().let { answer.isCompleted } })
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
        assertNull(broken.carrier())
        assertNull(broken.metaReferrer("123"))
        assertNull(broken.signingCertificate())
        assertNull(broken.domainVerification())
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
        assertEquals(Hardware(), device.hardware())
        assertEquals(DisplaySettings(), device.displaySettings())
        assertEquals(ReferrerStatus.ERROR, device.storeReferrers(listOf(Store.VIVO))[Store.VIVO]?.status)
    }

    @Test
    fun `a caller that gave up does not wait for a read that is stuck`() {
        val release = CountDownLatch(1)
        val begun = AtomicInteger()
        val stuck = AndroidDevice(
            context {
                begun.incrementAndGet()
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
                begun.set(0)
                giveUpOn(name, hasBegun = { begun.get() > 0 }) { read(stuck) }
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `the app's provider of the advertising id is asked like the phone, never on the main thread`() = runBlocking {
        var thread: Thread? = null
        val answer = device.advertisingId {
            thread = Thread.currentThread()
            AdtoAdvertisingId("an id")
        }
        assertEquals("an id", answer?.id)
        assertNotEquals(Looper.getMainLooper().thread, thread)
        assertTrue(thread!!.isDaemon)
        assertNull(device.advertisingId { null })
        assertNull(device.advertisingId { throw NoClassDefFoundError("not here") })
        val begun = CountDownLatch(1)
        val release = CountDownLatch(1)
        giveUpOn("the provider", hasBegun = { begun.count == 0L }) {
            device.advertisingId {
                begun.countDown()
                while (release.count > 0) {
                    try {
                        release.await()
                    } catch (_: InterruptedException) {
                    }
                }
                null
            }
        }
        release.countDown()
    }

    @Test
    fun `a cancelled referrer read still stops its stores at its own deadline`() {
        val begun = CountDownLatch(1)
        val release = CountDownLatch(1)
        val end = CompletableFuture<String>()
        val slow = AndroidDevice(
            context {
                begun.countDown()
                try {
                    release.await()
                    end.complete("went on")
                } catch (_: InterruptedException) {
                    end.complete("interrupted")
                }
            },
        )
        giveUpOn("storeReferrers", hasBegun = { begun.count == 0L }) { slow.storeReferrers(listOf(Store.VIVO)) }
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

    @Test
    fun `what waits for a quiet main thread comes after all that waits there already`() {
        val steps = mutableListOf<String>()
        val looper = Looper.getMainLooper()
        Thread { whenMainIsIdle { steps += "quiet" } }.run { start(); join() }
        Handler(looper).post { steps += "first" }
        Handler(looper).post { steps += "second" }
        shadowOf(looper).idle()
        assertEquals(listOf("first", "second", "quiet"), steps)
        shadowOf(looper).idle()
        assertEquals("once", 3, steps.size)
    }

    /** Robolectric does not know why a process is important. */
    @Implements(ActivityManager::class)
    class ShadowImportance {
        companion object {
            var importance = 0
            var reason = 0

            @Suppress("unused")
            @JvmStatic
            @Implementation
            fun getMyMemoryState(process: ActivityManager.RunningAppProcessInfo) {
                process.importance = importance
                process.importanceReasonCode = reason
            }
        }
    }

    @Test
    @Config(shadows = [ShadowImportance::class])
    fun `the app is on the screen when Android says so, and not for another app that uses it`() {
        fun isOnScreen(importance: Int, reason: Int): Boolean {
            ShadowImportance.importance = importance
            ShadowImportance.reason = reason
            return device.isOnScreen()
        }
        assertTrue(isOnScreen(IMPORTANCE_FOREGROUND, REASON_UNKNOWN))
        assertFalse("its service", isOnScreen(IMPORTANCE_FOREGROUND, REASON_SERVICE_IN_USE))
        assertFalse("its provider", isOnScreen(IMPORTANCE_FOREGROUND, REASON_PROVIDER_IN_USE))
        assertFalse(isOnScreen(IMPORTANCE_FOREGROUND_SERVICE, REASON_UNKNOWN))
        assertFalse(isOnScreen(IMPORTANCE_VISIBLE, REASON_UNKNOWN))
    }
}
