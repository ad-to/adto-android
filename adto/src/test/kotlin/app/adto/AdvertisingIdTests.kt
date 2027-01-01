package app.adto

import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import app.adto.testing.reopen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The advertising id, from a provider that the test makes up. The registration takes it along, and nothing else does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdvertisingIdTests {
    private val id = "38400000-8cf0-11bd-b23e-10b96e40000d"
    private val h = installHarness()
    private var asked = 0
    private var answer: () -> AdtoAdvertisingId? = { AdtoAdvertisingId(id) }

    private fun config() = Harness.config().advertisingIdProvider {
        asked++
        answer()
    }

    private fun open(config: AdtoConfig.Builder = config()) {
        h.start(config.build())
        h.starts.open()
        h.settle()
    }

    private fun adFields(body: Map<String, Any?> = h.installs.single()) = body.filterKeys { it.startsWith("ad_") }

    // As flutter_adto sends them: _readAdvertisingId in adto_impl.dart, and adto_app_install_request.dart.

    @Test
    fun `an allowed id goes with the registration`() {
        open()
        assertEquals(mapOf("ad_id" to id, "ad_tracking_limited" to false), adFields())
        assertEquals(1, asked)
    }

    @Test
    fun `of a limited one only that is sent, also when the provider gives the id`() {
        for (limited in listOf(AdtoAdvertisingId(id, limited = true), AdtoAdvertisingId(null, limited = true))) {
            assertNull(limited.id)
            answer = { limited }
            val h = installHarness()
            h.start(config().build())
            h.starts.open()
            h.settle()
            assertEquals(mapOf("ad_tracking_limited" to true), adFields(h.installs.single()))
        }
    }

    @Test
    fun `zeros and an empty text from the app's own provider are no id, but a limited one`() {
        for (none in listOf("00000000-0000-0000-0000-000000000000", " 00000000-0000-0000-0000-000000000000\n", "", " \n")) {
            answer = { AdtoAdvertisingId(none) }
            val h = installHarness()
            h.start(config().build())
            h.starts.open()
            h.settle()
            assertEquals("'$none'", mapOf("ad_tracking_limited" to true), adFields(h.installs.single()))
        }
    }

    @Test
    fun `an id is sent without the spaces around it`() {
        answer = { AdtoAdvertisingId(" $id\n") }
        open()
        assertEquals(mapOf("ad_id" to id, "ad_tracking_limited" to false), adFields())
    }

    @Test
    fun `a provider without an answer adds nothing`() {
        answer = { null }
        open()
        assertEquals(emptyMap<String, Any?>(), adFields())
        assertEquals(1, asked)
    }

    @Test
    fun `a provider that throws, whatever it is, adds nothing and breaks nothing`() {
        for (failure in listOf(IllegalStateException(id), NoClassDefFoundError(id), InterruptedException(id))) {
            answer = { throw failure }
            val h = installHarness()
            h.start(config().debugLogging(true).build())
            h.starts.open()
            h.settle()
            assertEquals("$failure", emptyMap<String, Any?>(), adFields(h.installs.single()))
            assertFalse("$failure", (h.log.debugged + h.log.warnings).any { id in it })
        }
    }

    @Test
    fun `the registration waits a second and a half for it, and then leaves without`() {
        h.device.hold("advertisingId")
        open()
        h.advance(1499)
        assertEquals(0, h.installs.size)
        h.advance(1)
        assertEquals(emptyMap<String, Any?>(), adFields())
        // A late answer changes nothing.
        h.device.release("advertisingId")
        h.advance(60_000)
        assertEquals(1, h.installs.size)
    }

    @Test
    fun `one that comes in time is sent`() {
        h.device.delays["advertisingId"] = 1400
        open()
        h.advance(1400)
        assertEquals(id, adFields()["ad_id"])
    }

    @Test
    fun `without a provider the registration is what it was`() {
        for (collect in listOf(null, AdtoCollection.entries.toSet())) {
            val without = installHarness()
            without.start(Harness.config().collect(collect).build())
            without.starts.open()
            without.settle()
            assertFalse("advertisingId" in without.device.reads)
            assertEquals(emptyMap<String, Any?>(), adFields(without.installs.single()))
            // And with one, nothing else changes.
            val with = installHarness()
            with.start(config().collect(collect).build())
            with.starts.open()
            with.settle()
            assertEquals(without.installs.single() - "install_attempt_id", with.installs.single() - "install_attempt_id" - "ad_id" - "ad_tracking_limited")
            assertEquals(without.transport.paths, with.transport.paths)
        }
    }

    @Test
    fun `a set of what is collected without it asks no provider`() {
        open(config().collect(setOf(AdtoCollection.DEVICE_TIER, AdtoCollection.OEM_REFERRERS)))
        assertEquals(0, asked)
        assertEquals(emptyMap<String, Any?>(), adFields())
    }

    @Test
    fun `it can be collected without the id of the device`() {
        open(config().collect(setOf(AdtoCollection.AD_ID)))
        assertEquals(id, adFields()["ad_id"])
        assertFalse("device_id" in h.installs.single())
        h.advance(60_000)
        assertFalse("deviceId" in h.device.reads)
    }

    @Test
    fun `no other request carries it`() {
        open()
        Adto.trackEvent("bought")
        h.flush()
        h.settle()
        assertTrue(h.transport.sent.size > 2)
        for (sent in h.transport.sent) assertEquals(sent.path, sent.path == INSTALLS, id in sent.request.url + sent.text)
    }

    // --- consent ---

    @Test
    fun `nobody is asked before a yes`() {
        open(config().enabled(false))
        h.advance(3_600_000)
        assertEquals(0, asked)
        assertEquals(emptyList<String>(), h.transport.paths)
        h.setEnabled(true)
        h.settle()
        assertEquals(1, asked)
        assertEquals(id, adFields()["ad_id"])
    }

    @Test
    fun `nobody is asked before the first screen, or after a no`() {
        h.start(config().build())
        h.settle()
        assertEquals(0, asked)
        h.setEnabled(false)
        h.starts.open()
        h.advance(3_600_000)
        h.reopen()
        assertEquals(0, asked)
        assertEquals(0, h.installs.size)
    }

    @Test
    fun `a no at any turn of the start asks nobody after it`() {
        for (steps in 0..60) {
            val h = installHarness()
            asked = 0
            h.start(config().build())
            h.starts.open()
            var askedAtTheNo = -1
            h.onLineAfter(steps) {
                Adto.setEnabled(false, object : AdtoCompletion {
                    override fun onComplete() {
                        askedAtTheNo = asked
                    }

                    override fun onError(error: AdtoError) = throw error
                })
            }
            h.advance(3_600_000)
            assertEquals("$steps", askedAtTheNo, asked)
        }
    }

    @Test
    fun `an id that was read before a no is not sent after the next yes`() {
        val ids = ArrayDeque(listOf("old", "fresh"))
        answer = { AdtoAdvertisingId(ids.removeFirst()) }
        h.device.hold("displaySettings")
        open()
        assertEquals(1, asked)
        h.setEnabled(false)
        h.settle()
        h.device.release("displaySettings")
        h.setEnabled(true)
        h.settle()
        assertEquals("fresh", adFields()["ad_id"])
    }

    @Test
    fun `a later try reads it again`() {
        h.transport.answer = { if (it.path == INSTALLS) Answer(503, "{}") else null }
        open()
        h.advance(20_000)
        assertEquals("one try, sent twice", listOf(id, id), h.installs.map { it["ad_id"] })
        assertEquals(1, asked)
        answer = { AdtoAdvertisingId(null, limited = true) }
        h.transport.answer = { null }
        h.advance(3_600_000)
        assertEquals(mapOf("ad_tracking_limited" to true), adFields(h.installs.last()))
    }

    // --- what is written down ---

    @Test
    fun `no log, no file and no text of the SDK has it`() {
        open(config().debugLogging(true))
        val config = config().build()
        assertTrue("$config", "advertisingIdProvider=true" in "$config")
        assertTrue("advertisingIdProvider=false" in "${Harness.config().build()}")
        assertEquals("AdtoAdvertisingId(limited=false)", AdtoAdvertisingId(id).toString())
        assertFalse((h.log.debugged + h.log.warnings).any { id in it })
        assertFalse(app.adto.device.StateFile.entries.any { id in h.storage.text(it).orEmpty() })
    }
}
