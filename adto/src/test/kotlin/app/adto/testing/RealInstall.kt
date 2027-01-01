package app.adto.testing

import app.adto.device.StateFile
import app.adto.internal.ClaimsSlot
import app.adto.internal.Core
import app.adto.internal.Json
import app.adto.internal.LateClaims
import app.adto.internal.LinkPipeline
import app.adto.internal.LinkSlot
import app.adto.internal.Wiring

internal const val INSTALLS = "/api/v1/app-installs"
internal const val EVENTS = "/api/v1/events"
internal const val PING = "/api/v1/device-ping"

/** The id in the server's answer to a registration. */
internal const val INSTALL_ID = "00000002-0000-4000-8000-000000000000"

/** The SDK as it is, but for [links] and [claims], and a server that takes every install. */
internal fun installHarness(links: (Core) -> LinkSlot = { LinkPipeline(it) }, claims: (Core) -> ClaimsSlot = { LateClaims(it) }) =
    Harness(Wiring(claims = claims, links = links)).apply {
        transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic"))
        transport.answer("$INSTALLS/*", CLAIM_TAKEN)
        transport.answer("/api/v1/sdk-config", Fixtures.wire("sdk-config"))
    }

/** The bodies of the registrations that were sent in this process. */
internal val Harness.installs get() = transport.sentTo(INSTALLS).map { it.json }

/** What is saved about the registration. */
internal val Harness.savedInstall get() = storage.text(StateFile.INSTALL)?.let(Json::readObject)

/** The start, and the first screen. */
internal fun Harness.open() {
    start()
    starts.open()
    settle()
}

/** The app's process ends, and the user opens the app again. */
internal fun Harness.reopen() {
    relaunch()
    starts.open()
    settle()
}

internal const val CLAIM = "$INSTALLS/$INSTALL_ID/claim"

/** The server's answer to a claim that changes nothing. As every verdict, it names the install. */
internal const val CLAIM_TAKEN = """{"matched":false,"type":"organic","install_id":"$INSTALL_ID","claim":"unchanged"}"""

/** The claims that were sent in this process. */
internal val Harness.claims get() = transport.sent.filter { it.path.endsWith("/claim") }

/** An earlier process registered the install, and [more] is what it saved about the referrer. */
internal fun Harness.registeredEarlier(id: String = INSTALL_ID, more: String = """"referrer_claimed":false,"referrer_status":"timeout","referrer_launches":0""") {
    storage.put(
        StateFile.INSTALL,
        """{"v":2,"status":"tracked","install_attempt_id":"attempt-1","attempt":3,"created_at":"2026-12-24T10:00:00Z","install_id":"$id",$more}""",
    )
}
