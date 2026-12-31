package app.adto.adid

import android.content.Context
import app.adto.AdtoAdvertisingId
import app.adto.AdtoAdvertisingIdProvider
import com.google.android.gms.ads.identifier.AdvertisingIdClient

/** Google's advertising id for `AdtoConfig.Builder.advertisingIdProvider`. */
public object AdtoAdId {
    /**
     * Reads the id from Google Play services each time the SDK asks. When the
     * user deleted the id or limited ad tracking, it answers with that and no
     * id, and without Google Play services with nothing.
     */
    @JvmStatic
    public fun provider(context: Context): AdtoAdvertisingIdProvider {
        // Null while the application object is still being created, and when an app in Java gives null.
        val given = orNull(context)
        val app = given?.applicationContext ?: given
        return AdtoAdvertisingIdProvider { app?.let { read { AdvertisingIdClient.getAdvertisingIdInfo(it) } } }
    }

    /** What [ask] got from Google. */
    internal fun read(ask: () -> AdvertisingIdClient.Info?): AdtoAdvertisingId? {
        val info = try {
            ask()
        } catch (_: Throwable) {
            // No Google Play services, or they are too old or did not answer. Google's code throws on the main thread too.
            null
        } ?: return null
        // It knows the zeros of a deleted id by itself.
        return AdtoAdvertisingId(info.id, limited = info.isLimitAdTrackingEnabled || info.id == null)
    }

    /** Java can give null all the same. The core has this function too. */
    private fun <T : Any> orNull(value: T): T? = value
}
