package app.adto.internal

import app.adto.device.ReferrerStatus
import app.adto.device.Store
import app.adto.device.StoreReferrer

/** What Play says about an install that came from no link. */
private const val ORGANIC_PLAY = "utm_source=google-play&utm_medium=organic"

/** The tap that a referrer names, as the server reads it. */
private val clickTag = Regex("adto_click=[A-Za-z0-9_-]")

private val StoreReferrer.namesClick: Boolean get() = referrer?.let(clickTag::containsMatchIn) == true

private val StoreReferrer.hasCampaign: Boolean get() = referrer?.trim().let { !it.isNullOrEmpty() && it != ORGANIC_PLAY }

private val StoreReferrer.isFinal: Boolean get() = ReferrerAnswer(status.wireName).isFinal

/** A tap first, then the install that began last, then Google Play and the others in the order of [Store]. */
private val bestFirst = compareBy<Map.Entry<Store, StoreReferrer>>(
    { !it.value.namesClick },
    { -(it.value.installBeginTime ?: 0) },
    { it.key },
)

/**
 * The one answer that the server gets, of [all] that the stores gave. The store
 * that installed the app knows best. While it has not answered for good, only a
 * tap that another store names settles the question. Else that store's referrer
 * goes under the installer's status, and the stores are asked again later.
 */
internal fun pickReferrer(all: Map<Store, StoreReferrer>, waitMs: Long): ReferrerAnswer {
    val owing = all.entries.firstOrNull { it.value.isInstaller && !it.value.isFinal }
    val best = all.entries.filter { it.value.hasCampaign }.minWithOrNull(bestFirst)
    val (store, answer) = best ?: owing ?: all.entries.firstOrNull { it.key == Store.GOOGLE_PLAY } ?: all.entries.firstOrNull()
        ?: return ReferrerAnswer(ReferrerStatus.NOT_AVAILABLE.wireName, waitMs = waitMs)
    val status = when {
        best != null -> if (owing == null || answer.namesClick) ReferrerStatus.OK else owing.value.status
        // It answered, and there is nothing in it.
        answer.status == ReferrerStatus.OK -> ReferrerStatus.ORGANIC
        else -> answer.status
    }
    return ReferrerAnswer(
        status.wireName,
        store,
        answer.copy(referrer = answer.referrer?.trim().takeIf { best != null }),
        attempts = all.values.sumOf { it.attempts },
        waitMs = waitMs,
        all = all,
    )
}
