package app.adto.device

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.res.Configuration
import android.content.res.Resources
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import app.adto.AdtoAdvertisingId
import app.adto.AdtoAdvertisingIdProvider
import app.adto.core.AdtoDevice
import app.adto.core.Pasteboard
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** The phone the app runs on. */
internal class AndroidDevice(
    context: Context,
    /**
     * The SDK's own threads. A store that never answers can hold one for good,
     * so it must not be one of the app's (`Dispatchers.IO`). They are daemons
     * and end when idle.
     */
    private val threads: ExecutorService = Executors.newCachedThreadPool(AdtoDevice.DaemonThreadFactory()),
    /** The name of this process; null when Android does not say it. */
    private val processName: () -> String? = ::currentProcessName,
) : Device {
    // Null while the application object is still being created.
    private val context: Context = context.applicationContext ?: context

    override val clipboard: Clipboard = AndroidClipboard(this.context)

    @Volatile
    private var lastActivity = WeakReference<Activity>(null)

    override fun activityStarted(activity: Activity) {
        lastActivity = WeakReference(activity)
    }

    private val resources: Resources get() = (lastActivity.get() ?: context).resources

    override fun isMainProcess(): Boolean {
        val process = orNull { processName() } ?: return true
        return process == orNull { context.applicationInfo.processName }
    }

    // Android's own code (OomAdjuster and ProcessList, version 14) makes a process as important as an app on the
    // screen that uses its service or provider, and then gives that as the reason. The app with the screen itself has
    // no reason. A normal start is important already before its first activity. Read there, not tried on a phone.
    override fun isOnScreen(): Boolean = orNull {
        val process = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(process)
        process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND &&
            process.importanceReasonCode == ActivityManager.RunningAppProcessInfo.REASON_UNKNOWN
    } ?: false

    override fun isReleaseBuild(): Boolean =
        orNull { context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 } ?: true

    override fun language(): String? = orNull { languageCode(resources.configuration.locales[0]) }

    override fun osVersion(): String? = Build.VERSION.RELEASE.orNullIfBlank()

    override suspend fun hardware(): Hardware = read(Hardware()) {
        Hardware(
            model = Build.MODEL.orNullIfBlank(),
            manufacturer = Build.MANUFACTURER.orNullIfBlank(),
            cpu = Build.SUPPORTED_ABIS.firstOrNull().orNullIfBlank(),
            osBuild = Build.ID.orNullIfBlank(),
            isPhysical = !isEmulator(),
        )
    }

    override suspend fun carrier(): Carrier? = read(null) {
        AdtoDevice.carrierInfo(context)?.let { info -> info.text("mcc")?.let { Carrier(it, info.text("mnc")) } }
    }

    override suspend fun webViewUserAgent(): String? = read(null) { AdtoDevice.webViewUserAgent(context) }

    override suspend fun metaReferrer(fbAppId: String): MetaReferrer? = read(null) {
        AdtoDevice.metaReferrer(context, fbAppId)?.let { answer ->
            answer.text("referrer")?.let { MetaReferrer(it, answer.time("ts"), answer.flag("isCt")) }
        }
    }

    override suspend fun signingCertificate(): String? = read(null) {
        MessageDigest.getInstance("SHA-256").digest(signature().toByteArray())
            .joinToString("") { "%02X".format(Locale.ROOT, it) }
    }

    /** The first one, also after the app changed its key. */
    private fun signature(): Signature {
        val packages = context.packageManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            // This one could once be fooled into other certificates. Here a wrong one opens nothing.
            @SuppressLint("PackageManagerGetSignatures")
            @Suppress("DEPRECATION")
            return packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures!!.first()
        }
        val info = packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!
        return (if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory).first()
    }

    override suspend fun domainVerification(): Map<String, String>? = read(null) { AdtoDevice.domainVerification(context) }

    override suspend fun screen(): Screen? = onMain {
        orNull {
            val metrics = resources.displayMetrics
            // Not decorView, which would make one.
            val window = lastActivity.get()?.window?.peekDecorView()?.takeIf { it.width > 0 && it.height > 0 }
            Screen(window?.width ?: metrics.widthPixels, window?.height ?: metrics.heightPixels, metrics.density)
        }
    }

    override suspend fun displaySettings(): DisplaySettings = read(DisplaySettings()) {
        DisplaySettings(
            darkMode = orNull {
                resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            },
            reduceMotion = orNull {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f
            },
        )
    }

    override suspend fun deviceId(): String? = read(null) { AdtoDevice.deviceId(context) }

    override suspend fun advertisingId(provider: AdtoAdvertisingIdProvider): AdtoAdvertisingId? = read(null) { provider.read() }

    override suspend fun appInfo(): AppInfo = read(AppInfo(context.packageName)) {
        val install = AdtoDevice.packageInstallInfo(context).orEmpty()
        val installer = install.text("installer")
        AppInfo(
            packageName = context.packageName,
            appName = orNull { context.applicationInfo.loadLabel(context.packageManager).toString().ifBlank { null } },
            versionName = orNull { versionName() },
            versionCode = install.number("versionCode"),
            firstInstallTime = install.time("firstInstallTime"),
            lastUpdateTime = install.time("lastUpdateTime"),
            installer = installer,
            installInitiator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                orNull { context.packageManager.getInstallSourceInfo(context.packageName).initiatingPackageName }
            } else {
                installer
            },
        )
    }

    private fun versionName(): String? {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        return info.versionName?.ifBlank { null }
    }

    override suspend fun storeReferrers(stores: Collection<Store>, timeoutMs: Long): Map<Store, StoreReferrer> {
        // The shared read takes an empty list for "all of them".
        if (stores.isEmpty()) return emptyMap()
        val failed = stores.associateWith { StoreReferrer(ReferrerStatus.ERROR, error = "the read did not start") }
        // Its deadline stops the stores one by one. An interrupt would only end its
        // wait for the first one, whose reader would go on.
        return read(failed, interrupt = false) {
            AdtoDevice.installReferrers(context, threads, timeoutMs, stores.map { it.wireName }).toStoreReferrers()
        }
    }

    override suspend fun connectionType(): ConnectionType? = read(null) {
        context.getSystemService(ConnectivityManager::class.java)?.let { manager ->
            val network = manager.getNetworkCapabilities(manager.activeNetwork)
            when {
                // Connected to something that leads nowhere, as in flutter_adto.
                network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true -> ConnectionType.NONE
                // A VPN has the transport of the network under it too, and that one counts.
                network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ConnectionType.CELLULAR
                network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ConnectionType.WIFI
                network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> ConnectionType.ETHERNET
                network.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> ConnectionType.VPN
                network.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> ConnectionType.BLUETOOTH
                else -> null
            }
        }
    }

    override fun stateFolder(): File? = orNull {
        AdtoDevice.noBackupDirectory(context)
            ?.let { File(it, StateFile.FOLDER) }
            // Asked again after mkdirs, which is false when somebody else just made it.
            ?.takeIf { it.isDirectory || it.mkdirs() || it.isDirectory }
    }

    override fun launchInfo(activity: Activity): LaunchInfo? = AdtoDevice.launchInfo(activity)?.toLaunchInfo()

    /**
     * Run [block] on [threads]; [fallback] when it throws, or when the phone
     * has no thread left to run it. Not `withContext`: that one waits for the
     * block to end even after a timeout, and a stuck call to another app never
     * does. A cancelled read is told so with an [interrupt].
     */
    private suspend fun <T> read(
        fallback: T,
        interrupt: Boolean = true,
        block: () -> T,
    ): T = suspendCancellableCoroutine { waiting ->
        try {
            val running = threads.submit {
                waiting.resume(
                    try {
                        block()
                    } catch (_: Throwable) {
                        fallback
                    },
                )
            }
            waiting.invokeOnCancellation { running.cancel(interrupt) }
        } catch (_: Throwable) {
            waiting.resume(fallback)
        }
    }
}

/** Android wants the clipboard read on a thread with a looper, so on the main thread. */
private class AndroidClipboard(private val context: Context) : Clipboard {
    override suspend fun hasText(): Boolean = onMain { Pasteboard.hasUrl(context) }

    override suspend fun readUrl(): String? = onMain { Pasteboard.readUrl(context) }

    override suspend fun changeMarker(): Long? = onMain { Pasteboard.changeMarker(context) }

    override suspend fun clear(): Boolean = onMain { Pasteboard.clear(context) }
}

/**
 * Runs [block], which must not throw, on the main thread. Not `withContext`: a
 * caller that gave up would wait for a main thread that is busy.
 */
private suspend fun <T> onMain(block: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return block()
    val main = Handler(Looper.getMainLooper())
    return suspendCancellableCoroutine { waiting ->
        val task = Runnable { waiting.resume(block()) }
        main.post(task)
        waiting.invokeOnCancellation { main.removeCallbacks(task) }
    }
}

/** An Android call can throw more than its documentation says, errors included. */
private inline fun <T> orNull(block: () -> T): T? = try {
    block()
} catch (_: Throwable) {
    null
}

/** Without reading a file or asking another process: this runs on the main thread, in the app's own start. */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
private fun currentProcessName(): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName()
    } else {
        // The same call, before it was public. These versions of Android do not hold back what is hidden.
        Class.forName("android.app.ActivityThread").getMethod("currentProcessName").invoke(null) as String?
    }

private fun String?.orNullIfBlank(): String? = this?.trim()?.ifEmpty { null }

/** Codes that Java keeps, or old phones hand out, and the ones of today: a link's click has the new ones. */
private val newLanguages = mapOf("iw" to "he", "in" to "id", "ji" to "yi", "jw" to "jv", "mo" to "ro")
private val newRegions = mapOf("BU" to "MM", "DD" to "DE", "FX" to "FR", "TP" to "TL", "YD" to "YE", "ZR" to "CD")

/** Not `Locale.toString()`, which has the old codes and adds a "#". */
internal fun languageCode(locale: Locale): String? {
    if (locale.language.isEmpty()) return null
    return listOf(
        newLanguages[locale.language] ?: locale.language,
        locale.script,
        newRegions[locale.country] ?: locale.country,
    ).filter { it.isNotEmpty() }.joinToString("_")
}

/** The rule of Flutter's device_info_plus, so that every AdTo SDK says the same about a phone. */
private fun isEmulator(): Boolean =
    Build.BRAND.startsWith("generic") && Build.DEVICE.startsWith("generic") ||
        Build.FINGERPRINT.startsWith("generic") ||
        Build.FINGERPRINT.startsWith("unknown") ||
        Build.HARDWARE.contains("goldfish") ||
        Build.HARDWARE.contains("ranchu") ||
        Build.MODEL.contains("google_sdk") ||
        Build.MODEL.contains("Emulator") ||
        Build.MODEL.contains("Android SDK built for x86") ||
        Build.MANUFACTURER.contains("Genymotion") ||
        listOf("sdk", "vbox86p", "emulator", "simulator").any { Build.PRODUCT.contains(it) }
