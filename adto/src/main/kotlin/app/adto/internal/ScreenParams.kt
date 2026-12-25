package app.adto.internal

/** The longest text that a parameter of a screen keeps. */
private const val MAX_TEXT = 256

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
                is String -> kept[key] = value.take(MAX_TEXT)
                is Boolean, is Number -> kept[key] = value
            }
        }
    } catch (_: Exception) {
        // What was read so far is good.
    }
    // It knows what a number may be.
    return jsonSafeMetadata(kept)?.ifEmpty { null }
}
