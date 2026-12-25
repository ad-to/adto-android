package app.adto.device

// The shared reads (app.adto.core) answer with loose maps. Here they get types:
// a key that is missing or holds something else counts as absent.

internal fun Map<*, *>.toLaunchInfo() = LaunchInfo(
    referrer = text("referrer"),
    fromHistory = flag("fromHistory") ?: false,
    hasIntentData = flag("hasIntentData") ?: false,
)

/** The answers by store. A store the SDK does not know is left out; an answer that is no map is an error. */
internal fun Map<*, *>.toStoreReferrers(): Map<Store, StoreReferrer> = Store.entries
    .filter { containsKey(it.wireName) }
    .associateWith { (this[it.wireName] as? Map<*, *>).orEmpty().toStoreReferrer() }

private fun Map<*, *>.toStoreReferrer() = StoreReferrer(
    status = ReferrerStatus.entries.find { it.wireName == text("status") } ?: ReferrerStatus.ERROR,
    referrer = text("referrer"),
    clickTime = time("clickTs"),
    installBeginTime = time("installBeginTs"),
    clickServerTime = time("clickServerTs"),
    installBeginServerTime = time("installBeginServerTs"),
    installVersion = text("installVersion"),
    instant = flag("instant"),
    isInstaller = flag("installer") ?: false,
    attempts = number("attempts")?.toInt() ?: 0,
    waitMs = number("waitMs") ?: 0,
    error = text("error"),
)

internal fun Map<*, *>.text(key: String): String? = (this[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }

internal fun Map<*, *>.number(key: String): Long? = (this[key] as? Number)?.toLong()

/** Zero means "not recorded". */
internal fun Map<*, *>.time(key: String): Long? = number(key)?.takeIf { it > 0 }

internal fun Map<*, *>.flag(key: String): Boolean? = this[key] as? Boolean
