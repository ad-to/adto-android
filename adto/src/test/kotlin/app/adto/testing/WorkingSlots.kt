package app.adto.testing

import app.adto.AdtoConversion
import app.adto.AdtoLinkClick
import app.adto.AdtoUser
import app.adto.internal.ApiRequest
import app.adto.internal.BatchOutcome
import app.adto.internal.Cause
import app.adto.internal.Core
import app.adto.internal.EVENT_CLOCK_GAP
import app.adto.internal.EventSender
import app.adto.internal.IsoTime
import app.adto.internal.LastOpen
import app.adto.internal.LinkSource
import app.adto.internal.NoInstall
import app.adto.internal.NoLinks
import app.adto.internal.NoTelemetry
import app.adto.internal.Reply
import app.adto.internal.Wiring
import app.adto.internal.string
import java.util.Date
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The least that an install, links and events do with Core, so that its rules
 * can be tested by what is sent, saved and heard.
 */
internal object WorkingSlots {
    val wiring get() = Wiring(install = ::SmallInstall, links = ::SmallLinks, telemetry = ::SmallTelemetry)
}

/** One registration for each start of the work, without a retry. */
internal open class SmallInstall(private val core: Core) : NoInstall() {
    private var attempt: Job? = null

    override fun collectionOn(cause: Cause) {
        if (core.installId != null) return
        val generation = core.generation
        attempt = core.jobs.launch {
            val request = ApiRequest("POST", "/api/v1/app-installs", "Failed to register the install", body = { mapOf("at" to 1) })
            val answer = core.api.report(request, generation) ?: return@launch
            // It is registered, also when the user said no meanwhile.
            core.save { it.state.setInstallId(answer.body.string("install_id")) }
        }
    }

    override suspend fun registeredBefore() = core.line.run { it.installId != null }

    override suspend fun awaitBeforeEvents(generation: Int) {
        core.line.run { attempt }?.join()
    }
}

/** Reports each link as an open, tells the listeners, and keeps links back until it may report. */
internal class SmallLinks(private val core: Core) : NoLinks() {
    private class Arrived(val url: String, val number: Long)

    private var ready = false
    private val waiting = mutableListOf<Arrived>()
    private val parked = mutableListOf<Arrived>()

    override fun arrive(url: String, source: LinkSource, receivedAtMs: Long, launchReferrer: String?) {
        val link = Arrived(url, core.nextLinkArrival())
        if (ready) handle(link) else waiting += link
    }

    override fun handleUrl(url: String, reply: Reply<AdtoLinkClick?>) {
        val link = Arrived(url, core.nextLinkArrival())
        report(link)
        reply.success(click(link))
    }

    override fun linksReady() {
        ready = true
        waiting.forEach(::handle)
        waiting.clear()
    }

    override fun collectionOn(cause: Cause) {
        parked.forEach(::report)
        parked.clear()
    }

    override fun collectionOff() = parked.clear()

    private fun handle(link: Arrived) {
        core.linkListeners.tell(click(link))
        report(link)
    }

    private fun report(link: Arrived) {
        if (core.denied || !core.mayReport(link.number)) return
        if (!core.collecting) {
            parked += link
            return
        }
        val generation = core.generation
        core.state.setLastOpen(LastOpen(click(link).slug, null, core.parts.clock.wallMs(), core.serverClock.gapToRecordMs()))
        core.jobs.launch {
            core.api.report(ApiRequest("POST", "/api/v1/app-opens", "Failed to report", body = { mapOf("slug" to click(link).slug) }), generation)
        }
    }

    private fun click(link: Arrived) = AdtoLinkClick(link.url, link.url.substringAfterLast('/'), "demo", Date(0))
}

/** Customers and events, on the real queue and the real state. */
internal open class SmallTelemetry(private val core: Core) : NoTelemetry() {
    private val sender = EventSender(core)

    override fun identify(user: AdtoUser) {
        if (core.denied) return
        core.state.setCustomer(user.customerId, identifyKey = user.customerId.takeIf { core.enabled })
        add(mapOf("type" to "identify", "customer_id" to user.customerId))
    }

    override fun trackEvent(name: String, data: Map<String, Any?>?) = add(mapOf("type" to "custom", "event_name" to name))

    override fun trackScreenView(name: String, params: Map<String, Any?>?) = add(mapOf("type" to "screen_view", "event_name" to name))

    override fun trackConversion(conversion: AdtoConversion) = add(mapOf("type" to "conversion", "revenue" to conversion.revenue))

    private fun add(event: Map<String, Any?>) = core.events.add(
        buildMap {
            putAll(event)
            core.state.customerId?.let { put("customer_id", it) }
            put("client_timestamp", IsoTime.write(core.parts.clock.wallMs()))
            core.serverClock.gapToRecordMs()?.let { put(EVENT_CLOCK_GAP, it) }
        },
    )

    override fun logout(reply: Reply<Unit>) {
        if (core.state.unreadable) core.state.noteLogout() else core.state.setCustomer(null, identifyKey = null)
        flush(reply)
    }

    override fun flush(reply: Reply<Unit>) = core.events.flush { reply.success(Unit) }

    override suspend fun sendBatch(batch: List<Map<String, Any?>>, generation: Int): BatchOutcome = sender.send(batch, generation)
}
