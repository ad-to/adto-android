package app.adto.internal

import app.adto.AdtoClickParams
import java.util.Locale

/** The `adto_*` parameters and the own parameters of a link; null when it has neither. */
internal fun clickParamsOf(url: String): AdtoClickParams? {
    val link = LinkUrl.parse(url) ?: return null
    fun own(name: String) = link.parameter("adto_$name")?.trim()?.ifEmpty { null }
    return AdtoClickParams(
        deepLink = own("deeplink"),
        label = own("label"),
        campaign = own("campaign"),
        adgroup = own("adgroup"),
        creative = own("creative"),
        tracker = own("tracker"),
        query = tapQuery(link),
    ).takeUnless { it == AdtoClickParams(deepLink = null) }
}

private const val MAX_KEYS = 20
private const val MAX_KEY = 64
private const val MAX_VALUE = 256
private const val MAX_SIZE = 2048

/** The server's own. */
private val engineKeys = setOf("_ch", "_ipad", "_ref")

/**
 * A tap's own parameters by the server's rules, so that an opened link and a
 * deferred one give the app the same map: a repeated key counts at its first
 * valid value, and the limits fall on the pairs in the order of the address.
 */
private fun tapQuery(link: LinkUrl): Map<String, String>? {
    val taken = LinkedHashMap<String, String>()
    // As JSON: the braces, then each pair with its colon and comma.
    var size = 2
    for ((key, value) in link.pairs) {
        if (taken.size >= MAX_KEYS) break
        val name = key.lowercase(Locale.ROOT)
        if (key.isEmpty() || name.startsWith("adto_") || name.startsWith("utm_") || name in engineKeys || key in taken) continue
        if (key.length > MAX_KEY || value.length > MAX_VALUE || hasControl(key) || hasControl(value)) continue
        size += Json.write(key).length + Json.write(value).length + if (taken.isEmpty()) 1 else 2
        if (size > MAX_SIZE) break
        taken[key] = value
    }
    return taken.ifEmpty { null }
}

private fun hasControl(text: String) = text.any { it < ' ' || it == '\u007f' }
