package app.adto.internal

/** The same as `version` in gradle.properties; a test fails when they differ. */
internal const val SDK_VERSION: String = "1.0.0-beta.1"

/** Sent as `x-adto-sdk` and as the `User-Agent`. */
internal const val SDK_IDENTITY: String = "adto-android/$SDK_VERSION"
