package app.adto

/**
 * What an [AdtoAdvertisingIdProvider] read.
 *
 * @param id Google's advertising id. An empty one, or the zeros that Google gives
 *   for one that the user deleted, is a [limited] one.
 * @param limited The user deleted the id or limited ad tracking.
 */
public class AdtoAdvertisingId @JvmOverloads constructor(id: String?, limited: Boolean = false) {
    /** The user deleted the id or limited ad tracking, or the id given was empty or all zeros. AdTo then gets this and no id. */
    @get:JvmName("isLimited")
    public val limited: Boolean = limited || id != null && (id.isBlank() || id.trim() == DELETED)

    /** Null when [limited]. */
    public val id: String? = if (this.limited) null else id?.trim()

    /** Leaves the id out. */
    override fun toString(): String = "AdtoAdvertisingId(limited=$limited)"

    private companion object {
        // `private` here too: a constant of a private companion is public in Java.
        private const val DELETED = "00000000-0000-0000-0000-000000000000"
    }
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
