package app.adto

import android.content.Intent
import app.adto.device.StateFile
import app.adto.internal.ArrivedLink
import app.adto.internal.LinkName
import app.adto.internal.LinkPipeline
import app.adto.internal.LinkReports
import app.adto.internal.LinkSource
import app.adto.internal.Storage
import app.adto.internal.Wiring
import app.adto.internal.toLinkResolution
import app.adto.testing.FakeAppStarts
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.PING
import app.adto.testing.SmallLinkReports
import app.adto.testing.listen
import app.adto.testing.openWith
import app.adto.testing.reported
import app.adto.testing.slugs
import app.adto.testing.tap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The way of a link from its arrival to the app, and what may be reported of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkTests {
    /** The registration and the ping go out at every first start. */
    private val Harness.pathsBesideTheInstall get() = transport.paths.filter { it != "POST $INSTALLS" && it != "POST $PING" }

    private val h = SmallLinkReports.harness()
    private val clicks = h.listen()
    private val spring = "https://demo.adto.app/spring"
    private val summer = "https://demo.adto.app/summer"
    private val waiting = Harness.config().enabled(false).build()

    private val settingsPath = "/api/v1/sdk-config"
    private val both = listOf("clicks spring", "app-opens spring")

    private fun start(config: AdtoConfig = Harness.config().build()) {
        h.start(config)
        h.starts.open()
        h.settle()
    }

    private fun resolves(path: String = "*") = h.transport.sentTo("/api/v1/resolve/$path").size

    /** Slugs that the listener got since the last look. */
    private var seen = 0
    private fun heard(): List<String> {
        h.settle()
        return clicks.drop(seen).slugs.also { seen = clicks.size }
    }

    // --- until links are handled ---

    @Test
    fun `links from before the first screen wait for it, and keep their order and their time`() {
        h.start()
        val at = h.clock.wallMs()
        h.tap(spring)
        h.advance(1000)
        val inApp = h.call { Adto.handleUrl(summer) }
        h.advance(60_000)
        assertEquals(emptyList<String>(), heard())
        assertFalse(inApp.isDone)
        assertEquals(emptyList<String>(), h.transport.paths)

        h.starts.open()
        assertEquals(listOf("spring", "summer"), heard())
        assertEquals(listOf(at, at + 1000), clicks.map { it.receivedAt.time })
        assertEquals("summer", inApp.result?.slug)
        assertEquals(both + "app-opens summer", h.reported)
        assertNotNull(clicks.first().linkResolution)
    }

    @Test
    fun `without a choice links wait for the first screen too, and a yes before it counts for them`() {
        h.start(waiting)
        h.tap(spring)
        assertEquals(emptyList<String>(), heard())
        h.setEnabled(true)
        h.starts.open()
        assertEquals(listOf("spring"), heard())
        assertNotNull(clicks.single().linkResolution)
        assertEquals(both, h.reported)
    }

    @Test
    fun `a link that arrives while the first launch loads its settings is delivered`() {
        val settings = h.transport.hold(settingsPath)
        start()
        h.tap(spring)
        assertEquals(emptyList<String>(), heard())
        settings.release()
        assertEquals(listOf("spring"), heard())
        assertEquals(both, h.reported)
    }

    @Test
    fun `the fifty newest links wait for the first screen, and who asked about an older one gets an answer`() {
        h.start()
        val initial = h.call { Adto.getInitialLink() }
        val activity = h.starts.activityCreated(FakeAppStarts.link(spring))
        val inApp = h.call { Adto.handleUrl(summer) }
        h.settle()
        for (i in 1..48) h.tap("https://demo.adto.app/link$i")
        h.settle()
        assertFalse(initial.isDone)
        h.tap("https://demo.adto.app/link49")
        h.settle()
        assertTrue(initial.isDone)
        assertFalse(inApp.isDone)
        h.tap("https://demo.adto.app/link50")
        h.settle()
        assertTrue(inApp.isDone)
        assertEquals(listOf(null, null), listOf(initial.result, inApp.result))
        h.starts.started(activity)
        assertEquals((1..50).map { "link$it" }, heard())
    }

    @Test
    fun `the fifty newest questions about the launch link wait, and an older one gets an answer`() {
        h.start()
        val questions = List(51) { h.call { Adto.getInitialLink() } }
        h.settle()
        assertEquals(listOf(questions.first()), questions.filter { it.isDone })
        assertNull(questions.first().result)
        // The link is known now, and waits for the screen: the same number holds.
        val activity = h.starts.activityCreated(FakeAppStarts.link(spring))
        val last = h.call { Adto.getInitialLink() }
        h.settle()
        assertEquals(questions.take(2), questions.filter { it.isDone })
        h.starts.started(activity)
        h.settle()
        assertEquals(List(50) { "spring" }, (questions.drop(2) + last).map { it.result?.slug })
    }

    @Test
    fun `two taps on one link are two, also when both waited`() {
        h.start()
        h.tap(spring)
        h.advance(9000)
        h.tap(spring)
        h.advance(2000)
        h.tap(spring)
        h.starts.open()
        assertEquals("the second came within ten seconds of the first", listOf("spring", "spring"), heard())
    }

    @Test
    fun `a link after a yes waits for the settings, which name the account's own domain`() {
        h.transport.answer(settingsPath, Fixtures.wire("sdk-config"))
        val settings = h.transport.hold(settingsPath)
        start(waiting)
        h.setEnabled(true)
        h.settle()
        h.tap("https://go.acme.app/spring")
        assertEquals(emptyList<String>(), heard())
        assertEquals(emptyList<String>(), h.reported)
        settings.release()
        assertEquals(listOf("spring"), heard())
        assertEquals("acme", clicks.single().username)
        assertNotNull(clicks.single().linkResolution)
        assertEquals(both, h.reported)
    }

    @Test
    fun `a link after a yes does not wait longer than the start does`() {
        h.transport.hold(settingsPath)
        start(waiting)
        h.setEnabled(true)
        h.settle()
        h.tap(spring)
        h.advance(2499)
        assertEquals(emptyList<String>(), heard())
        h.advance(1)
        assertEquals(listOf("spring"), heard())
        assertEquals(both, h.reported)
    }

    @Test
    fun `a no while a link waits for the settings lets it go to the app at once, and unreported`() {
        val settings = h.transport.hold(settingsPath)
        start(waiting)
        h.setEnabled(true)
        h.settle()
        h.tap(spring)
        val inApp = h.call { Adto.handleUrl(summer) }
        h.settle()
        h.setEnabled(false)
        assertEquals(listOf("spring", "summer"), heard())
        assertEquals("summer", inApp.result?.slug)
        assertNull(clicks.first().linkResolution)

        h.setEnabled(true)
        settings.release()
        h.advance(60_000)
        assertEquals("not twice", emptyList<String>(), heard())
        assertEquals(emptyList<String>(), h.reported)
        assertEquals(0, resolves())
    }

    @Test
    fun `a no and a yes while links wait for the first screen keep them out of the reports`() {
        h.start()
        h.tap(spring)
        h.setEnabled(false)
        h.setEnabled(true)
        h.tap(summer)
        h.starts.open()
        assertEquals(listOf("spring", "summer"), heard())
        assertEquals(listOf("clicks summer", "app-opens summer"), h.reported)
        assertEquals("nor asked about", 0, resolves("demo/spring"))
    }

    // --- consent ---

    @Test
    fun `a link before the first choice reaches the app at once, and its reports go after a yes`() {
        start(waiting)
        h.tap(spring)
        assertEquals(listOf("spring"), heard())
        assertNull(clicks.single().linkResolution)
        h.advance(60_000)
        assertEquals(emptyList<String>(), h.transport.paths)

        h.setEnabled(true)
        h.setEnabled(true)
        h.settle()
        assertEquals(both, h.reported)
        h.setEnabled(true)
        assertEquals(emptyList<String>(), heard())
        assertEquals("once, however often the app says yes", both, h.reported)
    }

    @Test
    fun `reports from before the first choice wait for the settings too`() {
        val settings = h.transport.hold(settingsPath)
        start(waiting)
        h.tap(spring)
        h.setEnabled(true)
        h.settle()
        h.tap(summer)
        h.settle()
        assertEquals(emptyList<String>(), h.reported)
        settings.release()
        h.settle()
        assertEquals("the older one first", both + listOf("clicks summer", "app-opens summer"), h.reported)
    }

    @Test
    fun `only the last ten links from before the first choice are reported`() {
        start(waiting)
        for (i in 1..12) h.tap("https://demo.adto.app/link$i")
        assertEquals("the app got them all", 12, heard().size)
        h.setEnabled(true)
        h.settle()
        assertEquals((3..12).map { "link$it" }, h.reported.filter { "clicks" in it }.map { it.substringAfter(' ') })
    }

    @Test
    fun `a no drops the reports from before the first choice, also when it is not the first call`() {
        start(waiting)
        h.tap(spring)
        h.settle()
        h.setEnabled(false)
        h.setEnabled(false)
        h.setEnabled(true)
        h.settle()
        assertEquals(emptyList<String>(), h.reported)
        assertEquals(listOf("spring"), heard())
    }

    @Test
    fun `a link under a no reaches the app, and is never reported`() {
        start()
        h.setEnabled(false)
        h.settle()
        h.transport.sent.clear()
        h.tap(spring)
        assertEquals("summer", h.now { Adto.handleUrl(summer) }?.slug)
        assertEquals(listOf("spring", "summer"), heard())
        assertEquals(emptyList<String>(), h.transport.paths)
        h.setEnabled(true)
        h.settle()
        assertEquals(emptyList<String>(), h.reported)
    }

    @Test
    fun `a link while the choice cannot be read reaches the app, and is not reported once a yes is read`() {
        h.storage.put(StateFile.SDK_STATE, """{"enabled":true}""")
        h.storage.failReads += StateFile.SDK_STATE
        start()
        h.tap(spring)
        assertEquals(listOf("spring"), heard())
        h.storage.failReads.clear()
        h.starts.comeBack()
        h.settle()
        h.tap(summer)
        assertEquals(listOf("summer"), heard())
        assertEquals(listOf("clicks summer", "app-opens summer"), h.reported)
    }

    @Test
    fun `a no before the reports and the question leave the phone stops all three`() {
        val held = listOf("clicks", "app-opens", "resolve/*").map { h.transport.holdBeforeSend("/api/v1/$it") }
        start()
        h.tap(spring)
        assertEquals(emptyList<String>(), heard())
        h.setEnabled(false)
        h.settle()
        held.forEach { it.release() }
        assertEquals(listOf("spring"), heard())
        assertNull(clicks.single().linkResolution)
        assertEquals(3, h.transport.refused)
        assertEquals(listOf("GET $settingsPath"), h.pathsBesideTheInstall)
    }

    @Test
    fun `an answer that comes after a no still reaches the app`() {
        val answer = h.transport.hold("/api/v1/resolve/*")
        start()
        h.tap(spring)
        h.settle()
        h.setEnabled(false)
        h.settle()
        h.setEnabled(true)
        answer.release()
        assertEquals(listOf("spring"), heard())
        assertNotNull(clicks.single().linkResolution)
        assertEquals("not again after the yes", both, h.reported)
    }

    // --- the account's own domain ---

    private val own = Harness.config().linkDomains(listOf("go.acme.app"))

    @Test
    fun `a link on an own domain is reported and asked about with the account that the server names`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.build())
        h.transport.answer(settingsPath, Fixtures.wire("sdk-config"))
        h.tap("https://go.acme.app/spring")
        assertEquals(listOf("spring"), heard())
        assertEquals("acme", clicks.single().username)
        assertEquals("acme", h.transport.sentTo("/api/v1/app-opens").single().json["username"])
        assertEquals(1, resolves("acme/spring"))
    }

    @Test
    fun `without an account the link is reported and not asked about`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.build())
        h.tap("https://go.acme.app/spring")
        assertEquals(listOf("spring"), heard())
        assertEquals("", clicks.single().username)
        assertEquals(both, h.reported)
        assertEquals("", h.transport.sentTo("/api/v1/app-opens").single().json["username"])
        assertEquals(0, resolves())
    }

    @Test
    fun `a custom domain shares four seconds between account lookup and resolution`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.build())
        h.transport.answer(settingsPath, Fixtures.wire("sdk-config"))
        val settings = h.transport.hold(settingsPath)
        h.transport.hold("/api/v1/resolve/*")
        h.tap("https://go.acme.app/spring")
        h.advance(1000)
        settings.release()
        h.advance(2999)
        assertEquals(1, resolves("acme/spring"))
        assertEquals("the request has what is left", 3000, h.transport.sentTo("/api/v1/resolve/*").single().request.timeoutMs)
        assertEquals(emptyList<String>(), heard())
        h.advance(1)
        assertEquals(listOf("spring"), heard())
        assertEquals("acme", clicks.single().username)
        assertNull(clicks.single().linkResolution)
    }

    @Test
    fun `revoking consent during account lookup prevents link resolution`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.build())
        h.transport.answer(settingsPath, Fixtures.wire("sdk-config"))
        val settings = h.transport.hold(settingsPath)
        h.tap("https://go.acme.app/spring")
        assertEquals(emptyList<String>(), heard())
        h.setEnabled(false)
        assertEquals("the app does not wait for what nobody will use", listOf("spring"), heard())
        h.setEnabled(true)
        settings.release()
        h.advance(10_000)
        assertEquals(emptyList<String>(), heard())
        assertEquals(emptyList<String>(), h.reported)
        assertEquals(0, resolves())
    }

    @Test
    fun `a no and a yes at once during account lookup keep the link out of the reports and of later events`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.build())
        h.transport.hold(settingsPath)
        h.tap("https://go.acme.app/spring")
        h.settle()
        h.setEnabled(false)
        h.setEnabled(true)
        h.advance(10_000)
        assertEquals(listOf("spring"), heard())
        assertEquals(emptyList<String>(), h.reported)
        assertNull(h.onLine { it.state.lastOpen })
    }

    @Test
    fun `denial during replay cannot restore a parked report`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.enabled(false).build())
        h.tap("https://go.acme.app/spring")
        h.settle()
        h.setEnabled(true)
        // The settings of the start fail, and the account is looked for once more.
        val settings = h.transport.hold(settingsPath)
        h.settle()
        h.setEnabled(false)
        settings.release()
        h.settle()
        h.setEnabled(true)
        h.advance(10_000)
        assertEquals(listOf("spring"), heard())
        assertEquals(emptyList<String>(), h.reported)
    }

    @Test
    fun `one look for an account lets no later link overtake, neither one from before the yes nor a new one`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.enabled(false).build())
        h.tap("https://go.acme.app/spring")
        h.tap(summer)
        h.settle()
        val settings = h.transport.hold(settingsPath)
        h.setEnabled(true)
        h.settle()
        h.advance(2500)
        h.tap("https://demo.adto.app/autumn")
        h.settle()
        assertEquals("the app does not wait for reports", listOf("spring", "summer", "autumn"), heard())
        assertEquals(emptyList<String>(), h.reported)
        settings.release()
        h.advance(1500)
        assertEquals(listOf("spring", "summer", "autumn"), h.reported.filter { "clicks" in it }.map { it.substringAfter(' ') })
        assertEquals("autumn", h.onLine { it.state.lastOpen }?.slug)
    }

    @Test
    fun `a look for an account that takes too long holds the other reports for a second and a half`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.build())
        h.transport.hold(settingsPath)
        h.tap("https://go.acme.app/spring")
        h.tap(summer)
        h.advance(1499)
        assertEquals(emptyList<String>(), h.reported)
        h.advance(1)
        assertEquals(both + listOf("clicks summer", "app-opens summer"), h.reported)
    }

    @Test
    fun `a look for an account that breaks holds no report back`() {
        h.device.failures["appInfo"] = StackOverflowError("spring")
        start(own.build())
        h.tap("https://go.acme.app/spring")
        h.tap(summer)
        h.advance(2500)
        assertEquals(both + listOf("clicks summer", "app-opens summer"), h.reported)
        assertEquals(listOf("spring", "summer"), heard())
    }

    @Test
    fun `a no during a look for an account drops the reports that wait behind it too`() {
        h.transport.answer(settingsPath, 503, "{}")
        start(own.build())
        val settings = h.transport.hold(settingsPath)
        h.tap("https://go.acme.app/spring")
        h.tap(summer)
        h.settle()
        h.setEnabled(false)
        h.setEnabled(true)
        settings.release()
        h.advance(10_000)
        assertEquals(emptyList<String>(), h.reported)
        assertNull(h.onLine { it.state.lastOpen })
        h.tap("https://demo.adto.app/autumn")
        h.settle()
        assertEquals("and the next one is reported", listOf("clicks autumn", "app-opens autumn"), h.reported)
    }

    @Test
    fun `a parked link takes the account from the settings of the yes, and stays older than the next link`() {
        h.transport.answer(settingsPath, Fixtures.wire("sdk-config"))
        val settings = h.transport.hold(settingsPath)
        start(own.enabled(false).build())
        h.tap("https://go.acme.app/spring")
        h.settle()
        h.setEnabled(true)
        h.tap(summer)
        settings.release()
        h.settle()
        assertEquals("acme", h.transport.sentTo("/api/v1/app-opens").first().json["username"])
        assertEquals("one request for the settings", 1, h.transport.sentTo(settingsPath).size)
        assertEquals("summer", h.onLine { it.state.lastOpen }?.slug)
    }

    // --- nothing keeps a link from the app ---

    @Test
    fun `reaches the listener without a resolution after 4 seconds`() {
        val slow = h.transport.hold("/api/v1/resolve/*")
        start()
        h.tap(spring)
        h.advance(3999)
        assertEquals(emptyList<String>(), heard())
        assertEquals("reported without waiting", both, h.reported)
        h.advance(1)
        assertEquals(listOf("spring"), heard())
        assertNull(clicks.single().linkResolution)
        assertNull(clicks.single().error)
        slow.release()
        assertEquals(emptyList<String>(), heard())
    }

    @Test
    fun `an answer that comes after the 4 seconds changes nothing`() {
        val answer = CompletableDeferred<AdtoLinkResolution>()
        val late = object : LinkReports {
            override fun report(link: ArrivedLink, generation: Int) = Unit
            override suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int) = answer.await()
        }
        val h = Harness(Wiring(links = { LinkPipeline(it, late) }))
        h.start()
        h.openWith(spring)
        h.advance(4000)
        val click = h.now { Adto.getInitialLink() }
        assertEquals("spring", click?.slug)
        answer.complete(Fixtures.wireObject("resolution").toLinkResolution())
        h.settle()
        assertSame(click, h.now { Adto.getInitialLink() })
    }

    @Test
    fun `the reports hear where a link came from`() {
        val referrers = mutableListOf<String?>()
        val told = object : LinkReports {
            override fun report(link: ArrivedLink, generation: Int) {
                referrers += link.launchReferrer
            }

            override suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int) = null
        }
        val h = Harness(Wiring(links = { LinkPipeline(it, told) }))
        fun from(url: String, referrer: String) = FakeAppStarts.link(url).putExtra(Intent.EXTRA_REFERRER_NAME, referrer)
        h.start()
        h.starts.started(h.starts.activityCreated(from(spring, "android-app://com.example")))
        h.starts.newIntent(from(summer, "https://example.org/page"))
        h.now { Adto.handleUrl("https://demo.adto.app/autumn") }
        assertEquals(listOf("android-app://com.example", "https://example.org/page", null), referrers)
    }

    @Test
    fun `a look at a link that breaks lets the link go at once`() {
        for (failure in listOf(IllegalStateException(spring), StackOverflowError(spring))) {
            val broken = object : LinkReports {
                override fun report(link: ArrivedLink, generation: Int) = Unit
                override suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int) = throw failure
            }
            val h = Harness(Wiring(links = { LinkPipeline(it, broken) }))
            val clicks = h.listen()
            h.start()
            h.openWith(spring)
            h.settle()
            assertEquals("$failure", listOf("spring"), clicks.slugs)
            assertEquals(emptyList<String>(), (h.log.debugged + h.log.warnings).filter { "spring" in it })
        }
    }

    /** Reports that go wrong in every way they can. */
    private class BadReports(private val hangs: Boolean) : LinkReports {
        override fun report(link: ArrivedLink, generation: Int) {
            if (!hangs) throw StackOverflowError(link.url)
        }

        override suspend fun resolve(name: LinkName, timeoutMs: Long, generation: Int) =
            if (hangs) withContext(NonCancellable) { awaitCancellation() } else error(name.slug)
    }

    @Test
    fun `reports that hang or break keep no link from the app`() {
        for (hangs in listOf(true, false)) {
            val h = Harness(Wiring(links = { LinkPipeline(it, BadReports(hangs)) }))
            val clicks = h.listen()
            h.start(own.enabled(false).build())
            h.openWith(spring)
            h.settle()
            h.setEnabled(true)
            h.tap(summer)
            h.settle()
            h.tap("https://go.acme.app/winter")
            val inApp = h.call { Adto.handleUrl("https://demo.adto.app/autumn") }
            h.advance(4000)
            assertEquals("hangs: $hangs", listOf("spring", "summer", "winter", "autumn"), clicks.slugs)
            assertEquals("autumn", inApp.result?.slug)
            for (secret in listOf("spring", "summer", "winter", "autumn")) {
                assertEquals(emptyList<String>(), (h.log.debugged + h.log.warnings).filter { secret in it })
            }
        }
    }

    @Test
    fun `a disk that throws anything at all still answers every question about a link`() {
        h.disk = object : Storage {
            override fun read(file: StateFile) = throw StackOverflowError()
            override fun write(file: StateFile, bytes: ByteArray) = throw StackOverflowError()
            override fun delete(file: StateFile) = throw StackOverflowError()
        }
        h.start()
        h.openWith(spring)
        val initial = h.call { Adto.getInitialLink() }
        val inApp = h.call { Adto.handleUrl(summer) }
        h.settle()
        assertTrue(initial.isDone)
        assertEquals("summer", inApp.result?.slug)
    }

    @Test
    fun `the real slot without reports gives the app its links`() {
        val h = Harness()
        val clicks = h.listen()
        h.start()
        h.openWith(spring)
        h.settle()
        assertEquals(listOf("spring"), clicks.slugs)
        assertEquals("spring", h.now { Adto.getInitialLink() }?.slug)
        assertEquals("summer", h.now { Adto.handleUrl(summer) }?.slug)
        assertEquals(listOf("GET $settingsPath"), h.pathsBesideTheInstall)
        assertEquals("the default answers", AdtoError.Type.UNKNOWN, (h.call { Adto.resolveLink("demo", "x") }.also { h.settle() }.error as AdtoError).type)
    }

    @Test
    fun `a listener that throws does not stop the others`() {
        Adto.addLinkClickListener { error("the app's own mistake") }
        val last = h.listen()
        start()
        h.tap(spring)
        // It reaches the app's main thread, as any mistake of the app does.
        assertThrows(IllegalStateException::class.java) { h.settle() }
        assertEquals(listOf("spring"), heard())
        assertEquals(listOf("spring"), last.slugs)
    }

    // --- what is no link for the app ---

    @Test
    fun `a link that is not AdTo's is dropped quietly, and the log does not name it`() {
        start()
        h.log.debugged.clear()
        val other = "https://shop.example.org/secret?user=ada"
        h.tap(other)
        h.tap("myapp://open/secret")
        assertNull(h.now { Adto.handleUrl(other) })
        assertEquals(emptyList<String>(), heard())
        assertEquals(List(3) { "A link was ignored: it is no AdTo link of this app" }, h.log.debugged)
        assertEquals(emptyList<String>(), h.log.warnings)
        assertEquals(listOf("GET $settingsPath"), h.pathsBesideTheInstall)
    }

    @Test
    fun `a sign-in link and a text that is no link are dropped at once, without a word`() {
        h.start()
        val answers = listOf(
            "$spring?access_token=secret", "fb1234://authorize#x", "not a link", "", "1a:b",
            // An AdTo link needs a scheme.
            "?adto_l=demo/spring",
        ).map { url -> h.call { Adto.handleUrl(url) } }
        h.tap("$spring?access_token=secret")
        h.settle()
        assertTrue("also before the first screen", answers.all { it.isDone && it.result == null })
        h.starts.open()
        assertEquals(emptyList<String>(), heard())
        assertEquals(emptyList<String>(), h.reported)
        assertEquals(emptyList<String>(), h.log.debugged.filter { "link" in it })
    }

    @Test
    fun `a malformed held link cannot block the next link`() {
        h.start()
        h.tap("https://demo.adto.app/bad?value=%FF")
        h.tap("https://demo.adto.app/good")
        h.starts.open()
        assertEquals(listOf("bad", "good"), heard())
    }

    // --- repeats ---

    @Test
    fun `an activity that passes its link on to another makes one click`() {
        h.start()
        h.openWith(spring)
        h.openWith(spring)
        assertEquals(listOf("spring"), heard())
        assertEquals(both, h.reported)
    }

    @Test
    fun `a repeat gets the click of the first, also while that one is on its way`() {
        val slow = h.transport.hold("/api/v1/resolve/*")
        start()
        h.tap(spring)
        val repeat = h.call { Adto.handleUrl(" $spring\n") }
        h.settle()
        assertFalse(repeat.isDone)
        slow.release()
        assertEquals(listOf("spring"), heard())
        assertSame(clicks.single(), repeat.result)
        assertEquals("ten seconds count too", clicks.single(), run { h.advance(10_000); h.now { Adto.handleUrl(spring) } })
        h.advance(1)
        assertTrue(h.now { Adto.handleUrl(spring) }!!.inApp)
        assertEquals(both + "app-opens spring", h.reported)
    }

    @Test
    fun `thousands of links in a row do not slow each other down`() {
        h.storage.put(StateFile.SDK_STATE, """{"enabled":false}""")
        start()
        val before = System.nanoTime()
        for (i in 1..60_000) h.sdk.post { it.links.arrive("https://demo.adto.app/link$i", LinkSource.SYSTEM, 0, null) }
        h.settle()
        val seconds = (System.nanoTime() - before) / 1_000_000_000
        assertEquals(60_000, clicks.size)
        assertTrue("$seconds s", seconds < 10)
    }

    @Test
    fun `a new process knows no link of the one before`() {
        h.start(waiting)
        h.openWith(spring)
        assertEquals(listOf("spring"), heard())
        h.relaunch()
        val next = h.listen()
        h.openWith(spring)
        h.settle()
        h.setEnabled(true)
        h.settle()
        assertEquals(listOf("spring"), next.slugs)
        assertEquals("only its own", both, h.reported)
    }

    // --- the link that started the app ---

    @Test
    fun `getInitialLink answers when the launch link is ready, whenever it is asked`() {
        h.start()
        val early = h.call { Adto.getInitialLink() }
        h.advance(60_000)
        assertFalse("nobody opened the app yet", early.isDone)
        h.openWith(spring)
        h.settle()
        assertEquals("spring", early.result?.slug)
        assertSame(early.result, h.now { Adto.getInitialLink() })
        assertEquals("the listener that was there first gets it too", listOf("spring"), heard())
        h.setEnabled(false)
        assertSame("also after a no", early.result, h.now { Adto.getInitialLink() })
    }

    @Test
    fun `getInitialLink answers without a launch link, also when a later one opens the app`() {
        h.start()
        val early = h.call { Adto.getInitialLink() }
        val activity = h.starts.activityCreated()
        h.settle()
        assertTrue("the first activity had none", early.isDone)
        assertNull(early.result)
        h.starts.started(activity)
        h.openWith(spring)
        assertEquals(listOf("spring"), heard())
        assertNull(h.now { Adto.getInitialLink() })
    }

    @Test
    fun `getInitialLink answers under a no, and for a link that is not AdTo's`() {
        h.storage.put(StateFile.SDK_STATE, """{"enabled":false}""")
        h.start()
        h.openWith(spring)
        val click = h.now { Adto.getInitialLink() }
        assertEquals("spring", click?.slug)
        assertNull(click?.linkResolution)
        for (url in listOf("https://example.org/x", "$spring?id_token=secret")) {
            h.relaunch()
            h.openWith(url)
            assertNull(h.now { Adto.getInitialLink() })
        }
        assertEquals(emptyList<String>(), h.transport.paths)
    }

    @Test
    fun `getInitialLink answers when the SDK started too late to see the first activity`() {
        h.device.onScreen = true
        h.start()
        h.settle()
        val initial = h.call { Adto.getInitialLink() }
        h.advance(1499)
        assertFalse(initial.isDone)
        h.advance(1)
        assertNull(initial.result)
        h.openWith(spring)
        assertEquals("the next activity's link is a link like any other", listOf("spring"), heard())
        assertNull(h.now { Adto.getInitialLink() })
    }

    @Test
    fun `the launch link may come after the links were let through`() {
        h.device.onScreen = true
        h.start()
        h.settle()
        val initial = h.call { Adto.getInitialLink() }
        h.advance(1000)
        h.openWith(spring)
        h.settle()
        assertEquals("spring", initial.result?.slug)
        h.advance(60_000)
        assertEquals("spring", h.now { Adto.getInitialLink() }?.slug)
    }

    @Test
    fun `a launch link that repeats an earlier one has the click of that one`() {
        h.start()
        h.sdk.post { it.links.arrive(spring, LinkSource.SYSTEM, 1, null) }
        h.openWith(spring)
        assertEquals(listOf("spring"), heard())
        assertSame(clicks.single(), h.now { Adto.getInitialLink() })
    }
}
