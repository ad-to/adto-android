package app.adto.device

import app.adto.core.ReferrerStatus as CoreStatus
import app.adto.core.ReferrerStores as CoreStores

// All times are milliseconds since 1970.

internal data class AppInfo(
    val packageName: String,
    val appName: String? = null,
    val versionName: String? = null,
    val versionCode: Long? = null,
    val firstInstallTime: Long? = null,
    val lastUpdateTime: Long? = null,
    /** The package of the store that owns the install now. */
    val installer: String? = null,
    /** The package that asked for the install. Below Android 11 the system knows only [installer]. */
    val installInitiator: String? = null,
)

internal data class Hardware(
    val model: String? = null,
    val manufacturer: String? = null,
    /** Such as `arm64-v8a`. */
    val cpu: String? = null,
    val osBuild: String? = null,
    /** False on an emulator. */
    val isPhysical: Boolean? = null,
)

/** The mobile network, as its two numbers. */
internal data class Carrier(val mcc: String, val mnc: String?)

internal data class MetaReferrer(
    val referrer: String,
    val time: Long? = null,
    /** The ad was tapped, not only seen. */
    val isClickThrough: Boolean? = null,
)

internal data class Screen(val widthPx: Int, val heightPx: Int, val density: Float) {
    /** Android's own line between the two. */
    val isTablet: Boolean get() = density > 0 && minOf(widthPx, heightPx) / density >= 600
}

/** Null: Android does not say. */
internal data class DisplaySettings(
    val darkMode: Boolean? = null,
    /** The user turned animations off. */
    val reduceMotion: Boolean? = null,
)

internal data class LaunchInfo(
    /** The app or page that opened the activity, as a URI. */
    val referrer: String?,
    /** Opened from the list of recent apps: its link is an old one. */
    val fromHistory: Boolean,
    val hasIntentData: Boolean,
)

/** [wireName] is what the server knows it as. */
internal enum class Store(val wireName: String) {
    GOOGLE_PLAY(CoreStores.GOOGLE_PLAY),
    HUAWEI(CoreStores.HUAWEI),
    SAMSUNG(CoreStores.SAMSUNG),
    XIAOMI(CoreStores.XIAOMI),
    VIVO(CoreStores.VIVO),
}

/** How a store's read ended. [wireName] is what the server knows it as. */
internal enum class ReferrerStatus(val wireName: String) {
    /** The store has a referrer. */
    OK(CoreStatus.OK),

    /** The store answered: this install has no campaign. */
    ORGANIC(CoreStatus.ORGANIC),

    /** The store app is too old. */
    FEATURE_NOT_SUPPORTED(CoreStatus.FEATURE_NOT_SUPPORTED),

    /** No connection to the store, after every attempt. */
    SERVICE_UNAVAILABLE(CoreStatus.SERVICE_UNAVAILABLE),

    /** The store refused the call, after every attempt. */
    DEVELOPER_ERROR(CoreStatus.DEVELOPER_ERROR),

    /** The store does not let this app read. */
    PERMISSION_ERROR(CoreStatus.PERMISSION_ERROR),

    /** Out of time. */
    TIMEOUT(CoreStatus.TIMEOUT),

    /** The phone lacks the store, or the app lacks the store's library. */
    NOT_AVAILABLE(CoreStatus.NOT_AVAILABLE),

    /** Anything else; [StoreReferrer.error] says what. */
    ERROR(CoreStatus.ERROR),
}

internal data class StoreReferrer(
    val status: ReferrerStatus,
    val referrer: String? = null,
    /** On the phone's clock, like [installBeginTime]. */
    val clickTime: Long? = null,
    val installBeginTime: Long? = null,
    /** On the store's clock, like [installBeginServerTime]. */
    val clickServerTime: Long? = null,
    val installBeginServerTime: Long? = null,
    /** The app version that the store first installed. */
    val installVersion: String? = null,
    /** Whether the user came from the instant version of the app. */
    val instant: Boolean? = null,
    /** Whether this store installed the app. */
    val isInstaller: Boolean = false,
    val attempts: Int = 0,
    val waitMs: Long = 0,
    val error: String? = null,
)

/** [wireName] is what the server knows it as. */
internal enum class ConnectionType(val wireName: String) {
    CELLULAR("cellular"),
    WIFI("wifi"),
    ETHERNET("ethernet"),
    VPN("vpn"),
    BLUETOOTH("bluetooth"),
    NONE("none"),
}

/**
 * The files in [Device.stateFolder]. Every AdTo SDK uses the same folder and
 * names, so an app that moves from one to another keeps its state. A changed
 * name loses the state of every app already out there: each of its users would
 * count as a new install.
 */
internal enum class StateFile(val fileName: String) {
    INSTALL(".adto_install.json"),
    SERVER_CONFIG(".adto_sdk_config.json"),
    SDK_STATE(".adto_sdk_state.json"),
    LOGOUT(".adto_logout.json"),
    EVENT_QUEUE(".adto_event_queue.jsonl"),
    ;

    companion object {
        const val FOLDER = "adto"
    }
}
