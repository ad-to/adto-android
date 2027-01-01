package app.adto.internal

import app.adto.AdtoAdNetwork
import app.adto.AdtoAdNetworkTouch
import app.adto.AdtoAppOpen
import app.adto.AdtoAppleSearchAds
import app.adto.AdtoClickParams
import app.adto.AdtoDeferredRoute
import app.adto.AdtoError
import app.adto.AdtoInstall
import app.adto.AdtoInstallLink
import app.adto.AdtoLink
import app.adto.AdtoLinkResolution
import java.util.Date

// The server's JSON as the public types. A field that is missing or of another
// type is null. Only a link without its address, or the like, is an error; a
// part of an install that is not whole is left out, so that it does not cost
// the app the verdict.

private fun Map<String, Any?>.requiredDate(key: String): Date =
    date(key) ?: throw AdtoError(AdtoError.Type.UNKNOWN, "The answer from AdTo has no \"$key\"")

internal fun Map<String, Any?>.toLinkResolution() = AdtoLinkResolution(
    id = required("id"),
    slug = required("slug"),
    target = string("target"),
    url = required("url"),
    type = required("type"),
    createdAt = requiredDate("created_at"),
    clickCount = long("click_count"),
    expiresAt = date("expires_at"),
    ttlSeconds = long("ttl_seconds"),
    metadata = obj("metadata"),
    iosDeepLinkPath = string("ios_deep_link_path"),
    androidDeepLinkPath = string("android_deep_link_path"),
)

internal fun Map<String, Any?>.toLink() = AdtoLink(
    id = string("id").orEmpty(),
    slug = required("slug"),
    target = string("target"),
    url = required("url"),
    appId = string("app_id"),
    clickCount = long("click_count") ?: 0,
    createdAt = requiredDate("created_at"),
    updatedAt = date("updated_at"),
    metadata = obj("metadata"),
    ogTitle = string("og_title"),
    ogDescription = string("og_description"),
    ogImageUrl = string("og_image_url"),
    iosDeepLinkPath = string("ios_deep_link_path"),
    androidDeepLinkPath = string("android_deep_link_path"),
    iosRedirectUrl = string("ios_redirect_url"),
    androidRedirectUrl = string("android_redirect_url"),
    fallbackUrl = string("fallback_url"),
    label = string("label"),
    campaign = string("campaign"),
    adgroup = string("adgroup"),
    creative = string("creative"),
    referrerCustomerId = string("referrer_customer_id"),
    iosTapToStore = bool("ios_tap_to_store"),
    mobileInterstitial = bool("mobile_interstitial"),
    appendClickId = bool("append_click_id"),
    forwardQuery = bool("forward_query"),
    createdVia = string("created_via"),
    templateId = string("template_id"),
    utmSource = string("utm_source"),
    utmMedium = string("utm_medium"),
    utmCampaign = string("utm_campaign"),
    utmTerm = string("utm_term"),
    utmContent = string("utm_content"),
    externalId = string("external_id"),
    expiresAt = date("expires_at"),
    expiredUrl = string("expired_url"),
    disabledAt = date("disabled_at"),
    disabledReason = string("disabled_reason"),
    archivedAt = date("archived_at"),
    deletedAt = date("deleted_at"),
)

/**
 * The id in the server's answer to a registration or a claim. The server always names the install, so an
 * answer that does not is from something in between, such as a gateway, also when it names a request.
 */
internal fun Map<String, Any?>.requiredInstallId(): String =
    required("install_id").ifBlank { throw AdtoError(AdtoError.Type.UNKNOWN, "The answer from AdTo names no install") }

internal fun Map<String, Any?>.toInstall(): AdtoInstall {
    val matched = bool("matched") == true
    return AdtoInstall(
        matched = matched,
        type = string("type") ?: if (matched) "non-organic" else "organic",
        matchSource = string("match_source"),
        referrerSource = string("referrer_source"),
        matchConfidence = string("match_confidence"),
        fraudFlags = strings("fraud_flags"),
        username = string("username"),
        slug = string("slug"),
        installId = string("install_id"),
        clickedAt = date("clicked_at"),
        link = obj("link")?.toInstallLink(),
        customParameters = obj("custom_params"),
        clickParams = obj("click_params")?.toClickParams(),
        deepLink = string("deep_link"),
        routing = obj("routing")?.toRoute(),
        replayed = bool("replayed") == true,
        isReinstall = bool("is_reinstall") == true,
        installState = string("install_state"),
        countedAs = string("counted_as"),
        claim = string("claim"),
        claimReason = string("claim_reason"),
        lastOpen = obj("last_open")?.toAppOpen(),
        appleSearchAds = obj("apple_search_ads")?.toAppleSearchAds(),
        network = obj("network")?.toAdNetwork(),
    )
}

private fun Map<String, Any?>.toInstallLink(): AdtoInstallLink? {
    return AdtoInstallLink(
        slug = string("slug") ?: return null,
        target = string("target"),
        url = string("url") ?: return null,
        createdAt = date("created_at") ?: return null,
        metadata = obj("metadata"),
        referrerCustomerId = string("referrer_customer_id"),
    )
}

internal fun Map<String, Any?>.toClickParams() = AdtoClickParams(
    deepLink = string("deep_link"),
    label = string("label"),
    campaign = string("campaign"),
    adgroup = string("adgroup"),
    creative = string("creative"),
    tracker = string("tracker"),
    query = obj("query")?.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }?.toMap()?.ifEmpty { null },
)

private fun Map<String, Any?>.toRoute() = AdtoDeferredRoute(
    username = string("username"),
    slug = string("slug"),
    deepLink = string("deep_link"),
    clickParams = obj("click_params")?.toClickParams(),
    confidence = string("confidence"),
    clickedAt = date("clicked_at"),
)

private fun Map<String, Any?>.toAppOpen(): AdtoAppOpen? {
    return AdtoAppOpen(
        username = string("username") ?: return null,
        slug = string("slug") ?: return null,
        clickId = string("click_id"),
        openedAt = date("opened_at") ?: return null,
    )
}

private fun Map<String, Any?>.toAdNetwork() = AdtoAdNetwork(
    status = string("status") ?: "pending",
    touch = obj("touch")?.let {
        AdtoAdNetworkTouch(
            network = it.string("network").orEmpty(),
            kind = it.string("kind").orEmpty(),
            touchedAt = it.date("touched_at"),
            campaignId = it.string("campaign_id"),
            campaignName = it.string("campaign_name"),
            adGroupId = it.string("ad_group_id"),
            adGroupName = it.string("ad_group_name"),
            adId = it.string("ad_id"),
            adName = it.string("ad_name"),
            publisher = it.string("publisher"),
            placement = it.string("placement"),
            claimId = it.string("claim_id"),
        )
    },
)

private fun Map<String, Any?>.toAppleSearchAds() = AdtoAppleSearchAds(
    status = string("status") ?: "pending",
    attribution = bool("attribution"),
    resolvedAt = date("resolved_at"),
    orgId = long("org_id"),
    campaignId = long("campaign_id"),
    adGroupId = long("ad_group_id"),
    keywordId = long("keyword_id"),
    adId = long("ad_id"),
    conversionType = string("conversion_type"),
    claimType = string("claim_type"),
    clickDate = string("click_date"),
    impressionDate = string("impression_date"),
    countryOrRegion = string("country_or_region"),
    supplyPlacement = string("supply_placement"),
)
