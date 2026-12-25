package app.adto.internal

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.adto.AdtoConversion
import app.adto.AdtoDiagnostics
import app.adto.AdtoInstall
import app.adto.AdtoLink
import app.adto.AdtoLinkClick
import app.adto.AdtoLinkRequest
import app.adto.AdtoLinkResolution
import app.adto.AdtoUser
import app.adto.device.Store
import app.adto.device.StoreReferrer

// The parts of the SDK that Core calls without knowing their code. Each slot
// starts with one that does nothing (NoInstall, …) and is filled in Wiring.
//
// A plain function is called on the line, so it must not wait. A `suspend`
// function is called from a job, so it holds no state of its own. A Reply has
// to be answered on every path, or the app's call never ends.

/** Why collection is on now. */
internal enum class Cause {
    /** The first screen of the process. */
    SCREEN,

    /** The app turned it on. */
    YES,

    /** The saved choice could not be read before, and is a yes. */
    REREAD,
}

/** The registration of the install. */
internal interface InstallSlot {
    /** The server's id of this install, when its own file has one. Null until that file was compared with this phone. */
    val installId: String?

    val registeredThisProcess: Boolean

    /** Whether nobody will register this install any more: the server has it, or the tries are over. False while [installId] is not known yet. */
    val isSettled: Boolean

    /** Starts a try to register the install, and the daily ping. */
    fun collectionOn(cause: Cause)

    /** Can come more than once, and without a [collectionOn] before it: an opt-out that failed is done again at each return. */
    fun collectionOff()

    /** The app came back to the screen. */
    fun foreground()

    /**
     * Registers again when the last try failed and a retry is due. [force]: the
     * connection may be back (an event batch went through), so do not wait for
     * the retry's time. Does nothing while a try runs.
     */
    fun retry(force: Boolean)

    /** The server no longer knows [lostInstallId]. */
    fun recover(lostInstallId: String)

    /** Whether an earlier process registered this install. */
    suspend fun registeredBefore(): Boolean

    /** Returns once the install try that an event batch waits for has ended. The batch waits 45 seconds at most. */
    suspend fun awaitBeforeEvents(generation: Int)
}

/** What a read of the stores gave: the store that counts, and every answer. */
internal class ReferrerAnswer(
    /** What the server knows the outcome as. */
    val status: String,
    val store: Store? = null,
    /** Of [store]. It may have no referrer in it. */
    val answer: StoreReferrer? = null,
    val attempts: Int = 0,
    val waitMs: Long = 0,
    val all: Map<Store, StoreReferrer> = emptyMap(),
)

/** An install the server just accepted. */
internal class RegisteredInstall(val install: AdtoInstall, val referrer: ReferrerAnswer) {
    /** For a try it had before, the server answers what it said then, and does not look at the referrer of this one. */
    val isReferrerUnseen get() = install.replayed && referrer.hasReferrer
}

/** The install referrer, and what is claimed after the registration. */
internal interface ClaimsSlot {
    /**
     * The answer less than a second after [timeoutMs] at the latest, which counts as
     * half a second to a minute. A read that is still running then goes on for a late claim.
     */
    suspend fun referrers(timeoutMs: Long): ReferrerAnswer

    fun afterRegistered(outcome: RegisteredInstall, generation: Int)

    /** At the first screen of a process that did not register the install itself. */
    fun lateClaimAtStart(generation: Int)

    fun collectionOff()
}

internal enum class LinkSource {
    /** The link of the first activity: the answer of `getInitialLink`. */
    LAUNCH,

    /** Any other link that Android opened the app with. */
    SYSTEM,
}

/** Links: those that open the app, and the app's own calls about them. */
internal interface LinkSlot {
    /** A link from Android. [receivedAtMs] is on the phone's clock, [launchReferrer] the app or page it came from. */
    fun arrive(url: String, source: LinkSource, receivedAtMs: Long, launchReferrer: String?)

    /** The first activity had no link: `getInitialLink` can answer. */
    fun noLaunchLink()

    /**
     * From now on links are handled as they come. Called also when collection is
     * off. It can come before the launch link, and before or after [collectionOn].
     */
    fun linksReady()

    fun collectionOn(cause: Cause)

    fun collectionOff()

    /** Only when [listener] is still in the list does it get the click that was held for it. */
    fun listenerAdded(listener: Listeners.Listener<AdtoLinkClick>)

    fun initialLink(reply: Reply<AdtoLinkClick?>)

    fun handleUrl(url: String, reply: Reply<AdtoLinkClick?>)

    fun createLink(request: AdtoLinkRequest, reply: Reply<AdtoLink>)

    fun createReferralLink(customerId: String, campaign: String?, reply: Reply<AdtoLink>)

    fun resolveLink(username: String, slug: String, reply: Reply<AdtoLinkResolution>)
}

/**
 * Takes the links out of Android's own objects. Called at once and in place, on
 * the thread that has them; it only posts what it found.
 */
internal interface LinkEntrySlot {
    /** Every activity of the app, on the main thread. */
    fun activityCreated(activity: Activity, savedInstanceState: Bundle?)

    fun newIntent(intent: Intent)
}

/** How an event batch ended. */
internal enum class BatchOutcome {
    /** The server has it: remove it from the queue. */
    SENT,

    /** The server will never take it: remove it from the queue. */
    REFUSED,

    /** Send it again later. */
    KEEP,
}

/** Customers and events. */
internal interface TelemetrySlot {
    fun collectionOff()

    fun identify(user: AdtoUser)

    fun trackEvent(name: String, data: Map<String, Any?>?)

    fun trackConversion(conversion: AdtoConversion)

    fun trackScreenView(name: String, params: Map<String, Any?>?)

    fun logout(reply: Reply<Unit>)

    fun flush(reply: Reply<Unit>)

    /** Sends the oldest events of the queue, as they are stored. */
    suspend fun sendBatch(batch: List<Map<String, Any?>>, generation: Int): BatchOutcome
}

/** What the app asks about its install and its set-up. */
internal interface ReportsSlot {
    /** Null when the server knows no install, or collection is off. */
    fun attribution(reply: Reply<AdtoInstall?>)

    fun diagnostics(startErrors: List<String>, reply: Reply<AdtoDiagnostics>)
}
