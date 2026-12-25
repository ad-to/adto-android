package app.adto.internal

import app.adto.AdtoError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

/**
 * The app's choice about collection: what a yes, a no, a start and a return to
 * the app do with it, and what may be sent. Each is one step on the line, so
 * nothing comes between its parts.
 */
internal class Consent(private val core: Core) {
    private val state = core.state
    private val log = core.parts.log

    /** Goes up at every opt-out. Work that began under an older one may not send. */
    var generation = 0
        private set

    private val permits = mutableSetOf<SendPermit>()

    /** What an opt-out cancels: waits and reads, but not the jobs around them, which still have to save how they ended. */
    private var waits = newWaits()

    /**
     * What the last opt-out could not do. Events from before it may still be on
     * the disk, so no yes counts until an opt-out has gone through: another one
     * of the app, or this one at the first screen or the next return.
     */
    private var unfinished: String? = null

    /**
     * The app said yes while the saved choice was unknown. What is read after
     * that counts no more. The choice stays unknown when the events from before
     * could not be deleted; then the first screen or the next return does this
     * yes again.
     */
    private var answered = false

    // --- sending ---

    fun canSend(generation: Int): Boolean = state.enabled && generation == this.generation

    fun permit(generation: Int): SendPermit? {
        if (!canSend(generation)) return null
        permits.removeAll { !it.isOpen }
        return SendPermit().also { permits += it }
    }

    private fun newWaits() = CoroutineScope(core.jobs.coroutineContext + SupervisorJob(core.jobs.coroutineContext.job))

    /** [block] beside the line, until an opt-out. */
    fun <T> startUntilOptOut(block: suspend () -> T): Deferred<T> = waits.async { block() }

    // --- the choice ---

    /** Before anything else on the line. */
    fun begin() {
        when {
            state.corrupt ->
                log.warn("Warning: the saved AdTo collection choice is corrupt. Collection is off until setEnabled is called.")
            state.unreadable ->
                log.warn("Warning: the saved AdTo collection choice could not be read. Collection is off until it can be read or setEnabled is called.")
            state.denied -> {
                discardLeftovers()
                unfinished?.let(core::startError)
            }
        }
    }

    /** A saved no was read. The process that took it may have ended before it was done, and older versions kept more. */
    private fun discardLeftovers() {
        val cleared = attempt { core.events.clear() }
        val forgotten = attempt { state.clearPersonal() }
        if (!cleared || !forgotten) unfinished = "Could not clear activity saved before the opt-out"
    }

    fun deny(reply: Reply<Unit>) {
        optOut()
        reply.end(unfinished)
    }

    /** One part that fails does not keep the others from their work, and leaves the opt-out [unfinished]. */
    private fun optOut() {
        core.reportNoLinkUntilNow()
        generation++
        permits.forEach { it.revoke() }
        permits.clear()
        core.stopCollecting()
        waits.cancel()
        waits = newWaits()
        // Before anything is cleared: a process that ends in between has to know at its next start.
        val saved = attempt { state.deny() }
        attempt { core.install.collectionOff() }
        attempt { core.claims.collectionOff() }
        attempt { core.links.collectionOff() }
        attempt { core.telemetry.collectionOff() }
        val cleared = attempt { core.events.clear() }
        unfinished = when {
            !saved -> "Could not save the collection opt-out"
            !cleared -> "Opt-out saved but could not clear queued events"
            else -> null
        }
        // They may still have waited for the settings.
        attempt { core.letWaitingLinksThrough() }
    }

    fun allow(reply: Reply<Unit>) {
        unfinished?.let { return reply.end(it) }
        val wasOn = state.enabled
        if (!optIn()) return reply.end("Could not clear queued events")
        if (!wasOn) core.onYes()
        reply.end(null)
    }

    /** False when events from before are still on the disk. Then the choice stays unknown, and none of them is sent. */
    private fun optIn(): Boolean {
        if (state.unreadable) {
            // It may have been a no, so nothing from before this answer is sent. Deleted first: a process
            // that ends in between must not find a yes and the old events.
            answered = true
            if (!attempt { core.events.clear() }) return false
        }
        if (state.denied) core.reportNoLinkUntilNow()
        state.allow()
        return true
    }

    /**
     * The app is on the screen. A choice that could not be read may be readable
     * now, or a yes that failed may go through: why collection may start then,
     * or null. It starts nothing. An opt-out that is [unfinished] is done again,
     * all of it: the next process may not know of it, or events from before it
     * are still on the disk.
     */
    fun readAgain(): Cause? {
        if (unfinished != null) optOut()
        if (!state.unreadable) return null
        if (answered) return if (optIn()) Cause.YES else null
        if (!state.read()) return null
        // It may have been a no while they came.
        core.reportNoLinkUntilNow()
        if (state.denied) discardLeftovers()
        return if (state.enabled) Cause.REREAD else null
    }

    private fun Reply<Unit>.end(failure: String?) =
        if (failure == null) success(Unit) else failure(AdtoError(AdtoError.Type.CONFIGURATION, failure))

    private inline fun attempt(step: () -> Unit): Boolean = try {
        step()
        true
    } catch (e: Throwable) {
        log.debug { "A part of the opt-out failed: ${e.javaClass.simpleName}" }
        false
    }
}

/** Null when an opt-out ended it. A caller that is cancelled itself ends as always. */
internal suspend fun <T> Deferred<T>.awaitUntilOptOut(): T? = try {
    await()
} catch (_: CancellationException) {
    currentCoroutineContext().ensureActive()
    null
}
