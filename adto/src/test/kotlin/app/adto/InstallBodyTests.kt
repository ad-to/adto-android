package app.adto

import app.adto.device.AppInfo
import app.adto.device.Carrier
import app.adto.device.ConnectionType
import app.adto.device.DisplaySettings
import app.adto.device.Hardware
import app.adto.device.MetaReferrer
import app.adto.device.ReferrerStatus
import app.adto.device.Screen
import app.adto.device.Store
import app.adto.device.StoreReferrer
import app.adto.internal.Json
import app.adto.internal.NoClaims
import app.adto.internal.ReferrerAnswer
import app.adto.internal.SDK_VERSION
import app.adto.internal.asObject
import app.adto.testing.FakeClock
import app.adto.testing.FakeTransport
import app.adto.testing.Fixtures
import app.adto.testing.Harness
import app.adto.testing.installHarness
import app.adto.testing.installs
import app.adto.testing.open
import java.util.Locale
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a registration says about the phone, field by field. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallBodyTests {
    private var referrer = ReferrerAnswer("not_available")
    private var readReferrer: suspend () -> ReferrerAnswer = { referrer }
    private var askedReferrerFor: Long? = null

    private fun harness() = installHarness {
        object : NoClaims() {
            override suspend fun referrers(timeoutMs: Long): ReferrerAnswer {
                askedReferrerFor = timeoutMs
                return readReferrer()
            }
        }
    }

    /** The first registration of a phone that [set] changed. */
    private fun body(config: AdtoConfig = Harness.config().build(), set: Harness.() -> Unit = {}): Map<String, Any?> {
        val h = harness()
        h.set()
        h.start(config)
        h.starts.open()
        h.settle()
        return h.installs.single()
    }

    private val installed = FakeClock.START_MS - 60_000

    private val always = mapOf(
        "app_platform" to "android_native",
        "app_version" to "1.2.3",
        "app_build_number" to "45",
        "os" to "android",
        "os_version" to "15",
        "language" to "en_US",
        "timezone" to "3:00:00.000000",
        "utc_offset_min" to 180L,
        "package_name" to "com.example.app",
        "installer_package" to "com.android.vending",
        "install_time" to installed,
        "update_time" to installed,
        "first_install_ts" to installed,
        "install_state" to "install",
        "referrer_status" to "not_available",
        "referrer_attempts" to 0L,
        "referrer_wait_ms" to 0L,
        "attempt" to 1L,
        "created_at_client" to "2026-12-25T10:00:00.000Z",
        "sent_at_client" to "2026-12-25T10:00:00.000Z",
        "metadata" to mapOf(
            "sdk_version" to SDK_VERSION,
            "platform" to "android",
            "is_mobile" to true,
            "api_version" to "v1",
            "logged_via" to "android_native_sdk_auto",
            "timestamp" to "2026-12-25T10:00:00.000Z",
            "build_signature" to "AB".repeat(32),
        ),
    )

    private val ofTheTier = mapOf(
        "device_id" to "0123456789abcdef",
        "device_model" to "Pixel 9",
        "device_manufacturer" to "Google",
        "device_kind" to "phone",
        "cpu_type" to "arm64-v8a",
        "os_build" to "AP4A.250105.002",
        "is_physical_device" to true,
        "screen_width" to "1080",
        "screen_height" to "2424",
        "screen_density" to "2.625",
        "connectivity_type" to "wifi",
        "carrier_mcc" to "602",
        "carrier_mnc" to "02",
        "dark_mode" to false,
        "reduce_motion" to false,
        "web_user_agent" to "Mozilla/5.0 (Linux; Android 15; Pixel 9)",
    )

    @Test
    fun `every field of an ordinary phone, and no other`() {
        val body = body()
        assertTrue(Regex("[0-9a-f-]{36}").matches(body["install_attempt_id"] as String))
        assertEquals(always + ofTheTier, body - "install_attempt_id")
    }

    @Test
    fun `without the device tier nothing of it is sent, or even read`() {
        val h = harness()
        h.start(Harness.config().collect(emptySet()).build())
        h.starts.open()
        h.settle()
        assertEquals(always, h.installs.single() - "install_attempt_id")
        // Meta's referrer is not part of the device tier, and this server knows a Facebook app.
        assertEquals(setOf("appInfo", "signingCertificate", "metaReferrer"), h.device.reads.toSet())
        // The referrers of other stores are something else.
        assertEquals(always, body(Harness.config().collect(setOf(AdtoCollection.OEM_REFERRERS)).build()) - "install_attempt_id")
        assertEquals(always + ofTheTier, body(Harness.config().collect(setOf(AdtoCollection.DEVICE_TIER)).build()) - "install_attempt_id")
    }

    private fun Harness.givesNothing() {
        device.apply {
            languageValue = null
            osVersionValue = null
            deviceIdValue = null
            appInfoValue = AppInfo("com.example.app")
            hardwareValue = Hardware()
            carrierValue = null
            webViewUserAgentValue = null
            signingCertificateValue = null
            screenValue = null
            displaySettingsValue = DisplaySettings()
            connectionTypeValue = null
        }
    }

    private val ofNoPhone = setOf(
        "app_platform", "os", "timezone", "utc_offset_min", "referrer_status", "referrer_attempts", "referrer_wait_ms",
        "install_attempt_id", "attempt", "created_at_client", "sent_at_client", "metadata",
    )

    @Test
    fun `a phone that gives nothing registers all the same`() {
        val body = body { givesNothing() }
        assertEquals(ofNoPhone + "package_name", body.keys)
        assertFalse("build_signature" in body["metadata"].asObject()!!)
    }

    @Test
    fun `a phone whose every read is stuck registers all the same`() {
        val h = harness()
        listOf(
            "deviceId", "appInfo", "hardware", "carrier", "webViewUserAgent", "metaReferrer", "signingCertificate", "screen", "displaySettings",
            "connectionType",
        ).forEach(h.device::hold)
        h.start(Harness.config().fbAppId("42").build())
        h.starts.open()
        // The settings, then the time of the install, then all the others.
        h.advance(2500 + 3000 + 4999)
        assertEquals(0, h.installs.size)
        h.advance(1)
        assertEquals(ofNoPhone + "os_version" + "language", h.installs.single().keys)
    }

    @Test
    fun `the app's own version numbers and store`() {
        assertEquals("com.store", body { device.appInfoValue = device.appInfoValue.copy(installInitiator = "com.store") }["installer_package"])
        assertEquals("com.android.vending", body { device.appInfoValue = device.appInfoValue.copy(installInitiator = null) }["installer_package"])
        val large = body { device.appInfoValue = device.appInfoValue.copy(versionName = "2.0 beta/1", versionCode = 5_000_000_000) }
        assertEquals("2.0 beta/1", large["app_version"])
        assertEquals("5000000000", large["app_build_number"])
    }

    @Test
    fun `an app that was updated long after its install says so`() {
        val body = body { device.appInfoValue = device.appInfoValue.copy(firstInstallTime = installed - 86_400_001) }
        assertEquals("update", body["install_state"])
        assertEquals(installed - 86_400_001, body["first_install_ts"])
        assertEquals(installed - 86_400_001, body["install_time"])
        assertEquals(installed, body["update_time"])
    }

    @Test
    fun `the time zone as flutter_adto writes it`() {
        for ((minutes, text) in listOf(
            0 to "0:00:00.000000", 330 to "5:30:00.000000", -270 to "-4:30:00.000000", -30 to "-0:30:00.000000", 840 to "14:00:00.000000",
        )) {
            val body = body { clock.offsetMin = minutes }
            assertEquals(text, body["timezone"])
            assertEquals(minutes.toLong(), body["utc_offset_min"])
        }
    }

    @Test
    fun `the screen`() {
        val tablet = body { device.screenValue = Screen(2560, 1600, 2f) }
        assertEquals(listOf("tablet", "2560", "1600", "2.000"), listOf("device_kind", "screen_width", "screen_height", "screen_density").map(tablet::get))
        val rounded = body { device.screenValue = Screen(720, 1600, 1.8125f) }
        assertEquals("1.813", rounded["screen_density"])
        val none = body { device.screenValue = Screen(0, 0, 2f) }
        assertEquals(emptySet<String>(), none.keys intersect setOf("device_kind", "screen_width", "screen_height", "screen_density"))
        assertFalse("screen_density" in body { device.screenValue = Screen(720, 1600, 0f) })
    }

    @Test
    fun `numbers are written the same in every language`() {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
        try {
            val body = body()
            assertEquals("2.625", body["screen_density"])
            assertEquals("3:00:00.000000", body["timezone"])
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `the connection, the carrier and the settings of the display`() {
        for (type in ConnectionType.entries) assertEquals(type.wireName, body { device.connectionTypeValue = type }["connectivity_type"])
        val body = body {
            device.carrierValue = Carrier("602", null)
            device.displaySettingsValue = DisplaySettings(darkMode = true, reduceMotion = true)
            device.hardwareValue = Hardware(isPhysical = false)
        }
        assertEquals("602", body["carrier_mcc"])
        assertFalse("carrier_mnc" in body)
        assertEquals(true, body["dark_mode"])
        assertEquals(true, body["reduce_motion"])
        assertEquals(false, body["is_physical_device"])
        assertFalse("only iOS has these", "text_size" in body || "high_contrast" in body)
    }

    @Test
    fun `everything the store that counts said, and a line for each store`() {
        val play = StoreReferrer(
            ReferrerStatus.OK, "adto_click=abcdefgh1234", clickTime = 1000, installBeginTime = 2000, clickServerTime = 1001,
            installBeginServerTime = 2001, installVersion = "1.0", instant = false, attempts = 2, waitMs = 340,
        )
        val samsung = StoreReferrer(ReferrerStatus.TIMEOUT, attempts = 3, waitMs = 5000)
        referrer = ReferrerAnswer("ok", Store.GOOGLE_PLAY, play, attempts = 2, waitMs = 340, all = mapOf(Store.GOOGLE_PLAY to play, Store.SAMSUNG to samsung))
        val body = body(Harness.config().installReferrerTimeoutMs(7000).build())
        assertEquals(7000L, askedReferrerFor)
        val expected = mapOf(
            "referrer_status" to "ok", "referrer_attempts" to 2L, "referrer_wait_ms" to 340L, "referrer_store" to "google_play",
            "install_referrer" to "adto_click=abcdefgh1234", "referrer_click_ts" to 1000L, "install_begin_ts" to 2000L,
            "referrer_click_server_ts" to 1001L, "install_begin_server_ts" to 2001L, "install_version" to "1.0", "google_play_instant" to false,
        )
        assertEquals(expected, body.filterKeys { it in expected })
        assertEquals(
            mapOf(
                "google_play" to mapOf("status" to "ok", "attempts" to 2L, "wait_ms" to 340L),
                "samsung" to mapOf("status" to "timeout", "attempts" to 3L, "wait_ms" to 5000L),
            ),
            body["metadata"].asObject()!!["referrer_reads"],
        )
    }

    @Test
    fun `a store without a referrer is not named as its source`() {
        val organic = StoreReferrer(ReferrerStatus.ORGANIC, referrer = "", installBeginTime = 2000)
        referrer = ReferrerAnswer("organic", Store.GOOGLE_PLAY, organic, all = mapOf(Store.GOOGLE_PLAY to organic))
        val body = body()
        assertEquals("organic", body["referrer_status"])
        assertEquals(2000L, body["install_begin_ts"])
        assertFalse("referrer_store" in body || "install_referrer" in body)
    }

    @Test
    fun `a read of the stores that breaks does not cost the registration`() {
        readReferrer = { error("the store is gone") }
        assertEquals("error", body()["referrer_status"])
    }

    @Test
    fun `Meta is asked with the app's own id, else with the one from the dashboard, and only then`() {
        fun Harness.hasMeta() {
            device.metaReferrerValue = MetaReferrer("""{"a":1}""", 3000, isClickThrough = true)
        }
        val meta = mapOf("meta_referrer" to """{"a":1}""", "meta_referrer_ts" to 3000L, "meta_referrer_is_ct" to true)
        fun metaOf(body: Map<String, Any?>) = body.filterKeys { it.startsWith("meta_") }

        fun Harness.dashboardHas(id: String?) =
            transport.answer("/api/v1/sdk-config", Json.write(Fixtures.wireObject("sdk-config") + ("fb_app_id" to id)))
        assertEquals(emptyMap<String, Any?>(), metaOf(body { hasMeta(); dashboardHas(null) }))
        assertEquals(emptyMap<String, Any?>(), metaOf(body(Harness.config().fbAppId(" ").build()) { hasMeta(); dashboardHas(null) }))
        assertEquals(meta, metaOf(body(Harness.config().fbAppId("42").build()) { hasMeta(); dashboardHas(null) }))
        assertEquals("it is not part of the device tier", meta, metaOf(body(Harness.config().collect(emptySet()).build()) { hasMeta(); dashboardHas("42") }))
        assertEquals(meta, metaOf(body(Harness.config().fbAppId("").build()) { hasMeta(); dashboardHas("42") }))
    }

    @Test
    fun `reads that take long are waited for as long as the stores are, and the others less`() {
        val slow = listOf("deviceId", "hardware", "screen")
        val aside = listOf("connectionType", "carrier", "webViewUserAgent", "displaySettings")
        fun with(ms: Long, config: AdtoConfig.Builder): Set<String> {
            val h = harness()
            (slow + aside).forEach { h.device.delays[it] = ms }
            h.start(config.build())
            h.starts.open()
            h.advance(20_000)
            return h.installs.single().keys
        }
        val ofSlow = setOf("device_id", "device_model", "screen_width")
        val ofAside = setOf("connectivity_type", "carrier_mcc", "web_user_agent", "dark_mode")
        assertEquals(ofSlow + ofAside, with(1400, Harness.config().installReferrerTimeoutMs(0)) intersect ofSlow + ofAside)
        assertEquals(emptySet<String>(), with(1600, Harness.config().installReferrerTimeoutMs(0)) intersect ofSlow + ofAside)
        assertEquals(ofSlow, with(4900, Harness.config()) intersect ofSlow + ofAside)
        assertEquals(emptySet<String>(), with(5100, Harness.config()) intersect ofSlow + ofAside)
    }

    @Test
    fun `no read holds the registration for more than a minute, whatever the app sets`() {
        val h = harness()
        listOf("deviceId", "hardware", "screen").forEach(h.device::hold)
        h.start(Harness.config().installReferrerTimeoutMs(Long.MAX_VALUE).build())
        h.starts.open()
        h.advance(60_000)
        assertEquals(1, h.installs.size)
    }

    @Test
    fun `the reads run at the same time`() {
        val h = harness()
        listOf("signingCertificate", "deviceId", "hardware", "screen", "carrier", "webViewUserAgent").forEach { h.device.delays[it] = 1000 }
        readReferrer = { delay(1000); referrer }
        h.open()
        h.advance(999)
        assertEquals(0, h.installs.size)
        h.advance(1)
        assertEquals(1, h.installs.size)
    }

    @Test
    fun `nothing of the phone gets into the log`() {
        val h = harness()
        h.transport.answer = { FakeTransport.Answer(503, """{"error":{"code":"busy","message":"device 0123456789abcdef"}}""") }
        h.open()
        h.advance(60_000)
        val id = h.installs.first()["install_attempt_id"] as String
        val log = (h.log.debugged + h.log.warnings).joinToString("\n")
        assertTrue(log, "The install was not registered" in log)
        for (secret in listOf("0123456789abcdef", id, "Pixel", "AB".repeat(32))) assertFalse(log, secret in log)
    }

    @Test
    fun `a read of the stores that never ends is ended by a no`() {
        var ended = false
        readReferrer = {
            try {
                awaitCancellation()
            } finally {
                ended = true
            }
        }
        val h = harness()
        h.open()
        h.setEnabled(false)
        h.settle()
        assertTrue(ended)
        assertEquals(0, h.installs.size)
    }
}
