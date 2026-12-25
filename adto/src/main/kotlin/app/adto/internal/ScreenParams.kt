package app.adto.internal

/** The longest screen name that the server stores. */
private const val MAX_NAME = 200

/** The longest text that a parameter of a screen keeps. */
private const val MAX_TEXT = 256

/**
 * The spaces that every AdTo SDK takes off a screen name, so that one screen has
 * one name on every platform. Kotlin's own `trim` takes other ones.
 */
private const val SPACES =
    "\t\n\u000b\u000c\r \u0085\u00a0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"

/** The name of a screen as it is sent. Empty when the app gave none. */
internal fun screenName(name: String): String = name.trim { it in SPACES }.cut(MAX_NAME)

/** Its first [max] characters. An emoji at the end that would be cut in half is left out. */
private fun String.cut(max: Int): String {
    if (length <= max) return this
    return take(if (this[max - 1].isHighSurrogate() && this[max].isLowSurrogate()) max - 1 else max)
}

/**
 * A copy of what the app says about a screen: texts, cut to 256 characters,
 * finite numbers and booleans. Anything else is left out. Null when nothing is
 * left. Never throws, also when the app's map fails or changes meanwhile.
 */
internal fun screenParams(params: Map<*, *>?): Map<String, Any?>? {
    if (params == null) return null
    val kept = LinkedHashMap<String, Any?>()
    try {
        for ((key, value) in params) {
            if (key !is String) continue
            when (value) {
                is String -> kept[key] = value.cut(MAX_TEXT)
                is Boolean, is Number -> kept[key] = value
            }
        }
    } catch (_: Exception) {
        // What was read so far is good.
    }
    // It knows what a number may be.
    return jsonSafeMetadata(kept)?.ifEmpty { null }
}
