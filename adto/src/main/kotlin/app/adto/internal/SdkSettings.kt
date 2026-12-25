package app.adto.internal

import app.adto.AdtoConfig
import app.adto.AdtoEnvironment
import app.adto.device.StateFile
import java.security.MessageDigest

/** The app's settings in the dashboard, as the server gives them. What the app sets itself counts more. */
internal data class SdkSettings(
    val appId: String = "",
    /** For Meta's install referrer. */
    val fbAppId: String? = null,
    /** Whether to ask the stores of Huawei, Samsung, Xiaomi and vivo for a referrer. */
    val oemStoreReferrers: Boolean = true,
    /** Null: as the platform has it. */
    val readClipboardOnInstall: Boolean? = null,
    val iosTapToStore: Boolean = false,
    val iosAppScheme: String? = null,
    val androidAppScheme: String? = null,
    val iosBundleId: String? = null,
    val androidPackage: String? = null,
    /** Where the account's links live: its own domain first. */
    val linkHosts: List<String> = emptyList(),
    /** The account the key belongs to. */
    val username: String? = null,
    val environment: AdtoEnvironment = AdtoEnvironment.LIVE,
    val cacheSeconds: Long = 3600,
) {
    /** In the server's own form, for the file. */
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "app_id" to appId,
        "fb_app_id" to fbAppId,
        "oem_store_referrers" to oemStoreReferrers,
        "read_clipboard_on_install" to readClipboardOnInstall,
        "ios_tap_to_store" to iosTapToStore,
        "ios_app_scheme" to iosAppScheme,
        "android_app_scheme" to androidAppScheme,
        "ios_bundle_id" to iosBundleId,
        "android_package" to androidPackage,
        "link_hosts" to linkHosts,
        "username" to username,
        "environment" to if (environment == AdtoEnvironment.TEST) "test" else "live",
        "cache_seconds" to cacheSeconds,
    )
}

internal fun Map<String, Any?>.toSdkSettings(): SdkSettings {
    val default = SdkSettings()
    return SdkSettings(
        appId = string("app_id") ?: default.appId,
        fbAppId = string("fb_app_id"),
        oemStoreReferrers = bool("oem_store_referrers") ?: default.oemStoreReferrers,
        readClipboardOnInstall = bool("read_clipboard_on_install"),
        iosTapToStore = bool("ios_tap_to_store") ?: default.iosTapToStore,
        iosAppScheme = string("ios_app_scheme"),
        androidAppScheme = string("android_app_scheme"),
        iosBundleId = string("ios_bundle_id"),
        androidPackage = string("android_package"),
        linkHosts = strings("link_hosts"),
        username = string("username"),
        environment = if (string("environment") == "test") AdtoEnvironment.TEST else AdtoEnvironment.LIVE,
        cacheSeconds = long("cache_seconds") ?: default.cacheSeconds,
    )
}

/** Whose settings a file has: they belong to one key and one server. Tells nothing about the key. */
internal fun settingsOwner(config: AdtoConfig): String =
    MessageDigest.getInstance("SHA-256").digest("${config.apiKey}\n${config.apiUrl}".toByteArray()).toHex().take(16)

/** The last settings from the server, on disk. Those of another [owner] count as none. On the line only. */
internal class SdkSettingsStore(
    private val storage: Storage,
    private val clock: Clock,
    private val log: Logger,
    private val owner: String,
) {
    private class Saved(val settings: SdkSettings, val fetchedAtMs: Long)

    private var saved: Saved? = null
    private var loaded = false

    /** Also when they are old. A file that cannot be read counts as none: the server has them. */
    val settings: SdkSettings? get() = load()?.settings

    /** A time in the future is from a clock that was wrong: it says nothing. */
    val isFresh: Boolean
        get() {
            val saved = load() ?: return false
            val ageMs = clock.wallMs() - saved.fetchedAtMs
            return ageMs >= 0 && ageMs / 1000 < saved.settings.cacheSeconds
        }

    private fun load(): Saved? {
        if (loaded) return saved
        loaded = true
        val file = (storage.read(StateFile.SERVER_CONFIG) as? ReadResult.Found)?.bytes ?: return null
        val json = Json.readObject(file.toString(Charsets.UTF_8).trimStart('\uFEFF')) ?: return null
        if (json.string("owner") != owner) return null
        val settings = json.obj("config")?.toSdkSettings() ?: return null
        saved = Saved(settings, json.time("fetched_at") ?: Long.MIN_VALUE / 2)
        return saved
    }

    fun save(settings: SdkSettings) {
        loaded = true
        saved = Saved(settings, clock.wallMs())
        val json = linkedMapOf("fetched_at" to IsoTime.write(clock.wallMs()), "owner" to owner, "config" to settings.toJson())
        try {
            storage.write(StateFile.SERVER_CONFIG, Json.write(json).toByteArray())
        } catch (e: Exception) {
            log.debug { "The app settings could not be saved: $e" }
        }
    }
}
