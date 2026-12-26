package app.adto.internal

import app.adto.AdtoError
import app.adto.AdtoInstall
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Registers the install once. One try at a time reads the phone and sends the
 * registration, twice at most; the next one follows later, in this process or at
 * the next start. All tries of an install carry the same id, so that the server
 * counts one, also when an answer got lost.
 *
 * An opt-out ends the reads and the pauses of a try, but not the try: it still
 * has to save how it ended.
 */
internal class InstallRegistrar(private val core: Core) : InstallSlot {
    private val clock = core.parts.clock
    private val log = core.parts.log
    private val ping = DevicePing(core)

    /** What is saved about the registration. A late referrer is noted here too. */
    val saved = InstallStateStore(core.parts.storage, clock, log)

    /** The try that runs, until its end is saved. */
    private var trying: Job? = null

    /** When to try again, on the clock that never goes back. Null while a try runs or collection is off, and when this process will not. */
    private var retryAtMs: Long? = null
    private var retryTimer: Cancellable? = null
    private var retries = 0

    /** The last try had no connection, so one that works again can start the next. */
    private var hadNoConnection = false
    private var endedAtMs = 0L

    override var registeredThisProcess = false
        private set

    /** Whether what is saved is surely of this phone: a look could compare the two, or this process registered it. */
    private var isLookedAt = false

    /** Null until [isLookedAt]: the file can have come here from another phone. */
    override val installId: String? get() = if (isLookedAt) saved.current?.installId else null

    override val isSettled: Boolean get() = isLookedAt && saved.isSettled

    // --- when a try starts ---

    override fun collectionOn(cause: Cause) {
        ping.send()
        startTry()
    }

    override fun collectionOff() = stopRetries()

    override fun foreground() = retry(force = true)

    override fun retry(force: Boolean) {
        val at = retryAtMs ?: return
        val now = clock.monoMs()
        // A connection that is back says nothing about a server that refused.
        val mayBeBack = force && hadNoConnection && now - endedAtMs >= RETRY_SPACING_MS
        if (now >= at || mayBeBack) startTry()
    }

    private fun retryAfter(waitMs: Long) {
        retryAtMs = clock.monoMs() + waitMs
        retryTimer = core.scheduler.after(waitMs) { startTry() }
    }

    private fun stopRetries() {
        retryTimer?.cancel()
        retryTimer = null
        retryAtMs = null
    }

    // --- one try ---

    private sealed interface End {
        /** An opt-out came before the look at the file, so there is nothing to note. */
        object Unbegun : End

        /** There is nothing to register. */
        object Settled : End

        class Busy(val againInMs: Long) : End

        class Registered(val install: AdtoInstall, val installId: String, val referrer: ReferrerAnswer) : End

        /**
         * [fromElsewhere]: something in between answered, not AdTo. That connection works, so only the timer brings
         * the next try: when a server is down, not every phone may ask again at once.
         */
        class Failed(val failure: String, val retryAfterMs: Long? = null, val fromElsewhere: Boolean = false) : End
    }

    private fun startTry() {
        // One from before an opt-out may still run. It starts the next one itself.
        if (trying != null) return
        stopRetries()
        val generation = core.generation
        trying = core.jobs.launch {
            val end = try {
                attempt(generation)
            } catch (e: Throwable) {
                log.debug { "The install was not registered: ${(e as? AdtoError)?.forLog ?: e.javaClass.simpleName}" }
                End.Failed(installFailure(e), (e as? AdtoError)?.retryAfterMs, e is AdtoError && isFromElsewhere(e))
            }
            core.save { ended(end, generation) }
        }
    }

    private suspend fun attempt(generation: Int): End {
        val installedAt = core.untilOptOut(generation) { firstInstallTime() }
        val decision = core.line.run {
            if (!core.canSend(generation)) return@run null
            look(installedAt)
            saved.begin(installedAt)
        }
        val state = when (decision) {
            null -> return End.Unbegun
            InstallDecision.Settled -> return End.Settled
            is InstallDecision.Busy -> return End.Busy(decision.againInMs)
            is InstallDecision.Start -> decision.state
        }
        val reads = core.untilOptOut(generation) { readForInstall(core, generation) } ?: return End.Failed(INTERRUPTED)
        val answer = send(state, reads, generation) ?: return End.Failed(INTERRUPTED)
        // Without the id the app's events could never name the install. The same registration, sent again, gets it.
        return End.Registered(answer.body.toInstall(), answer.body.required("install_id"), reads.referrer)
    }

    /** Null when an opt-out came first. */
    private suspend fun send(state: InstallState, reads: InstallReads, generation: Int): ApiAnswer? {
        val request = ApiRequest(
            "POST",
            "/api/v1/app-installs",
            "Failed to register the install",
            timeoutMs = REQUEST_TIMEOUT_MS,
            body = { installBody(state, reads, clock.wallMs(), clock.utcOffsetMin()) },
        )
        // Only the server itself can say that it has the install.
        suspend fun post() = core.api.report(request, generation)?.fromAdto(request)
        try {
            return post()
        } catch (e: AdtoError) {
            if (isFromElsewhere(e)) throw e
            val asked = e.retryAfterMs
            if (installRetryDecision(e.statusCode) != RetryDecision.RETRY_NOW || asked != null && asked > LONGEST_PAUSE_MS) throw e
            core.untilOptOut(generation) { delay(asked ?: backoffDelayMs(attempt = 1)) }
        }
        return post()
    }

    /** All that follows a try, in one step. */
    private fun ended(end: End, generation: Int) {
        trying = null
        endedAtMs = clock.monoMs()
        hadNoConnection = false
        val goesOn = core.canSend(generation)
        when (end) {
            End.Unbegun -> Unit
            // An app that had another AdTo SDK may have the id in the install's own file only.
            End.Settled -> saved.current?.installId?.let(core.state::setInstallId)
            is End.Registered -> registered(end, goesOn, generation)
            is End.Busy -> if (goesOn) retryAfter(end.againInMs)
            is End.Failed -> failed(end, goesOn)
        }
        // The app said no and yes again while the try ran.
        if (!goesOn && core.collecting) startTry()
    }

    /** The server has the install, also when the user said no meanwhile: it must not be registered again after the next yes. */
    private fun registered(end: End.Registered, goesOn: Boolean, generation: Int) {
        registeredThisProcess = true
        isLookedAt = true
        val outcome = RegisteredInstall(end.install, end.referrer)
        // Its own file first: from that one the next start can fill the other. The app hears of it when both are saved.
        saved.update {
            it.copy(
                status = InstallStatus.TRACKED,
                trackedAtMs = clock.wallMs(),
                lastError = null,
                installId = end.installId,
                referrerClaimed = end.referrer.isFinal && !outcome.isReferrerUnseen,
                referrerStatus = end.referrer.status,
                referrerSent = end.referrer.hasReferrer && !outcome.isReferrerUnseen,
            )
        }
        core.state.setInstallId(end.installId)
        log.debug { "The install is registered" }
        core.deliver(end.install)
        if (goesOn) core.claims.afterRegistered(outcome, generation)
    }

    private fun failed(end: End.Failed, goesOn: Boolean) {
        val failure = if (goesOn) end.failure else INTERRUPTED
        saved.update { it.copy(status = InstallStatus.FAILED, lastAttemptAtMs = clock.wallMs(), lastError = failure) }
        hadNoConnection = isConnectionFailure(failure) && !end.fromElsewhere
        if (!goesOn || !mayPass(failure)) return
        val wait = maxOf(RETRY_WAITS_MS[retries.coerceAtMost(RETRY_WAITS_MS.lastIndex)], end.retryAfterMs ?: 0)
        retries++
        log.debug { "The install is not registered yet ($failure). The next try is in ${wait / 1000} s" }
        retryAfter(wait)
    }

    // --- what others ask ---

    override fun recover(lostInstallId: String) {
        // A late answer can be about an install that was replaced already. A try that runs may have looked at the file
        // before it changes here. The server says it again with every batch, so nothing is missed.
        if (!core.collecting || trying != null || lostInstallId != core.installId) return
        if (!saved.beginRecovery(lostInstallId)) return
        log.debug { "The server does not know this install any more. It is registered again" }
        core.state.setInstallId(null)
        // Its waits begin anew too: those before were for another registration.
        retries = 0
        startTry()
    }

    override suspend fun registeredBefore(): Boolean {
        val installedAt = firstInstallTime()
        return core.line.run {
            // A no changes nothing that is saved.
            if (!core.enabled) return@run false
            val state = look(installedAt) ?: return@run false
            if (!isLookedAt) return@run false
            if (registeredThisProcess || !saved.isSettled) return@run false
            // Its own file is written first, so where the two differ it has the newer id.
            state.installId?.let(core.state::setInstallId)
            true
        }
    }

    /** What is saved for this install. The id beside a file from another phone is that phone's too, so it goes: no event may name it. */
    private fun look(installedAt: Long?): InstallState? {
        val state = saved.load(installedAt)
        if (saved.isForeign) core.state.setInstallId(null)
        // Else the file says which install it is about, and the phone does not say whether that is this one.
        if (installedAt != null || state?.firstInstallTime == null) isLookedAt = true
        return state
    }

    override suspend fun awaitBeforeEvents(generation: Int) {
        while (true) {
            val running = core.line.run {
                if (!core.canSend(generation)) return@run null
                retry(force = false)
                trying
            } ?: return
            // After it there may be one more: the app said no and yes meanwhile.
            core.untilOptOut(generation) { running.join() }
        }
    }

    private suspend fun firstInstallTime(): Long? = withTimeoutOrNull(APP_INFO_WAIT_MS) { core.deviceValues.appInfo() }?.firstInstallTime

    private companion object {
        const val REQUEST_TIMEOUT_MS = 15_000L

        /** A longer pause that the server asks for ends the try. */
        const val LONGEST_PAUSE_MS = 10_000L

        /** After each try that failed; the last one repeats. */
        val RETRY_WAITS_MS = listOf(30_000L, 120_000L, 300_000L, 600_000L)

        /** Between two tries when the connection may be back. */
        const val RETRY_SPACING_MS = 30_000L
    }
}

/** The pause the server asked for. */
private val AdtoError.retryAfterMs: Long? get() = details?.get("retry_after_ms") as? Long
