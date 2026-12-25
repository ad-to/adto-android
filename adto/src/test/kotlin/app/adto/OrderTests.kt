package app.adto

import app.adto.device.StateFile
import app.adto.internal.Json
import app.adto.internal.LinkPipeline
import app.adto.internal.Wiring
import app.adto.internal.asObject
import app.adto.testing.Harness
import app.adto.testing.SmallInstall
import app.adto.testing.SmallLinkReports
import app.adto.testing.listen
import app.adto.testing.openWith
import app.adto.testing.reported
import app.adto.testing.slugs
import app.adto.testing.tap
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What came first stays first, however long each thing takes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderTests {
    private val h = SmallLinkReports.harness()

    private fun open() {
        h.start()
        h.starts.open()
        h.settle()
    }

    @Test
    fun `handleUrl emits after an earlier stream link still resolving`() {
        open()
        val slow = h.transport.hold("/api/v1/resolve/demo/slow")
        val clicks = h.listen()
        h.tap("https://demo.adto.app/slow")
        h.settle()
        assertEquals("its caller does not wait", "inapp", h.now { Adto.handleUrl("https://demo.adto.app/inapp") }?.slug)
        assertEquals(emptyList<String>(), clicks.slugs)
        slow.release()
        h.settle()
        assertEquals(listOf("slow", "inapp"), clicks.slugs)
    }

    @Test
    fun `a slow handleUrl emits before a later platform link`() {
        open()
        val slow = h.transport.hold("/api/v1/resolve/demo/slow")
        val clicks = h.listen()
        val inApp = h.call { Adto.handleUrl("https://demo.adto.app/slow") }
        h.settle()
        h.tap("https://demo.adto.app/fast")
        h.settle()
        assertEquals(1, h.transport.sentTo("/api/v1/resolve/demo/fast").size)
        assertEquals(emptyList<String>(), clicks.slugs)
        slow.release()
        h.settle()
        assertEquals("slow", inApp.result?.slug)
        assertEquals(listOf("slow", "fast"), clicks.slugs)
    }

    @Test
    fun `held links follow the launch link even if it resolves last`() {
        val slow = h.transport.hold("/api/v1/resolve/demo/spring")
        val clicks = h.listen()
        h.start()
        h.openWith("https://demo.adto.app/spring")
        h.tap("https://demo.adto.app/summer")
        h.settle()
        assertEquals(1, h.transport.sentTo("/api/v1/resolve/demo/summer").size)
        assertEquals(emptyList<String>(), clicks.slugs)
        slow.release()
        h.settle()
        assertEquals(listOf("spring", "summer"), clicks.slugs)
    }

    @Test
    fun `denial drops pending link reports and ignores later ones`() {
        h.start(Harness.config().enabled(false).build())
        h.openWith("https://demo.adto.app/spring")
        h.settle()
        h.setEnabled(false)
        val summer = h.now { Adto.handleUrl("https://demo.adto.app/summer") }
        assertEquals("summer", summer?.slug)
        h.setEnabled(true)
        h.settle()
        assertEquals(emptyList<String>(), h.reported)
    }

    @Test
    fun `the state keeps the choice, the install and the last open, whichever is written last`() {
        h.wiring = Wiring(install = ::SmallInstall, links = { LinkPipeline(it, SmallLinkReports(it)) })
        h.transport.answer("/api/v1/app-installs", """{"install_id":"install-1"}""")
        h.start(Harness.config().enabled(false).build())
        h.openWith("https://demo.adto.app/spring")
        h.settle()
        h.setEnabled(true)
        h.settle()
        val state = Json.readObject(h.storage.text(StateFile.SDK_STATE)!!)!!
        assertEquals(true, state["enabled"])
        assertEquals("install-1", state["install_id"])
        assertEquals("spring", state["last_open"].asObject()!!["slug"])
    }
}
