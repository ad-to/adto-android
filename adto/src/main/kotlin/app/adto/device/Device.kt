package app.adto.device

import android.app.Activity
import app.adto.AdtoAdvertisingId
import app.adto.AdtoAdvertisingIdProvider
import app.adto.core.AdtoDevice
import java.io.File

/**
 * What the SDK reads from the phone, with types. [AndroidDevice] is the real
 * phone; tests use a fake.
 *
 * No read throws, except that a cancelled one ends like any cancelled
 * coroutine. A value that is absent, unreadable or of the wrong type is null
 * (or false, or an empty map): no install report may fail over one of them.
 *
 * The plain functions answer at once. [stateFolder] looks at the disk, so call
 * it on the SDK's line.
 *
 * Every suspending read may be called on the main thread and never blocks it.
 * Some wait for another app, so put a timeout around one that must not hold
 * the caller up: it stops waiting at once, even when the read itself is stuck.
 */
internal interface Device {
    val clipboard: Clipboard

    /**
     * Whether this is the app's main process. The SDK runs in no other: two of
     * them would write the same files. True when Android does not say.
     */
    fun isMainProcess(): Boolean

    /**
     * Whether the app has a screen that the user sees now, or is about to. False
     * when Android does not say, and when only another app uses this one.
     */
    fun isOnScreen(): Boolean

    /** Whether the app is built for its users: no debugger can be attached. True when Android does not say. */
    fun isReleaseBuild(): Boolean

    /** The user's first language as `en_US` or `zh_Hans_CN`, in the codes of today (`he`, not `iw`). */
    fun language(): String?

    /** Such as `15`. */
    fun osVersion(): String?

    /** `ANDROID_ID`: the same after a reinstall, different for each signing key and user. */
    suspend fun deviceId(): String?

    /** What the app's own [provider] answers. Null too when it throws. */
    suspend fun advertisingId(provider: AdtoAdvertisingIdProvider): AdtoAdvertisingId?

    suspend fun appInfo(): AppInfo

    /**
     * One answer for each of [stores], after [timeoutMs] at the latest (held
     * between half a second and a minute). A store that has not answered by
     * then says [ReferrerStatus.TIMEOUT].
     *
     * A timeout around this call throws the answer away. To use what arrives
     * later, start the read on its own and wait for it with a timeout.
     */
    suspend fun storeReferrers(
        stores: Collection<Store> = Store.entries,
        timeoutMs: Long = AdtoDevice.DEFAULT_REFERRER_TIMEOUT_MS,
    ): Map<Store, StoreReferrer>

    /** Null when Android does not say. No connection is [ConnectionType.NONE]. */
    suspend fun connectionType(): ConnectionType?

    /**
     * The folder of the SDK's own files ([StateFile]), created when it is
     * missing. No backup holds it, so a restored phone never brings along
     * another install's state.
     *
     * Null when there is none. Never use another folder then: a saved opt-out
     * would not be found there, and "nothing saved" would turn collection on.
     */
    fun stateFolder(): File?

    suspend fun hardware(): Hardware

    /** Null without a SIM card. */
    suspend fun carrier(): Carrier?

    /** What this phone's browser view calls itself. */
    suspend fun webViewUserAgent(): String?

    /** What Facebook, Instagram or Facebook Lite knows about this install, for the app's own Facebook app id. */
    suspend fun metaReferrer(fbAppId: String): MetaReferrer?

    /** SHA-256 of the certificate the app is signed with: upper-case hex without colons. */
    suspend fun signingCertificate(): String?

    /**
     * For each domain that the app's manifest claims, whether Android opens its
     * links in the app: `verified`, `selected` (by the user) or `none`. Null
     * below Android 12.
     */
    suspend fun domainVerification(): Map<String, String>?

    /** The app's window, or the whole screen while there is none. */
    suspend fun screen(): Screen?

    suspend fun displaySettings(): DisplaySettings

    /**
     * Call on the main thread when an activity started. [language], [screen]
     * and [displaySettings] ask the last one, because an app can change them
     * for its own screens. It is not kept alive.
     */
    fun activityStarted(activity: Activity)

    /** How [activity] was opened. Reads only the activity, so call it on the main thread. */
    fun launchInfo(activity: Activity): LaunchInfo?
}

/** The clipboard. Android 12 and later tell the user about every [readUrl], and about nothing else here. */
internal interface Clipboard {
    /** Whether it holds text that is not marked as sensitive. Never looks at the text, so it may not be a link. */
    suspend fun hasText(): Boolean

    /** The clipboard's text when all of it is one link. */
    suspend fun readUrl(): String?

    /** Changes with every copy: compare two to know that the clipboard is still the one that was read. */
    suspend fun changeMarker(): Long?

    /** Whether it was cleared. */
    suspend fun clear(): Boolean
}
