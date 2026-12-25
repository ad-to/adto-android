package app.adto

import app.adto.internal.linkMetadata

/** A link to create, for [Adto.createLink]. */
public class AdtoLinkRequest private constructor(builder: Builder) {
    public val slug: String = builder.slug
    public val target: String? = builder.target
    public val metadata: Map<String, Any?>? = builder.metadata
    public val appId: String? = builder.appId
    public val iosDeepLinkPath: String? = builder.iosDeepLinkPath
    public val androidDeepLinkPath: String? = builder.androidDeepLinkPath
    public val iosRedirectUrl: String? = builder.iosRedirectUrl
    public val androidRedirectUrl: String? = builder.androidRedirectUrl
    public val fallbackUrl: String? = builder.fallbackUrl
    public val ogTitle: String? = builder.ogTitle
    public val ogDescription: String? = builder.ogDescription
    public val ogImageUrl: String? = builder.ogImageUrl
    public val label: String? = builder.label
    public val campaign: String? = builder.campaign
    public val adgroup: String? = builder.adgroup
    public val creative: String? = builder.creative

    /** Its [metadata] could not be copied whole. It is null then, and the link is not created. */
    internal val hasBadMetadata: Boolean = builder.hasBadMetadata

    override fun toString(): String = "AdtoLinkRequest(slug=$slug)"

    /** @param slug The last part of the link's address. */
    public class Builder(internal val slug: String) {
        internal var target: String? = null
            private set
        internal var metadata: Map<String, Any?>? = null
            private set
        internal var hasBadMetadata: Boolean = false
            private set
        internal var appId: String? = null
            private set
        internal var iosDeepLinkPath: String? = null
            private set
        internal var androidDeepLinkPath: String? = null
            private set
        internal var iosRedirectUrl: String? = null
            private set
        internal var androidRedirectUrl: String? = null
            private set
        internal var fallbackUrl: String? = null
            private set
        internal var ogTitle: String? = null
            private set
        internal var ogDescription: String? = null
            private set
        internal var ogImageUrl: String? = null
            private set
        internal var label: String? = null
            private set
        internal var campaign: String? = null
            private set
        internal var adgroup: String? = null
            private set
        internal var creative: String? = null
            private set

        /** Where a visitor without the app goes when nothing below says more. Default: the app's fallback address. */
        public fun target(value: String?): Builder = apply { target = value }

        /**
         * Your own data, given to the app with the install or the opened link. May hold what
         * [Adto.trackEvent] takes, and is copied like it. [Adto.createLink] fails when the whole link is larger
         * than 1 MB, when it has far more values than fit in that, when more than 32 maps and lists are inside each
         * other, or when one of them throws while it is read.
         */
        public fun metadata(value: Map<String, Any?>?): Builder = apply {
            metadata = value?.let(::linkMetadata)
            hasBadMetadata = value != null && metadata == null
        }

        /** The app the link belongs to. Default: this app, or the account's first one when AdTo does not know this app. */
        public fun appId(value: String?): Builder = apply { appId = value }

        /** The route to open in the iOS app, such as `products/42`. */
        public fun iosDeepLinkPath(value: String?): Builder = apply { iosDeepLinkPath = value }

        /** The route to open in the Android app, such as `products/42`. */
        public fun androidDeepLinkPath(value: String?): Builder = apply { androidDeepLinkPath = value }

        /** Where an iPhone or iPad without the app goes. */
        public fun iosRedirectUrl(value: String?): Builder = apply { iosRedirectUrl = value }

        /** Where an Android phone without the app goes. */
        public fun androidRedirectUrl(value: String?): Builder = apply { androidRedirectUrl = value }

        /** Where a computer goes. */
        public fun fallbackUrl(value: String?): Builder = apply { fallbackUrl = value }

        /** The title of the link's preview. */
        public fun ogTitle(value: String?): Builder = apply { ogTitle = value }

        /** The text of the link's preview. */
        public fun ogDescription(value: String?): Builder = apply { ogDescription = value }

        /** The image of the link's preview. */
        public fun ogImageUrl(value: String?): Builder = apply { ogImageUrl = value }

        public fun label(value: String?): Builder = apply { label = value }

        public fun campaign(value: String?): Builder = apply { campaign = value }

        public fun adgroup(value: String?): Builder = apply { adgroup = value }

        public fun creative(value: String?): Builder = apply { creative = value }

        public fun build(): AdtoLinkRequest = AdtoLinkRequest(this)
    }
}
