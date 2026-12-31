package app.adto

/** What the SDK may collect. See [AdtoConfig.Builder.collect]. */
public enum class AdtoCollection {
    /**
     * The device id (`ANDROID_ID`), model, manufacturer, processor, system
     * build, screen, connection type and carrier, and whether dark mode and
     * reduced motion are on.
     */
    DEVICE_TIER,

    /** The install referrers of the Huawei, Samsung, Xiaomi and vivo stores. Google Play's is always read. */
    OEM_REFERRERS,

    /**
     * Google's advertising id, or that the user limited it. Only with an
     * [AdtoConfig.Builder.advertisingIdProvider]. Google forbids connecting it to
     * a lasting id of the device such as `ANDROID_ID`, which is in [DEVICE_TIER].
     */
    AD_ID,
}
