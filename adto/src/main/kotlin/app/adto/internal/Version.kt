package app.adto.internal

/** The same as `version` in gradle.properties; a test fails when they differ. */
internal const val SDK_VERSION: String = "1.0.0-beta.1"

/** Sent as the `User-Agent`, and as `x-adto-sdk` unless an SDK on top of this one names itself there. */
internal const val SDK_IDENTITY: String = "adto-android/$SDK_VERSION"
