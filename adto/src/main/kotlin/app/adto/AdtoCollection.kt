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
}
