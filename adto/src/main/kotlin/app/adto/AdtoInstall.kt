package app.adto

import app.adto.internal.describe
import java.util.Date

/** AdTo's answer about this install: which link led to it, and where to take the user. */
public class AdtoInstall internal constructor(
    /** Whether a link gets the credit for the install. */
    public val matched: Boolean,
    /** `organic` or `non-organic`. */
    public val type: String,
    /** How the link was found: `referrer`, `clipboard` or `fingerprint`. Null for an organic install. */
    public val matchSource: String? = null,
    /** Whose referrer it was: `google_play`, `huawei`, `samsung`, `xiaomi`, `vivo` or `meta`. */
    public val referrerSource: String? = null,
    /** `guaranteed`, `high`, `medium` or `low`. Only the first two give credit. */
    public val matchConfidence: String? = null,
    /** The fraud rules this install hit, such as `emulator`. Empty when clean. */
    public val fraudFlags: List<String> = emptyList(),
    public val username: String? = null,
    /** The link that gets the credit. */
    public val slug: String? = null,
    /** AdTo's id of the install. */
    public val installId: String? = null,
    public val clickedAt: Date? = null,
    public val link: AdtoInstallLink? = null,
    /** The link's own data. Whole numbers are `Long`, others `Double`. */
    public val customParameters: Map<String, Any?>? = null,
    /** What the address of the tapped link carried. */
    public val clickParams: AdtoClickParams? = null,
    /** The route to open, from the tapped link's `adto_deeplink`. */
    public val deepLink: String? = null,
    /** Where to take the user. Can be there without credit, when [matched] is false. */
    public val routing: AdtoDeferredRoute? = null,
    /** The server had registered this install before. */
    public val replayed: Boolean = false,
    /** The app was on this phone before. */
    public val isReinstall: Boolean = false,
    /** What the SDK saw: `install`, `reinstall` or `update`. */
    public val installState: String? = null,
    /** What AdTo's reports count it as: `install`, `reinstall` or `update`. */
    public val countedAs: String? = null,
    /** For a referrer that came after the registration: `upgraded`, `unchanged` or `rejected`. */
    public val claim: String? = null,
    public val claimReason: String? = null,
    /** The last link that opened the installed app. */
    public val lastOpen: AdtoAppOpen? = null,
    /** Apple Ads' record of the install. Only for an install on iOS. */
    public val appleSearchAds: AdtoAppleSearchAds? = null,
    /** The ad network that has the install. Null when no network was asked. */
    public val network: AdtoAdNetwork? = null,
) {
    private fun fields() = listOf(
        "matched" to matched,
        "type" to type,
        "matchSource" to matchSource,
        "referrerSource" to referrerSource,
        "matchConfidence" to matchConfidence,
        "fraudFlags" to fraudFlags,
        "username" to username,
        "slug" to slug,
        "installId" to installId,
        "clickedAt" to clickedAt,
        "link" to link,
        "customParameters" to customParameters,
        "clickParams" to clickParams,
        "deepLink" to deepLink,
        "routing" to routing,
        "replayed" to replayed,
        "isReinstall" to isReinstall,
        "installState" to installState,
        "countedAs" to countedAs,
        "claim" to claim,
        "claimReason" to claimReason,
        "lastOpen" to lastOpen,
        "appleSearchAds" to appleSearchAds,
        "network" to network,
    )

    override fun equals(other: Any?): Boolean = other is AdtoInstall && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoInstall", fields())
}

/** The link that led to an install. */
public class AdtoInstallLink internal constructor(
    public val slug: String,
    public val target: String? = null,
    public val url: String,
    public val createdAt: Date,
    public val metadata: Map<String, Any?>? = null,
    /** The customer who invited this user. Use it for a screen; pay rewards from your server. */
    public val referrerCustomerId: String? = null,
) {
    private fun fields() = listOf(
        "slug" to slug,
        "target" to target,
        "url" to url,
        "createdAt" to createdAt,
        "metadata" to metadata,
        "referrerCustomerId" to referrerCustomerId,
    )

    override fun equals(other: Any?): Boolean = other is AdtoInstallLink && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoInstallLink", fields())
}

/** Where to take a new user. */
public class AdtoDeferredRoute internal constructor(
    // No default: with one for every value, Java would see a public empty constructor.
    public val username: String?,
    public val slug: String? = null,
    /** The route to open, such as `voucher?code=X`. */
    public val deepLink: String? = null,
    public val clickParams: AdtoClickParams? = null,
    /** `guaranteed`, `high` or `medium`. */
    public val confidence: String? = null,
    public val clickedAt: Date? = null,
) {
    private fun fields() = listOf(
        "username" to username,
        "slug" to slug,
        "deepLink" to deepLink,
        "clickParams" to clickParams,
        "confidence" to confidence,
        "clickedAt" to clickedAt,
    )

    override fun equals(other: Any?): Boolean = other is AdtoDeferredRoute && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoDeferredRoute", fields())
}

/** A link that opened the installed app. */
public class AdtoAppOpen internal constructor(
    public val username: String,
    public val slug: String,
    public val clickId: String? = null,
    public val openedAt: Date,
) {
    private fun fields() = listOf(
        "username" to username,
        "slug" to slug,
        "clickId" to clickId,
        "openedAt" to openedAt,
    )

    override fun equals(other: Any?): Boolean = other is AdtoAppOpen && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoAppOpen", fields())
}

/** Which ad network has an install. */
public class AdtoAdNetwork internal constructor(
    /** `pending` until every network has answered, then `resolved`. */
    public val status: String,
    /** The ad. Null when a link has the install, or nobody does. */
    public val touch: AdtoAdNetworkTouch? = null,
) {
    private fun fields() = listOf(
        "status" to status,
        "touch" to touch,
    )

    override fun equals(other: Any?): Boolean = other is AdtoAdNetwork && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoAdNetwork", fields())
}

/** The ad that a network says led to an install. The ids are the network's own. */
public class AdtoAdNetworkTouch internal constructor(
    /** `apple_ads` or `meta`. */
    public val network: String,
    /** `click` or `view`. */
    public val kind: String,
    public val touchedAt: Date? = null,
    public val campaignId: String? = null,
    public val campaignName: String? = null,
    public val adGroupId: String? = null,
    public val adGroupName: String? = null,
    public val adId: String? = null,
    public val adName: String? = null,
    /** The app the ad ran in, such as `instagram`. */
    public val publisher: String? = null,
    /** The place in it, such as `instagram_reels`. */
    public val placement: String? = null,
    public val claimId: String? = null,
) {
    private fun fields() = listOf(
        "network" to network,
        "kind" to kind,
        "touchedAt" to touchedAt,
        "campaignId" to campaignId,
        "campaignName" to campaignName,
        "adGroupId" to adGroupId,
        "adGroupName" to adGroupName,
        "adId" to adId,
        "adName" to adName,
        "publisher" to publisher,
        "placement" to placement,
        "claimId" to claimId,
    )

    override fun equals(other: Any?): Boolean = other is AdtoAdNetworkTouch && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoAdNetworkTouch", fields())
}

/** Apple Ads' record of an install. */
public class AdtoAppleSearchAds internal constructor(
    /** `pending`, `resolved`, `no_attribution`, `invalid` or `expired`. */
    public val status: String,
    /** Whether Apple found an ad. Null while it has not answered. */
    public val attribution: Boolean? = null,
    public val resolvedAt: Date? = null,
    public val orgId: Long? = null,
    public val campaignId: Long? = null,
    public val adGroupId: Long? = null,
    public val keywordId: Long? = null,
    public val adId: Long? = null,
    /** `Download`, `Redownload` or `PreOrder`. */
    public val conversionType: String? = null,
    /** `Click` or `Impression`. */
    public val claimType: String? = null,
    /** As Apple writes it. */
    public val clickDate: String? = null,
    /** As Apple writes it. */
    public val impressionDate: String? = null,
    public val countryOrRegion: String? = null,
    public val supplyPlacement: String? = null,
) {
    private fun fields() = listOf(
        "status" to status,
        "attribution" to attribution,
        "resolvedAt" to resolvedAt,
        "orgId" to orgId,
        "campaignId" to campaignId,
        "adGroupId" to adGroupId,
        "keywordId" to keywordId,
        "adId" to adId,
        "conversionType" to conversionType,
        "claimType" to claimType,
        "clickDate" to clickDate,
        "impressionDate" to impressionDate,
        "countryOrRegion" to countryOrRegion,
        "supplyPlacement" to supplyPlacement,
    )

    override fun equals(other: Any?): Boolean = other is AdtoAppleSearchAds && fields() == other.fields()

    override fun hashCode(): Int = fields().hashCode()

    override fun toString(): String = describe("AdtoAppleSearchAds", fields())
}
