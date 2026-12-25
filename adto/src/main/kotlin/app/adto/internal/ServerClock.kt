package app.adto.internal

import kotlin.math.abs

/** Less is no gap: the header has whole seconds, and the answer took time to arrive. */
internal const val CLOCK_GAP_MIN_MS = 60_000L

/** On a queued event: the gap that was known when it was queued. Never sent. */
internal const val EVENT_CLOCK_GAP = "_adto_clock_gap_ms"

/** On a queued event: the gap that was known when the link in its `open_at` opened the app. Never sent. */
internal const val OPEN_CLOCK_GAP = "_adto_open_clock_gap_ms"

/** No phone is two hundred years off. Something else wrote such a note. */
private const val CLOCK_GAP_MAX_MS = 200 * 366 * 86_400_000L

/**
 * How far the phone's clock is from the server's, learned from every answer. A
 * phone with a wrong time would sign each request outside the server's window.
 * Only the signature, the times of events and the day of the ping use it.
 * Nothing is saved: each process learns it again. On the line only.
 */
internal class ServerClock(private val phone: Clock) {
    /** Server minus phone. 0 until an answer says otherwise. */
    var offsetMs: Long = 0
        private set

    /** Whether an answer has told the time in this process. */
    var known: Boolean = false
        private set

    fun nowMs(): Long = phone.wallMs() + offsetMs

    /** Learns from an answer's headers. One that is not from the server itself, but from a proxy or a login page, has no `x-request-id`. */
    fun observe(headers: Map<String, String>) {
        if ("x-request-id" !in headers) return
        val server = headers["date"]?.let { HttpDate.read(it) } ?: return
        val gap = server - phone.wallMs()
        offsetMs = if (abs(gap) >= CLOCK_GAP_MIN_MS) gap else 0
        known = true
    }

    /** What to note on something recorded now; null while nobody told the time. */
    fun gapToRecordMs(): Long? = offsetMs.takeIf { known }

    /**
     * A queued event as it is sent: without the notes, and with its times on the
     * server's clock. Each moves by the gap known when it was recorded, or by
     * today's when none was. While no answer told the time, the times stay on
     * the phone's clock, as the signature does.
     */
    fun eventToSend(event: Map<String, Any?>): Map<String, Any?> {
        val sent = LinkedHashMap(event)
        sent -= EVENT_CLOCK_GAP
        sent -= OPEN_CLOCK_GAP
        if (!known) return sent
        fun shift(time: String, note: String) {
            if (time in sent) sent[time] = shiftIso(sent[time], (event[note] as? Long)?.takeIf { it in -CLOCK_GAP_MAX_MS..CLOCK_GAP_MAX_MS } ?: offsetMs)
        }
        shift("client_timestamp", EVENT_CLOCK_GAP)
        shift("open_at", OPEN_CLOCK_GAP)
        return sent
    }
}

/** An ISO time moved by [byMs]. By nothing, or when it is no time, it stays as it was written. */
internal fun shiftIso(value: Any?, byMs: Long): Any? {
    if (value !is String || byMs == 0L) return value
    return IsoTime.read(value)?.let { IsoTime.write(it + byMs) } ?: value
}

/** The server did not take the request because of the time it was signed with. Nothing was counted. */
internal fun HttpResponse.isClockRefusal(): Boolean =
    status == 401 && Json.readObject(text())?.obj("error")?.string("code") == "stale_timestamp"

internal fun HttpResponse.text(): String = body.toString(Charsets.UTF_8)
