package app.adto

import app.adto.device.StateFile
import app.adto.internal.Json
import app.adto.internal.SDK_IDENTITY
import app.adto.internal.TransportFailure
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.installHarness
import app.adto.testing.open
import app.adto.testing.reopen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What `diagnostics()` says is wrong, and that it sends and changes nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiagnosticsTests {
    private val noSettings = "The app could not be compared with the dashboard: the SDK has no settings from the server yet. " +
        "It asks for them after the first screen, while collection is on."

    /** As the server's sample settings have it. */
    private val hosts = listOf("go.acme.app", "acme.adto.app")
    private val good = Harness.config().linkDomains(listOf(" GO.acme.app. ")).build()

    /** An app that is as the sample says, but for [settings] in the dashboard. */
    private fun app(settings: Map<String, Any?> = emptyMap()) = installHarness().apply {
        transport.answer("/api/v1/sdk-config", Json.write(Json.readObject(Fixtures.wire("sdk-config"))!! + settings))
        device.appInfoValue = device.appInfoValue.copy(packageName = "com.example.testapp")
        device.domainVerificationValue = hosts.associateWith { "verified" }
    }

    /** One that asked the server for its settings. */
    private fun opened(config: AdtoConfig = good, settings: Map<String, Any?> = emptyMap()) = app(settings).apply {
        start(config)
        starts.open()
        settle()
    }

    /** Asks, and checks that nothing left the phone and nothing on it changed. */
    private fun ask(h: Harness): AdtoDiagnostics {
        h.settle()
        val requests = h.transport.sent.size
        val files = h.storage.files.toMap()
        val found = h.now { Adto.diagnostics() }
        h.settle()
        assertEquals("it sends nothing", requests, h.transport.sent.size)
        assertEquals("it saves nothing", files, h.storage.files.toMap())
        return found
    }

    @Test
    fun `an app that is set up right is ok`() {
        val found = ask(opened())
        assertEquals(AdtoDiagnostics(emptyList(), emptyList()), found)
        assertTrue(found.isOk)
    }

    @Test
    fun `what the dashboard does not have is not compared`() {
        for (name in listOf(null, "")) {
            val h = opened(settings = mapOf("android_package" to name, "link_hosts" to emptyList<String>()))
            h.device.domainVerificationValue = emptyMap()
            assertEquals(emptyList<String>(), ask(h).warnings)
        }
    }

    // --- each warning ---

    @Test
    fun `another package than the dashboard has`() {
        val h = app().apply { device.appInfoValue = device.appInfoValue.copy(packageName = "com.example.dev") }
        h.start(good)
        h.starts.open()
        assertEquals(listOf("The dashboard has package com.example.testapp, this build is com.example.dev."), ask(h).warnings)
    }

    @Test
    fun `a link domain that the app does not list, except AdTo's own`() {
        val h = opened(Harness.config().linkDomains(listOf("links.acme.app")).build())
        val expected = "The link domain go.acme.app is not in AdtoConfig.linkDomains: its links can be dropped at the first launch, " +
            "until the SDK has the settings from the server."
        assertEquals(listOf(expected), ask(h).warnings)
    }

    @Test
    fun `a link domain that Android does not open in the app`() {
        val h = opened()
        val notVerified = "is not verified, so its links open the browser. Android checks it shortly after each install, " +
            "but only if the intent filter in the manifest has android:autoVerify=\"true\"."
        val texts = mapOf(
            null to "is not declared in the manifest intent filter.",
            "none" to notVerified,
            "1024" to notVerified,
            "selected" to "is not verified. Its links open this app only because the user chose that in the phone's settings.",
        )
        for ((state, text) in texts) {
            h.device.domainVerificationValue = mapOf("other.example.com" to "none", "acme.adto.app" to "verified") +
                (state?.let { mapOf("go.acme.app" to it) }.orEmpty())
            assertEquals(listOf("Android App Links: go.acme.app $text"), ask(h).warnings)
        }
        h.device.domainVerificationValue = emptyMap()
        assertEquals("each of them", 2, ask(h).warnings.size)
        // Below Android 12.
        h.device.domainVerificationValue = null
        assertEquals(emptyList<String>(), ask(h).warnings)
    }

    @Test
    fun `a key of the other environment`() {
        val expectsTest = "This build expects a test key, but its key belongs to the live environment."
        val expectsLive = "This build expects a live key, but its key belongs to the test environment."
        val release = "A release build with a test environment key: its installs and events stay out of your live numbers."
        fun check(expected: AdtoEnvironment?, key: String, releaseBuild: Boolean, warning: String?) {
            val config = Harness.config().linkDomains(hosts).environment(expected).build()
            val h = opened(config, mapOf("environment" to key))
            h.device.releaseBuild = releaseBuild
            assertEquals("$expected $key $releaseBuild", listOfNotNull(warning), ask(h).warnings)
        }
        for (releaseBuild in listOf(false, true)) {
            check(null, "live", releaseBuild, null)
            check(null, "test", releaseBuild, if (releaseBuild) release else null)
            check(AdtoEnvironment.LIVE, "live", releaseBuild, null)
            check(AdtoEnvironment.LIVE, "test", releaseBuild, expectsLive)
            check(AdtoEnvironment.TEST, "test", releaseBuild, null)
            check(AdtoEnvironment.TEST, "live", releaseBuild, expectsTest)
        }
    }

    // --- when it is asked ---

    @Test
    fun `without settings it says that nothing was compared`() {
        val background = app()
        background.start(good)
        assertEquals("before the first screen", listOf(noSettings), ask(background).warnings)

        val waiting = app()
        waiting.start(Harness.config().enabled(false).build())
        waiting.starts.open()
        assertEquals("before a yes", listOf(noSettings), ask(waiting).warnings)
        assertEquals(emptyList<String>(), waiting.transport.paths)

        val offline = app()
        offline.transport.fail("/api/v1/sdk-config", TransportFailure.DNS)
        offline.start(good)
        offline.starts.open()
        assertEquals("without a connection", listOf(noSettings), ask(offline).warnings)
    }

    @Test
    fun `settings that are on their way are waited for, but not for long`() {
        val h = app()
        h.device.domainVerificationValue = null
        val answer = h.transport.hold("/api/v1/sdk-config")
        h.start(Harness.config().build())
        h.starts.open()
        h.settle()
        val first = h.call { Adto.diagnostics() }
        h.advance(2499)
        assertFalse(first.isDone)
        h.advance(1)
        assertEquals(listOf(noSettings), first.result.warnings)

        val second = h.call { Adto.diagnostics() }
        h.advance(1000)
        assertFalse(second.isDone)
        answer.release()
        h.settle()
        assertEquals("they are compared", listOf(true), second.result.warnings.map { "is not in AdtoConfig.linkDomains" in it })
        assertEquals(1, h.transport.sentTo("/api/v1/sdk-config").size)
    }

    @Test
    fun `settings that are on their way at a no are not waited for`() {
        val h = app()
        h.transport.hold("/api/v1/sdk-config")
        h.start(good)
        h.starts.open()
        h.settle()
        h.setEnabled(false)
        assertEquals(listOf(noSettings), ask(h).warnings)
        h.setEnabled(true)
        h.settle()
        val waits = h.call { Adto.diagnostics() }
        h.settle()
        assertFalse("the yes asks again", waits.isDone)
    }

    @Test
    fun `with the settings of an earlier launch it needs neither a yes nor a screen`() {
        val h = opened()
        h.device.domainVerificationValue = mapOf("acme.adto.app" to "verified")
        h.setEnabled(false)
        val afterANo = ask(h).warnings
        assertEquals(1, afterANo.size)
        h.relaunch()
        assertEquals(afterANo, ask(h).warnings)
        assertEquals(emptyList<String>(), h.transport.paths)
    }

    @Test
    fun `a choice that cannot be read is said`() {
        val h = opened()
        h.end()
        h.storage.put(StateFile.SDK_STATE, "")
        h.start()
        assertEquals(listOf("Collection is off: the saved choice could not be read."), ask(h).warnings)
        h.setEnabled(true)
        assertEquals(emptyList<String>(), ask(h).warnings)
    }

    @Test
    fun `after a start that failed there are only its errors`() {
        val h = app()
        h.start(AdtoConfig.Builder("").build())
        assertEquals(AdtoDiagnostics(listOf("The API key is empty. AdTo did not start."), emptyList()), ask(h))
    }

    @Test
    fun `before the start it says that the SDK is not started, and after it no more`() {
        val h = app()
        val early = ask(h)
        assertEquals(AdtoDiagnostics(listOf("Adto is not initialized. Call initialize() first."), emptyList()), early)
        assertFalse(early.isOk)
        h.start(good)
        assertEquals(emptyList<String>(), ask(h).startErrors)
    }

    @Test
    fun `a phone that does not answer is not waited for long, and a no does not end it`() {
        val h = opened(Harness.config().build())
        val all = ask(h).warnings
        assertEquals(1, all.size)
        for (read in listOf("appInfo", "domainVerification")) h.device.hold(read)
        h.relaunch()
        val found = h.call { Adto.diagnostics() }
        h.settle()
        h.setEnabled(false)
        h.advance(1499)
        assertFalse(found.isDone)
        h.advance(1)
        assertEquals("the rest is compared all the same", all, found.result.warnings)
        assertTrue("the read is taken back", "domainVerification" in h.device.cancelled)
    }

    @Test
    fun `reads that never end hold it only until their limit, also while the stores are stuck`() {
        val h = opened(Harness.config().build())
        val all = ask(h).warnings
        h.storage.put(StateFile.INSTALL, h.storage.text(StateFile.INSTALL)!!.replace("\"referrer_claimed\":true", "\"referrer_claimed\":false"))
        h.device.stuck += listOf("appInfo", "domainVerification", "storeReferrers")
        h.reopen()
        h.advance(10_000)
        assertTrue("the stores are asked", "storeReferrers" in h.device.reads)
        repeat(2) {
            val found = h.call { Adto.diagnostics() }
            h.advance(1500)
            assertEquals(all, found.result.warnings)
        }
    }

    @Test
    fun `a read that breaks is said, and does not reach the app`() {
        for (read in listOf("appInfo", "domainVerification")) {
            val h = opened()
            h.device.failures[read] = IllegalStateException("about com.example.testapp")
            h.relaunch()
            h.start()
            val found = ask(h)
            assertFalse(read, found.isOk)
            assertEquals("the start errors stay", listOf("Adto.initialize was called again. Only the first call counts."), found.startErrors)
            val warning = "The check could not be finished: something went wrong inside the SDK (IllegalStateException)."
            assertEquals(read, listOf(warning), found.warnings)
            assertTrue("The check of diagnostics() failed: IllegalStateException" in h.log.debugged)
        }
    }

    // --- the log ---

    @Test
    fun `the debug log says how the SDK is, and names nobody`() {
        val h = app()
        h.device.domainVerificationValue = emptyMap()
        fun state(): String {
            ask(h)
            return h.log.debugged.last { it.startsWith("Diagnostics") }
        }
        val sdk = "Diagnostics: $SDK_IDENTITY"
        h.start(Harness.config().enabled(false).build())
        assertEquals("$sdk, collection is off until the app calls setEnabled(true), no registered install is known, no settings from the server, 1 warnings", state())
        h.setEnabled(true)
        h.starts.open()
        assertEquals("$sdk, collection is on, the install is registered, the settings are from the server, 3 warnings", state())
        h.setEnabled(false)
        assertTrue("off, because the app called setEnabled(false)" in state())
        h.end()
        h.storage.put(StateFile.SDK_STATE, "")
        h.start()
        assertTrue("off, because the saved choice cannot be read" in state())
        for (name in listOf("com.example", "acme", Harness.API_KEY)) {
            assertEquals(emptyList<String>(), h.log.debugged.filter { name in it })
        }
    }
}
