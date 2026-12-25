package app.adto

import app.adto.internal.describe
import java.util.Date

/** A link that [Adto.createLink] or [Adto.createReferralLink] gave. */
public class AdtoLink internal constructor(
    public val id: String,
    public val slug: String,
    /** Where the link leads without the app; null when it uses the app's fallback address. */
    public val target: String? = null,
    /** The full address, ready to share. */
    public val url: String,
    /** The app it belongs to; null for the account's first app. */
    public val appId: String? = null,
    public val clickCount: Long = 0,
    public val createdAt: Date,
    public val updatedAt: Date? = null,
    /** The link's own data. Whole numbers are `Long`, others `Double`. */
    public val metadata: Map<String, Any?>? = null,
    public val ogTitle: String? = null,
    public val ogDescription: String? = null,
    public val ogImageUrl: String? = null,
    public val iosDeepLinkPath: String? = null,
    public val androidDeepLinkPath: String? = null,
    public val iosRedirectUrl: String? = null,
    public val androidRedirectUrl: String? = null,
    public val fallbackUrl: String? = null,
    public val label: String? = null,
    public val campaign: String? = null,
    public val adgroup: String? = null,
    public val creative: String? = null,
    /** For a referral link: the customer it belongs to. */
    public val referrerCustomerId: String? = null,
    /** Null follows the app's setting, like the next ones. */
    public val iosTapToStore: Boolean? = null,
    public val mobileInterstitial: Boolean? = null,
    public val appendClickId: Boolean? = null,
    public val forwardQuery: Boolean? = null,
    /** Where the link was made: `dashboard`, `api`, `sdk` or `mcp`. */
    public val createdVia: String? = null,
    public val templateId: String? = null,
    public val utmSource: String? = null,
    public val utmMedium: String? = null,
    public val utmCampaign: String? = null,
    public val utmTerm: String? = null,
    public val utmContent: String? = null,
    /** Your own id for the link. */
    public val externalId: String? = null,
    public val expiresAt: Date? = null,
    /** Where the link leads once it has expired. */
    public val expiredUrl: String? = null,
    /** Paused since then. */
    public val disabledAt: Date? = null,
    public val disabledReason: String? = null,
    /** Filed away in the dashboard. The link still works. */
    public val archivedAt: Date? = null,
    public val deletedAt: Date? = null,
) {
    private fun fields() = listOf(
        "id" to id,
        "slug" to slug,
        "target" to target,
        "url" to url,
        "appId" to appId,
        "clickCount" to clickCount,
        "createdAt" to createdAt,
        "updatedAt" to updatedAt,
        "metadata" to metadata,
        "ogTitle" to ogTitle,
        "ogDescription" to ogDescription,
        "ogImageUrl" to ogImageUrl,
        "iosDeepLinkPath" to iosDeepLinkPath,
        "androidDeepLinkPath" to androidDeepLinkPath,
        "iosRedirectUrl" to iosRedirectUrl,
        "androidRedirectUrl" to androidRedirectUrl,
        "fallbackUrl" to fallbackUrl,
        "label" to label,
        "campaign" to campaign,
        "adgroup" to adgroup,
        "creative" to creative,
        "referrerCustomerId" to referrerCustomerId,
        "iosTapToStore" to iosTapToStore,
        "mobileInterstitial" to mobileInterstitial,
        "appendClickId" to appendClickId,
        "forwardQuery" to forwardQuery,
        "createdVia" to createdVia,
        "templateId" to templateId,
        "utmSource" to utmSource,
        "utmMedium" to utmMedium,
        "utmCampaign" to utmCampaign,
        "utmTerm" to utmTerm,
        "utmContent" to utmContent,
        "externalId" to externalId,
        "expiresAt" to expiresAt,
        "expiredUrl" to expiredUrl,
        "disabledAt" to disabledAt,
        "disabledReason" to disabledReason,
        "archivedAt" to archivedAt,
        "deletedAt" to deletedAt,
    )

    override fun equals(other: Any?): Boolean = other is AdtoLink && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoLink", fields())
}
