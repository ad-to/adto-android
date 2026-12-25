package app.adto.internal

import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IsoTimeTest {
    private val zone = TimeZone.getDefault()
    private val locale = Locale.getDefault()

    @After
    fun reset() {
        TimeZone.setDefault(zone)
        Locale.setDefault(locale)
    }

    @Test
    fun `writes UTC with milliseconds, whatever the phone's zone and digits are`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
        assertEquals("2026-12-25T10:00:00.007Z", IsoTime.write(1_798_192_800_007))
        assertEquals("1970-01-01T00:00:00.000Z", IsoTime.write(0))
        assertEquals("1969-12-31T23:59:59.999Z", IsoTime.write(-1))
        assertEquals("2024-02-29T23:59:59.000Z", IsoTime.write(1_709_251_199_000))
    }

    @Test
    fun `reads what the SDKs and the server write`() {
        val ten = 1_798_192_800_000
        assertEquals(ten, IsoTime.read("2026-12-25T10:00:00Z"))
        assertEquals(ten + 120, IsoTime.read("2026-12-25T10:00:00.12Z"))
        assertEquals("Flutter writes six digits", ten + 123, IsoTime.read("2026-12-25T10:00:00.123987Z"))
        assertEquals(ten + 999, IsoTime.read("2026-12-25T10:00:00.999999999Z"))
        assertEquals(ten, IsoTime.read("2026-12-25T13:30:00+03:30"))
        assertEquals(ten, IsoTime.read("2026-12-25T05:00:00.000-0500"))
        assertEquals(ten, IsoTime.read("2026-12-25 10:00Z"))
        for (ms in listOf(0L, -1, ten + 7, 4_102_444_800_000)) assertEquals(ms, IsoTime.read(IsoTime.write(ms)))
    }

    @Test
    fun `a time without a zone is the phone's own`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Africa/Cairo"))
        assertEquals(1_798_192_800_123, IsoTime.read("2026-12-25T12:00:00.123456"))
    }

    @Test
    fun `anything else is no time`() {
        for (text in listOf("", "soon", "2026-12-25", "2026-13-01T00:00:00Z", "2026-02-30T00:00:00Z", "2026-12-25T25:00:00Z", "2026-12-25T10:00:00Zzz", "1798192800000")) {
            assertNull(text, IsoTime.read(text))
        }
    }
}
