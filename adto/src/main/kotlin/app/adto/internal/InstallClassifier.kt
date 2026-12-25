package app.adto.internal

/** An update this soon after the install still belongs to it: a fix on the same day, or a store that signs the app again. */
private const val UPDATE_AFTER_MS = 24 * 3_600_000L

/**
 * What a registration is about. The app's users of today register too, with the
 * first version that has the SDK, and the server must not look for a click that
 * led to them: that is an `update`. Android cannot see a reinstall; the server
 * can. Null when the phone does not say.
 */
internal fun installKind(firstInstallTime: Long?, lastUpdateTime: Long?): String? {
    if (firstInstallTime == null || lastUpdateTime == null) return null
    return if (lastUpdateTime - firstInstallTime > UPDATE_AFTER_MS) "update" else "install"
}
