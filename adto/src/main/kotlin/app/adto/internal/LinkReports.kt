package app.adto.internal

import app.adto.AdtoCollection
import app.adto.AdtoError
import app.adto.AdtoLinkResolution
import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What a link tells the server and asks it. */
internal interface LinkReports {
    /**
     * On the line, once for each link that may be reported. It must not wait,
     * so it only starts what it sends, for work of [generation]. [link] has its
     * [name][ArrivedLink.name], with an empty account when nobody knows it.
     *
     * They come in the order the links arrived. While the account of one is
     * looked up, for 1.5 seconds at most, the newer ones wait for it.
     */
    fun report(link: ArrivedLink, generation: Int)

    /**
     * For jobs: what the server knows about a link, for work of [generation]: null after an opt-out.
     * The app waits for it, but not longer than [timeoutMs].
     */
    suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int): AdtoLinkResolution?
}

/**
 * Tells the server which links opened the app: a click, unless the link was
 * tapped inside the app, and an open. A report that fails is not sent again,
 * except at once when the phone's clock was wrong.
 */
internal class ServerLinkReports(private val core: Core) : LinkReports {
    private val device = core.parts.device
    private val log = core.parts.log
    private val collectsTier = core.config.collect.let { it == null || AdtoCollection.DEVICE_TIER in it }

    private class Opened(val number: Long, val open: LastOpen?)

    /**
     * The opens that events may name, by the number of their link: the last one, or one before it when the server
     * refuses that. Nothing older than one that the server did not refuse.
     */
    private val opens = mutableListOf<Opened>()

    override fun report(link: ArrivedLink, generation: Int) {
        val name = link.name ?: return
        val url = LinkUrl.parse(link.url) ?: return
        val clickId = validClickId(url.parameter("adto_click"))
        val open = LastOpen(name.slug, clickId, link.receivedAtMs, core.serverClock.gapToRecordMs())
        // Before anything is sent, so that an event right after the link names it.
        remember(open, link.number)
        if (!link.inApp) core.jobs.launch { sendClick(link, name, url, clickId, generation) }
        core.jobs.launch { sendOpen(name, open, generation) }
    }

    private suspend fun sendClick(link: ArrivedLink, name: LinkName, url: LinkUrl, clickId: String?, generation: Int) {
        val (deviceId, hardware) = core.untilOptOut(generation) {
            coroutineScope {
                val deviceId = async { read(READ_WAIT_MS) { core.deviceValues.deviceId(generation) } }
                val hardware = async { if (collectsTier) read(READ_WAIT_MS) { device.hardware() } else null }
                deviceId.await() to hardware.await()
            }
        } ?: return
        val request = ApiRequest(
            "POST",
            "/api/v1/clicks",
            "Failed to report the click of a link",
            body = {
                val now = core.parts.clock.wallMs()
                linkedMapOf(
                    "slug" to name.slug,
                    "click_id" to clickId,
                    "device_type" to "mobile",
                    "platform" to "android",
                    "is_mobile_app" to true,
                    "session_id" to "${now}_${Random.nextInt(10_000)}",
                    "language" to device.language(),
                    "os_version" to device.osVersion(),
                    "device_id" to deviceId,
                    "device_model" to hardware?.model,
                    "client_click_time" to IsoTime.write(link.receivedAtMs),
                    "launch_referrer" to link.launchReferrer,
                    "metadata" to mapOf("sdk_version" to SDK_VERSION, "timestamp" to IsoTime.write(now)),
                    // The rest of the address stays on the phone. The app can have put anything there.
                    "link_params" to url.pairs.filter { (key, _) -> key.startsWith("adto_") }.toMap().ifEmpty { null },
                ).filterValues { it != null } + url.pairs.filter { (key, _) -> key.startsWith("utm_") }
            },
        )
        try {
            core.api.report(request, generation)
        } catch (e: AdtoError) {
            log.debug { "The click of a link was not taken: ${e.forLog}" }
        }
    }

    private suspend fun sendOpen(name: LinkName, open: LastOpen, generation: Int) {
        val (deviceId, version) = core.untilOptOut(generation) {
            coroutineScope {
                val deviceId = async { read(READ_WAIT_MS) { core.deviceValues.deviceId(generation) } }
                val app = async { read(READ_WAIT_MS) { core.deviceValues.appInfo() } }
                deviceId.await() to app.await()?.versionName
            }
        } ?: return
        val request = ApiRequest(
            "POST",
            "/api/v1/app-opens",
            "Failed to report the open of a link",
            body = {
                buildMap {
                    if (open.clickId != null) put("click_id", open.clickId)
                    put("username", name.username)
                    put("slug", name.slug)
                    put("app_version", version)
                    put("os", "android")
                    if (deviceId != null) put("device_id", deviceId)
                    // An open does not wait for the install. The id in the state can still be that of the phone a
                    // backup came from; the install's own is known once somebody looked.
                    it.install.installId?.let { id -> put("install_id", id) }
                }
            },
        )
        try {
            // After a no the list is another one.
            core.api.report(request, generation) ?: return
        } catch (e: AdtoError) {
            log.debug { "The open of a link was not taken: ${e.forLog}" }
            // A page of something in between says nothing about the link.
            if (e.statusCode in NOT_LIVE && !isFromElsewhere(e)) return core.save { forget(open) }
        }
        core.save { settled(open) }
    }

    // --- the link that events name ---

    private fun remember(open: LastOpen, number: Long) {
        // A no made the state forget it, or it is from an earlier process.
        if (opens.lastOrNull()?.open !== core.state.lastOpen) {
            opens.clear()
            opens += Opened(0, core.state.lastOpen)
        }
        // However late a link is reported, it does not take the place of a newer one.
        val place = opens.indexOfLast { it.number < number } + 1
        opens.add(place, Opened(number, open))
        if (place == opens.lastIndex) core.state.setLastOpen(open)
    }

    /** The link is not live, so it opened nothing that counts, and the open before it stands again. */
    private fun forget(refused: LastOpen) {
        opens.removeAll { it.open === refused }
        core.state.undoLastOpen(refused, opens.lastOrNull()?.open)
    }

    /** The server will not refuse it any more, so no event will name an older one. */
    private fun settled(open: LastOpen) {
        // Not there after a no.
        val place = opens.indexOfFirst { it.open === open }
        repeat(place) { opens.removeAt(0) }
    }

    override suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int): AdtoLinkResolution? {
        val request = resolveRequest(name, timeoutMs)
        return core.api.report(request, generation)?.fromAdto(request)?.body?.toLinkResolution()
    }

    private companion object {
        /** The server does not know the link, or it is paused or over. */
        val NOT_LIVE = setOf(404, 410)
    }
}
