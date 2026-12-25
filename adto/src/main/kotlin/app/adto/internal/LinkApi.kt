package app.adto.internal

import app.adto.AdtoError
import app.adto.AdtoLink
import app.adto.AdtoLinkRequest
import app.adto.AdtoLinkResolution

/** The app's own calls about links. The app asked for them itself, so they need no consent and no screen. */
internal class LinkApi(private val core: Core) {
    fun createLink(link: AdtoLinkRequest, reply: Reply<AdtoLink>) = core.answer(reply) {
        val failure = "Failed to create link"
        val body = linkBody(link) ?: throw AdtoError(AdtoError.Type.CONFIGURATION, "$failure: its data is too large or nested too deep")
        ask(ApiRequest("POST", "/api/v1/links", failure, accept = setOf(201), body = { body })).toLink()
    }

    fun createReferralLink(customerId: String, campaign: String?, reply: Reply<AdtoLink>) = core.answer(reply) {
        val body = mapOf("customer_id" to customerId, "campaign" to campaign).filterValues { it != null }
        // 200: the customer had this link already.
        ask(ApiRequest("POST", "/api/v1/referral-links", "Failed to create the referral link", accept = setOf(200, 201), body = { body })).toLink()
    }

    fun resolveLink(username: String, slug: String, reply: Reply<AdtoLinkResolution>) =
        core.answer(reply) { ask(resolveRequest(LinkName(username, slug))).toLinkResolution() }

    private suspend fun ask(request: ApiRequest): Map<String, Any?> = core.api.ask(request).fromAdto(request).body
}

/** Null when it is too large: a link never loses a part of its data for that. */
private fun linkBody(link: AdtoLinkRequest): Map<String, Any?>? {
    if (link.isTooLarge) return null
    return linkedMapOf(
        "slug" to link.slug,
        "target" to link.target,
        "metadata" to link.metadata,
        "app_id" to link.appId,
        "ios_deep_link_path" to link.iosDeepLinkPath,
        "android_deep_link_path" to link.androidDeepLinkPath,
        "ios_redirect_url" to link.iosRedirectUrl,
        "android_redirect_url" to link.androidRedirectUrl,
        "fallback_url" to link.fallbackUrl,
        "og_title" to link.ogTitle,
        "og_description" to link.ogDescription,
        "og_image_url" to link.ogImageUrl,
        "label" to link.label,
        "campaign" to link.campaign,
        "adgroup" to link.adgroup,
        "creative" to link.creative,
    ).filterValues { it != null }.takeIf { Json.write(it).toByteArray().size <= MAX_LINK_BYTES }
}

/** Anyone may ask where a link leads, so it carries nothing that says who does. */
internal fun resolveRequest(name: LinkName, timeoutMs: Long = 30_000) = ApiRequest(
    "GET",
    "/api/v1/resolve/${encodePathPart(name.username)}/${encodePathPart(name.slug)}",
    "Failed to resolve link",
    timeoutMs,
    signed = false,
)

/** An answer of something in between, such as the login page of a Wi-Fi network, is none. */
internal fun ApiAnswer.fromAdto(request: ApiRequest): ApiAnswer = if (isFromAdto) this else throw notFromAdto(request)
