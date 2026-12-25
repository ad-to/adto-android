package app.adto

import app.adto.internal.clickParamsOf
import app.adto.internal.describe
import java.util.Date

/** A link that opened the app, or that the app passed to [Adto.handleUrl]. */
public class AdtoLinkClick internal constructor(
    /** The link as it arrived. */
    public val originalUrl: String,
    /** The last part of the link's address. */
    public val slug: String,
    /** The account the link belongs to. Empty for a link on your own domain while the account is not known. */
    public val username: String,
    /** When the app got the link, on the phone's clock. */
    public val receivedAt: Date,
    /** Set when the link could not be handled. */
    public val error: AdtoError? = null,
    /** What AdTo knows about the link. Null when collection is off, or no answer came in time. */
    public val linkResolution: AdtoLinkResolution? = null,
    /** The link was tapped inside the app and came through [Adto.handleUrl]. */
    public val inApp: Boolean = false,
) {
    public val isResolved: Boolean get() = linkResolution != null && error == null

    public val targetUrl: String? get() = linkResolution?.target

    public val linkType: String? get() = linkResolution?.type

    /** The `adto_*` parameters and the own parameters of [originalUrl]. Null when it has none. */
    public val clickParams: AdtoClickParams? by lazy { clickParamsOf(originalUrl) }

    private fun fields() = listOf(
        "originalUrl" to originalUrl,
        "slug" to slug,
        "username" to username,
        "receivedAt" to receivedAt,
        "error" to error,
        "linkResolution" to linkResolution,
        "inApp" to inApp,
    )

    override fun equals(other: Any?): Boolean = other is AdtoLinkClick && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoLinkClick", fields())
}
