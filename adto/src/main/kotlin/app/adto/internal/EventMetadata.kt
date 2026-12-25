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
internal fun jsonSafeMetadata(metadata: Map<*, *>?): Map<String, Any?>? {
    if (metadata == null) return null
    val safe = MetadataCopy().copy(metadata)
    @Suppress("UNCHECKED_CAST")
    return if (safe === OMIT) emptyMap() else safe as Map<String, Any?>
}

private class MetadataCopy {
    /** The maps and lists around the current value. */
    private val path = IdentityHashMap<Any, Unit>()

    fun copy(value: Any?): Any? = when (value) {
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
        if (path.size >= MAX_DEPTH || path.containsKey(value)) return OMIT
        path[value] = Unit
        return try {
            copy()
        } catch (_: Exception) {
            // The app's own collection failed, or changed while it was read.
            OMIT
        } finally {
            path.remove(value)
        }
    }

    private fun copyMap(map: Map<*, *>): Any {
        val copy = LinkedHashMap<String, Any?>()
        for ((key, value) in map) {
            val name = when (key) {
                is String -> key
                is Number, is Boolean -> key.toString()
                else -> continue
            }
            val safe = copy(value)
            if (safe !== OMIT) copy[name] = safe
        }
        return copy
    }

    private fun copyList(items: Iterable<*>): Any {
        val copy = ArrayList<Any?>()
        for (item in items) {
            // A lazy one may never end.
            if (copy.size >= MAX_ITEMS) return OMIT
            copy += copy(item).takeIf { it !== OMIT }
        }
        return copy
    }
}
