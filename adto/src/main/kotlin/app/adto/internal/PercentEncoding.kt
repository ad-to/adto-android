package app.adto.internal

private const val LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

/** One part of a path, encoded as `Uri.encodeComponent` in Dart does. */
internal fun encodePathPart(text: String): String = encode(text, "$LETTERS-_.!~*'()")

/** One key or value of a query, encoded as `Uri.encodeQueryComponent` in Dart does. */
internal fun encodeQueryPart(text: String): String = encode(text, "$LETTERS-_.~ ").replace(' ', '+')

private fun encode(text: String, plain: String): String = buildString {
    for (byte in text.toByteArray()) {
        val value = byte.toInt() and 0xff
        if (value.toChar() in plain) append(value.toChar()) else append('%').append(DIGITS[value shr 4]).append(DIGITS[value and 0xf])
    }
}

private const val DIGITS = "0123456789ABCDEF"
