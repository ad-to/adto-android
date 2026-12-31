package app.adto

import app.adto.device.ReferrerStatus
import app.adto.device.StateFile
import app.adto.device.Store
import app.adto.device.StoreReferrer
import app.adto.internal.TransportFailure
import app.adto.testing.CLAIM
import app.adto.testing.CLAIM_TAKEN
import app.adto.testing.EVENTS
import app.adto.testing.FakeTransport.Answer
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.INSTALLS
import app.adto.testing.INSTALL_ID
import app.adto.testing.claims
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import app.adto.testing.registeredEarlier
import app.adto.testing.reopen
import app.adto.testing.savedInstall
import app.adto.testing.sentEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the stores know about the install: with the registration, or claimed after it, once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReferrerTests {
    private val ad = "utm_source=apps.facebook.com&utm_content=x"
    private val tap = "adto_click=samsung-click-1&adto_l=demo/welcome"
    private val hasAd = StoreReferrer(ReferrerStatus.OK, referrer = ad)
    private val failed = StoreReferrer(ReferrerStatus.ERROR)
    private val installerFailed = failed.copy(isInstaller = true)
    private val installerHasTap = StoreReferrer(ReferrerStatus.OK, referrer = tap, isInstaller = true)

    private val h = installHarness()

    private val Harness.storeReads get() = device.reads.count { it == "storeReferrers" }
    private val Harness.referrersClaimed get() = claims.map { it.json["install_referrer"] }

    private fun Harness.stores(play: StoreReferrer, samsung: StoreReferrer? = null) {
        device.referrers.clear()
        device.referrers[Store.GOOGLE_PLAY] = play
        samsung?.let { device.referrers[Store.SAMSUNG] = it }
    }

    /** The claims of the next [times] starts. */
    private fun claimsOver(times: Int) = (1..times).flatMap {
        h.reopen()
        h.claims.map { claim -> claim.json }
    }

    private fun upgraded() = Fixtures.wire("install-verdict-matched").replaceFirst("{", """{"claim":"upgraded",""")
        .replace("00000001-0000-4000-8000-000000000000", INSTALL_ID)

    // --- with the registration ---

    @Test
    fun `the registration carries another store's referrer, and the installer's tap still follows it, once`() {
        h.stores(hasAd, installerFailed)
        h.open()
        assertEquals(ad, h.installs.single()["install_referrer"])
        assertEquals("google_play", h.installs.single()["referrer_store"])
        assertEquals("error", h.installs.single()["referrer_status"])
        assertEquals(emptyList<Any>(), claimsOver(1))

        h.stores(hasAd, installerHasTap)
        val claim = claimsOver(1).single()
        assertEquals("late_referrer", claim["claim_source"])
        assertEquals(tap, claim["install_referrer"])
        assertEquals("samsung", claim["referrer_store"])
        assertEquals("ok", claim["referrer_status"])
        assertEquals(emptyList<Any>(), claimsOver(2))
        assertEquals("not asked again", 3, h.storeReads)
    }

    @Test
    fun `a final answer goes with the registration, and nothing follows`() {
        h.stores(StoreReferrer(ReferrerStatus.ORGANIC, isInstaller = true))
        h.open()
        assertEquals("organic", h.installs.single()["referrer_status"])
        assertEquals(true, h.savedInstall!!["referrer_claimed"])
        assertEquals(emptyList<Any>(), h.claims + claimsOver(2))
        assertEquals(1, h.storeReads)
    }

    @Test
    fun `the app decides which stores are asked, then the account, and else all are`() {
        val all = Store.entries.toSet()
        val play = setOf(Store.GOOGLE_PLAY)
        fun asked(account: Boolean?, app: Set<AdtoCollection>?): Set<Store> {
            val h = installHarness()
            val settings = if (account == null) "{}" else """{"app_id":"a","oem_store_referrers":$account}"""
            h.transport.answer("/api/v1/sdk-config", settings)
            h.start(Harness.config().collect(app).build())
            h.starts.open()
            h.settle()
            return h.device.storesAsked.single().first.toSet()
        }
        assertEquals(all, asked(account = null, app = null))
        assertEquals(all, asked(account = true, app = null))
        assertEquals(play, asked(account = false, app = null))
        assertEquals(play, asked(account = true, app = emptySet()))
        assertEquals(all, asked(account = false, app = setOf(AdtoCollection.OEM_REFERRERS)))
    }

    @Test
    fun `a read that breaks costs the registration nothing, and is made again later`() {
        h.device.failures["storeReferrers"] = LinkageError("a store's library")
        h.open()
        assertEquals("error", h.installs.single()["referrer_status"])
        h.reopen()
        assertEquals(2, h.storeReads)
        assertEquals("nothing went wrong inside the SDK", emptyList<String>(), h.log.warnings)
        h.device.failures.clear()
        h.stores(hasAd)
        assertEquals(ad, claimsOver(3).single()["install_referrer"])
    }

    // --- a store that takes long, or never answers ---

    /** The first try is over and events left, both not later than [ms]. */
    private fun assertHeldNoLongerThan(ms: Long, config: AdtoConfig.Builder = Harness.config(), read: Harness.() -> Unit) {
        val h = installHarness()
        h.read()
        h.start(config.build())
        h.starts.open()
        h.settle()
        Adto.trackEvent("e")
        val flush = h.flush()
        h.advance(ms - 1)
        assertEquals("before the limit", 0, h.installs.size)
        assertFalse("events wait for the try", flush.isDone)
        h.advance(1)
        assertEquals("timeout", h.installs.single()["referrer_status"])
        assertEquals(ms, h.installs.single()["referrer_wait_ms"])
        assertFalse("install_referrer" in h.installs.single())
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals(listOf("e"), h.sentEvents.map { it["event_name"] })
        assertEquals(INSTALL_ID, h.transport.sentTo(EVENTS).single().json["install_id"])
        assertTrue(flush.isDone)
    }

    @Test
    fun `a store that never answers holds the registration and the events only until its limit`() {
        assertHeldNoLongerThan(5750) { device.hold("storeReferrers") }
        assertHeldNoLongerThan(5750) { device.stuck += "storeReferrers" }
    }

    @Test
    fun `whatever limit the app sets, there is one`() {
        for ((set, limit) in listOf(-1L to 1250L, 0L to 1250L, 2000L to 2750L)) {
            assertHeldNoLongerThan(limit, Harness.config().installReferrerTimeoutMs(set)) { device.stuck += "storeReferrers" }
        }
        // Longer than the events ever wait.
        for (set in listOf(60_000L, Long.MAX_VALUE)) {
            val h = installHarness()
            h.device.stuck += "storeReferrers"
            h.start(Harness.config().installReferrerTimeoutMs(set).build())
            h.starts.open()
            h.advance(60_749)
            assertEquals(0, h.installs.size)
            h.advance(1)
            assertEquals("tracked", h.savedInstall!!["status"])
        }
    }

    @Test
    fun `an opt-out ends the wait for a store that is stuck, and the next yes registers`() {
        h.device.stuck += "storeReferrers"
        h.open()
        h.setEnabled(false)
        h.settle()
        assertEquals("failed", h.savedInstall!!["status"])
        h.device.stuck.clear()
        h.stores(hasAd)
        h.setEnabled(true)
        h.settle()
        assertEquals(ad, h.installs.single()["install_referrer"])
        assertEquals(emptyList<Any>(), h.claims)
    }

    @Test
    fun `tries that fail do not add one stuck read after the other`() {
        h.device.stuck += "storeReferrers"
        h.transport.answer(INSTALLS, 503, "{}")
        h.open()
        h.advance(3_600_000)
        assertTrue("tries: ${h.installs.size}", h.installs.size > 10)
        assertEquals(1, h.storeReads)
    }

    @Test
    fun `the store is asked for as long as the app says`() {
        h.start(Harness.config().installReferrerTimeoutMs(3000).build())
        h.starts.open()
        h.settle()
        assertEquals(3000L, h.device.storesAsked.single().second)
    }

    @Test
    fun `a referrer that comes after the registration left is claimed, and the store is still asked again`() {
        h.stores(hasAd, installerFailed)
        h.device.hold("storeReferrers")
        h.open()
        h.advance(5750)
        assertFalse("install_referrer" in h.installs.single())
        h.device.release("storeReferrers")
        h.settle()
        assertEquals(CLAIM, h.claims.single().path)
        assertEquals(ad, h.claims.single().json["install_referrer"])
        assertEquals("error", h.claims.single().json["referrer_status"])

        h.stores(hasAd, installerHasTap)
        assertEquals(tap, claimsOver(1).single()["install_referrer"])
        assertEquals(emptyList<Any>(), claimsOver(1))
    }

    @Test
    fun `one that comes while the registration is on its way is claimed after its answer`() {
        h.stores(hasAd)
        h.device.delays["storeReferrers"] = 7000
        val answer = h.transport.hold(INSTALLS)
        h.open()
        h.advance(8000)
        assertEquals(1, h.installs.size)
        assertEquals("the install has no id yet", emptyList<Any>(), h.claims)
        answer.release()
        h.settle()
        assertEquals(listOf<Any?>(ad), h.referrersClaimed)
        assertEquals(true, h.savedInstall!!["referrer_claimed"])
        h.advance(3_600_000)
        assertEquals("once", 1, h.claims.size)
        assertEquals(emptyList<Any>(), claimsOver(2))
    }

    @Test
    fun `one that comes between two tries goes with the second`() {
        h.stores(hasAd)
        h.device.delays["storeReferrers"] = 10_000
        h.transport.answer(INSTALLS, 503, "{}")
        h.open()
        h.advance(10_000)
        h.device.delays.clear()
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic"))
        h.advance(60_000)
        assertEquals(ad, h.installs.last()["install_referrer"])
        assertEquals(emptyList<Any>(), h.claims)
    }

    // --- later starts ---

    @Test
    fun `a store that never answers is asked at five later starts`() {
        h.stores(hasAd, installerFailed)
        h.open()
        assertEquals(emptyList<Any>(), claimsOver(7))
        assertEquals(6, h.storeReads)
        assertEquals(5L, h.savedInstall!!["referrer_launches"])
    }

    @Test
    fun `a later start is counted before the stores are asked`() {
        h.registeredEarlier()
        h.device.hold("storeReferrers")
        // Each of these processes ends while it reads.
        repeat(8) { h.reopen() }
        assertEquals(5, h.storeReads)
        assertEquals(5L, h.savedInstall!!["referrer_launches"])
    }

    @Test
    fun `without a screen nothing is counted, read or claimed`() {
        h.registeredEarlier()
        h.stores(hasAd)
        h.start()
        h.advance(60_000)
        assertEquals(0, h.storeReads)
        assertEquals(0L, h.savedInstall!!["referrer_launches"])
        h.starts.open()
        h.settle()
        assertEquals(listOf<Any?>(ad), h.referrersClaimed)
        h.starts.comeBack()
        h.settle()
        assertEquals("a return is no start", 1, h.storeReads)
    }

    @Test
    fun `an install that is not registered claims nothing`() {
        for (status in listOf("failed", "pending", "abandoned")) {
            val h = installHarness()
            h.stores(hasAd)
            h.transport.answer(INSTALLS, 503, "{}")
            h.registeredEarlier()
            h.storage.put(StateFile.INSTALL, h.storage.text(StateFile.INSTALL)!!.replace("tracked", status))
            h.open()
            h.advance(60_000)
            assertEquals(status, emptyList<Any>(), h.claims)
            assertEquals("$status: no later start", 0L, h.savedInstall!!["referrer_launches"])
        }
    }

    @Test
    fun `a file that lost its id counts nothing and asks no store`() {
        h.registeredEarlier()
        h.storage.put(StateFile.INSTALL, h.storage.text(StateFile.INSTALL)!!.replace(""""install_id":"$INSTALL_ID",""", ""))
        h.stores(hasAd)
        h.open()
        repeat(3) { h.reopen() }
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals(0, h.storeReads)
        assertEquals(0L, h.savedInstall!!["referrer_launches"])
    }

    @Test
    fun `a referrer that Play gives only later is claimed once, while the installer keeps failing`() {
        h.stores(failed, installerFailed)
        h.open()
        assertFalse("install_referrer" in h.installs.single())
        h.stores(hasAd, installerFailed)
        val claim = claimsOver(6).single()
        assertEquals(ad, claim["install_referrer"])
        assertEquals("google_play", claim["referrer_store"])
        assertEquals("error", claim["referrer_status"])
        assertEquals(6, h.storeReads)
    }

    @Test
    fun `after a claim under the installer's status, its tap is still claimed`() {
        h.stores(failed, installerFailed)
        h.open()
        h.stores(hasAd, installerFailed)
        assertEquals(ad, claimsOver(2).single()["install_referrer"])
        h.stores(hasAd, installerHasTap)
        val claim = claimsOver(2).single()
        assertEquals(tap, claim["install_referrer"])
        assertEquals("ok", claim["referrer_status"])
    }

    @Test
    fun `an answer without a referrer is claimed too when it is final`() {
        h.registeredEarlier()
        h.stores(StoreReferrer(ReferrerStatus.ORGANIC, isInstaller = true))
        val claim = claimsOver(3).single()
        assertEquals("organic", claim["referrer_status"])
        assertFalse("install_referrer" in claim || "referrer_store" in claim)
        assertEquals("organic", h.savedInstall!!["referrer_status"])
    }

    @Test
    fun `one that is not final, on a registration that the server answered before, is claimed once by the next start`() {
        h.transport.answer(INSTALLS, replay)
        h.stores(hasAd, installerFailed)
        h.open()
        assertEquals(ad, h.installs.single()["install_referrer"])
        assertEquals(emptyList<Any>(), h.claims)
        assertEquals(ad, claimsOver(3).single()["install_referrer"])
    }

    // --- a registration that the server had already answered ---

    private val replay = Fixtures.wire("install-verdict-organic").replaceFirst("{", """{"replayed":true,""")

    /** The first try leaves without the stores' answer, and its own answer gets lost. */
    private fun loseTheFirstAnswer() {
        h.stores(hasAd, installerFailed)
        h.device.delays["storeReferrers"] = 7000
        h.transport.fail(INSTALLS)
        h.open()
        h.advance(8000)
        assertTrue(h.installs.isNotEmpty() && h.installs.none { "install_referrer" in it })
        assertEquals("failed", h.savedInstall!!["status"])
        h.transport.answer(INSTALLS, replay)
        h.device.delays.clear()
    }

    @Test
    fun `a final referrer that the server did not look at, because the first answer got lost, is claimed at once`() {
        loseTheFirstAnswer()
        h.stores(hasAd, installerHasTap)
        h.transport.answer(CLAIM, upgraded())
        h.advance(60_000)
        assertEquals(tap, h.installs.last()["install_referrer"])
        assertEquals("not what the first read had", listOf<Any?>(tap), h.referrersClaimed)
        assertEquals("samsung", h.claims.single().json["referrer_store"])
        assertEquals("ok", h.claims.single().json["referrer_status"])
        assertEquals(true, h.savedInstall!!["referrer_claimed"])
        assertEquals("upgraded", Adto.currentInstall?.claim)
        h.advance(3_600_000)
        assertEquals("once", 1, h.claims.size)
        assertEquals(emptyList<Any>(), claimsOver(2))
    }

    @Test
    fun `without a referrer there is nothing to claim after it`() {
        loseTheFirstAnswer()
        h.stores(StoreReferrer(ReferrerStatus.ORGANIC, isInstaller = true))
        h.advance(60_000)
        assertEquals("organic", h.installs.last()["referrer_status"])
        assertEquals("tracked", h.savedInstall!!["status"])
        assertEquals(true, h.savedInstall!!["referrer_claimed"])
        assertEquals(emptyList<Any>(), h.claims + claimsOver(2))
    }

    @Test
    fun `it stays open until the server has answered the claim`() {
        // Each time the claim does not get there, or its answer does not get back before the process ends.
        val ends = mapOf<String, Harness.() -> Unit>(
            "before it is sent" to { transport.holdBeforeSend(CLAIM).also { open() }.let { assertEquals(1, it.waiting) } },
            "before its answer" to { transport.hold(CLAIM).also { open() }.let { assertEquals(1, it.waiting) } },
            "no connection" to { transport.fail(CLAIM).also { open() } },
            "a server that is down" to { transport.answer(CLAIM, 503, "{}").also { open() } },
            "an answer that names no install" to { transport.answer(CLAIM, """{"claim":"unchanged"}""").also { open() } },
        )
        for ((name, run) in ends) {
            val h = installHarness()
            h.stores(hasAd)
            h.transport.answer(INSTALLS, replay)
            h.run()
            assertEquals(name, listOf("tracked", "ok", false), listOf("status", "referrer_status", "referrer_claimed").map(h.savedInstall!!::get))
            h.end()
            // The next process has a server that answers.
            h.transport.answer = { if (it.path == CLAIM) Answer(200, CLAIM_TAKEN) else null }
            h.transport.holdNoMore()
            h.start()
            h.starts.open()
            h.settle()
            assertEquals(name, listOf<Any?>(ad), h.referrersClaimed)
            assertEquals(name, true, h.savedInstall!!["referrer_claimed"])
            h.reopen()
            assertEquals(name, emptyList<Any>(), h.claims)
        }
    }

    @Test
    fun `a file without the newer fields counts as nothing sent`() {
        h.registeredEarlier(id = "ins_1", more = """"referrer_claimed":false,"referrer_status":"error","referrer_launches":1,"plugin_version":"1.4.0"""")
        h.stores(hasAd, installerFailed)
        h.open()
        assertEquals(emptyList<Any>(), h.installs)
        assertEquals("$INSTALLS/ins_1/claim", h.claims.single().path)
        assertEquals(emptyList<Any>(), claimsOver(2))
    }

    // --- the request ---

    @Test
    fun `a claim names the referrer in the fields of the registration, and the store's times as they are`() {
        val answer = StoreReferrer(
            ReferrerStatus.OK, tap, clickTime = 1_760_000_000_000, installBeginTime = 1_760_000_020_000, clickServerTime = 1_760_000_001_000,
            installBeginServerTime = 1_760_000_021_000, installVersion = "1.2.3", instant = false, isInstaller = true, attempts = 2, waitMs = 40,
        )
        fun harness() = installHarness().apply {
            // The phone's clock is two hours behind.
            transport.serverAheadMs = 7_200_000
            stores(answer)
        }
        val registration = harness().apply { open() }.installs.single()
        val h = harness()
        h.registeredEarlier()
        h.open()
        val sent = h.claims.single()
        assertEquals("POST $CLAIM", "$sent")
        assertEquals(15_000L, sent.request.timeoutMs)
        val claim = sent.json
        assertEquals(
            mapOf(
                "claim_source" to "late_referrer",
                "install_referrer" to tap,
                "referrer_store" to "google_play",
                "referrer_status" to "ok",
                "referrer_attempts" to 2L,
                "referrer_wait_ms" to 0L,
                "referrer_click_ts" to 1_760_000_000_000,
                "install_begin_ts" to 1_760_000_020_000,
                "referrer_click_server_ts" to 1_760_000_001_000,
                "install_begin_server_ts" to 1_760_000_021_000,
                "install_version" to "1.2.3",
                "google_play_instant" to false,
                "attempt" to 3L,
            ),
            claim,
        )
        for (field in claim.keys - "claim_source" - "attempt") assertEquals(field, registration[field], claim[field])
    }

    @Test
    fun `an id is one part of the address, whatever is in it`() {
        h.registeredEarlier(id = "a/b?c")
        h.stores(hasAd)
        h.open()
        assertEquals("$INSTALLS/a%2Fb%3Fc/claim", h.claims.single().path)
    }

    @Test
    fun `the log names no referrer and no id`() {
        h.registeredEarlier()
        h.stores(hasAd)
        h.transport.answer(CLAIM, 400, """{"error":{"code":"bad_request","message":"bad referrer $ad of $INSTALL_ID"}}""")
        h.open()
        val lines = h.log.debugged + h.log.warnings
        assertTrue(lines.any { "referrer was not claimed" in it })
        for (secret in listOf(ad, INSTALL_ID, Harness.API_KEY)) assertFalse(lines.any { secret in it })
    }

    // --- the answer ---

    @Test
    fun `an answer that changes the verdict is told to the app, once`() {
        h.transport.answer(CLAIM, upgraded())
        h.registeredEarlier()
        h.stores(hasAd)
        val heard = mutableListOf<AdtoInstall>()
        h.start()
        Adto.addInstallListener { heard += it }
        h.starts.open()
        h.settle()
        assertEquals(listOf("upgraded"), heard.map { it.claim })
        assertEquals(INSTALL_ID, heard.single().installId)
        assertEquals("upgraded", Adto.currentInstall?.claim)
        h.reopen()
        assertNull(Adto.currentInstall)
        assertEquals(emptyList<Any>(), h.claims)
    }

    @Test
    fun `it is saved before the app hears of it`() {
        h.transport.answer(CLAIM, upgraded())
        h.registeredEarlier()
        h.stores(hasAd)
        val told = mutableListOf<AdtoInstall?>()
        h.start()
        h.storage.during = { if (it == "write INSTALL") told += Adto.currentInstall }
        h.starts.open()
        h.settle()
        assertEquals("the count of this start, then the claim", listOf(null, null), told)
        assertEquals("upgraded", Adto.currentInstall?.claim)
    }

    @Test
    fun `an answer that changes nothing is not told`() {
        for (claim in listOf("unchanged", "rejected")) {
            val h = installHarness()
            h.transport.answer(CLAIM, upgraded().replace("upgraded", claim))
            h.registeredEarlier()
            h.stores(hasAd)
            h.open()
            assertEquals(1, h.claims.size)
            assertEquals(claim, true, h.savedInstall!!["referrer_claimed"])
            assertNull(claim, Adto.currentInstall)
        }
    }

    @Test
    fun `a claim that failed is sent by a later start, once, and what is final ends it`() {
        val again = listOf(
            "no connection" to Answer(0, "", failure = TransportFailure.CONNECTION),
            "a server that is down" to Answer(503, "{}"),
            "too many requests" to Answer(429, "{}"),
            "a refusal" to Answer(403, "{}"),
            "a page of the Wi-Fi network" to Answer(200, """{"ok":true}""", fromServer = false),
            // A gateway can name a request of its own.
            "an answer that names no install" to Answer(200, """{"ok":true}"""),
            "an answer with an empty id" to Answer(200, """{"install_id":"","claim":"unchanged"}"""),
            "an answer with a blank id" to Answer(200, """{"install_id":" ","claim":"unchanged"}"""),
            "an answer with an id that is no text" to Answer(200, """{"install_id":null,"claim":"unchanged"}"""),
            "an answer without a body" to Answer(200, ""),
            "another one's 404" to Answer(404, "{}", fromServer = false),
            "a redirect" to Answer(302, ""),
        )
        val over = listOf("an answer" to Answer(200, CLAIM_TAKEN), "an install nobody knows" to Answer(404, """{"error":{"code":"not_found"}}"""))
        for ((name, answer) in again + over) {
            val h = installHarness()
            h.registeredEarlier()
            h.stores(hasAd)
            h.transport.answer = { if (it.path == CLAIM) answer else null }
            h.open()
            h.advance(600_000)
            assertEquals("$name: not again in this process", 1, h.claims.size)
            assertEquals(name, name in over.map { it.first }, h.savedInstall!!["referrer_claimed"])
            h.transport.answer = null
            val later = (1..3).sumOf {
                h.reopen()
                h.claims.size
            }
            assertEquals(name, if (name in over.map { it.first }) 0 else 1, later)
        }
    }

    @Test
    fun `a claim that never gets an answer with an install is sent at five later starts`() {
        h.registeredEarlier()
        h.stores(hasAd)
        h.transport.answer(CLAIM, """{"ok":true}""")
        assertEquals(5, claimsOver(7).size)
        assertEquals(5, h.storeReads)
        assertEquals(false, h.savedInstall!!["referrer_claimed"])
    }

    @Test
    fun `a first referrer under a status that is not final counts as sent only when the answer names the install`() {
        h.registeredEarlier()
        h.stores(hasAd, installerFailed)
        h.transport.answer(CLAIM, """{"ok":true}""")
        assertEquals(1, claimsOver(1).size)
        assertEquals(false, h.savedInstall!!["referrer_sent"])
        h.transport.answer(CLAIM, CLAIM_TAKEN)
        assertEquals(ad, claimsOver(1).single()["install_referrer"])
        assertEquals(true, h.savedInstall!!["referrer_sent"])
        assertEquals(emptyList<Any>(), claimsOver(2))
    }

    @Test
    fun `an answer that names no install is not told to the app, and nothing is sent again after a no`() {
        h.registeredEarlier()
        h.stores(hasAd)
        h.transport.answer(CLAIM, """{"claim":"upgraded","matched":true}""")
        h.open()
        assertEquals(1, h.claims.size)
        assertNull(Adto.currentInstall)
        h.setEnabled(false)
        h.settle()
        assertEquals(emptyList<Any>(), claimsOver(2))
        h.transport.answer(CLAIM, CLAIM_TAKEN)
        h.setEnabled(true)
        h.settle()
        assertEquals("the next start asks", emptyList<Any>(), h.claims)
        assertEquals(ad, claimsOver(3).single()["install_referrer"])
        assertEquals(true, h.savedInstall!!["referrer_claimed"])
    }

    @Test
    fun `a first referrer under a status that is not final ends at a 404 too`() {
        h.registeredEarlier()
        h.stores(hasAd, installerFailed)
        h.transport.answer(CLAIM, 404, "{}")
        assertEquals(1, claimsOver(4).size)
        assertEquals(1, h.storeReads)
        assertEquals("error", h.savedInstall!!["referrer_status"])
    }

    @Test
    fun `a claim whose answer a process did not live to save is sent again`() {
        h.registeredEarlier()
        h.stores(hasAd)
        val answer = h.transport.hold(CLAIM)
        h.open()
        assertEquals(1, h.claims.size)
        h.end()
        answer.release()
        h.settle()
        assertEquals(false, h.savedInstall!!["referrer_claimed"])
        assertEquals(1, claimsOver(3).size)
    }

    @Test
    fun `the events do not wait for a late read or a claim`() {
        h.registeredEarlier()
        h.stores(hasAd)
        h.device.stuck += "storeReferrers"
        h.start()
        h.starts.open()
        Adto.trackEvent("e")
        h.flush()
        h.settle()
        assertEquals(1, h.sentEvents.size)
    }

    // --- an install that the server lost ---

    private val newId = "00000003-0000-4000-8000-000000000000"

    private fun lose() {
        h.transport.answer(INSTALLS, Fixtures.wire("install-verdict-organic").replace(INSTALL_ID, newId))
        h.onLine { it.install.recover(INSTALL_ID) }
    }

    @Test
    fun `a claim for a lost install says nothing about the new one`() {
        h.registeredEarlier()
        h.stores(hasAd, installerFailed)
        h.transport.answer(CLAIM, upgraded())
        val answer = h.transport.hold(CLAIM)
        h.open()
        h.device.hold("storeReferrers")
        lose()
        h.advance(5750)
        assertEquals(newId, h.savedInstall!!["install_id"])
        answer.release()
        h.settle()
        assertEquals(false, h.savedInstall!!["referrer_sent"])
        assertEquals("the verdict of the new one stays", newId, Adto.currentInstall?.installId)
        // What the stores say now is for the new one.
        h.device.release("storeReferrers")
        h.settle()
        assertEquals(listOf(CLAIM, "$INSTALLS/$newId/claim"), h.claims.map { it.path })
        assertEquals(true, h.savedInstall!!["referrer_sent"])
    }

    @Test
    fun `a read that a lost install and the new one wait for is claimed once`() {
        h.registeredEarlier()
        h.stores(hasAd)
        h.device.hold("storeReferrers")
        h.open()
        lose()
        h.advance(5750)
        assertEquals(newId, h.savedInstall!!["install_id"])
        h.device.release("storeReferrers")
        h.settle()
        assertEquals(listOf("$INSTALLS/$newId/claim"), h.claims.map { it.path })
        assertEquals(1, h.storeReads)
    }

    @Test
    fun `at no step is a claim sent for an install that is lost`() {
        var claimed = 0
        var stopped = 0
        for (steps in 0..40) {
            val h = installHarness()
            h.registeredEarlier()
            h.stores(hasAd)
            h.device.hold("storeReferrers")
            h.open()
            h.transport.answer(INSTALLS, 503, "{}")
            var lost = false
            h.device.release("storeReferrers")
            h.onLineAfter(steps) {
                it.install.recover(INSTALL_ID)
                lost = it.installId == null
            }
            h.settle()
            assertTrue("$steps", lost)
            if (h.claims.isEmpty()) stopped++ else claimed++
            // One that was signed before may still leave. Its body has the tries of the lost install.
            assertTrue("$steps", h.claims.all { it.json["attempt"] == 3L })
        }
        assertTrue("both sides of it: $claimed claimed, $stopped stopped", claimed > 0 && stopped > 0)
    }
}
