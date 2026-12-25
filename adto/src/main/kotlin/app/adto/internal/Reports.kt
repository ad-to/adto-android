package app.adto.internal

import app.adto.AdtoDiagnostics
import app.adto.AdtoInstall
import kotlinx.coroutines.async

/** What the app can ask about: the attribution of its install, and what is set up wrongly. */
internal class Reports(private val core: Core) : ReportsSlot {
    override fun attribution(reply: Reply<AdtoInstall?>) {
        val generation = core.generation
        val asked = core.jobs.async { AttributionRead(core).ask(generation) }
        // With collection off, and at an opt-out, the app has its answer at once. A request that is on its way then
        // ends by itself, for nobody.
        core.answer(reply) { core.untilOptOut(generation) { asked.await() } }
    }

    /** Sends nothing, so it needs neither a yes nor a screen. */
    override fun diagnostics(startErrors: List<String>, reply: Reply<AdtoDiagnostics>) {
        core.answer(reply) { AdtoDiagnostics(startErrors, Diagnostics(core).warnings()) }
    }
}
