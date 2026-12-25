package app.adto.internal

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date

/**
 * JSON as every AdTo SDK writes it: keys in the order of the map, `/` and
 * letters outside ASCII as they are. The SDKs share files on the phone and
 * compare what they wrote, so this must not change. Android's own `JSONObject`
 * escapes `/`.
 */
internal object Json {
    /** Throws [IllegalArgumentException] for a value JSON does not have. */
    fun write(value: Any?): String = StringBuilder().also { write(value, it) }.toString()

    private fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is String -> writeText(value, out)
            is Boolean, is Int, is Long, is BigInteger, is BigDecimal -> out.append(value)
            is Double -> {
                require(value.isFinite()) { "JSON has no $value" }
                out.append(value)
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeText(requireNotNull(key as? String) { "a JSON key must be text" }, out)
                    out.append(':')
                    write(item, out)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { i, item ->
                    if (i > 0) out.append(',')
                    write(item, out)
                }
                out.append(']')
            }
            else -> throw IllegalArgumentException("JSON has no ${value.javaClass.name}")
        }
    }

    private fun writeText(text: String, out: StringBuilder) {
        out.append('"')
        for (i in text.indices) {
            when (val c = text[i]) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\t' -> out.append("\\t")
                '\n' -> out.append("\\n")
                '\u000c' -> out.append("\\f")
                '\r' -> out.append("\\r")
                else -> if (c < ' ' || isHalfOfPair(text, i)) out.escape(c) else out.append(c)
            }
        }
        out.append('"')
    }

    /** Half of a surrogate pair is no character: UTF-8 would turn it into "?". */
    private fun isHalfOfPair(text: String, i: Int): Boolean = when {
        text[i].isHighSurrogate() -> text.getOrNull(i + 1)?.isLowSurrogate() != true
        text[i].isLowSurrogate() -> text.getOrNull(i - 1)?.isHighSurrogate() != true
        else -> false
    }

    private fun StringBuilder.escape(c: Char) {
        append("\\u").append(c.code.toString(16).padStart(4, '0'))
    }

    /**
     * A JSON text as `Map<String, Any?>` (in the order of the text), `List`,
     * `String`, `Long`, `Double`, `Boolean` or null. Throws [IOException] when
     * it is not JSON, or something follows it.
     */
    fun read(text: String): Any? = try {
        // The reader wants an object or a list at the top.
        val reader = JsonReader(StringReader("[$text]"))
        reader.beginArray()
        val value = reader.value(depth = 0)
        reader.endArray()
        if (reader.peek() != JsonToken.END_DOCUMENT) throw IOException("text after the JSON")
        value
    } catch (e: IllegalStateException) {
        throw IOException("not the JSON that was expected", e)
    } catch (e: NumberFormatException) {
        throw IOException("not a number", e)
    }

    /** Null when [text] is not a JSON object. */
    fun readObject(text: String): Map<String, Any?>? = try {
        read(text).asObject()
    } catch (_: IOException) {
        null
    }

    private fun JsonReader.value(depth: Int): Any? {
        // One call for each level: a hostile text could have thousands.
        if (depth > MAX_DEPTH) throw IOException("too deep")
        return when (peek()) {
            JsonToken.BEGIN_OBJECT -> LinkedHashMap<String, Any?>().also {
                beginObject()
                while (hasNext()) it[nextName()] = value(depth + 1)
                endObject()
            }
            JsonToken.BEGIN_ARRAY -> ArrayList<Any?>().also {
                beginArray()
                while (hasNext()) it += value(depth + 1)
                endArray()
            }
            JsonToken.STRING -> nextString()
            JsonToken.NUMBER -> nextString().let { it.toLongOrNull() ?: it.toDouble() }
            JsonToken.BOOLEAN -> nextBoolean()
            JsonToken.NULL -> null.also { nextNull() }
            else -> throw IOException("not JSON")
        }
    }

    private const val MAX_DEPTH = 200
}

// What was read, by type: null when the key is missing or holds something else.

@Suppress("UNCHECKED_CAST")
internal fun Any?.asObject(): Map<String, Any?>? = this as? Map<String, Any?>

internal fun Map<String, Any?>.string(key: String): String? = this[key] as? String

internal fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean

internal fun Map<String, Any?>.long(key: String): Long? = (this[key] as? Number)?.toLong()

internal fun Map<String, Any?>.obj(key: String): Map<String, Any?>? = this[key].asObject()

internal fun Map<String, Any?>.strings(key: String): List<String> = (this[key] as? List<*>).orEmpty().filterIsInstance<String>()

/** Milliseconds since 1970. */
internal fun Map<String, Any?>.time(key: String): Long? = string(key)?.let { IsoTime.read(it) }

internal fun Map<String, Any?>.date(key: String): Date? = time(key)?.let { Date(it) }
