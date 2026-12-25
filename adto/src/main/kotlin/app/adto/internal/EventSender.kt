package app.adto.internal

import app.adto.AdtoError
import kotlinx.coroutines.withTimeoutOrNull

/** Sends one batch of the [EventQueue]. Called from its job. */
internal class EventSender(private val core: Core) {
    suspend fun send(batch: List<Map<String, Any?>>, generation: Int): BatchOutcome {
        // The first events should name the install. A registration that runs now gets some time for that, but one
        // that never ends must not hold up all events.
        val install = core.line.run { if (it.collecting && it.installId == null) it.install else null }
        // Then its try may still be running, and a second one beside it could register twice.
        var installIsStuck = false
        if (install != null) {
            core.untilOptOut(generation) {
                installIsStuck = withTimeoutOrNull(INSTALL_WAIT_MS) { install.awaitBeforeEvents(generation) } == null
            }
        }
        val deviceId = withTimeoutOrNull(DEVICE_ID_WAIT_MS) { core.deviceValues.deviceId(generation) }
        var installId: String? = null
        val request = ApiRequest(
            "POST",
            "/api/v1/events",
            "Failed to send events",
            accept = ACCEPTED,
            // After a refusal for the clock the batch waits for the next flush, with its times moved anew.
            resend = false,
            body = {
                installId = it.installId
                buildMap {
                    if (deviceId != null) put("device_id", deviceId)
                    if (installId != null) put("install_id", installId)
                    put("events", batch.map(it.serverClock::eventToSend))
                }
            },
        )
        val answer = try {
            core.api.report(request, generation) ?: return BatchOutcome.KEEP
        } catch (e: AdtoError) {
            core.parts.log.debug { "The events were not sent: ${e.forLog}" }
            val status = e.statusCode
            return when {
                status == null -> BatchOutcome.KEEP
                // It has them, though its answer could not be read.
                status in ACCEPTED -> BatchOutcome.SENT
                shouldDropEventBatch(status) -> BatchOutcome.REFUSED
                else -> BatchOutcome.KEEP
            }
        }
        val rejected = (answer.body["rejected"] as? List<*>).orEmpty().size
        if (rejected > 0) core.parts.log.debug { "The server did not take $rejected of ${batch.size} events" }
        core.save { core ->
            if (!core.canSend(generation) || !core.collecting) return@save
            val sentId = installId
            when {
                sentId == null -> if (core.installId == null && !installIsStuck) core.install.retry(force = true)
                answer.body.string("action") == "reregister" -> core.install.recover(sentId)
            }
        }
        return BatchOutcome.SENT
    }

    private companion object {
        val ACCEPTED = (200..299).toSet()

        const val INSTALL_WAIT_MS = 45_000L

        /** Without it the batch still names the install, so events do not wait long for a phone that is stuck. */
        const val DEVICE_ID_WAIT_MS = 1500L
    }
}

/** Sends what is stored. Customers and events themselves are not built yet. */
internal class StoredEvents(private val core: Core) : NoTelemetry() {
    private val sender = EventSender(core)

    override fun flush(reply: Reply<Unit>) = core.events.flush { reply.success(Unit) }

    override suspend fun sendBatch(batch: List<Map<String, Any?>>, generation: Int) = sender.send(batch, generation)
}
