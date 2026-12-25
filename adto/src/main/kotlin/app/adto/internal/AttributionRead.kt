package app.adto.internal

import app.adto.AdtoError
import app.adto.AdtoInstall
import kotlinx.coroutines.withTimeoutOrNull

/** Asks the server what it knows about this install. For a job. */
internal class AttributionRead(private val core: Core) {
    /** Null when the server knows no install, when there is no id to ask by, and after an opt-out. Throws [AdtoError]. */
    suspend fun ask(generation: Int): AdtoInstall? {
        val deviceId = withTimeoutOrNull(DEVICE_ID_WAIT_MS) { core.deviceValues.deviceId(generation) }
        if (deviceId == null) {
            // Early in a start the id of the install can still be in the install's own file only, or be that of the
            // phone a backup came from. This look settles it.
            val install = core.line.run { it.install }
            core.untilOptOut(generation) { install.registeredBefore() }
        }
        val installId = core.line.run {
            // The id in the state may be that of another phone, until the install's own file was compared with this one.
            it.install.installId ?: if (it.install.isSettled) it.installId else null
        }
        val query = when {
            deviceId != null -> "device_id=${encodeQueryPart(deviceId)}"
            installId != null -> "install_id=${encodeQueryPart(installId)}"
            else -> return null
        }
        val request = ApiRequest("GET", "/api/v1/attribution?$query", "Failed to fetch attribution")
        val answer = try {
            core.api.report(request, generation)?.fromAdto(request) ?: return null
        } catch (e: AdtoError) {
            if (e.statusCode != 404) throw e
            // A page of something in between says nothing about the install.
            if (isFromElsewhere(e)) throw notFromAdto(request)
            // Only what was asked by the install's id is about that one. An answer from before a no changes nothing,
            // also when a yes came after it.
            if (deviceId == null && installId != null && e.code == "install_not_found") {
                core.line.run { if (it.canSend(generation)) it.install.recover(installId) }
            }
            return null
        }
        // An answer about something else would read as "no link led to this install".
        if (answer.body.bool("matched") == null) throw unreadable(request, answer.status, answer.requestId)
        val install = answer.body.toInstall()
        return core.line.run {
            if (!it.canSend(generation)) return@run null
            // While this install is still to be registered, the server can only speak of an earlier one on this phone.
            // And when there was an id and it is gone, it lost that install, and this answer is from before that.
            if (it.install.isSettled && installId == null && it.installId == null) {
                install.installId?.ifEmpty { null }?.let(it.state::setInstallId)
            }
            install
        }
    }

    private companion object {
        /** The app waits for the answer, and the install's own id is as good. */
        const val DEVICE_ID_WAIT_MS = 1500L
    }
}
