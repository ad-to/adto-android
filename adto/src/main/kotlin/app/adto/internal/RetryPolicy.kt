package app.adto.internal

import java.util.Random
import kotlin.math.roundToLong

internal enum class RetryDecision {
    /** It may pass: try again in this process, after a pause. */
    RETRY_NOW,

    /** The same request would fail again now. The next start of the app may have a fix. */
    RETRY_LATER,

    DONE,
}

/** What follows an attempt to register the install. [status] is null when no answer came. */
internal fun installRetryDecision(status: Int?): RetryDecision = when {
    status == null -> RetryDecision.RETRY_NOW
    status in 200..299 -> RetryDecision.DONE
    status == 408 || status == 429 || status >= 500 -> RetryDecision.RETRY_NOW
    else -> RetryDecision.RETRY_LATER
}

/**
 * Whether the server will never take this event batch, so that it must not hold
 * up the ones behind it. A wrong key, a timeout and too many requests can pass.
 */
internal fun shouldDropEventBatch(status: Int): Boolean =
    status in 400..499 && status != 401 && status != 408 && status != 429

/**
 * The pause after attempt number [attempt], from 1: twice as long each time.
 * [random] takes up to half of it off, so that many phones do not come back at
 * the same moment.
 */
internal fun backoffDelayMs(attempt: Int, baseMs: Long = 1000, maxMs: Long = 60_000, random: Random = Random()): Long {
    val full = baseMs * (1L shl (attempt - 1).coerceIn(0, 20))
    return (full * (0.5 + random.nextDouble() * 0.5)).roundToLong().coerceAtMost(maxMs)
}

private const val LONGEST_PAUSE_MS = 24 * 3_600_000L

/**
 * The pause that a `Retry-After` header asks for: seconds, or a date, but a day
 * at most. A date is on the server's clock, so [nowMs] has to be too. Null when
 * it asks for none.
 */
internal fun retryAfterMs(header: String?, nowMs: Long): Long? {
    val value = header?.trim()?.ifEmpty { null } ?: return null
    if (value.all { it in '0'..'9' }) return (value.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(LONGEST_PAUSE_MS / 1000) * 1000
    return HttpDate.read(value)?.let { (it - nowMs).coerceIn(0, LONGEST_PAUSE_MS) }
}
