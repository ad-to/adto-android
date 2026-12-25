package app.adto.device

import android.app.Activity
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
 * Every suspending read may be called on the main thread and never blocks it.
 * Some wait for another app, so put a timeout around one that must not hold
 * the caller up: it stops waiting at once, even when the read itself is stuck.
 */
internal interface Device {
    val clipboard: Clipboard

    /** `ANDROID_ID`: the same after a reinstall, different for each signing key and user. */
    suspend fun deviceId(): String?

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
    suspend fun stateFolder(): File?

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
