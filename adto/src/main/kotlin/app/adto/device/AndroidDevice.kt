package app.adto.device

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import app.adto.core.AdtoDevice
import app.adto.core.Pasteboard
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The phone the app runs on. */
internal class AndroidDevice(
    context: Context,
    /**
     * The SDK's own threads. A store that never answers can hold one for good,
     * so it must not be one of the app's (`Dispatchers.IO`). They are daemons
     * and end when idle.
     */
    private val threads: ExecutorService = Executors.newCachedThreadPool(AdtoDevice.DaemonThreadFactory()),
) : Device {
    // Null while the application object is still being created.
    private val context: Context = context.applicationContext ?: context

    override val clipboard: Clipboard = AndroidClipboard(this.context)

    override suspend fun deviceId(): String? = read(null) { AdtoDevice.deviceId(context) }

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

    override suspend fun stateFolder(): File? = read(null) {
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

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }
}

/** An Android call can throw more than its documentation says, errors included. */
private inline fun <T> orNull(block: () -> T): T? = try {
    block()
} catch (_: Throwable) {
    null
}
