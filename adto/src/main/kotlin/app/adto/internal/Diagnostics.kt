package app.adto.internal

import app.adto.AdtoEnvironment
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** Compares the app with what the dashboard has about it, as far as the SDK knows that. For a job. Sends nothing. */
internal class Diagnostics(private val core: Core) {
    private val config = core.config
    private val device = core.parts.device

    /** What the SDK knows at one moment. Made on the line. */
    private class Known(core: Core) {
        val choiceUnknown = core.state.unreadable
        val settings = core.settings.current

        /** For the log: `AdtoDiagnostics` has only what is wrong. Names nobody. */
        val inWords = listOf(
            SDK_IDENTITY,
            when {
                choiceUnknown -> "collection is off, because the saved choice cannot be read"
                core.enabled -> "collection is on"
                core.denied -> "collection is off, because the app called setEnabled(false)"
                else -> "collection is off until the app calls setEnabled(true)"
            },
            if (core.installId == null) "no registered install is known" else "the install is registered",
            if (settings == null) "no settings from the server" else "the settings are from the server",
        ).joinToString()
    }

    /** What is wrong, in words for the app's developer. No wait here is long: what is not known in time is not compared. */
    suspend fun warnings(): List<String> {
        // Right after the first screen the answer is only a moment away.
        core.line.run { it.settings.onItsWay }?.let { withTimeoutOrNull(SETTINGS_WAIT_MS) { it.await() } }
        val known = core.line.run(::Known)
        val warnings = buildList {
            if (known.choiceUnknown) add("Collection is off: the saved choice could not be read.")
            if (known.settings == null) add(NO_SETTINGS) else compare(known.settings)
        }
        core.parts.log.debug { "Diagnostics: ${known.inWords}, ${warnings.size} warnings" }
        return warnings
    }

    private suspend fun MutableList<String>.compare(settings: SdkSettings) = coroutineScope {
        val packageName = async { inTime { core.deviceValues.appInfo().packageName } }
        val appLinks = async { inTime { device.domainVerification() } }

        val expected = config.environment
        if (expected != null && expected != settings.environment) {
            add("This build expects a ${expected.word} key, but its key belongs to the ${settings.environment.word} environment.")
        } else if (expected == null && settings.environment == AdtoEnvironment.TEST && device.isReleaseBuild()) {
            add("A release build with a test environment key: its installs and events stay out of your live numbers.")
        }
        val here = packageName.await()
        val inDashboard = settings.androidPackage?.ifEmpty { null }
        if (here != null && inDashboard != null && here != inDashboard) add("The dashboard has package $inDashboard, this build is $here.")
        for (domain in settings.linkHosts) {
            // Known without the server: listed by the app, or under AdTo's own domain.
            if (parseAdtoUrl("https://$domain/slug", config.apiUrl, config.linkRoot, config.linkDomains) != null) continue
            add(
                "The link domain $domain is not in AdtoConfig.linkDomains: its links can be dropped at the first launch, " +
                    "until the SDK has the settings from the server.",
            )
        }
        val states = appLinks.await() ?: return@coroutineScope
        for (domain in settings.linkHosts) appLinkProblem(domain, states[domain])?.let(::add)
    }

    /** Null when the phone takes longer. The read is a job of its own, because one that is stuck may not end with the wait for it. */
    private suspend fun <T> inTime(read: suspend () -> T): T? {
        val reading = core.jobs.async { read() }
        try {
            return withTimeoutOrNull(READ_WAIT_MS) { reading.await() }
        } finally {
            reading.cancel()
        }
    }

    private fun appLinkProblem(domain: String, state: String?): String? = when (state) {
        "verified" -> null
        null -> "Android App Links: $domain is not declared in the manifest intent filter."
        "selected" -> "Android App Links: $domain is not verified. Its links open this app only because the user chose that in the phone's settings."
        else -> "Android App Links: $domain is not verified, so its links open the browser. Android checks it shortly after each " +
            "install, but only if the intent filter in the manifest has android:autoVerify=\"true\"."
    }

    private val AdtoEnvironment.word get() = if (this == AdtoEnvironment.TEST) "test" else "live"

    private companion object {
        const val SETTINGS_WAIT_MS = 2500L

        const val NO_SETTINGS = "The app could not be compared with the dashboard: the SDK has no settings from the server yet. " +
            "It asks for them after the first screen, while collection is on."
    }
}
