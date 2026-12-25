package app.adto.internal

import app.adto.AdtoCollection
import app.adto.device.AppInfo
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/** What more than one part of the SDK needs from the phone: read once, for all of them. For jobs. */
internal class DeviceValues(private val core: Core) {
    private val device = core.parts.device
    private val collectsDeviceId = core.config.collect.let { it == null || AdtoCollection.DEVICE_TIER in it }

    // Touched on the line only.
    private var deviceId: Deferred<String?>? = null
    private var appInfo: Deferred<AppInfo>? = null

    /**
     * The id of the phone. Null when the app does not let the SDK collect it, when
     * the phone gave none (then the next call asks again), and when an opt-out
     * came first. It waits for as long as the phone takes.
     */
    suspend fun deviceId(generation: Int): String? {
        val read = core.line.run {
            if (!collectsDeviceId || !it.canSend(generation)) return@run null
            deviceId?.takeUnless { read -> read.isCancelled }
                ?: it.consent.startUntilOptOut { device.deviceId() }.also { read -> deviceId = read }
        } ?: return null
        val id = read.awaitUntilOptOut()
        if (id == null) core.line.run { if (deviceId === read) deviceId = null }
        return id
    }

    /** About this app, whatever the choice about collection is. */
    suspend fun appInfo(): AppInfo {
        val read = core.line.run { appInfo ?: it.jobs.async { device.appInfo() }.also { read -> appInfo = read } }
        val info = read.await()
        // Nothing but the name: the read failed, and may work the next time.
        if (info == AppInfo(info.packageName)) core.line.run { if (appInfo === read) appInfo = null }
        return info
    }
}
