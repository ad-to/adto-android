package app.adto

import app.adto.device.StateFile
import app.adto.internal.FileStorage
import app.adto.internal.IsoTime
import app.adto.internal.Json
import app.adto.internal.asObject
import app.adto.internal.string
import app.adto.testing.Fixtures
import app.adto.testing.INSTALLS
import app.adto.testing.INSTALL_ID
import app.adto.testing.installHarness
import app.adto.testing.installs
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An app that had flutter_adto and now has this SDK goes on with the same files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlutterStateTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val h = installHarness()

    private fun file(file: StateFile) = File(temporary.root, file.fileName)

    /** The build leaves out files whose name starts with a dot, so the copies have none. */
    private fun path(folder: String, file: StateFile) = "flutter-state/$folder/${file.fileName.drop(1)}"

    private fun original(folder: String, file: StateFile) = Fixtures.text(path(folder, file))

    /** The app is opened on a copy of what flutter_adto left. */
    private fun open(folder: String) {
        for (file in StateFile.entries) {
            if (javaClass.getResource("/fixtures/${path(folder, file)}") != null) file(file).writeText(original(folder, file))
        }
        h.disk = FileStorage { temporary.root }
        h.start()
        h.starts.open()
        h.settle()
    }

    private fun events() = h.transport.sentTo("/api/v1/events").flatMap { it.json["events"] as List<*> }.map { it.asObject()!! }

    @Test
    fun `a registered install goes on, and its events are sent as they are`() {
        // Without a gap to the server's clock no time is moved.
        open("registered")
        val old = original("registered", StateFile.EVENT_QUEUE).lines().filter { it.isNotEmpty() }.map { Json.readObject(it)!! }
        assertEquals(3, old.size)
        assertEquals(old, events())
        assertEquals(INSTALL_ID, h.transport.sentTo("/api/v1/events").single().json["install_id"])
        assertEquals("no second registration", 0, h.transport.sentTo(INSTALLS).size)
        assertEquals("", file(StateFile.EVENT_QUEUE).readText())

        Adto.trackEvent("after")
        h.now { Adto.flush() }
        assertEquals("customer-1", events().last().string("customer_id"))
    }

    @Test
    fun `a registered install whose id is in its own file only goes on too`() {
        file(StateFile.INSTALL).writeText(original("registered", StateFile.INSTALL))
        open("no-other-files")
        h.advance(60_000)
        assertEquals(emptyList<Any>(), h.installs)
        assertEquals(INSTALL_ID, h.onLine { it.state.installId })
        assertEquals("the file stays as it is", original("registered", StateFile.INSTALL), file(StateFile.INSTALL).readText())
    }

    @Test
    fun `the values of the last identify compare equal`() {
        open("registered")
        assertEquals(Json.write(listOf("customer-1", "Test Customer", "test@example.com", null)), h.onLine { it.state.lastIdentify })
        val open = h.onLine { it.state.lastOpen }!!
        assertEquals("spring", open.slug)
        assertEquals("click_12345", open.clickId)
        assertEquals("2026-12-25T14:12:47.483Z", IsoTime.write(open.openedAtMs))
    }

    @Test
    fun `the state is written back as flutter_adto writes it`() {
        open("registered")
        h.onLine { it.state.setPingDay("2026-12-25") }
        val expected = original("registered", StateFile.SDK_STATE)
            .replace("47.483025Z", "47.483Z")
            .replace(Regex("}$"), ""","ping_day":"2026-12-25"}""")
        assertEquals(expected, file(StateFile.SDK_STATE).readText())
    }

    @Test
    fun `a saved no is kept, and nothing is sent`() {
        open("saved-no")
        assertFalse(h.now { Adto.isEnabled() })
        Adto.trackEvent("after")
        h.advance(60_000)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals(original("saved-no", StateFile.SDK_STATE), file(StateFile.SDK_STATE).readText())
    }

    @Test
    fun `an install that is not registered yet has no choice, and is registered with the same id`() {
        val saved = Json.readObject(original("waiting-install", StateFile.INSTALL))!!
        open("waiting-install")
        assertTrue(h.now { Adto.isEnabled() })
        val sent = h.installs.single()
        assertEquals(saved["install_attempt_id"], sent["install_attempt_id"])
        assertEquals(3L, sent["attempt"])
        assertEquals("http_503", sent["previous_error"])
        assertEquals(INSTALL_ID, h.onLine { it.installId })
        assertEquals("tracked", Json.readObject(file(StateFile.INSTALL).readText())!!["status"])
        assertEquals(emptyList<String>(), h.log.warnings)
    }
}
