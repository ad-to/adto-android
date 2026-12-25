package app.adto.internal

import app.adto.AdtoConfig
import app.adto.AdtoDiagnostics
import app.adto.AdtoError
import app.adto.AdtoInstall
import app.adto.AdtoLinkClick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * All state of a started SDK. Touched on the line only: there are no locks, and
 * none are needed. What waits runs in [jobs] and comes back through [line].
 */
internal class Core(
    val line: Line,
    val config: AdtoConfig,
    val parts: Parts,
    private val audience: Audience,
    private val startErrors: StartErrors,
    /** Whom the requests name in `x-adto-sdk`, as `name/version`. */
    sdkIdentity: String = SDK_IDENTITY,
) {
    val jobs = CoroutineScope(
        SupervisorJob() + parts.jobDispatcher +
            CoroutineExceptionHandler { _, e -> parts.log.warn("Work inside the SDK failed: ${e.javaClass.simpleName}") },
    )
    val scheduler: Scheduler = JobScheduler(jobs, line)

    // --- what is saved ---

    /** Read here, so nothing can run before the saved choice is known. */
    val state = SdkStateStore(parts.storage, parts.log, enabledByDefault = config.enabled)
    val events = EventQueue(this)

    // --- requests ---

    val serverClock = ServerClock(parts.clock)
    val api = ApiClient(line, config, parts.transport, parts.clock, sdkIdentity)
    val deviceValues = DeviceValues(this)
    val settings = ServerSettings(this, SdkSettingsStore(parts.storage, parts.clock, parts.log, settingsOwner(config))) {
        deviceValues.appInfo().packageName
    }

    // --- slots ---

    val install: InstallSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.install(this) }
    val claims: ClaimsSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.claims(this) }
    val links: LinkSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.links(this) }
    val telemetry: TelemetrySlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.telemetry(this) }
    val reports: ReportsSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.reports(this) }

    // --- consent ---

    val consent = Consent(this)

    val enabled: Boolean get() = state.enabled

    /** What the app reports is dropped, not only held back. See [SdkStateStore.denied]. */
    val denied: Boolean get() = state.denied

    /** Goes up at every opt-out. Work that began under an older one may not send. */
    val generation: Int get() = consent.generation

    fun canSend(generation: Int): Boolean = consent.canSend(generation)

    /**
     * Leave to send one request, for work that began under [generation]; null
     * when it may not send any more. Ask for it in the same step that builds
     * the request, and hand it to the transport.
     */
    fun permit(generation: Int): SendPermit? = consent.permit(generation)

    fun setEnabled(on: Boolean, reply: Reply<Unit>) = if (on) consent.allow(reply) else consent.deny(reply)

    /**
     * For jobs: a sleep or a read of the phone that an opt-out ends. Null then,
     * and when work of [generation] may not send any more. The job itself goes
     * on, to save how it ended. A [block] that can give null itself looks the
     * same here: ask [canSend] on the line to tell the two apart.
     */
    suspend fun <T> untilOptOut(generation: Int, block: suspend () -> T): T? {
        val wait = line.run { if (it.canSend(generation)) consent.startUntilOptOut(block) else null } ?: return null
        try {
            return wait.awaitUntilOptOut()
        } finally {
            wait.cancel()
        }
    }

    /** For jobs: [Line.run] for what has to be saved, also when the job was cancelled. */
    suspend fun <T> save(block: (Core) -> T): T = withContext(NonCancellable) { line.run(block) }

    // --- the start, and the app's screens ---

    /** Whether the user has seen the app in this process. Before that, the SDK registers and reports nothing. */
    var screenShown: Boolean = false
        private set

    /**
     * Whether the slots do their work: from `collectionOn` to an opt-out. Later
     * than [enabled], which is true from the start or the yes on. Until then
     * links, events and returns to the app already come in, and only wait.
     */
    var collecting: Boolean = false
        private set

    private var linksReady = false

    /**
     * The start itself. It sends nothing, except events of an install that is
     * registered. [listeners] are those for links that the app added before it.
     */
    fun begin(listeners: List<Listeners.Listener<AdtoLinkClick>>) {
        listeners.forEach(::linkListenerAdded)
        if (!enabled) return
        val generation = generation
        val install = install
        jobs.launch {
            // Nobody may ever open the app in this process. A new install waits for that, but not the events of a known one.
            if (!install.registeredBefore()) return@launch
            line.run {
                if (!canSend(generation) || screenShown) return@run
                events.start()
                events.flush()
            }
        }
    }

    /** The first screen of the process. */
    fun onScreenShown() {
        if (screenShown) return
        screenShown = true
        // The process may have started before the user unlocked the phone.
        consent.readAgain()
        events.readAgain()
        // Off: links still go to the app, and need nothing from the server.
        if (enabled) collectWithSettings(Cause.SCREEN) else letWaitingLinksThrough()
    }

    /** The app came back to the screen, after [onScreenShown]. */
    fun onForeground() {
        if (!screenShown) return
        if (collecting) install.foreground()
        consent.readAgain()?.let(::collectWithSettings)
        events.readAgain()
    }

    /** The app said yes. Before the first screen that changes nothing yet. */
    fun onYes() {
        if (screenShown) collectWithSettings(Cause.YES)
    }

    /**
     * The one way to start the work. What the account chose holds from the first
     * request on, so this waits for the settings. An opt-out meanwhile stops it.
     */
    private fun collectWithSettings(cause: Cause) {
        val generation = generation
        settings.beforeStart { if (canSend(generation)) collectionOn(cause) }
    }

    /** All in one step: an event batch looks for a running install try to wait for. */
    private fun collectionOn(cause: Cause) {
        collecting = true
        letWaitingLinksThrough()
        install.collectionOn(cause)
        links.collectionOn(cause)
        events.start()
        events.flush()
        // The app said yes only now: there is nothing left over from an earlier process.
        if (cause != Cause.YES) claimLate()
    }

    /** After the install try of this start, which may make it needless. */
    private fun claimLate() {
        val generation = generation
        val install = install
        jobs.launch {
            untilOptOut(generation) { install.awaitBeforeEvents(generation) }
            line.run { if (canSend(generation) && !install.registeredThisProcess) claims.lateClaimAtStart(generation) }
        }
    }

    /** For an opt-out. The slots hear of it on their own. */
    fun stopCollecting() {
        collecting = false
        events.stop()
    }

    /** Once a screen was shown: links that came before it, or while the settings were read, go on. */
    fun letWaitingLinksThrough() {
        if (linksReady || !screenShown) return
        linksReady = true
        links.linksReady()
    }

    // --- the install's verdict ---

    /** A new verdict: kept for `currentInstall` and given to every listener. */
    fun deliver(install: AdtoInstall) {
        audience.currentInstall = install
        audience.installs.tell(install)
    }

    /** A new listener first gets the current verdict, unless it already got one after it was added. */
    fun installListenerAdded(listener: Listeners.Listener<AdtoInstall>) {
        val current = audience.currentInstall ?: return
        if (listener in audience.installs && !listener.heardAny) listener.tell(current)
    }

    /** From memory, also when collection is off. */
    fun attribution(reply: Reply<AdtoInstall?>) {
        val current = audience.currentInstall
        if (current != null) reply.success(current) else reports.attribution(reply)
    }

    // --- for the slots ---

    /** The server's id of this install, when it is known. */
    val installId: String? get() = state.installId ?: install.installId

    private var linkArrivals = 0L
    private var notReportedThrough = 0L

    /** The number of a link that just came in. Take it before anything waits. */
    fun nextLinkArrival(): Long = ++linkArrivals

    /** Whether link number [arrival] may be reported: not when it came before an opt-out, or while the choice was a no or unknown. */
    fun mayReport(arrival: Long): Boolean = arrival > notReportedThrough

    /** The links that came so far are for the app only. */
    fun reportNoLinkUntilNow() {
        notReportedThrough = linkArrivals
    }

    val linkListeners: Listeners<AdtoLinkClick> get() = audience.links

    /** Tells the links slot, once. One that is added while the SDK starts comes here twice. */
    fun linkListenerAdded(listener: Listeners.Listener<AdtoLinkClick>) {
        if (listener.announced) return
        listener.announced = true
        links.listenerAdded(listener)
    }

    /** For `diagnostics()`. Printed too, also without debug logging. */
    fun startError(text: String) = startErrors.add(text)

    fun diagnostics(reply: Reply<AdtoDiagnostics>) = reports.diagnostics(startErrors.list, reply)

    /** Runs [work] beside the line for one of the app's calls. Whatever it throws reaches [reply] as an [AdtoError]. */
    fun <T> answer(reply: Reply<T>, work: suspend () -> T) {
        jobs.launch {
            try {
                reply.success(work())
            } catch (e: CancellationException) {
                reply.failure(AdtoError(AdtoError.Type.UNKNOWN, "The call was stopped"))
                throw e
            } catch (e: Throwable) {
                parts.log.debug { "A call failed: ${e.asAdtoError().forLog}" }
                reply.failure(e.asAdtoError())
            }
        }
    }
}

/** Without the text of what was thrown, which can name what it was about. */
internal fun Throwable.asAdtoError(): AdtoError =
    this as? AdtoError ?: AdtoError(AdtoError.Type.UNKNOWN, "Something went wrong inside the SDK: ${javaClass.simpleName}")

/** For the log: without the server's own words, which can repeat an id or a link from the request. */
internal val AdtoError.forLog: String
    get() = listOfNotNull(type, statusCode, code, requestId).joinToString(" ")
