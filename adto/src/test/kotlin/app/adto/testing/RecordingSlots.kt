package app.adto.testing

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.adto.AdtoConversion
import app.adto.AdtoDiagnostics
import app.adto.AdtoInstall
import app.adto.AdtoLink
import app.adto.AdtoLinkClick
import app.adto.AdtoLinkRequest
import app.adto.AdtoLinkResolution
import app.adto.AdtoUser
import app.adto.internal.Cause
import app.adto.internal.LinkSource
import app.adto.internal.Listeners
import app.adto.internal.NoClaims
import app.adto.internal.NoInstall
import app.adto.internal.NoLinkEntry
import app.adto.internal.NoLinks
import app.adto.internal.NoReports
import app.adto.internal.NoTelemetry
import app.adto.internal.Reply
import app.adto.internal.Wiring
import java.util.Date

/** Fills every slot with one that writes down each call and answers it. Only the line writes in [calls]. */
internal class RecordingSlots {
    val calls = mutableListOf<String>()

    val click = AdtoLinkClick("https://demo.adto.app/spring", "spring", "demo", Date(FakeClock.START_MS))
    val install = AdtoInstall(matched = false, type = "organic")
    val link = AdtoLink(id = "1", slug = "spring", url = "https://demo.adto.app/spring", createdAt = Date(FakeClock.START_MS))
    val resolution = AdtoLinkResolution(
        id = "1", slug = "spring", url = "https://demo.adto.app/spring", type = "permanent", createdAt = Date(FakeClock.START_MS),
    )

    val wiring = Wiring(
        install = {
            object : NoInstall() {
                override fun collectionOn(cause: Cause) = record("install on $cause")
                override fun collectionOff() = record("install off")
                override fun foreground() = record("install foreground")
            }
        },
        claims = {
            object : NoClaims() {
                override fun collectionOff() = record("claims off")
            }
        },
        links = {
            object : NoLinks() {
                override fun arrive(url: String, source: LinkSource, receivedAtMs: Long, launchReferrer: String?) = record("arrive $source $url")
                override fun linksReady() = record("links ready")
                override fun collectionOn(cause: Cause) = record("links on $cause")
                override fun collectionOff() = record("links off")
                override fun listenerAdded(listener: Listeners.Listener<AdtoLinkClick>) = record("listenerAdded")
                override fun initialLink(reply: Reply<AdtoLinkClick?>) = answer("initialLink", reply, click)
                override fun handleUrl(url: String, reply: Reply<AdtoLinkClick?>) = answer("handleUrl $url", reply, click)
                override fun createLink(request: AdtoLinkRequest, reply: Reply<AdtoLink>) = answer("createLink ${request.slug}", reply, link)
                override fun createReferralLink(customerId: String, campaign: String?, reply: Reply<AdtoLink>) =
                    answer("createReferralLink $customerId $campaign", reply, link)
                override fun resolveLink(username: String, slug: String, reply: Reply<AdtoLinkResolution>) =
                    answer("resolveLink $username/$slug", reply, resolution)
            }
        },
        telemetry = {
            object : NoTelemetry() {
                override fun collectionOff() = record("telemetry off")
                override fun identify(user: AdtoUser) = record("identify ${user.customerId}")
                override fun trackEvent(name: String, data: Map<String, Any?>?) = record("event $name $data")
                override fun trackConversion(conversion: AdtoConversion) = record("conversion ${conversion.revenue}")
                override fun trackScreenView(name: String, params: Map<String, Any?>?) = record("screen $name $params")
                override fun logout(reply: Reply<Unit>) = answer("logout", reply, Unit)
                override fun flush(reply: Reply<Unit>) = answer("flush", reply, Unit)
            }
        },
        reports = {
            object : NoReports() {
                override fun attribution(reply: Reply<AdtoInstall?>) = answer("attribution", reply, install)
                override fun diagnostics(startErrors: List<String>, reply: Reply<AdtoDiagnostics>) =
                    answer("diagnostics", reply, AdtoDiagnostics(startErrors, listOf("a warning")))
            }
        },
        linkEntry = { line, parts ->
            object : NoLinkEntry() {
                override fun activityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    val url = activity.intent.dataString ?: return
                    if (savedInstanceState == null) line.post { it.links.arrive(url, LinkSource.LAUNCH, parts.clock.wallMs(), null) }
                }

                override fun newIntent(intent: Intent) {
                    val url = intent.dataString ?: return
                    line.post { it.links.arrive(url, LinkSource.SYSTEM, parts.clock.wallMs(), null) }
                }
            }
        },
    )

    private fun record(call: String) {
        calls += call
    }

    private fun <T> answer(call: String, reply: Reply<T>, value: T) {
        record(call)
        reply.success(value)
    }
}
