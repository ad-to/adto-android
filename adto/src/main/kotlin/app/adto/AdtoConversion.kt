package app.adto

import app.adto.internal.eventMetadata
import app.adto.internal.orNull

/** A purchase, renewal, refund or cancellation, for [Adto.trackConversion]. */
public class AdtoConversion private constructor(builder: Builder) {
    public val revenue: Double = builder.revenue
    public val currency: String? = builder.currency
    public val eventName: String? = builder.eventName
    public val productId: String? = builder.productId
    public val transactionId: String? = builder.transactionId
    public val originalTransactionId: String? = builder.originalTransactionId
    public val store: AdtoStore? = builder.store
    public val purchaseType: AdtoPurchaseType? = builder.purchaseType
    public val quantity: Int? = builder.quantity
    public val transactionType: AdtoTransactionType = builder.transactionType
    public val metadata: Map<String, Any?>? = builder.metadata

    override fun toString(): String =
        "AdtoConversion(revenue=$revenue, currency=$currency, eventName=$eventName, transactionType=$transactionType)"

    /** @param revenue The amount in [currency]. For a refund, the amount that was given back. */
    public class Builder(internal val revenue: Double) {
        internal var currency: String? = null
            private set
        internal var eventName: String? = null
            private set
        internal var productId: String? = null
            private set
        internal var transactionId: String? = null
            private set
        internal var originalTransactionId: String? = null
            private set
        internal var store: AdtoStore? = null
            private set
        internal var purchaseType: AdtoPurchaseType? = null
            private set
        internal var quantity: Int? = null
            private set
        internal var transactionType = AdtoTransactionType.PURCHASE
            private set
        internal var metadata: Map<String, Any?>? = null
            private set

        /** An ISO 4217 code, such as `EUR`. */
        public fun currency(value: String?): Builder = apply { currency = value }

        /** Default: `purchase`, or the transaction type. */
        public fun eventName(value: String?): Builder = apply { eventName = value }

        public fun productId(value: String?): Builder = apply { productId = value }

        /** The store's id. With it, a purchase that is reported twice counts once. */
        public fun transactionId(value: String?): Builder = apply { transactionId = value }

        /** On Google Play: the whole purchase token. It stays the same when a subscription renews. */
        public fun originalTransactionId(value: String?): Builder = apply { originalTransactionId = value }

        public fun store(value: AdtoStore?): Builder = apply { store = value }

        public fun purchaseType(value: AdtoPurchaseType?): Builder = apply { purchaseType = value }

        public fun quantity(value: Int?): Builder = apply { quantity = value }

        /** Default: [AdtoTransactionType.PURCHASE]. */
        public fun transactionType(value: AdtoTransactionType): Builder = apply {
            transactionType = orNull(value) ?: AdtoTransactionType.PURCHASE
        }

        /** May hold what [Adto.trackEvent] takes, and is copied like it. */
        public fun metadata(value: Map<String, Any?>?): Builder = apply { metadata = eventMetadata(value) }

        public fun build(): AdtoConversion = AdtoConversion(this)
    }
}

/** The store a purchase was made in. */
public enum class AdtoStore(internal val wireName: String) {
    APP_STORE("app_store"),

    /** Google Play. */
    PLAY("play"),
}

public enum class AdtoPurchaseType(internal val wireName: String) {
    ONE_TIME("one_time"),
    SUBSCRIPTION("subscription"),
}

public enum class AdtoTransactionType(internal val wireName: String) {
    PURCHASE("purchase"),

    /** Its revenue is subtracted. */
    REFUND("refund"),

    /** A subscription that will not renew. Counts no revenue. */
    CANCEL("cancel"),
}
