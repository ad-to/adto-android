package app.adto.internal

import app.adto.AdtoCollection
import app.adto.AdtoError
import app.adto.AdtoInstall
import app.adto.core.AdtoDevice
import app.adto.device.ReferrerStatus
import app.adto.device.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the stores know about the install. It goes with the registration when it
 * is there in time. What comes later is claimed after it, once. While the answer
 * is not final, later starts of the app ask the stores again.
 */
internal class LateClaims(private val core: Core) : ClaimsSlot {
    private val clock = core.parts.clock
    private val log = core.parts.log

    /** What is saved about the registration, with what the server knows of the referrer. */
    private val saved get() = (core.install as? InstallRegistrar)?.saved

    /**
     * The install that a claim is for: only one that its own file names. An id that only
     * the state has may be of an earlier install on this phone.
     */
    private val installId get() = core.install.installId

    private var lastRead: Deferred<ReferrerAnswer?>? = null

    /** The last read that a registration left without. */
    private var late: Deferred<ReferrerAnswer?>? = null

    /** The install whose claim is on its way. An install that was lost meanwhile and the new one can wait for the same read. */
    private var claiming: String? = null

    // --- the slot ---

    override suspend fun referrers(timeoutMs: Long): ReferrerAnswer {
        val startedAt = clock.monoMs()
        val read = core.line.run { read(timeoutMs, it.generation) }
        // This ends here in any case, also when the read is stuck and does not even hear that nobody waits any more.
        withTimeoutOrNull(storesWaitMs(timeoutMs)) { read.await() }?.let { return it }
        core.line.run { late = read }
        return ReferrerAnswer(ReferrerStatus.TIMEOUT.wireName, waitMs = clock.monoMs() - startedAt)
    }

    override fun afterRegistered(outcome: RegisteredInstall, generation: Int) {
        if (outcome.isReferrerUnseen && outcome.referrer.isFinal) {
            // Nothing better can come. One that is not final waits for the next start, which asks the stores again.
            core.jobs.launch { claim(outcome.referrer, generation) }
        } else {
            late?.let { claimWhenRead(it, generation) }
        }
    }

    override fun lateClaimAtStart(generation: Int) {
        val state = saved?.current ?: return
        // Without it no claim can leave.
        if (installId == null) return
        if (state.status != InstallStatus.TRACKED || state.referrerClaimed || state.referrerLaunches >= MOST_LATER_READS) return
        // Before the read: one that takes the app down must not do it at every start.
        saved?.update { it.copy(referrerLaunches = it.referrerLaunches + 1) }
        claimWhenRead(read(core.config.installReferrerTimeoutMs, generation), generation)
    }

    /**
     * The reads end with the other waits. One that is stuck does not, and the next
     * yes has to ask again. What was read before is not claimed after it.
     */
    override fun collectionOff() {
        lastRead = null
        late = null
    }

    // --- the stores ---

    /** The stores stop at their own limit, and say then which of them have not answered. The rest is for a slow phone to hand that over. */
    private fun storesWaitMs(timeoutMs: Long) =
        timeoutMs.coerceIn(AdtoDevice.MIN_REFERRER_TIMEOUT_MS, AdtoDevice.MAX_REFERRER_TIMEOUT_MS) + HAND_OVER_MS

    /**
     * Asks the stores, on the line. Only an opt-out ends the read, and its answer is
     * null then. One that still runs is used again: when it is stuck it holds
     * threads, and each new try would add more.
     */
    private fun read(timeoutMs: Long, generation: Int): Deferred<ReferrerAnswer?> {
        lastRead?.let { if (it.isActive) return it }
        val allStores = core.config.collect?.let { AdtoCollection.OEM_REFERRERS in it } ?: core.settings.current?.oemStoreReferrers ?: true
        val stores = if (allStores) Store.entries else listOf(Store.GOOGLE_PLAY)
        val startedAt = clock.monoMs()
        return core.jobs.async {
            core.untilOptOut(generation) {
                try {
                    val all = core.parts.device.storeReferrers(stores, timeoutMs)
                    pickReferrer(all, clock.monoMs() - startedAt)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    ReferrerAnswer(ReferrerStatus.ERROR.wireName, waitMs = clock.monoMs() - startedAt)
                }
            }
        }.also { lastRead = it }
    }

    // --- the claim ---

    private fun claimWhenRead(read: Deferred<ReferrerAnswer?>, generation: Int) {
        core.jobs.launch { read.await()?.let { claim(it, generation) } }
    }

    /** Whether [answer] tells the server something new. One that is not final does so only with the first referrer. */
    private fun isNews(answer: ReferrerAnswer): Boolean {
        val state = saved?.current ?: return false
        return !state.referrerClaimed && (answer.isFinal || answer.hasReferrer && !state.referrerSent)
    }

    private suspend fun claim(answer: ReferrerAnswer, generation: Int) {
        val id = core.line.run {
            installId?.takeIf { id -> id != claiming && isNews(answer) }?.also { id -> claiming = id }
        } ?: return
        try {
            send(id, answer, generation)
        } finally {
            core.save { if (claiming == id) claiming = null }
        }
    }

    private suspend fun send(id: String, answer: ReferrerAnswer, generation: Int) {
        val request = ApiRequest(
            "POST",
            "/api/v1/app-installs/${encodePathPart(id)}/claim",
            "Failed to claim the install referrer",
            timeoutMs = REQUEST_TIMEOUT_MS,
            body = {
                // The server may have lost this install a moment ago. The next registration asks the stores itself.
                if (installId != id) throw AdtoError(AdtoError.Type.UNKNOWN, "The install is registered again")
                claimBody(answer, saved?.current?.attempt)
            },
        )
        val verdict = try {
            val reply = core.api.report(request, generation)?.fromAdto(request) ?: return
            // Without the id nobody knows whether the server has the claim, so it stays open.
            reply.body.requiredInstallId()
            reply.body.toInstall()
        } catch (e: AdtoError) {
            if (e.statusCode != 404 || isFromElsewhere(e)) {
                log.debug { "The install referrer was not claimed: ${e.forLog}" }
                return
            }
            // The server does not know the install, so there is nothing left to claim.
            null
        }
        // Also after a no: the server has it.
        core.save { claimed(id, answer, verdict) }
    }

    private fun claimed(id: String, answer: ReferrerAnswer, verdict: AdtoInstall?) {
        // It says nothing about an install that took the place of this one.
        if (installId != id) return
        val isOver = answer.isFinal || verdict == null
        saved?.update {
            if (isOver) it.copy(referrerClaimed = true, referrerStatus = answer.status) else it.copy(referrerSent = true)
        }
        if (verdict?.claim == "upgraded") core.deliver(verdict)
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 15_000L
        const val HAND_OVER_MS = 750L

        /** Starts of the app that ask again. */
        const val MOST_LATER_READS = 5
    }
}

/** The referrer in the same fields as in the registration. */
private fun claimBody(answer: ReferrerAnswer, attempt: Int?): Map<String, Any?> = linkedMapOf(
    "claim_source" to "late_referrer",
    "install_referrer" to answer.answer?.referrer?.ifEmpty { null },
    "referrer_store" to answer.store?.wireName?.takeIf { answer.hasReferrer },
    "referrer_status" to answer.status,
    "referrer_attempts" to answer.attempts,
    "referrer_wait_ms" to answer.waitMs,
    "referrer_click_ts" to answer.answer?.clickTime,
    "install_begin_ts" to answer.answer?.installBeginTime,
    // The store's own clock, so they are not corrected.
    "referrer_click_server_ts" to answer.answer?.clickServerTime,
    "install_begin_server_ts" to answer.answer?.installBeginServerTime,
    "install_version" to answer.answer?.installVersion,
    "google_play_instant" to answer.answer?.instant,
    "attempt" to attempt,
).filterValues { it != null }
