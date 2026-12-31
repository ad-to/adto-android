package app.adto.internal

import app.adto.AdtoError
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Tells the server once a day that this phone uses the app: it counts who comes back. Only with the device tier, because it names the phone. */
internal class DevicePing(private val core: Core) {
    /** On the line. */
    fun send() {
        if (core.state.pingDay == today()) return
        val generation = core.generation
        core.jobs.launch {
            val deviceId = core.deviceValues.deviceId(generation) ?: return@launch
            val version = core.untilOptOut(generation) { withTimeoutOrNull(APP_INFO_WAIT_MS) { core.deviceValues.appInfo() } }?.versionName
            val request = ApiRequest(
                "POST",
                "/api/v1/device-ping",
                "Failed to send the daily ping",
                accept = (200..299).toSet(),
                // The next start is soon enough.
                resend = false,
                body = { mapOf("device_id" to deviceId, "app_version" to version, "os" to "android").filterValues { it != null } },
            )
            try {
                core.api.report(request, generation)?.fromAdto(request) ?: return@launch
            } catch (e: AdtoError) {
                core.parts.log.debug { "The daily ping was not taken: ${e.forLog}" }
                return@launch
            }
            // The server counts its own days, and this answer may have been the first to tell the time.
            core.save { it.state.setPingDay(today()) }
        }
    }

    private fun today() = IsoTime.write(core.serverClock.nowMs()).take("2026-12-25".length)
}
