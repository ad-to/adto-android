package app.adto.internal

import app.adto.AdtoConfig
import app.adto.AdtoDiagnostics
import app.adto.AdtoError
import app.adto.AdtoInstall
import app.adto.AdtoLinkClick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * All state of a started SDK. Touched on the line only: there are no locks, and
 * none are needed. What waits runs in [jobs] and comes back through [line].
 *
 * Not complete yet: the choice of `setEnabled` lives in memory only, and
 * nothing tells it about the app's screens.
 */
internal class Core(
    val line: Line,
    val config: AdtoConfig,
    val parts: Parts,
    private val audience: Audience,
    private val startErrors: StartErrors,
) {
    val jobs = CoroutineScope(
        SupervisorJob() + parts.jobDispatcher +
            CoroutineExceptionHandler { _, e -> parts.log.warn("Work inside the SDK failed: $e") },
    )
    val scheduler: Scheduler = JobScheduler(jobs, line)

    // --- requests ---

    val serverClock = ServerClock(parts.clock)
    val api = ApiClient(line, config, parts.transport, parts.clock)
    val settings = ServerSettings(this, SdkSettingsStore(parts.storage, parts.clock, parts.log, settingsOwner(config))) {
        parts.device.appInfo().packageName
    }

    // --- slots ---

    val install: InstallSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.install(this) }
    val claims: ClaimsSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.claims(this) }
    val links: LinkSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.links(this) }
    val telemetry: TelemetrySlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.telemetry(this) }
    val reports: ReportsSlot by lazy(LazyThreadSafetyMode.NONE) { parts.wiring.reports(this) }

    // --- consent ---

    var enabled: Boolean = config.enabled
        private set

    /** Goes up at every opt-out. Work that began under an older one may not send. */
    var generation: Int = 0
        private set

    private val permits = mutableSetOf<SendPermit>()

    fun canSend(generation: Int): Boolean = enabled && generation == this.generation

    /**
     * Leave to send one request, for work that began under [generation]; null
     * when it may not send any more. Ask for it in the same step that builds
     * the request, and hand it to the transport.
     */
    fun permit(generation: Int): SendPermit? {
        if (!canSend(generation)) return null
        permits.removeAll { !it.isOpen }
        return SendPermit().also { permits += it }
    }

    fun setEnabled(on: Boolean, reply: Reply<Unit>) {
        if (on) {
            val changed = !enabled
            enabled = true
            if (changed && screenShown) collectWithSettings(Cause.YES)
        } else {
            generation++
            permits.forEach { it.revoke() }
            permits.clear()
            enabled = false
            install.collectionOff()
            links.collectionOff()
            telemetry.collectionOff()
            // They may still have waited for the settings.
            if (screenShown) letLinksThrough()
        }
        reply.success(Unit)
    }

    // --- the app's screens ---

    /** Whether the user has seen the app in this process. Before that, the SDK registers and reports nothing. */
    var screenShown: Boolean = false
        private set

    private var linksReady = false

    /** The first screen of the process. */
    fun onScreenShown() {
        if (screenShown) return
        screenShown = true
        // Off: links still go to the app, and need nothing from the server.
        if (!enabled) return letLinksThrough()
        collectWithSettings(Cause.SCREEN)
    }

    /**
     * What the account chose holds from the first request on. An opt-out while this waits stops it.
     *
     * Meanwhile [enabled] is already true, and links, events and `foreground` already come in. A slot
     * starts to report at `collectionOn`, not before.
     */
    private fun collectWithSettings(cause: Cause) {
        val generation = generation
        settings.beforeStart { if (canSend(generation)) collectionOn(cause) }
    }

    private fun letLinksThrough() {
        if (linksReady) return
        linksReady = true
        links.linksReady()
    }

    /** The app came back to the screen, after [onScreenShown]. */
    fun onForeground() {
        if (screenShown) install.foreground()
    }

    /** All in one step: an event batch looks for a running install try to wait for. */
    private fun collectionOn(cause: Cause) {
        letLinksThrough()
        install.collectionOn(cause)
        links.collectionOn(cause)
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

    val linkListeners: Listeners<AdtoLinkClick> get() = audience.links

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
                parts.log.debug { "A call failed: $e" }
                reply.failure(e.asAdtoError())
            }
        }
    }
}

/** Without the text of what was thrown, which can name what it was about. */
internal fun Throwable.asAdtoError(): AdtoError =
    this as? AdtoError ?: AdtoError(AdtoError.Type.UNKNOWN, "Something went wrong inside the SDK: ${javaClass.simpleName}")
