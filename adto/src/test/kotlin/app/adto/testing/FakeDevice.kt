package app.adto.testing

import android.app.Activity
import app.adto.AdtoAdvertisingId
import app.adto.AdtoAdvertisingIdProvider
import app.adto.device.AppInfo
import app.adto.device.Carrier
import app.adto.device.Clipboard
import app.adto.device.ConnectionType
import app.adto.device.Device
import app.adto.device.DisplaySettings
import app.adto.device.Hardware
import app.adto.device.LaunchInfo
import app.adto.device.MetaReferrer
import app.adto.device.ReferrerStatus
import app.adto.device.Screen
import app.adto.device.Store
import app.adto.device.StoreReferrer
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A phone whose every value a test can set, and whose every read it can [hold]. */
internal class FakeDevice : Device {
    var mainProcess = true

    /** Whether the app was opened before the SDK started. */
    var onScreen = false
    var releaseBuild = false
    var languageValue: String? = "en_US"
    var osVersionValue: String? = "15"
    var deviceIdValue: String? = "0123456789abcdef"
    var appInfoValue = AppInfo(
        packageName = "com.example.app",
        appName = "Example",
        versionName = "1.2.3",
        versionCode = 45,
        firstInstallTime = FakeClock.START_MS - 60_000,
        lastUpdateTime = FakeClock.START_MS - 60_000,
        installer = "com.android.vending",
        installInitiator = "com.android.vending",
    )
    var hardwareValue = Hardware("Pixel 9", "Google", "arm64-v8a", "AP4A.250105.002", isPhysical = true)
    var carrierValue: Carrier? = Carrier("602", "02")
    var webViewUserAgentValue: String? = "Mozilla/5.0 (Linux; Android 15; Pixel 9)"
    var metaReferrerValue: MetaReferrer? = null
    var signingCertificateValue: String? = "AB".repeat(32)
    var domainVerificationValue: Map<String, String>? = null
    var screenValue: Screen? = Screen(1080, 2424, 2.625f)
    var displaySettingsValue = DisplaySettings(darkMode = false, reduceMotion = false)
    var connectionTypeValue: ConnectionType? = ConnectionType.WIFI
    var stateFolderValue: File? = null

    /** The stores of this phone. The others answer that they are not there. */
    val referrers = mutableMapOf<Store, StoreReferrer>()

    /** Which stores were asked, and for how long, each time. */
    val storesAsked = mutableListOf<Pair<Collection<Store>, Long>>()

    val startedActivities = mutableListOf<Activity>()

    /** The names of the suspending reads so far, in order. */
    val reads = mutableListOf<String>()

    /** Those that ended because nobody waits for them any more. */
    val cancelled = mutableListOf<String>()
    private val held = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /** The suspending read called [name] answers only after [release]. */
    fun hold(name: String) {
        held[name] = CompletableDeferred()
    }

    fun release(name: String) {
        held.remove(name)?.complete(Unit)
    }

    /** How long the suspending read of a name takes. */
    val delays = mutableMapOf<String, Long>()

    /** The suspending reads that never end, not even when nobody waits for them any more. */
    val stuck = mutableSetOf<String>()

    /** What the suspending read of a name throws. */
    val failures = mutableMapOf<String, Throwable>()

    private suspend fun <T> read(name: String, value: () -> T): T {
        reads += name
        try {
            delays[name]?.let { delay(it) }
            held[name]?.await()
        } catch (e: CancellationException) {
            cancelled += name
            throw e
        }
        if (name in stuck) withContext(NonCancellable) { awaitCancellation() }
        failures[name]?.let { throw it }
        return value()
    }

    override fun isMainProcess() = mainProcess
    override fun isOnScreen() = onScreen
    override fun isReleaseBuild() = releaseBuild
    override fun language() = languageValue
    override fun osVersion() = osVersionValue
    override fun stateFolder() = stateFolderValue
    override suspend fun deviceId() = read("deviceId") { deviceIdValue }
    override suspend fun appInfo() = read("appInfo") { appInfoValue }
    override suspend fun hardware() = read("hardware") { hardwareValue }
    override suspend fun carrier() = read("carrier") { carrierValue }
    override suspend fun webViewUserAgent() = read("webViewUserAgent") { webViewUserAgentValue }
    override suspend fun metaReferrer(fbAppId: String) = read("metaReferrer") { metaReferrerValue }
    override suspend fun signingCertificate() = read("signingCertificate") { signingCertificateValue }
    override suspend fun domainVerification() = read("domainVerification") { domainVerificationValue }
    override suspend fun screen() = read("screen") { screenValue }
    override suspend fun displaySettings() = read("displaySettings") { displaySettingsValue }
    override suspend fun connectionType() = read("connectionType") { connectionTypeValue }

    override suspend fun advertisingId(provider: AdtoAdvertisingIdProvider): AdtoAdvertisingId? = read("advertisingId") { provider.read() }

    override suspend fun storeReferrers(stores: Collection<Store>, timeoutMs: Long): Map<Store, StoreReferrer> {
        storesAsked += stores to timeoutMs
        return read("storeReferrers") { stores.associateWith { referrers[it] ?: StoreReferrer(ReferrerStatus.NOT_AVAILABLE) } }
    }

    override fun activityStarted(activity: Activity) {
        startedActivities += activity
    }

    override fun launchInfo(activity: Activity) = LaunchInfo(
        referrer = activity.referrer?.toString(),
        fromHistory = false,
        hasIntentData = activity.intent?.data != null,
    )

    override val clipboard = object : Clipboard {
        override suspend fun hasText() = false
        override suspend fun readUrl(): String? = null
        override suspend fun changeMarker(): Long? = null
        override suspend fun clear() = false
    }
}
