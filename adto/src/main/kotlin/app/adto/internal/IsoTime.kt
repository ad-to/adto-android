package app.adto.internal

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/**
 * ISO 8601 times. Written in UTC with milliseconds. Read as every AdTo SDK
 * writes them: with up to 9 digits after the second, in UTC, with an offset, or
 * without a zone, which means the phone's own.
 */
internal object IsoTime {
    private val utc = TimeZone.getTimeZone("UTC")

    private val format = Regex(
        """(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:[.,](\d{1,9}))?)?(?:([zZ])|([+-])(\d{2}):?(\d{2}))?""",
    )

    /** `2026-12-25T10:11:12.123Z` for milliseconds since 1970. */
    fun write(ms: Long): String {
        // The root locale: others have their own digits.
        val c = GregorianCalendar(utc, Locale.ROOT).apply { timeInMillis = ms }
        return String.format(
            Locale.ROOT,
            "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ",
            c[Calendar.YEAR], c[Calendar.MONTH] + 1, c[Calendar.DAY_OF_MONTH],
            c[Calendar.HOUR_OF_DAY], c[Calendar.MINUTE], c[Calendar.SECOND], c[Calendar.MILLISECOND],
        )
    }

    /** Milliseconds since 1970; null when [text] is no such time. */
    fun read(text: String): Long? {
        val parts = format.matchEntire(text.trim())?.groupValues ?: return null
        fun number(i: Int) = parts[i].ifEmpty { "0" }.toInt()
        val hasZone = parts[8].isNotEmpty() || parts[9].isNotEmpty()
        val calendar = GregorianCalendar(if (hasZone) utc else TimeZone.getDefault(), Locale.ROOT).apply {
            isLenient = false
            clear()
            set(number(1), number(2) - 1, number(3), number(4), number(5), number(6))
            set(Calendar.MILLISECOND, parts[7].padEnd(3, '0').take(3).toInt())
        }
        val local = try {
            calendar.timeInMillis
        } catch (_: IllegalArgumentException) {
            // No such day or hour.
            return null
        }
        val offset = (number(10) * 60L + number(11)) * 60_000
        return if (parts[9] == "-") local + offset else local - offset
    }
}

/** The dates in HTTP headers, in the one form that servers write today: `Sun, 06 Nov 1994 08:49:37 GMT`. */
internal object HttpDate {
    private val format = Regex("""[A-Z][a-z]{2}, (\d{2}) ([A-Z][a-z]{2}) (\d{4}) (\d{2}:\d{2}:\d{2}) GMT""")
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** Milliseconds since 1970; null when [text] is no such date. */
    fun read(text: String): Long? {
        val (day, name, year, time) = format.matchEntire(text.trim())?.destructured ?: return null
        val month = (months.indexOf(name) + 1).toString().padStart(2, '0')
        return IsoTime.read("$year-$month-${day}T${time}Z")
    }
}
