package app.adto.internal

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Locale

/**
 * The parts of a link, read as every AdTo SDK reads them. `java.net.URI`
 * refuses addresses that phones do open, and Android's `Uri` never says that a
 * text is no address.
 */
internal class LinkUrl private constructor(
    /** In lower case. Empty when there is none. */
    val scheme: String,
    /** In lower case, without user and port. Empty when there is none. */
    val host: String,
    /** The parts of the path that are not empty, decoded. */
    val segments: List<String>,
    /** The decoded pairs of the query in order, repeats included. `+` is a space. */
    val pairs: List<Pair<String, String>>,
    /** Not decoded. */
    val fragment: String,
) {
    /** The last value of [key], as `Uri.queryParameters` in Dart has it. */
    fun parameter(key: String): String? = pairs.lastOrNull { it.first == key }?.second

    companion object {
        // Appendix B of RFC 3986, with the scheme's letters checked.
        private val parts = Regex("""(?:([A-Za-z][A-Za-z0-9+.-]*):)?(?://([^/?#]*))?([^?#]*)(?:\?([^#]*))?(?:#(.*))?""", RegexOption.DOT_MATCHES_ALL)

        /** Null when [text] is no address. */
        fun parse(text: String): LinkUrl? {
            val (scheme, authority, path, query, fragment) = parts.matchEntire(text)?.destructured ?: return null
            // Without a scheme, a colon in the first part would have been one: "1a:b".
            if (scheme.isEmpty() && authority.isEmpty() && ':' in path.substringBefore('/')) return null
            return LinkUrl(
                scheme = scheme.lowercase(Locale.ROOT),
                host = hostOf(authority) ?: return null,
                segments = path.split('/').filter { it.isNotEmpty() }.map { decode(it) },
                pairs = query.split('&').filter { it.isNotEmpty() }.map { pair ->
                    val spaced = pair.replace('+', ' ')
                    decode(spaced.substringBefore('=')) to decode(spaced.substringAfter('=', ""))
                },
                fragment = fragment,
            )
        }

        private fun hostOf(authority: String): String? {
            val address = authority.substringAfterLast('@')
            // An IPv6 address has colons of its own.
            val end = address.lastIndexOf(']') + 1
            val host = address.substring(0, end) + address.substring(end).substringBefore(':')
            val port = address.substring(end).substringAfter(':', "")
            if (!port.all { it in '0'..'9' }) return null
            return decode(host).lowercase(Locale.ROOT)
        }

        /** Turns `%2F` into `/`. What is no such code, or no UTF-8, stays as it is. */
        fun decode(text: String): String {
            if ('%' !in text) return text
            val bytes = ByteArrayOutputStream(text.length)
            var i = 0
            while (i < text.length) {
                val code = if (text[i] == '%' && i + 2 < text.length) hex(text[i + 1], text[i + 2]) else null
                if (code != null) {
                    bytes.write(code)
                    i += 3
                } else {
                    // Up to the next one, so that no pair of surrogates is cut.
                    val next = text.indexOf('%', i + 1).let { if (it < 0) text.length else it }
                    bytes.write(text.substring(i, next).toByteArray())
                    i = next
                }
            }
            return try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                text
            }
        }

        private fun hex(high: Char, low: Char): Int? {
            val h = Character.digit(high, 16)
            val l = Character.digit(low, 16)
            return if (h < 0 || l < 0 || high > 'f' || low > 'f') null else h * 16 + l
        }
    }
}
