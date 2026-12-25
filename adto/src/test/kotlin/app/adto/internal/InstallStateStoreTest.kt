package app.adto.internal

import app.adto.device.StateFile
import app.adto.testing.FakeClock
import app.adto.testing.FakeLogger
import app.adto.testing.FakeStorage
import java.util.TimeZone
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The file that says whether the install is registered. Needs Robolectric for Android's JSON. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallStateStoreTest {
    private val storage = FakeStorage()
    private val clock = FakeClock(TestCoroutineScheduler())
    private var store = open()
    private val day = 86_400_000L

    private fun open() = InstallStateStore(storage, clock, FakeLogger())

    private fun restart() {
        storage.relaunch()
        store = open()
    }

    private val file get() = Json.readObject(storage.text(StateFile.INSTALL)!!)!!

    private fun started(decision: InstallDecision) = (decision as InstallDecision.Start).state

    private fun fail(reason: String) = store.update { it.copy(status = InstallStatus.FAILED, lastError = reason) }

    private fun track(id: String) = store.update { it.copy(status = InstallStatus.TRACKED, installId = id) }

    private fun put(status: String, more: String = "") =
        storage.put(StateFile.INSTALL, """{"v":2,"status":"$status","install_attempt_id":"attempt-1","attempt":10,"created_at":"2026-12-23T10:00:00.000Z"$more}""")

    @Test
    fun `the first start begins try 1 and notes it before anything is sent`() {
        val state = started(store.begin(1000))
        assertEquals(1, state.attempt)
        assertTrue(state.attemptId, Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(state.attemptId))
        assertEquals(
            """{"v":2,"status":"pending","install_attempt_id":"${state.attemptId}","attempt":1,"created_at":"2026-12-25T10:00:00.000Z",""" +
                """"attempted_at":"2026-12-25T10:00:00.000Z","package_first_install_ts":1000,"referrer_claimed":false,"referrer_launches":0,""" +
                """"referrer_sent":false,"asa_claimed":false,"plugin_version":"$SDK_VERSION"}""",
            storage.text(StateFile.INSTALL),
        )
    }

    @Test
    fun `every value outlives a restart`() {
        val all = InstallState(
            InstallStatus.FAILED, "a", 3, createdAtMs = 1000, attemptedAtMs = 2000, trackedAtMs = 3000, lastAttemptAtMs = 4000,
            lastError = "dns", installId = "i", firstInstallTime = 5, referrerClaimed = true, referrerStatus = "ok", referrerLaunches = 2,
            referrerSent = true, asaClaimed = true, recoveredFrom = "lost",
        )
        assertEquals(all, InstallState.from(Json.readObject(Json.write(all.toJson()))!!))
    }

    @Test
    fun `a registered install is settled at every later start`() {
        store.begin(1000)
        track("install-1")
        restart()
        assertEquals(InstallDecision.Settled, store.begin(1000))
        assertEquals("install-1", store.current?.installId)
    }

    @Test
    fun `a failed try is followed by one with the same id, and the reason and the first time stay`() {
        val first = started(store.begin(null))
        fail("http_503")
        clock.wallShiftMs = 3_600_000
        restart()
        val second = started(store.begin(null))
        assertEquals(2, second.attempt)
        assertEquals(first.attemptId, second.attemptId)
        assertEquals("http_503", second.lastError)
        assertEquals(first.createdAtMs, second.createdAtMs)
        assertEquals(first.createdAtMs + 3_600_000, second.attemptedAtMs)
    }

    @Test
    fun `a try of a process that ended is waited for, and then it was interrupted`() {
        store.begin(null)
        for ((after, wait) in listOf(0L to 91_000L, 30_000L to 61_000L, 89_999L to 1001L)) {
            clock.wallShiftMs = after
            restart()
            assertEquals("$after", wait, (store.begin(null) as InstallDecision.Busy).againInMs)
        }
        clock.wallShiftMs = 90_000
        restart()
        val next = started(store.begin(null))
        assertEquals(2, next.attempt)
        assertEquals("interrupted", next.lastError)
    }

    @Test
    fun `a try from the future says that the phone's clock was wrong, so nobody waits for it`() {
        store.begin(null)
        clock.wallShiftMs = -1
        restart()
        assertEquals(2, started(store.begin(null)).attempt)
    }

    @Test
    fun `tries go on for 14 days, however many there are`() {
        store.begin(null)
        for (attempt in 2..30) {
            fail("timeout")
            clock.wallShiftMs += 3_600_000
            restart()
            assertEquals(attempt, started(store.begin(null)).attempt)
        }
        fail("timeout")
        clock.wallShiftMs = 14 * day - 1
        restart()
        assertEquals(31, started(store.begin(null)).attempt)
        fail("timeout")
        clock.wallShiftMs = 14 * day
        restart()
        assertEquals(InstallDecision.Settled, store.begin(null))
        assertEquals("abandoned", file["status"])
        assertEquals("2027-01-08T10:00:00.000Z", file["last_attempt_at"])
        restart()
        assertEquals("for good", InstallDecision.Settled, store.begin(null))
    }

    @Test
    fun `a try that was cut off 14 days ago is given up too`() {
        store.begin(null)
        clock.wallShiftMs = 14 * day
        restart()
        assertEquals(InstallDecision.Settled, store.begin(null))
        assertEquals("abandoned", file["status"])
    }

    @Test
    fun `an install that an older version gave up on is tried again while it is young`() {
        put("abandoned", ""","last_error":"AdtoError: request timed out"""")
        val state = started(store.begin(null))
        assertEquals(11, state.attempt)
        assertEquals("attempt-1", state.attemptId)
        assertEquals("AdtoError: request timed out", state.lastError)
        put("abandoned")
        clock.wallShiftMs = 12 * day
        restart()
        storage.log.clear()
        assertEquals(InstallDecision.Settled, store.begin(null))
        assertEquals("nothing to change", listOf("read INSTALL"), storage.log)
    }

    @Test
    fun `a file from another install counts as none`() {
        store.begin(1000)
        track("old")
        restart()
        assertNull(store.load(2000))
        assertNull("also when the phone does not say it the second time", store.load(null))
        val state = started(store.begin(null))
        assertEquals(1, state.attempt)
        assertNull(state.installId)
        assertEquals(2000L, state.firstInstallTime)
    }

    @Test
    fun `without the time on one side the file counts`() {
        store.begin(1000)
        track("i")
        restart()
        assertEquals("i", store.load(null)?.installId)
        put("tracked", ""","install_id":"i"""")
        restart()
        assertEquals("i", store.load(2000)?.installId)
    }

    @Test
    fun `a time that the first try did not learn is noted by the next one`() {
        store.begin(null)
        fail("interrupted")
        store.begin(1000)
        assertEquals(1000L, file["package_first_install_ts"])
    }

    @Test
    fun `a file of an older form, a damaged one and one that cannot be read count as none`() {
        for (text in listOf(
            """{"status":"tracked","tracked_at":"2026-01-01T00:00:00Z"}""",
            """{"v":3,"status":"tracked","install_attempt_id":"a","created_at":"2026-12-25T10:00:00Z"}""",
            """{"v":2,"status":"new","install_attempt_id":"a","created_at":"2026-12-25T10:00:00Z"}""",
            """{"v":2,"status":"tracked","install_attempt_id":"","created_at":"2026-12-25T10:00:00Z"}""",
            """{"v":2,"status":"tracked","install_attempt_id":"a"}""",
            """{"v":2,"status":"tracked","install_att""",
            "[]", "",
        )) {
            storage.put(StateFile.INSTALL, text)
            restart()
            assertEquals(text, 1, started(store.begin(null)).attempt)
        }
        put("tracked")
        storage.failReads += StateFile.INSTALL
        restart()
        assertNull(store.load(null))
        storage.failReads.clear()
        assertEquals("it can be read now", "attempt-1", store.load(null)?.attemptId)
    }

    @Test
    fun `an empty id is none, and a byte order mark does no harm`() {
        put("tracked", ""","install_id":""""")
        storage.put(StateFile.INSTALL, "\uFEFF" + storage.text(StateFile.INSTALL))
        val state = store.load(null)!!
        assertEquals("attempt-1", state.attemptId)
        assertNull(state.installId)
    }

    @Test
    fun `a look changes no file`() {
        put("pending", ""","package_first_install_ts":1000""")
        storage.log.clear()
        store.load(2000)
        assertEquals(listOf("read INSTALL"), storage.log)
    }

    @Test
    fun `times without a zone are the phone's own`() {
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT+3"))
        try {
            put("pending", ""","attempted_at":"2026-12-25T12:59:30.123456"""")
            assertEquals(91_000L - 29_877, (store.begin(null) as InstallDecision.Busy).againInMs)
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    @Test
    fun `a write that was cut off leaves the last state whole`() {
        store.begin(null)
        track("install-1")
        storage.cutAt = "write INSTALL"
        store.update { it.copy(referrerSent = true) }
        restart()
        assertEquals("install-1", store.load(null)?.installId)
        assertEquals(false, store.current?.referrerSent)
    }

    @Test
    fun `a disk that takes nothing changes nothing for this process`() {
        storage.failWrites += StateFile.INSTALL
        val id = started(store.begin(null)).attemptId
        fail("dns")
        val next = started(store.begin(null))
        assertEquals(id, next.attemptId)
        assertEquals(2, next.attempt)
    }

    @Test
    fun `a lost install starts anew under another id, and names the lost one`() {
        val first = started(store.begin(1000)).attemptId
        store.update {
            it.copy(status = InstallStatus.TRACKED, installId = "lost", referrerClaimed = true, referrerStatus = "ok", referrerSent = true, asaClaimed = true)
        }
        clock.wallShiftMs = 30 * day
        assertTrue(store.beginRecovery("lost"))
        assertEquals("another phone's copy of the file is still seen", 1000L, store.current!!.firstInstallTime)
        restart()
        val state = started(store.begin(1000))
        assertNotEquals(first, state.attemptId)
        assertEquals(1, state.attempt)
        assertEquals("lost", state.recoveredFrom)
        assertEquals("its two weeks begin now", clock.wallMs(), state.createdAtMs)
        assertEquals(1000L, state.firstInstallTime)
        assertNull(state.installId)
        assertEquals(listOf(true, "ok", true), listOf(state.referrerClaimed, state.referrerStatus, state.asaClaimed))
        assertFalse("the new one has none", state.referrerSent)
    }

    @Test
    fun `the same loss counts once`() {
        store.begin(null)
        track("lost")
        assertTrue(store.beginRecovery("lost"))
        val id = store.current!!.attemptId
        assertFalse(store.beginRecovery("lost"))
        restart()
        assertFalse("after a restart too", store.beginRecovery("lost"))
        assertEquals(id, store.current!!.attemptId)
    }
}
