package app.adto.internal

import app.adto.AdtoLink
import app.adto.AdtoLinkClick
import app.adto.AdtoLinkRequest
import app.adto.AdtoLinkResolution
import java.util.Date
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a link tells the server and asks it. */
internal interface LinkReports {
    /**
     * On the line, once for each link that may be reported. It must not wait,
     * so it only starts what it sends, for work of [generation]. [link] has its
     * [name][ArrivedLink.name], with an empty account when nobody knows it.
     *
     * They come in the order the links arrived. While the account of one is
     * looked up, for 1.5 seconds at most, the newer ones wait for it.
     */
    fun report(link: ArrivedLink, generation: Int)

    /**
     * For jobs: what the server knows about a link, for work of [generation]: null after an opt-out.
     * The app waits for it, but not longer than [timeoutMs].
     */
    suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int): AdtoLinkResolution?
}

/** Until the reports are built: links reach the app, and the server hears nothing. */
internal class NoLinkReports : LinkReports {
    override fun report(link: ArrivedLink, generation: Int) = Unit
    override suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int): AdtoLinkResolution? = null
}

/** A link on its way to the app. On the line only. */
internal class ArrivedLink(
    val url: String,
    /** From [Core.nextLinkArrival]: a newer link has a higher one, however long each takes. */
    val number: Long,
    /** On the phone's clock. */
    val receivedAtMs: Long,
    /** The same moment on [Clock.monoMs]. */
    val arrivedAtMs: Long,
    /** The user tapped it inside the app, which passed it on. */
    val inApp: Boolean = false,
    /** The app or page it came from. */
    val launchReferrer: String? = null,
) {
    /** Null until it was read, and when it is no AdTo link. */
    var name: LinkName? = null

    /** Its account is known, or was looked for in vain. */
    var isNamed = false

    /** What the app gets, once the link [isDone]. Null when it is no AdTo link. */
    var click: AdtoLinkClick? = null
        private set
    var isDone = false
        private set

    /** Whether anybody listened at the moment it was done. */
    var wasListenedFor = false

    private val questions = mutableListOf<(AdtoLinkClick?) -> Unit>()

    /** [then] hears what became of the link: now, or when it is done. */
    fun whenDone(then: (AdtoLinkClick?) -> Unit) {
        if (isDone) then(click) else questions += then
    }

    fun end(click: AdtoLinkClick?) {
        this.click = click
        isDone = true
        questions.forEach { it(click) }
        questions.clear()
    }
}

/**
 * The way of every link through the SDK: from its arrival to the app's
 * listeners, in the order the links came. What it sends goes through [reports],
 * and nothing there can keep a link from the app.
 */
internal class LinkPipeline(
    private val core: Core,
    private val reports: LinkReports = NoLinkReports(),
) : LinkSlot {
    private val log = core.parts.log
    private val clock = core.parts.clock
    private val api = LinkApi(core)

    private var ready = false

    /** Links that nobody looked at yet, oldest first. */
    private val waiting = ArrayDeque<ArrivedLink>()

    /** By address, oldest first: those that a repeat can still come for. */
    private val recent = mutableMapOf<String, ArrivedLink>()

    /** The app has them. Their reports wait for its first yes. */
    private val parked = ArrayDeque<ArrivedLink>()

    /** Links on their way to [reports], in the order they came. The first one that is not named holds the others back. */
    private val unreported = ArrayDeque<ArrivedLink>()

    /** Every link the listeners have not had, in the order they came. The first one that is not done holds the others back. */
    private val delivery = ArrayDeque<ArrivedLink>()

    /** The highest number that the app got or that is held. Nothing older is held after it. */
    private var newestArrival = 0L

    private class Held(val click: AdtoLinkClick, val sinceMs: Long)

    /** The newest click that nobody listened for. Kept while it is [readByApp], for when every reader turns out to be cancelled. */
    private var held: Held? = null

    private var launchKnown = false
    private var launch: ArrivedLink? = null
    private val launchQuestions = ArrayDeque<Reply<AdtoLinkClick?>>()

    /** The app has it from `getInitialLink`, so many times. */
    private var readByApp: AdtoLinkClick? = null
    private var readers = 0

    // --- the way in ---

    override fun arrive(url: String, source: LinkSource, receivedAtMs: Long, launchReferrer: String?) {
        val link = ArrivedLink(url, core.nextLinkArrival(), receivedAtMs, clock.monoMs(), launchReferrer = launchReferrer)
        if (source == LinkSource.LAUNCH) launchIs(link)
        enter(link)
    }

    override fun handleUrl(url: String, reply: Reply<AdtoLinkClick?>) {
        val link = ArrivedLink(url.trim(), core.nextLinkArrival(), clock.wallMs(), clock.monoMs(), inApp = true)
        link.whenDone { click ->
            if (click != null) passArrival(link.number)
            reply.success(click)
        }
        enter(link)
    }

    private fun enter(link: ArrivedLink) {
        val url = LinkUrl.parse(link.url)
        // It goes no further, and into no log: it can carry the user's token.
        if (url == null || url.scheme.isEmpty() || isSignInCallback(url)) return link.end(null)
        waiting += link
        handleWaiting()
        // A process can run for days without a screen. Whoever asked about the oldest one still gets an answer.
        if (waiting.size > MAX_WAITING) finish(waiting.removeFirst())
    }

    override fun linksReady() {
        ready = true
        handleWaiting()
        // The SDK started after the app's first activity was made, so nobody will say which link that one had.
        if (!launchKnown) core.scheduler.after(LAUNCH_WAIT_MS) { launchIs(null) }
    }

    /** After a yes the settings are read first. They name the account's own domains, and tell which links are AdTo's. */
    private val waitsForSettings get() = core.enabled && !core.collecting

    private fun handleWaiting() {
        while (ready && !waitsForSettings) {
            val link = waiting.removeFirstOrNull() ?: return
            guarded(link) { handle(link) }
        }
    }

    /** What breaks for one link costs no other one, and every question about it still gets its answer. */
    private inline fun guarded(link: ArrivedLink, step: () -> Unit) = try {
        step()
    } catch (e: Throwable) {
        log.debug { "A link could not be handled: ${e.javaClass.simpleName}" }
        finish(link)
    }

    // --- one link ---

    private fun handle(link: ArrivedLink) {
        val name = core.linkName(link.url)
        if (name == null) {
            log.debug { "A link was ignored: it is no AdTo link of this app" }
            return finish(link)
        }
        forgetRecentBefore(link.arrivedAtMs - REPEAT_MS)
        // The same tap, handed on by another activity or by the app itself.
        recent[link.url]?.let { return it.whenDone(link::end) }
        recent[link.url] = link
        link.name = name
        delivery += link
        when {
            !core.mayReport(link.number) || core.denied -> finish(link)
            !core.collecting -> {
                parked += link
                if (parked.size > MAX_PARKED) parked.removeFirst()
                finish(link)
            }
            else -> lookUp(link, core.generation)
        }
    }

    /** Looks at no more than it forgets: there can be thousands. */
    private fun forgetRecentBefore(ms: Long) {
        val oldest = recent.values.iterator()
        while (oldest.hasNext() && oldest.next().arrivedAtMs < ms) oldest.remove()
    }

    /** Reports the link and asks what it is. The app waits for the second only, and not for long. */
    private fun lookUp(link: ArrivedLink, generation: Int) {
        val endsAt = clock.monoMs() + LOOK_UP_MS
        val timer = core.scheduler.after(LOOK_UP_MS) { finish(link) }
        val naming = report(link, generation)
        core.jobs.launch {
            var resolution: AdtoLinkResolution? = null
            try {
                naming?.join()
                val name = core.line.run { link.name }
                if (!name?.username.isNullOrEmpty()) resolution = reports.resolve(name, endsAt - clock.monoMs(), generation)
            } catch (e: Throwable) {
                log.debug { "A link was not looked up: ${e.asAdtoError().forLog}" }
            }
            core.line.post {
                timer.cancel()
                finish(link, resolution)
            }
        }
    }

    /**
     * In this step, unless a link's account has to be looked up first: that of
     * this one, by the job it gives, or of an older one. The server takes the
     * report without the account too.
     */
    private fun report(link: ArrivedLink, generation: Int): Job? {
        nameAccount(link, core.settings.current?.username)
        unreported += link
        if (!link.name?.username.isNullOrEmpty()) {
            named(link)
            return null
        }
        return core.jobs.launch {
            val username = try {
                core.untilOptOut(generation) { core.settings.accountName(generation) }
            } catch (e: Throwable) {
                log.debug { "The account of a link was not found: ${e.javaClass.simpleName}" }
                null // The links behind this one must not wait for good.
            }
            core.line.run {
                nameAccount(link, username)
                named(link)
            }
        }
    }

    /** An opt-out has emptied the list, so what is in it may be reported. */
    private fun named(link: ArrivedLink) {
        link.isNamed = true
        while (unreported.firstOrNull()?.isNamed == true) {
            val next = unreported.removeFirst()
            guarded(next) { reports.report(next, core.generation) }
        }
    }

    private fun nameAccount(link: ArrivedLink, username: String?) {
        val name = link.name ?: return
        if (name.username.isEmpty() && username != null) link.name = name.copy(username = username)
    }

    // --- consent ---

    /** The app has the parked links already, so only their reports go now. */
    override fun collectionOn(cause: Cause) {
        val generation = core.generation
        while (true) {
            val link = parked.removeFirstOrNull() ?: break
            report(link, generation)
        }
        handleWaiting()
    }

    override fun collectionOff() {
        parked.clear()
        unreported.clear()
        // Those that waited for the settings go to the app without them.
        handleWaiting()
    }

    // --- the way out ---

    /** The link has all it will get. Only the first call counts. */
    private fun finish(link: ArrivedLink, resolution: AdtoLinkResolution? = null) {
        if (link.isDone) return
        link.wasListenedFor = !core.linkListeners.isEmpty
        link.end(
            link.name?.let {
                AdtoLinkClick(link.url, it.slug, it.username, Date(link.receivedAtMs), linkResolution = resolution, inApp = link.inApp)
            },
        )
        while (delivery.firstOrNull()?.isDone == true) delivery.removeFirst().let { done -> done.click?.let { emit(done, it) } }
    }

    private fun emit(link: ArrivedLink, click: AdtoLinkClick) {
        // The app has this one from its own call. Who listens later did not wait for it.
        if (link.inApp && !link.wasListenedFor) return
        val listeners = core.linkListeners.now
        if (listeners.isEmpty() && (link.inApp || link.number < newestArrival)) return
        passArrival(link.number)
        if (listeners.isEmpty()) held = Held(click, clock.monoMs()) else listeners.forEach { it.tell(click) }
    }

    /** The app got link [number], or it is held: nothing older is held on. */
    private fun passArrival(number: Long) {
        if (number <= newestArrival) return
        newestArrival = number
        held = null
    }

    override fun listenerAdded(listener: Listeners.Listener<AdtoLinkClick>) {
        // Cancelled already: the click waits for the next one.
        if (listener !in core.linkListeners) return
        val held = held?.takeUnless { it.click === readByApp } ?: return
        this.held = null
        if (clock.monoMs() - held.sinceMs < HOLD_MS) listener.tell(held.click)
    }

    // --- the link that started the app ---

    override fun noLaunchLink() = launchIs(null)

    /** Only the first answer counts. */
    private fun launchIs(link: ArrivedLink?) {
        if (launchKnown) return
        launchKnown = true
        launch = link
        if (link == null) answerLaunchQuestions() else link.whenDone { answerLaunchQuestions() }
    }

    override fun initialLink(reply: Reply<AdtoLinkClick?>) {
        launchQuestions += reply
        if (launchQuestions.size > MAX_WAITING) launchQuestions.removeFirst().success(null)
        answerLaunchQuestions()
    }

    private fun answerLaunchQuestions() {
        val link = launch
        if (!launchKnown || link?.isDone == false) return
        val click = link?.click
        while (true) {
            val reply = launchQuestions.removeFirstOrNull() ?: return
            if (link == null || click == null) {
                reply.success(null)
            } else {
                // Now, not when the caller has it: a listener that was added right after the call is next on the line.
                launchIsRead(link, click)
                reply.success(click) { core.line.post { launchWasLost() } }
            }
        }
    }

    private fun launchIsRead(link: ArrivedLink, click: AdtoLinkClick) {
        readByApp = click
        readers++
        // The same address again is the same click, under a newer number.
        val same = held?.takeIf { it.click === click }
        passArrival(link.number)
        if (same != null) held = same
    }

    /** One caller was cancelled before it had the link. When no other has it, it goes to the listeners after all. */
    private fun launchWasLost() {
        if (--readers > 0) return
        readByApp = null
        core.linkListeners.now.forEach(::listenerAdded)
    }

    // --- the app's own calls ---

    override fun createLink(request: AdtoLinkRequest, reply: Reply<AdtoLink>) = api.createLink(request, reply)

    override fun createReferralLink(customerId: String, campaign: String?, reply: Reply<AdtoLink>) =
        api.createReferralLink(customerId, campaign, reply)

    override fun resolveLink(username: String, slug: String, reply: Reply<AdtoLinkResolution>) = api.resolveLink(username, slug, reply)

    companion object {
        /** The same address within this time is the same tap. */
        const val REPEAT_MS = 10_000L

        /** For the account and the link together. */
        const val LOOK_UP_MS = 4000L

        /** How long a click waits for its first listener. */
        const val HOLD_MS = 60_000L

        const val LAUNCH_WAIT_MS = 1500L
        const val MAX_PARKED = 10

        /** Of links, and of questions about the launch link. The oldest ones make room. */
        const val MAX_WAITING = 50
    }
}
