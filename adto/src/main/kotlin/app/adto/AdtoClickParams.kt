package app.adto

import app.adto.internal.describe

/** What the address of a tapped link carried. */
public class AdtoClickParams internal constructor(
    /** The route to open in the app, from `adto_deeplink`. */
    // No default: with one for every value, Java would see a public empty constructor.
    public val deepLink: String?,
    public val label: String? = null,
    public val campaign: String? = null,
    public val adgroup: String? = null,
    public val creative: String? = null,
    public val tracker: String? = null,
    /**
     * The address's other parameters: for `?product=camera`, `product` is `camera`. At most 20, of at
     * most 256 characters each. Links should not carry personal data.
     */
    public val query: Map<String, String>? = null,
) {
    private fun fields() = listOf(
        "deepLink" to deepLink,
        "label" to label,
        "campaign" to campaign,
        "adgroup" to adgroup,
        "creative" to creative,
        "tracker" to tracker,
        "query" to query,
    )

    override fun equals(other: Any?): Boolean = other is AdtoClickParams && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoClickParams", fields())
}
