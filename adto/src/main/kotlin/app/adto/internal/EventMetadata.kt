package app.adto.internal

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date
import java.util.IdentityHashMap

/** Deeper values, and cycles, are left out. */
private const val MAX_DEPTH = 32

/** Not even a list of zeros with more items fits in one event. */
private const val MAX_ITEMS = 16 * 1024

/** For a value that cannot be sent. */
private val OMIT = Any()

/**
 * A copy of the app's [metadata] as JSON can carry it, so that no value loses
 * the event and a later change to the app's map changes nothing: a date becomes
 * its ISO 8601 UTC text, an enum its name. NaN, a number that is infinite or
 * larger than a double can be, and any other object are left out of a map, and
 * are null in a list. Keys that are numbers or booleans become text; other keys
 * that are no text are left out.
 */
internal fun jsonSafeMetadata(metadata: Map<*, *>?): Map<String, Any?>? = copyOf(metadata, maxBytes = Long.MAX_VALUE)

/**
 * The same for the data of an event. It ends where the text is surely larger
 * than an event can be: a list that stands many times in others is small in the
 * app's memory and endless as text. What is copied until then is too large
 * already, so the queue drops the event.
 */
internal fun eventMetadata(metadata: Map<*, *>?): Map<String, Any?>? = copyOf(metadata, EventQueue.MAX_EVENT_BYTES.toLong())

/** The server takes no larger request for a link. */
internal const val MAX_LINK_BYTES = 1024 * 1024

/**
 * The same for the data of a link, which stays with the link, so it is never
 * cut: null when it is too large to copy, has more than [MAX_DEPTH] maps and
 * lists inside each other, contains itself, or fails while it is read. Whether
 * the server takes what is left is only known for the whole link.
 */
internal fun linkMetadata(metadata: Map<*, *>): Map<String, Any?>? = try {
    copyOf(metadata, MAX_LINK_BYTES.toLong(), whole = true)
} catch (_: NotWhole) {
    null
}

private class NotWhole : Exception()

private fun copyOf(metadata: Map<*, *>?, maxBytes: Long, whole: Boolean = false): Map<String, Any?>? {
    if (metadata == null) return null
    val safe = MetadataCopy(maxBytes, whole).copy(metadata)
    @Suppress("UNCHECKED_CAST")
    return if (safe === OMIT) emptyMap() else safe as Map<String, Any?>
}

/** [whole]: it throws [NotWhole] where it would leave out a map or list, or a part of one. */
private class MetadataCopy(private val maxBytes: Long, private val whole: Boolean) {
    /** Two characters for each, at least. */
    private val maxItems = if (whole) maxBytes / 2 else MAX_ITEMS.toLong()

    /** The maps and lists around the current value. */
    private val path = IdentityHashMap<Any, Unit>()

    /** The text of the copy has at least this size. Never more than the real one, or an event that fits would be lost. */
    private var bytes = 0L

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
        return try {
            copy()
        } catch (e: NotWhole) {
            throw e
        } catch (_: Exception) {
            // The app's own collection failed, or changed while it was read.
            bytes = before
            leaveOut()
        } finally {
            path.remove(value)
        }
    }

    private fun leaveOut(): Any = if (whole) throw NotWhole() else OMIT

    private fun isFull(): Boolean = bytes > maxBytes && (!whole || throw NotWhole())

    // Both read the app's collection to its end first: what is left out must not count.

    private fun copyMap(map: Map<*, *>): Any {
        val given = LinkedHashMap<String, Any?>()
        for ((key, value) in map) {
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
            // A lazy one may never end.
            if (given.size >= maxItems) return leaveOut()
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
