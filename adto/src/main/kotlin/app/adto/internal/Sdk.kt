package app.adto.internal

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import app.adto.AdtoCallback
import app.adto.AdtoConfig
import app.adto.AdtoDiagnostics
import app.adto.AdtoError
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers

/**
 * The SDK in one process of the app: whether it has started, and how a call of
 * the app gets to the line and its answer back. `Adto` is its public face.
 */
internal class Sdk(
    private val main: Executor = MainThread,
    /** For what is printed before there is a config. */
    private val log: Logger = AndroidLogger(debugLogging = false),
    private val whenMainIdle: (() -> Unit) -> Unit = ::whenMainIsIdle,
    private val makeParts: (Context, AdtoConfig) -> Parts = ::androidParts,
) {
    private class Running(val line: Line, val parts: Parts, val linkEntry: LinkEntrySlot)

    val audience = Audience(main) { running?.parts?.jobDispatcher ?: Dispatchers.IO }
    val startErrors = StartErrors(log)

    private val started = AtomicBoolean()
    private val warnedTooEarly = AtomicBoolean()

    @Volatile
    private var running: Running? = null

    /** What the app's screens do. For tests: Android itself calls it in an app. */
    var appStarts: AppStarts? = null
        private set

    /**
     * Never throws: this runs in the app's own start. [sdkIdentity] is for an SDK
     * on top of this one, which names itself to the server as `name/version`.
     */
    fun initialize(context: Context, config: AdtoConfig, sdkIdentity: String = SDK_IDENTITY) {
        try {
            if (orNull(context) == null || orNull(config) == null) {
                startErrors.add("Adto.initialize was called with null. AdTo did not start.")
                return
            }
            if (config.apiKey.isBlank()) {
                startErrors.add("The API key is empty. AdTo did not start.")
                return
            }
            if (config.isUnprotected) {
                startErrors.add("The base URL has to begin with https://, except for a server on your own computer. AdTo did not start.")
                return
            }
            if (!started.compareAndSet(false, true)) {
                startErrors.add("Adto.initialize was called again. Only the first call counts.")
                return
            }
            val parts = makeParts(context.applicationContext ?: context, config)
            if (!parts.device.isMainProcess()) {
                startErrors.add("AdTo runs in the app's main process only, and this is another one. AdTo did not start.")
                return
            }
            otherSdk(sdkIdentity)?.let {
                startErrors.add("Another AdTo SDK ($it) runs in this app already, and an app can have only one. AdTo did not start.")
                return
            }
            val line = DispatcherLine(parts.lineDispatcher, parts.log) {
                Core(it, config, parts, audience, startErrors, sdkIdentity).also { core -> core.consent.begin() }
            }
            val linkEntry = parts.wiring.linkEntry(line, parts)
            running = Running(line, parts, linkEntry)
            // Makes the core, which reads the saved choice, unless a call of another thread came first and did.
            val listeners = audience.links.now
            line.post { it.begin(listeners) }
            watchScreens(context, AppStarts(line, parts.device, linkEntry, parts.log, whenMainIdle))
        } catch (e: Throwable) {
            started.set(false)
            startErrors.add("AdTo did not start: $e")
        }
    }

    /** On the calling thread: the next screen may be the first one. */
    private fun watchScreens(context: Context, starts: AppStarts) {
        // An application object that is still being made has no other above it.
        try {
            starts.watch(applicationOf(context.applicationContext ?: context))
            appStarts = starts
        } catch (e: Throwable) {
            log.debug { "$e" }
            startErrors.add("AdTo cannot see the app's screens, so it registers no install. Call Adto.initialize with the application.")
        }
    }

    /** Some apps wrap even their application. */
    private tailrec fun applicationOf(context: Context?): Application = when (context) {
        is Application -> context
        is ContextWrapper -> applicationOf(context.baseContext)
        else -> error("there is no application")
    }

    /** All there is to report before the start. One that was refused has said why. */
    fun startReport(): AdtoDiagnostics {
        val errors = startErrors.list
        val notStarted = errors.isEmpty() && !isStarted
        return AdtoDiagnostics(if (notStarted) listOf("Adto is not initialized. Call initialize() first.") else errors, warnings = emptyList())
    }

    private val isStarted: Boolean get() = running != null

    val linkEntry: LinkEntrySlot? get() = running?.linkEntry ?: tooEarly()

    /** A call without an answer. Dropped, with one warning, when the SDK has not started. */
    fun post(command: (Core) -> Unit) {
        val running = running ?: tooEarly() ?: return
        running.line.post(command = command)
    }

    /** In place of a [call] that an app in Java made with null where a value is needed. */
    fun calledWithNull(call: String) = postIfStarted { it.parts.log.debug { "Adto.$call was called with null. The call is ignored." } }

    /** Like [post], for what is no mistake before the start. */
    fun postIfStarted(command: (Core) -> Unit) {
        running?.line?.post(command = command)
    }

    /**
     * A call with an answer. The command is posted first and stands on its own:
     * a caller that is cancelled stops waiting, and takes nothing back.
     */
    suspend fun <T> ask(command: (Core, Reply<T>) -> Unit): T {
        val running = running ?: throw notStarted()
        val reply = WaitingReply<T>(running.parts.jobDispatcher)
        running.line.ask(reply, command)
        return reply.await()
    }

    fun <T> ask(callback: AdtoCallback<T>?, command: (Core, Reply<T>) -> Unit) {
        val reply = CallbackReply(main, callback)
        val running = running ?: return reply.failure(notStarted())
        running.line.ask(reply, command)
    }

    /** For a call that never fails: [otherwise] when the SDK has not started, or something broke. */
    suspend fun <T> askOr(otherwise: T, command: (Core, Reply<T>) -> Unit): T {
        if (!isStarted) return otherwise
        return try {
            ask(command)
        } catch (_: AdtoError) {
            otherwise
        }
    }

    fun <T> askOr(otherwise: T, callback: AdtoCallback<T>?, command: (Core, Reply<T>) -> Unit) {
        val forgiving = callback?.let {
            object : AdtoCallback<T> {
                override fun onSuccess(value: T) = it.onSuccess(value)

                override fun onError(error: AdtoError) = it.onSuccess(otherwise)
            }
        }
        ask(forgiving, command)
    }

    /** A command that throws or cannot run has to answer too, or its caller waits forever. */
    private fun <T> Line.ask(reply: Reply<T>, command: (Core, Reply<T>) -> Unit) =
        post(failed = { reply.failure(it.asAdtoError()) }) { core -> command(core, reply) }

    private fun tooEarly(): Nothing? {
        if (warnedTooEarly.compareAndSet(false, true)) {
            log.warn("Adto was called before Adto.initialize, or AdTo did not start. The call is ignored.")
        }
        return null
    }

    private fun notStarted() = AdtoError(AdtoError.Type.CONFIGURATION, "Adto is not initialized")
}

/** What went wrong at the start: printed once each, and listed by `diagnostics()`. From any thread. */
internal class StartErrors(private val log: Logger) {
    private val texts = CopyOnWriteArrayList<String>()

    val list: List<String> get() = texts.toList()

    fun add(text: String) {
        if (texts.addIfAbsent(text)) log.warn(text)
    }
}
