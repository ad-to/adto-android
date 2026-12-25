package app.adto

import app.adto.device.ReferrerStatus
import app.adto.device.Store
import app.adto.device.StoreReferrer
import app.adto.testing.CLAIM
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.claims
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import app.adto.testing.registeredEarlier
import app.adto.testing.reopen
import app.adto.testing.savedInstall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A no, and a yes after it, at every moment of a late claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReferrerConsentTests {
    private val ad = "utm_source=apps.facebook.com&utm_content=x"
    private val play = Store.GOOGLE_PLAY to StoreReferrer(ReferrerStatus.OK, referrer = ad)
    private val samsungFailed = Store.SAMSUNG to StoreReferrer(ReferrerStatus.ERROR, isInstaller = true)
    private val upgraded = Fixtures.wire("install-verdict-matched").replaceFirst("{", """{"claim":"upgraded",""")

    private fun Harness.answer(on: Boolean) {
        setEnabled(on)
        settle()
    }

    /** An earlier process registered the install, and the stores have a referrer now. */
    private fun registered() = installHarness().apply {
        registeredEarlier()
        device.referrers += play
    }

    private fun Harness.claimsOver(times: Int) = (1..times).flatMap {
        reopen()
        claims
    }

    @Test
    fun `an answer that comes after a no is not sent, and is claimed once by a start after a yes`() {
        for (stores in listOf(mapOf(play), mapOf(play, samsungFailed))) {
            for (later in listOf(false, true)) {
                val at = "${stores.keys}, later: $later"
                val h = installHarness()
                if (later) {
                    h.device.referrers += Store.GOOGLE_PLAY to StoreReferrer(ReferrerStatus.ERROR)
                    h.open()
                    h.relaunch()
                }
                h.device.referrers += stores
                h.device.hold("storeReferrers")
                h.start()
                h.starts.open()
                h.advance(5750)
                assertEquals(at, if (later) emptyList<Any?>() else listOf(null), h.installs.map { it["install_referrer"] })
                h.answer(false)
                h.device.release("storeReferrers")
                h.settle()
                assertEquals(at, 0, h.claims.size)
                h.answer(true)
                assertEquals(at, 0, h.claims.size)
                assertEquals(at, ad, h.claimsOver(3).single().json["install_referrer"])
            }
        }
    }

    @Test
    fun `a no at any step stops a claim that has not left, and is never followed by one`() {
        var sent = 0
        var stopped = 0
        for (steps in 0..60) {
            val h = registered()
            h.start()
            h.starts.open()
            var before = -1
            h.onLineAfter(steps) {
                h.setEnabled(false)
                it.line.post { before = h.claims.size }
            }
            h.advance(60_000)
            assertEquals("$steps", before, h.claims.size)
            // What was sent is saved, and what was not is not.
            assertEquals("$steps", before == 1, h.savedInstall!!["referrer_claimed"])
            if (before == 1) sent++ else stopped++
        }
        assertTrue("both sides of it: $sent sent, $stopped stopped", sent > 0 && stopped > 0)
    }

    @Test
    fun `a no ends the read of the stores, for the registration and after it`() {
        for ((name, wait) in listOf("while the registration waits" to 1000L, "after it left" to 6000L)) {
            val h = installHarness()
            h.device.hold("storeReferrers")
            h.open()
            h.advance(wait)
            assertEquals(name, emptyList<String>(), h.device.cancelled)
            h.answer(false)
            assertEquals(name, listOf("storeReferrers"), h.device.cancelled)
        }
        val h = registered()
        h.device.hold("storeReferrers")
        h.open()
        h.answer(false)
        assertEquals("at a later start", listOf("storeReferrers"), h.device.cancelled)
    }

    @Test
    fun `a no right before the request leaves stops it`() {
        val h = registered()
        val gate = h.transport.holdBeforeSend(CLAIM)
        h.open()
        assertEquals(1, gate.waiting)
        h.answer(false)
        gate.release()
        h.settle()
        assertEquals(0, h.claims.size)
        assertEquals(1, h.transport.refused)
        assertEquals(false, h.savedInstall!!["referrer_claimed"])
        h.answer(true)
        assertEquals("the next start does it", 1, h.claimsOver(3).size)
    }

    @Test
    fun `the answer to a claim that had left counts after a no`() {
        for (yes in listOf(false, true)) {
            val h = registered()
            h.transport.answer(CLAIM, upgraded)
            val answer = h.transport.hold(CLAIM)
            h.open()
            h.answer(false)
            if (yes) h.answer(true)
            answer.release()
            h.settle()
            assertEquals(true, h.savedInstall!!["referrer_claimed"])
            assertEquals("upgraded", Adto.currentInstall?.claim)
            h.answer(true)
            assertEquals(0, h.claimsOver(2).size)
        }
    }

    @Test
    fun `a no while the registration is on its way leaves the late answer for the next start`() {
        val h = installHarness()
        h.device.referrers += play
        h.device.delays["storeReferrers"] = 7000
        val answer = h.transport.hold(INSTALLS)
        h.open()
        h.advance(6000)
        h.answer(false)
        answer.release()
        h.advance(10_000)
        assertEquals("tracked", h.savedInstall!!["status"])
        h.answer(true)
        h.advance(60_000)
        assertEquals(0, h.claims.size)
        h.device.delays.clear()
        assertEquals(1, h.claimsOver(3).size)
        assertEquals(0, h.installs.size)
    }

    @Test
    fun `what was read before a no, for a try that failed, is not claimed after the next yes`() {
        val h = installHarness()
        h.device.referrers += play
        h.device.delays["storeReferrers"] = 7000
        h.transport.answer(INSTALLS, 503, "{}")
        h.open()
        h.advance(7000)
        assertEquals("it left without the store's answer", setOf(null), h.installs.map { it["install_referrer"] }.toSet())
        h.answer(false)

        h.device.delays.clear()
        h.device.referrers += Store.GOOGLE_PLAY to StoreReferrer(ReferrerStatus.ERROR)
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic"))
        h.answer(true)
        h.advance(60_000)
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals("error", h.installs.last()["referrer_status"])
        assertEquals(0, h.claims.size)
    }

    @Test
    fun `a no at any step after a replayed registration leaves its referrer to one claim`() {
        val claimedAt = mutableSetOf<String>()
        for (steps in 0..60) {
            val h = installHarness()
            h.device.referrers += play
            h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic").replaceFirst("{", """{"replayed":true,"""))
            val answer = h.transport.hold(INSTALLS)
            h.open()
            assertEquals(1, h.installs.size)
            answer.release()
            var before = -1
            h.onLineAfter(steps) {
                h.setEnabled(false)
                it.line.post { before = h.claims.size }
            }
            h.advance(60_000)
            assertEquals("$steps: none after the no", before, h.claims.size)
            assertEquals("$steps", "tracked", h.savedInstall!!["status"])
            assertEquals("$steps", before == 1, h.savedInstall!!["referrer_claimed"])
            h.answer(true)
            assertEquals("$steps: a yes has only what the next start finds", before, h.claims.size)
            assertEquals("$steps", 1 - before, h.claimsOver(3).size)
            claimedAt += if (before == 1) "before the no" else "after the yes"
        }
        assertEquals("both sides of it", 2, claimedAt.size)
    }

    @Test
    fun `a no and a yes at once, and a second yes, claim nothing twice`() {
        for (steps in 0..40) {
            val h = registered()
            h.start()
            h.starts.open()
            h.onLineAfter(steps) {
                h.setEnabled(false)
                h.setEnabled(true)
                h.setEnabled(true)
            }
            h.advance(60_000)
            val now = h.claims.size
            assertEquals("$steps", 1, now + h.claimsOver(3).size)
        }
    }

    @Test
    fun `after a saved no nothing is read or claimed`() {
        val h = registered()
        h.start()
        h.answer(false)
        h.reopen()
        h.advance(60_000)
        assertEquals(0, h.device.reads.count { it == "storeReferrers" })
        assertEquals(0L, h.savedInstall!!["referrer_launches"])
        h.answer(true)
        assertEquals("a yes has only what the next start finds", 0, h.claims.size)
        assertEquals(1, h.claimsOver(3).size)
    }
}
