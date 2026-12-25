package app.adto.internal

import app.adto.AdtoDiagnostics
import app.adto.AdtoInstall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async

/** What the app can ask about: the attribution of its install, and what is set up wrongly. */
internal class Reports(private val core: Core) : ReportsSlot {
    override fun attribution(reply: Reply<AdtoInstall?>) {
        val generation = core.generation
        if (!core.canSend(generation)) return reply.success(null)
        val asked = core.jobs.async { AttributionRead(core).ask(generation) }
        // An opt-out answers the app at once. A request that is on its way then ends by itself, for nobody.
        core.answer(reply) { core.untilOptOut(generation) { asked.await() } }
    }

    /** Sends nothing, so it needs neither a yes nor a screen. */
    override fun diagnostics(startErrors: List<String>, reply: Reply<AdtoDiagnostics>) {
        core.answer(reply) {
            val warnings = try {
                Diagnostics(core).warnings()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Without a warning it would read as "all is well".
                val kind = e.javaClass.simpleName
                core.parts.log.debug { "The check of diagnostics() failed: $kind" }
                listOf("The check could not be finished: something went wrong inside the SDK ($kind).")
            }
            AdtoDiagnostics(startErrors, warnings)
        }
    }
}
