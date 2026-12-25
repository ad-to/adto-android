package app.adto

import app.adto.internal.describe
import java.util.Date

/** What AdTo knows about a link. */
public class AdtoLinkResolution internal constructor(
    public val id: String,
    public val slug: String,
    /** Where the link leads without the app; null when it uses the app's fallback address. */
    public val target: String? = null,
    /** The full address of the link. */
    public val url: String,
    /** `permanent` or `temporary`. */
    public val type: String,
    public val createdAt: Date,
    /** Only for a permanent link. */
    public val clickCount: Long? = null,
    /** Null when it does not expire. */
    public val expiresAt: Date? = null,
    /** Only for a temporary link. */
    public val ttlSeconds: Long? = null,
    /** The link's own data. Whole numbers are `Long`, others `Double`. */
    public val metadata: Map<String, Any?>? = null,
    public val iosDeepLinkPath: String? = null,
    public val androidDeepLinkPath: String? = null,
) {
    /** The route to open in the app, such as `products/42`: the Android one, else the iOS one. */
    public val deepLinkPath: String? get() = androidDeepLinkPath ?: iosDeepLinkPath

    public val isPermanent: Boolean get() = type == "permanent"

    public val isTemporary: Boolean get() = type == "temporary"

    private fun fields() = listOf(
        "id" to id,
        "slug" to slug,
        "target" to target,
        "url" to url,
        "type" to type,
        "createdAt" to createdAt,
        "clickCount" to clickCount,
        "expiresAt" to expiresAt,
        "ttlSeconds" to ttlSeconds,
        "metadata" to metadata,
        "iosDeepLinkPath" to iosDeepLinkPath,
        "androidDeepLinkPath" to androidDeepLinkPath,
    )

    override fun equals(other: Any?): Boolean = other is AdtoLinkResolution && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoLinkResolution", fields())
}
