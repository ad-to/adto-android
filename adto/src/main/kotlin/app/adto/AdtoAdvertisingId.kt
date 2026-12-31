package app.adto

/**
 * What an [AdtoAdvertisingIdProvider] read.
 *
 * @param id Google's advertising id. Not kept when [limited].
 * @property limited The user deleted the id or limited ad tracking. AdTo then gets this and no id.
 */
public class AdtoAdvertisingId @JvmOverloads constructor(id: String?, public val limited: Boolean = false) {
    public val id: String? = if (limited) null else id

    /** Leaves the id out. */
    override fun toString(): String = "AdtoAdvertisingId(limited=$limited)"
}

/**
 * Reads the advertising id for the SDK, which never does that itself. The
 * library `app.adto:adto-android-adid` has one: `AdtoAdId.provider(context)`.
 */
public fun interface AdtoAdvertisingIdProvider {
    /**
     * Called on a thread of the SDK's own, for every try to register the install,
     * and only while collection is on. It may block, but the registration waits
     * 1.5 seconds for it and then goes without the id, as it does when this
     * throws. Null: there is nothing to say.
     */
    public fun read(): AdtoAdvertisingId?
}
