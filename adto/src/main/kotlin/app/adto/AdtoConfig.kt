package app.adto

import app.adto.internal.orNull

/** The settings the SDK starts with. */
public class AdtoConfig private constructor(builder: Builder) {
    /** Without the spaces and line ends that copying can add. */
    public val apiKey: String = orNull(builder.apiKey)?.trim().orEmpty()
    public val enabled: Boolean = builder.enabled
    public val baseUrl: String? = builder.baseUrl
    public val linkRootDomain: String? = builder.linkRootDomain
    public val linkDomains: List<String> = builder.linkDomains
    public val collect: Set<AdtoCollection>? = builder.collect
    public val advertisingIdProvider: AdtoAdvertisingIdProvider? = builder.advertisingIdProvider
    public val persistDeviceId: Boolean = builder.persistDeviceId
    public val installReferrerTimeoutMs: Long = builder.installReferrerTimeoutMs
    public val fbAppId: String? = builder.fbAppId
    public val environment: AdtoEnvironment? = builder.environment
    public val debugLogging: Boolean = builder.debugLogging

    /** Names the settings, and only the start of the key. */
    override fun toString(): String {
        val key = if (apiKey.length > SHOWN_OF_KEY) "${apiKey.take(SHOWN_OF_KEY)}..." else "***"
        return "AdtoConfig(apiKey=$key, enabled=$enabled, baseUrl=$baseUrl, linkRootDomain=$linkRootDomain, " +
            "linkDomains=$linkDomains, collect=$collect, advertisingIdProvider=${advertisingIdProvider != null}, " +
            "persistDeviceId=$persistDeviceId, " +
            "installReferrerTimeoutMs=$installReferrerTimeoutMs, fbAppId=$fbAppId, environment=$environment, " +
            "debugLogging=$debugLogging)"
    }

    /** @param apiKey An SDK key (`adto_pub_…`). Never ship the account key (`adto_…`): it can delete links. */
    public class Builder(internal val apiKey: String) {
        internal var enabled = true
            private set
        internal var baseUrl: String? = null
            private set
        internal var linkRootDomain: String? = null
            private set
        internal var linkDomains = emptyList<String>()
            private set
        internal var collect: Set<AdtoCollection>? = null
            private set
        internal var advertisingIdProvider: AdtoAdvertisingIdProvider? = null
            private set
        internal var persistDeviceId = true
            private set
        internal var installReferrerTimeoutMs = 5000L
            private set
        internal var fbAppId: String? = null
            private set
        internal var environment: AdtoEnvironment? = null
            private set
        internal var debugLogging = false
            private set

        /**
         * Whether collection is on until the app calls [Adto.setEnabled]; the
         * choice saved there wins from then on. With false, events and link
         * reports wait for that choice. Default: true.
         */
        public fun enabled(value: Boolean): Builder = apply { enabled = value }

        /** The address of the API, when it is not AdTo's own. With `http://` the SDK starts only for a server on your own computer. */
        public fun baseUrl(value: String?): Builder = apply { baseUrl = value }

        /**
         * The domain that links are under (`https://<username>.<domain>/<slug>`).
         * Default: `adto.app`, or the host of [baseUrl] when that is set.
         */
        public fun linkRootDomain(value: String?): Builder = apply { linkRootDomain = value }

        /**
         * Your own link domains, such as `go.example.com`. List them if you have
         * any: the SDK also learns the active one from the server, but until it
         * knows your account's settings, links on a domain that is not listed
         * can be dropped.
         */
        public fun linkDomains(value: List<String>): Builder = apply {
            val given: List<String?>? = orNull(value)
            linkDomains = given.orEmpty().filterNotNull()
        }

        /**
         * Exactly what this build collects, whatever the dashboard says. Null,
         * the default: the device tier, the store referrers unless the
         * dashboard turns them off, and the advertising id if there is an
         * [advertisingIdProvider].
         */
        public fun collect(value: Set<AdtoCollection>?): Builder = apply { collect = value?.toSet() }

        /**
         * Reads the advertising id, which goes with the registration of the
         * install and nowhere else. Give `AdtoAdId.provider(context)` of the
         * library `app.adto:adto-android-adid`. Null, the default: no id. A
         * [collect] without [AdtoCollection.AD_ID] turns it off too.
         */
        public fun advertisingIdProvider(value: AdtoAdvertisingIdProvider?): Builder = apply { advertisingIdProvider = value }

        /** No effect on Android, where the device id survives a reinstall by itself. Default: true. */
        public fun persistDeviceId(value: Boolean): Builder = apply { persistDeviceId = value }

        /**
         * How long the first registration waits for the stores' install
         * referrers. One that comes later is still sent. Default: 5000.
         */
        public fun installReferrerTimeoutMs(value: Long): Builder = apply { installReferrerTimeoutMs = value }

        /** Your Facebook App ID, for Meta's install referrer. Default: the one saved in the dashboard. */
        public fun fbAppId(value: String?): Builder = apply { fbAppId = value }

        /** Which environment the key should belong to. Only a check: [Adto.diagnostics] warns when it does not. */
        public fun environment(value: AdtoEnvironment?): Builder = apply { environment = value }

        /** Prints what the SDK does to the log. Default: false. */
        public fun debugLogging(value: Boolean): Builder = apply { debugLogging = value }

        public fun build(): AdtoConfig = AdtoConfig(this)
    }

    private companion object {
        // `private` here too: a constant of a private companion is public in Java.
        private const val SHOWN_OF_KEY = 8
    }
}
