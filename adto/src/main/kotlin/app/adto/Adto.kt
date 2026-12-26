package app.adto

import android.content.Context
import android.content.Intent
import app.adto.internal.Sdk
import app.adto.internal.eventMetadata
import app.adto.internal.orNull
import app.adto.internal.screenParams
import app.adto.internal.unlessNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * AdTo for Android. Every function can be called from any thread, returns at
 * once or suspends, and works in the order of the calls.
 */
public object Adto {
    /** Tests put their own here. */
    @Volatile
    internal var sdk: Sdk = Sdk()

    /** Starts the SDK. Call once in `Application.onCreate`. Returns at once and never throws; problems show in [diagnostics]. */
    @JvmStatic
    public fun initialize(context: Context, config: AdtoConfig) {
        sdk.initialize(context, config)
    }

    /**
     * Turns collection on or off and saves the choice. Throws [AdtoError] if an
     * opt-out could not be saved or finished, or if a yes could not delete the
     * events from before it. While the app keeps running, the SDK tries that
     * again when the user comes back to it.
     *
     * A yes also fails while an earlier opt-out is not finished. Then only the
     * opt-out is tried again: call `setEnabled(true)` again later. Cancelling the
     * caller does not take the choice back.
     */
    @JvmStatic
    @JvmSynthetic
    public suspend fun setEnabled(enabled: Boolean) {
        sdk.ask { core, reply -> core.setEnabled(enabled, reply) }
    }

    /** Turns collection on or off and saves the choice. [completion] gets an error where the other `setEnabled` throws one. */
    @JvmStatic
    public fun setEnabled(enabled: Boolean, completion: AdtoCompletion?) {
        sdk.ask(completion?.asCallback()) { core, reply -> core.setEnabled(enabled, reply) }
    }

    /** Whether collection is on now. */
    @JvmStatic
    @JvmSynthetic
    public suspend fun isEnabled(): Boolean = sdk.askOr(false) { core, reply -> reply.success(core.enabled) }

    /** Whether collection is on now. */
    @JvmStatic
    public fun isEnabled(callback: AdtoCallback<Boolean>) {
        sdk.askOr(false, callback) { core, reply -> reply.success(core.enabled) }
    }

    /**
     * Names the signed-in customer. A repeat with the same values sends nothing,
     * except the first one after `setEnabled(true)` turned collection on: what
     * was reported before that may be too old to be sent.
     */
    @JvmStatic
    public fun identify(user: AdtoUser) {
        // No customer is not a logout.
        if (orNull(user)?.customerId == null) return sdk.calledWithNull("identify")
        sdk.post { it.telemetry.identify(user) }
    }

    /** Forgets the customer, then sends what is queued. Completes when that send has ended. */
    @JvmStatic
    @JvmSynthetic
    public suspend fun logout() {
        sdk.askOr(Unit) { core, reply -> core.telemetry.logout(reply) }
    }

    /** Forgets the customer, then sends what is queued. Completes when that send has ended, and never with an error. */
    @JvmStatic
    public fun logout(completion: AdtoCompletion?) {
        sdk.askOr(Unit, completion?.asCallback()) { core, reply -> core.telemetry.logout(reply) }
    }

    /**
     * Records a custom event. [data] may hold strings, numbers, booleans, dates,
     * enums, lists and maps; anything else is left out. It is copied before
     * this returns. An event whose data is too large is not sent at all.
     */
    @JvmStatic
    @JvmOverloads
    public fun trackEvent(name: String, data: Map<String, Any?>? = null) {
        if (orNull(name) == null) return sdk.calledWithNull("trackEvent")
        val copy = eventMetadata(data)
        sdk.post { it.telemetry.trackEvent(name, copy) }
    }

    /** Records a purchase, renewal or refund. */
    @JvmStatic
    public fun trackConversion(conversion: AdtoConversion) {
        if (orNull(conversion) == null) return sdk.calledWithNull("trackConversion")
        sdk.post { it.telemetry.trackConversion(conversion) }
    }

    /** Records that a screen was shown. [params] may hold strings, numbers and booleans. */
    @JvmStatic
    @JvmOverloads
    public fun trackScreenView(name: String, params: Map<String, Any?>? = null) {
        if (orNull(name) == null) return sdk.calledWithNull("trackScreenView")
        val copy = screenParams(params)
        sdk.post { it.telemetry.trackScreenView(name, copy) }
    }

    /** Sends queued events now. */
    @JvmStatic
    @JvmSynthetic
    public suspend fun flush() {
        sdk.askOr(Unit) { core, reply -> core.telemetry.flush(reply) }
    }

    /** Sends queued events now. Completes when that send has ended, and never with an error. */
    @JvmStatic
    public fun flush(completion: AdtoCompletion?) {
        sdk.askOr(Unit, completion?.asCallback()) { core, reply -> core.telemetry.flush(reply) }
    }

    /**
     * Links that open the app. A link that arrived up to 60 seconds before the
     * first collector goes to that collector only.
     */
    @JvmStatic
    public val linkClicks: Flow<AdtoLinkClick> = flow {
        val sdk = sdk
        emitAll(sdk.audience.links.asFlow { listener -> sdk.postIfStarted { it.linkListenerAdded(listener) } })
    }

    /** Links that open the app, on the main thread. The same as [linkClicks]. */
    @JvmStatic
    public fun addLinkClickListener(listener: AdtoListener<AdtoLinkClick>): AdtoCancellable {
        if (orNull(listener) == null) return AdtoCancellable { }
        val sdk = sdk
        return sdk.audience.links.add(listener) { added -> sdk.postIfStarted { it.linkListenerAdded(added) } }
    }

    /** Call from `Activity.onNewIntent`. Launch links need no call. */
    @JvmStatic
    public fun onNewIntent(intent: Intent?) {
        sdk.linkEntry?.newIntent(intent ?: return)
    }

    /**
     * The link that started the app, or null. The answer can take until the app
     * has shown its first screen, so do not wait for it before you show one.
     */
    @JvmStatic
    @JvmSynthetic
    public suspend fun getInitialLink(): AdtoLinkClick? = sdk.askOr(null) { core, reply -> core.links.initialLink(reply) }

    /**
     * The link that started the app, or null. The answer can take until the app
     * has shown its first screen, so do not wait for it before you show one.
     */
    @JvmStatic
    public fun getInitialLink(callback: AdtoCallback<AdtoLinkClick?>) {
        sdk.askOr(null, callback) { core, reply -> core.links.initialLink(reply) }
    }

    /**
     * A link the user tapped inside the app: counted as an open, not as a
     * click. Null if it is not an AdTo link. Your link listeners get it too,
     * with `inApp` set: open its screen in one of the two places only. The
     * answer can take until the app has shown its first screen, so do not wait
     * for it before you show one. At most 50 links wait for that or for the
     * account's settings. One more takes the place of the oldest, which is then
     * answered with null although it is an AdTo link.
     */
    @JvmStatic
    @JvmSynthetic
    public suspend fun handleUrl(url: String): AdtoLinkClick? =
        sdk.askOr(null, unlessNull(url) { core, reply -> core.links.handleUrl(url, reply) })

    /**
     * A link the user tapped inside the app: counted as an open, not as a
     * click. Null if it is not an AdTo link. Your link listeners get it too,
     * with `inApp` set: open its screen in one of the two places only. The
     * answer can take until the app has shown its first screen, so do not wait
     * for it before you show one. At most 50 links wait for that or for the
     * account's settings. One more takes the place of the oldest, which is then
     * answered with null although it is an AdTo link.
     */
    @JvmStatic
    public fun handleUrl(url: String, callback: AdtoCallback<AdtoLinkClick?>) {
        sdk.askOr(null, callback, unlessNull(url) { core, reply -> core.links.handleUrl(url, reply) })
    }

    /**
     * The server's answer about this install, with the deferred link if there
     * is one. A new collector first gets the current answer.
     */
    @JvmStatic
    public val installs: Flow<AdtoInstall> = flow {
        val sdk = sdk
        emitAll(sdk.audience.installs.asFlow { listener -> sdk.postIfStarted { it.installListenerAdded(listener) } })
    }

    /** The server's answer about this install, on the main thread. The same as [installs]. */
    @JvmStatic
    public fun addInstallListener(listener: AdtoListener<AdtoInstall>): AdtoCancellable {
        if (orNull(listener) == null) return AdtoCancellable { }
        val sdk = sdk
        return sdk.audience.installs.add(listener) { added -> sdk.postIfStarted { it.installListenerAdded(added) } }
    }

    /** The last answer of [installs] in this process. */
    @JvmStatic
    public val currentInstall: AdtoInstall? get() = sdk.audience.currentInstall

    /**
     * The install's attribution, from memory or the server. Null if the server
     * knows no install. While collection is off the server is not asked, so it is
     * null unless this process has the answer already. Needs no screen.
     *
     * It does not wait for the registration: until the install is registered this is
     * null, or the answer about an earlier install on this phone. At the first launch
     * use [addInstallListener] or [currentInstall].
     *
     * Fails with an [AdtoError] when the server cannot be reached, refuses, or gives
     * an answer that cannot be read, and when the SDK has not started.
     */
    @JvmStatic
    @JvmSynthetic
    public suspend fun getAttributionData(): AdtoInstall? = sdk.ask { core, reply -> core.attribution(reply) }

    /**
     * The install's attribution, from memory or the server. Null if the server
     * knows no install. While collection is off the server is not asked, so it is
     * null unless this process has the answer already. Needs no screen.
     *
     * It does not wait for the registration: until the install is registered this is
     * null, or the answer about an earlier install on this phone. At the first launch
     * use [addInstallListener] or [currentInstall].
     *
     * Fails with an [AdtoError] when the server cannot be reached, refuses, or gives
     * an answer that cannot be read, and when the SDK has not started.
     */
    @JvmStatic
    public fun getAttributionData(callback: AdtoCallback<AdtoInstall?>) {
        sdk.ask(callback) { core, reply -> core.attribution(reply) }
    }

    /** Creates a link. Needs a key that may create links (`links:write`), else it fails with status 403. */
    @JvmStatic
    @JvmSynthetic
    public suspend fun createLink(request: AdtoLinkRequest): AdtoLink =
        sdk.ask(unlessNull(orNull(request)?.slug) { core, reply -> core.links.createLink(request, reply) })

    /** Creates a link. Needs a key that may create links (`links:write`), else it fails with status 403. */
    @JvmStatic
    public fun createLink(request: AdtoLinkRequest, callback: AdtoCallback<AdtoLink>) {
        sdk.ask(callback, unlessNull(orNull(request)?.slug) { core, reply -> core.links.createLink(request, reply) })
    }

    /**
     * The link a customer invites others with: made at the first call, the same one at every later call.
     * Each customer has one, so the campaign counts only at the first.
     */
    @JvmStatic
    @JvmSynthetic
    public suspend fun createReferralLink(customerId: String, campaign: String? = null): AdtoLink =
        sdk.ask(unlessNull(customerId) { core, reply -> core.links.createReferralLink(customerId, campaign, reply) })

    /**
     * The link a customer invites others with: made at the first call, the same one at every later call.
     * Each customer has one, so the campaign counts only at the first.
     */
    @JvmStatic
    public fun createReferralLink(customerId: String, campaign: String?, callback: AdtoCallback<AdtoLink>) {
        sdk.ask(callback, unlessNull(customerId) { core, reply -> core.links.createReferralLink(customerId, campaign, reply) })
    }

    /** What AdTo knows about a link. */
    @JvmStatic
    @JvmSynthetic
    public suspend fun resolveLink(username: String, slug: String): AdtoLinkResolution =
        sdk.ask(unlessNull(username, slug) { core, reply -> core.links.resolveLink(username, slug, reply) })

    /** What AdTo knows about a link. */
    @JvmStatic
    public fun resolveLink(username: String, slug: String, callback: AdtoCallback<AdtoLinkResolution>) {
        sdk.ask(callback, unlessNull(username, slug) { core, reply -> core.links.resolveLink(username, slug, reply) })
    }

    /**
     * What is set up wrongly: start errors, key, package, link domains. Never
     * fails and sends nothing, so it works with collection off too. It compares
     * the app with the settings that the SDK last got from the server, and says
     * so when there are none: the SDK asks for them after the first screen.
     */
    @JvmStatic
    @JvmSynthetic
    public suspend fun diagnostics(): AdtoDiagnostics {
        val sdk = sdk
        return sdk.askOr(sdk.startReport()) { core, reply -> core.diagnostics(reply) }
    }

    /**
     * What is set up wrongly: start errors, key, package, link domains. Never
     * fails and sends nothing, so it works with collection off too. It compares
     * the app with the settings that the SDK last got from the server, and says
     * so when there are none: the SDK asks for them after the first screen.
     */
    @JvmStatic
    public fun diagnostics(callback: AdtoCallback<AdtoDiagnostics>) {
        val sdk = sdk
        sdk.askOr(sdk.startReport(), callback) { core, reply -> core.diagnostics(reply) }
    }
}
