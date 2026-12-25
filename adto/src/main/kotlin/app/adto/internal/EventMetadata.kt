package app.adto.internal

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap

/** Deeper values, and cycles, are left out. */
private const val MAX_DEPTH = 32

/** Not even a list of zeros with more items fits in one event. */
private const val MAX_ITEMS = 16 * 1024

/** The steps that the data of one event may take. Many times what any event needs that can be sent. */
private const val MAX_STEPS = 16L * EventQueue.MAX_EVENT_BYTES

/** The server takes no larger request for a link. */
internal const val MAX_LINK_BYTES = 1024 * 1024

/** The same for the data of a link. Data that fits has an eighth of these values at most, and may have others that are left out. */
private const val MAX_LINK_STEPS = 4L * MAX_LINK_BYTES

/**
 * What a collection of the app that throws counts as. To make and catch the
 * exception takes as long as hundreds of plain values, so data full of such
 * collections would else hold up the app's call many times longer.
 */
private const val FAILURE_STEPS = 256

/** For a value that cannot be sent. */
private val OMIT = Any()

/**
 * In place of data that takes too long to copy: its event is dropped, because
 * half of the data would say something else. This very object, as an app can
 * give an empty map too.
 */
internal val TOO_MUCH_DATA: Map<String, Any?> = Collections.unmodifiableMap(HashMap())

/**
 * A copy of the app's [metadata] as JSON can carry it, so that no value loses
 * the event and a later change to the app's map changes nothing: a date becomes
 * its ISO 8601 UTC text, an enum its name. NaN, a number that is infinite or
 * larger than a double can be, and any other object are left out of a map, and
 * are null in a list. Keys that are numbers or booleans become text; other keys
 * that are no text are left out.
 */
internal fun jsonSafeMetadata(metadata: Map<*, *>?): Map<String, Any?>? =
    copyOf(metadata, maxBytes = Long.MAX_VALUE, maxSteps = Long.MAX_VALUE)

/**
 * The same for the data of an event. It ends where the text is surely larger
 * than an event can be: a list that stands many times in others is small in the
 * app's memory and endless as text. What is copied until then is too large
 * already, so the queue drops the event. [TOO_MUCH_DATA] when it is small as
 * text, but takes too many steps: parts that are left out can do that.
 */
internal fun eventMetadata(metadata: Map<*, *>?): Map<String, Any?>? = try {
    copyOf(metadata, EventQueue.MAX_EVENT_BYTES.toLong(), MAX_STEPS)
} catch (_: GivenUp) {
    TOO_MUCH_DATA
}

/**
 * The same for the data of a link, which stays with the link, so it is never
 * cut: null when it is too large to copy or takes too many steps, has more than
 * [MAX_DEPTH] maps and lists inside each other, contains itself, or fails while it
 * is read. Whether the server takes what is left is only known for the whole link.
 */
internal fun linkMetadata(metadata: Map<*, *>): Map<String, Any?>? = try {
    copyOf(metadata, MAX_LINK_BYTES.toLong(), MAX_LINK_STEPS, whole = true)
} catch (_: GivenUp) {
    null
}

/** Ends a copy at once, wherever it is. */
private class GivenUp : Exception()

private fun copyOf(metadata: Map<*, *>?, maxBytes: Long, maxSteps: Long, whole: Boolean = false): Map<String, Any?>? {
    if (metadata == null) return null
    val safe = MetadataCopy(maxBytes, maxSteps, whole).copy(metadata)
    @Suppress("UNCHECKED_CAST")
    return if (safe === OMIT) emptyMap() else safe as Map<String, Any?>
}

/** Throws [GivenUp] after [maxSteps], and with [whole] also where it would leave out a map or list, or a part of one. */
private class MetadataCopy(private val maxBytes: Long, private val maxSteps: Long, private val whole: Boolean) {
    /** The maps and lists around the current value. */
    private val path = IdentityHashMap<Any, Unit>()

    /** The text of the copy has at least this size. Never more than the real one, or an event that fits would be lost. */
    private var bytes = 0L

    /** Every value that was read, also of what is left out, and [FAILURE_STEPS] for each failure. Unlike [bytes] it is never set back. */
    private var steps = 0L

    /** Those of [steps] that are values of the maps and lists around the current one. They all stay in memory until it is copied. */
    private var held = 0L

    private fun count(more: Int = 1) {
        steps += more
        if (steps > maxSteps) throw GivenUp()
    }

    /** Counts one value of a map or list, while the app's collection is read: it may never end. */
    private fun countValue() {
        count()
        held++
        // In a text that is sent whole each takes two characters at least.
        if (whole && held > maxBytes / 2) throw GivenUp()
    }

    fun copy(value: Any?): Any? {
        val safe = convert(value)
        // A text with its quotes. Anything else is a character at least: of a map or list it is one of the brackets.
        if (safe !== OMIT) bytes += if (safe is String) safe.length + 2 else 1
        return safe
    }

    private fun convert(value: Any?): Any? = when (value) {
        null, is Boolean, is String -> value
        is CharSequence, is Char -> value.toString()
        is Byte, is Short, is Int, is Long -> (value as Number).toLong()
        // One that no double can hold would be read back as infinite, and hold up every event of its batch.
        is BigInteger, is BigDecimal -> if ((value as Number).toDouble().isFinite()) value else OMIT
        is Float -> if (value.isFinite()) value.toString().toDouble() else OMIT
        is Number -> value.toDouble().takeIf { it.isFinite() } ?: OMIT
        is Date -> IsoTime.write(value.time)
        is Enum<*> -> value.name
        is Map<*, *> -> inside(value) { copyMap(value) }
        is Iterable<*> -> inside(value) { copyList(value) }
        is Array<*> -> inside(value) { copyList(value.asList()) }
        else -> OMIT
    }

    /** The same value may stand in two places, but not inside itself. */
    private inline fun inside(value: Any, copy: () -> Any): Any {
        if (path.size >= MAX_DEPTH || path.containsKey(value)) return leaveOut()
        path[value] = Unit
        val before = bytes
        val heldBefore = held
        return try {
            copy()
        } catch (e: GivenUp) {
            throw e
        } catch (_: Exception) {
            // The app's own collection failed, or changed while it was read.
            bytes = before
            count(FAILURE_STEPS)
            leaveOut()
        } finally {
            held = heldBefore
            path.remove(value)
        }
    }

    private fun leaveOut(): Any = if (whole) throw GivenUp() else OMIT

    private fun isFull(): Boolean = bytes > maxBytes && (!whole || throw GivenUp())

    // Both read the app's collection to its end first: what is left out must not count as text.

    private fun copyMap(map: Map<*, *>): Any {
        val given = LinkedHashMap<String, Any?>()
        for ((key, value) in map) {
            countValue()
            when (key) {
                is String -> given[key] = value
                is Number, is Boolean -> given[key.toString()] = value
            }
        }
        val copy = LinkedHashMap<String, Any?>()
        for ((name, value) in given) {
            if (isFull()) break
            val safe = copy(value)
            if (safe === OMIT) continue
            copy[name] = safe
            // The quotes, the colon, and a comma or the other bracket.
            bytes += name.length + 4
        }
        return copy
    }

    private fun copyList(items: Iterable<*>): Any {
        val given = ArrayList<Any?>()
        for (item in items) {
            countValue()
            if (!whole && given.size >= MAX_ITEMS) return OMIT
            given += item
        }
        val copy = ArrayList<Any?>()
        for (item in given) {
            if (isFull()) break
            copy += copy(item).takeIf { it !== OMIT }
            // A comma or the other bracket.
            bytes++
        }
        return copy
    }
}
