package app.adto.internal

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.adto.AdtoConversion
import app.adto.AdtoDiagnostics
import app.adto.AdtoError
import app.adto.AdtoInstall
import app.adto.AdtoLink
import app.adto.AdtoLinkClick
import app.adto.AdtoLinkRequest
import app.adto.AdtoLinkResolution
import app.adto.AdtoUser
import app.adto.device.ReferrerStatus

// What fills a slot until its real code is there: it sends nothing, keeps
// nothing and answers every call. Tests build their own on top of these.

private fun <T> Reply<T>.notBuilt() = failure(AdtoError(AdtoError.Type.UNKNOWN, "This version cannot do that yet"))

internal open class NoInstall : InstallSlot {
    override val installId: String? = null
    override val registeredThisProcess: Boolean = false
    override val isSettled: Boolean = false
    override fun collectionOn(cause: Cause) = Unit
    override fun collectionOff() = Unit
    override fun foreground() = Unit
    override fun retry(force: Boolean) = Unit
    override fun recover(lostInstallId: String) = Unit
    override suspend fun registeredBefore(): Boolean = false
    override suspend fun awaitBeforeEvents(generation: Int) = Unit
}

internal open class NoClaims : ClaimsSlot {
    override suspend fun referrers(timeoutMs: Long) = ReferrerAnswer(ReferrerStatus.NOT_AVAILABLE.wireName)
    override fun afterRegistered(outcome: RegisteredInstall, generation: Int) = Unit
    override fun lateClaimAtStart(generation: Int) = Unit
    override fun collectionOff() = Unit
}

internal open class NoLinks : LinkSlot {
    override fun arrive(url: String, source: LinkSource, receivedAtMs: Long, launchReferrer: String?) = Unit
    override fun noLaunchLink() = Unit
    override fun linksReady() = Unit
    override fun collectionOn(cause: Cause) = Unit
    override fun collectionOff() = Unit
    override fun listenerAdded(listener: Listeners.Listener<AdtoLinkClick>) = Unit
    override fun initialLink(reply: Reply<AdtoLinkClick?>) = reply.success(null)
    override fun handleUrl(url: String, reply: Reply<AdtoLinkClick?>) = reply.success(null)
    override fun createLink(request: AdtoLinkRequest, reply: Reply<AdtoLink>) = reply.notBuilt()
    override fun createReferralLink(customerId: String, campaign: String?, reply: Reply<AdtoLink>) = reply.notBuilt()
    override fun resolveLink(username: String, slug: String, reply: Reply<AdtoLinkResolution>) = reply.notBuilt()
}

internal open class NoLinkEntry : LinkEntrySlot {
    override fun activityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun newIntent(intent: Intent) = Unit
}

internal open class NoTelemetry : TelemetrySlot {
    override fun collectionOff() = Unit
    override fun identify(user: AdtoUser) = Unit
    override fun trackEvent(name: String, data: Map<String, Any?>?) = Unit
    override fun trackConversion(conversion: AdtoConversion) = Unit
    override fun trackScreenView(name: String, params: Map<String, Any?>?) = Unit
    override fun logout(reply: Reply<Unit>) = reply.success(Unit)
    override fun flush(reply: Reply<Unit>) = reply.success(Unit)
    override suspend fun sendBatch(batch: List<Map<String, Any?>>, generation: Int) = BatchOutcome.KEEP
}

internal open class NoReports : ReportsSlot {
    override fun attribution(reply: Reply<AdtoInstall?>) = reply.success(null)
    override fun diagnostics(startErrors: List<String>, reply: Reply<AdtoDiagnostics>) =
        reply.success(AdtoDiagnostics(startErrors, warnings = emptyList()))
}
