package app.adto.testing

import app.adto.Adto
import app.adto.AdtoLinkClick

internal const val CLICKS = "/api/v1/clicks"
internal const val OPENS = "/api/v1/app-opens"

/** The SDK as it is, and a server that knows every link. */
internal fun linkHarness() = Harness().apply { transport.answer("/api/v1/resolve/*", Fixtures.wire("resolution")) }

/** The app's first screen, opened by [url]. */
internal fun Harness.openWith(url: String) = starts.started(starts.activityCreated(FakeAppStarts.link(url)))

/** A link while the app is open. */
internal fun Harness.tap(url: String) = starts.newIntent(FakeAppStarts.link(url))

/** What a new listener hears from now on. */
internal fun Harness.listen(): List<AdtoLinkClick> = mutableListOf<AdtoLinkClick>().also { heard -> Adto.addLinkClickListener { heard += it } }

internal val List<AdtoLinkClick>.slugs get() = map { it.slug }

/** The clicks and opens so far, as `clicks spring`. */
internal val Harness.reported: List<String>
    get() = transport.sent.filter { it.path == CLICKS || it.path == OPENS }
        .map { "${it.path.substringAfterLast('/')} ${it.json["slug"]}" }
