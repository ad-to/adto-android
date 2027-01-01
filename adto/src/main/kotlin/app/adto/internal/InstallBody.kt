package app.adto.internal

import app.adto.AdtoAdvertisingId
import app.adto.AdtoCollection
import app.adto.core.AdtoDevice
import app.adto.device.AppInfo
import app.adto.device.Carrier
import app.adto.device.ConnectionType
import app.adto.device.DisplaySettings
import app.adto.device.Hardware
import app.adto.device.MetaReferrer
import app.adto.device.ReferrerStatus
import app.adto.device.Screen
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** How long the SDK waits for what Android knows about the app. */
internal const val APP_INFO_WAIT_MS = 3000L

/** How long a report waits for one value of the phone, and then goes without. */
internal const val READ_WAIT_MS = 1500L

internal val ReferrerAnswer.hasReferrer: Boolean get() = !answer?.referrer.isNullOrEmpty()

/** Whether asking the store again would give the same. */
internal val ReferrerAnswer.isFinal: Boolean get() = status in finalStatuses

private val finalStatuses = setOf(
    ReferrerStatus.OK,
    ReferrerStatus.ORGANIC,
    ReferrerStatus.FEATURE_NOT_SUPPORTED,
    ReferrerStatus.PERMISSION_ERROR,
    ReferrerStatus.DEVELOPER_ERROR,
    ReferrerStatus.NOT_AVAILABLE,
).map { it.wireName }

/** What the registration says about the phone. Null: it did not say, or not in time. */
internal class InstallReads(
    val app: AppInfo?,
    val certificate: String?,
    val referrer: ReferrerAnswer,
    val metaReferrer: MetaReferrer?,
    /** Null when the app does not let the SDK collect it. */
    val tier: DeviceTier?,
    /** Null too when the app has no provider for it, or does not let the SDK collect it. */
    val advertisingId: AdtoAdvertisingId?,
    val language: String?,
    val osVersion: String?,
)

internal class DeviceTier(
    val deviceId: String?,
    val hardware: Hardware?,
    val screen: Screen?,
    val connection: ConnectionType?,
    val carrier: Carrier?,
    val webViewUserAgent: String?,
    val display: DisplaySettings?,
)

/** Everything at once, for a job. No read that fails or takes too long costs the registration. */
internal suspend fun readForInstall(core: Core, generation: Int): InstallReads = coroutineScope {
    val config = core.config
    val device = core.parts.device
    val (claims, savedFbAppId) = core.line.run { it.claims to it.settings.current?.fbAppId }
    val fbAppId = config.fbAppId?.trim()?.ifEmpty { null } ?: savedFbAppId?.trim()?.ifEmpty { null }

    val app = async { read(APP_INFO_WAIT_MS) { core.deviceValues.appInfo() } }
    val certificate = async { read(APP_INFO_WAIT_MS) { device.signingCertificate() } }
    val referrer = async { orNull { claims.referrers(config.installReferrerTimeoutMs) } ?: ReferrerAnswer(ReferrerStatus.ERROR.wireName) }
    val metaReferrer = async { fbAppId?.let { read(READ_WAIT_MS) { device.metaReferrer(it) } } }
    val collectsTier = config.collect.let { it == null || AdtoCollection.DEVICE_TIER in it }
    val tier = async { if (collectsTier) readTier(core, generation) else null }

    val provider = config.advertisingIdProvider?.takeIf { config.collect == null || AdtoCollection.AD_ID in config.collect }
    val advertisingId = async { provider?.let { read(READ_WAIT_MS) { device.advertisingId(it) } } }

    InstallReads(
        app.await(), certificate.await(), referrer.await(), metaReferrer.await(), tier.await(), advertisingId.await(),
        // These two take no time. The phone is ready by now.
        language = device.language(),
        osVersion = device.osVersion(),
    )
}

private suspend fun readTier(core: Core, generation: Int): DeviceTier = coroutineScope {
    val device = core.parts.device
    // The registration waits this long for the stores anyway, and on a slow phone these reads need it too.
    val longWait = core.config.installReferrerTimeoutMs.coerceIn(READ_WAIT_MS, AdtoDevice.MAX_REFERRER_TIMEOUT_MS)
    val deviceId = async { read(longWait) { core.deviceValues.deviceId(generation) } }
    val hardware = async { read(longWait) { device.hardware() } }
    val screen = async { read(longWait) { device.screen() } }
    val connection = async { read(READ_WAIT_MS) { device.connectionType() } }
    val carrier = async { read(READ_WAIT_MS) { device.carrier() } }
    val webViewUserAgent = async { read(READ_WAIT_MS) { device.webViewUserAgent() } }
    val display = async { read(READ_WAIT_MS) { device.displaySettings() } }
    DeviceTier(
        deviceId.await(), hardware.await(), screen.await(), connection.await(), carrier.await(), webViewUserAgent.await(), display.await(),
    )
}

/** For jobs: what [block] reads from the phone. Null when that fails or takes longer. */
internal suspend fun <T> read(waitMs: Long, block: suspend () -> T?): T? = orNull { withTimeoutOrNull(waitMs) { block() } }

private suspend fun <T> orNull(block: suspend () -> T?): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    null
}

/**
 * The registration, as the server reads it: a value that nobody knows is left
 * out. The model, the system's version, the language and the shorter side of the
 * screen are compared with those of a click, so they have to be written as the
 * other AdTo SDKs write them.
 */
internal fun installBody(state: InstallState, reads: InstallReads, nowMs: Long, utcOffsetMin: Int): Map<String, Any?> {
    val app = reads.app
    val tier = reads.tier
    val hardware = tier?.hardware
    // A window that has no size yet would look like another phone's.
    val screen = tier?.screen?.takeIf { it.widthPx > 0 && it.heightPx > 0 }
    val store = reads.referrer.answer
    val body = linkedMapOf(
        "app_platform" to "android_native",
        "app_version" to app?.versionName,
        "app_build_number" to app?.versionCode?.toString(),
        "os" to "android",
        "os_version" to reads.osVersion,
        "language" to reads.language,
        "timezone" to offsetText(utcOffsetMin),
        "utc_offset_min" to utcOffsetMin,
        "metadata" to metadata(reads, nowMs),

        "device_id" to tier?.deviceId,
        "device_model" to hardware?.model,
        "device_manufacturer" to hardware?.manufacturer,
        "device_kind" to screen?.let { if (it.isTablet) "tablet" else "phone" },
        "cpu_type" to hardware?.cpu,
        "os_build" to hardware?.osBuild,
        "is_physical_device" to hardware?.isPhysical,
        "screen_width" to screen?.widthPx?.toString(),
        "screen_height" to screen?.heightPx?.toString(),
        "screen_density" to screen?.density?.takeIf { it > 0 }?.let { "%.3f".format(Locale.ROOT, it) },
        "connectivity_type" to tier?.connection?.wireName,
        "carrier_mcc" to tier?.carrier?.mcc,
        "carrier_mnc" to tier?.carrier?.mnc,
        "dark_mode" to tier?.display?.darkMode,
        "reduce_motion" to tier?.display?.reduceMotion,
        "web_user_agent" to tier?.webViewUserAgent,

        "package_name" to app?.packageName,
        "installer_package" to (app?.installInitiator ?: app?.installer),
        "install_time" to app?.firstInstallTime,
        "update_time" to app?.lastUpdateTime,
        "first_install_ts" to app?.firstInstallTime,
        "install_state" to if (state.recoveredFrom != null) "reinstall" else installKind(app?.firstInstallTime, app?.lastUpdateTime),

        "referrer_status" to reads.referrer.status,
        "referrer_attempts" to reads.referrer.attempts,
        "referrer_wait_ms" to reads.referrer.waitMs,
        "referrer_store" to reads.referrer.store?.wireName?.takeIf { reads.referrer.hasReferrer },
        "install_referrer" to store?.referrer?.ifEmpty { null },
        "referrer_click_ts" to store?.clickTime,
        "install_begin_ts" to store?.installBeginTime,
        "referrer_click_server_ts" to store?.clickServerTime,
        "install_begin_server_ts" to store?.installBeginServerTime,
        "install_version" to store?.installVersion,
        "google_play_instant" to store?.instant,
        "meta_referrer" to reads.metaReferrer?.referrer,
        "meta_referrer_ts" to reads.metaReferrer?.time,
        "meta_referrer_is_ct" to reads.metaReferrer?.isClickThrough,

        "ad_id" to reads.advertisingId?.id,
        "ad_tracking_limited" to reads.advertisingId?.limited,

        "install_attempt_id" to state.attemptId,
        "attempt" to state.attempt,
        "previous_error" to previousError(state.lastError),
        "recovered_from" to state.recoveredFrom,
        "created_at_client" to IsoTime.write(state.createdAtMs),
        "sent_at_client" to IsoTime.write(nowMs),
    )
    return body.filterValues { it != null }
}

/** To look into a problem later. The server compares only the certificate. */
private fun metadata(reads: InstallReads, nowMs: Long): Map<String, Any?> = linkedMapOf(
    "sdk_version" to SDK_VERSION,
    "platform" to "android",
    "is_mobile" to true,
    "api_version" to "v1",
    "logged_via" to "android_native_sdk_auto",
    "timestamp" to IsoTime.write(nowMs),
    "build_signature" to reads.certificate,
    "referrer_reads" to reads.referrer.all.entries.associate { (store, answer) ->
        store.wireName to mapOf("status" to answer.status.wireName, "attempts" to answer.attempts, "wait_ms" to answer.waitMs)
    }.ifEmpty { null },
).filterValues { it != null }

/** `3:00:00.000000`, as Dart writes a duration: the first AdTo SDK was in Dart. */
private fun offsetText(minutes: Int): String {
    val sign = if (minutes < 0) "-" else ""
    return "%s%d:%02d:00.000000".format(Locale.ROOT, sign, abs(minutes) / 60, abs(minutes) % 60)
}
