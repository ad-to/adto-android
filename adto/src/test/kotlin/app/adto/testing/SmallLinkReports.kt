package app.adto.testing

import app.adto.Adto
import app.adto.AdtoError
import app.adto.AdtoLinkClick
import app.adto.AdtoLinkResolution
import app.adto.internal.ApiRequest
import app.adto.internal.ArrivedLink
import app.adto.internal.Core
import app.adto.internal.LastOpen
import app.adto.internal.LinkName
import app.adto.internal.LinkPipeline
import app.adto.internal.LinkReports
import app.adto.internal.LinkUrl
import app.adto.internal.Wiring
import app.adto.internal.toLinkResolution
import app.adto.internal.validClickId
import kotlinx.coroutines.launch

/**
 * The least that a link tells the server: a click, unless it was tapped inside
 * the app, and an open. And it asks what the link is.
 */
internal class SmallLinkReports(private val core: Core) : LinkReports {
    override fun report(link: ArrivedLink, generation: Int) {
        val name = link.name!!
        val clickId = validClickId(LinkUrl.parse(link.url)?.parameter("adto_click"))
        val fields = mapOf("username" to name.username, "slug" to name.slug, "click_id" to clickId)
        if (!link.inApp) send("clicks", fields, generation) { }
        val previous = core.state.lastOpen
        val open = LastOpen(name.slug, clickId, link.receivedAtMs, core.serverClock.gapToRecordMs())
        core.state.setLastOpen(open)
        send("app-opens", fields, generation) { core.line.run { it.state.undoLastOpen(open, previous) } }
    }

    private fun send(path: String, fields: Map<String, Any?>, generation: Int, refused: suspend () -> Unit) {
        core.jobs.launch {
            try {
                core.api.report(ApiRequest("POST", "/api/v1/$path", "Failed to report a link", body = { fields }), generation)
            } catch (e: AdtoError) {
                if (e.statusCode == 404 || e.statusCode == 410) refused()
            }
        }
    }

    override suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int): AdtoLinkResolution? = core.api.report(
        ApiRequest("GET", "/api/v1/resolve/${name.username}/${name.slug}", "Failed to resolve a link", timeoutMs, signed = false),
        generation,
    )?.body?.toLinkResolution()

    companion object {
        /** The real links with these reports, and the server that knows every link. */
        fun harness(wiring: Wiring = Wiring(links = { LinkPipeline(it, SmallLinkReports(it)) })) = Harness(wiring).also {
            it.transport.answer("/api/v1/resolve/*", Fixtures.wire("resolution"))
        }
    }
}

/** The app's first screen, opened by [url]. */
internal fun Harness.openWith(url: String) = starts.started(starts.activityCreated(FakeAppStarts.link(url)))

/** A link while the app is open. */
internal fun Harness.tap(url: String) = starts.newIntent(FakeAppStarts.link(url))

/** What a new listener hears from now on. */
internal fun Harness.listen(): List<AdtoLinkClick> = mutableListOf<AdtoLinkClick>().also { heard -> Adto.addLinkClickListener { heard += it } }

internal val List<AdtoLinkClick>.slugs get() = map { it.slug }

/** The clicks and opens so far, as `clicks spring`. */
internal val Harness.reported: List<String>
    get() = transport.sent.filter { it.path in setOf("/api/v1/clicks", "/api/v1/app-opens") }
        .map { "${it.path.substringAfterLast('/')} ${it.json["slug"]}" }
