package app.adto.internal

import java.util.Locale

/** Which link an address names. [username] is empty for the account's own domain while the account is not known. */
internal data class LinkName(val username: String, val slug: String)

/** The link that [url] names for this app; null when it is no AdTo link. */
internal fun Core.linkName(url: String): LinkName? = parseAdtoUrl(
    url,
    apiUrl = config.apiUrl,
    linkRoot = config.linkRoot,
    linkDomains = config.linkDomains + settings.current?.linkHosts.orEmpty(),
    username = settings.current?.username,
)

/**
 * An AdTo link has one of these forms:
 *
 * - `https://<username>.<link root>/<slug>`
 * - `https://<one of the account's own domains>/<slug>`
 * - `<API host>/r/<username>/<slug>`, also on an own domain
 * - `<the app's scheme>://<any route>?adto_l=<username>/<slug>`. The route is
 *   the app's own, so without `adto_l` it is no AdTo link
 * - for development: `adto://<username>/<slug>` and
 *   `http://localhost:3000?user=<username>/<slug>`
 *
 * Without a [linkRoot] it is the host of [apiUrl]. [username] is the account
 * that owns [linkDomains].
 */
internal fun parseAdtoUrl(
    url: String,
    apiUrl: String,
    linkRoot: String?,
    linkDomains: List<String> = emptyList(),
    username: String? = null,
): LinkName? {
    val link = LinkUrl.parse(url) ?: return null
    val parts = link.segments

    if ("localhost" in link.host) {
        link.parameter("user")?.let { user ->
            val names = user.split('/')
            return if (names.size == 2) LinkName(names[0], names[1]) else null
        }
    }
    if (link.scheme != "http" && link.scheme != "https") {
        link.parameter("adto_l")?.let { return tagged(it) }
        return if (link.scheme == "adto" && link.host.isNotEmpty() && parts.isNotEmpty()) LinkName(link.host, parts[0]) else null
    }

    val apiHost = LinkUrl.parse(apiUrl)?.host.orEmpty()
    val root = linkRoot?.ifEmpty { null } ?: apiHost
    val byPath = if (parts.size >= 3 && parts[0] == "r") LinkName(parts[1], parts[2]) else null
    // The API and the accounts' subdomains are no own domains, whatever the list says.
    val own = linkDomains.map { it.trim().lowercase(Locale.ROOT).trimEnd('.') }
        .filter { it.isNotEmpty() && it != apiHost && !it.endsWith(".$root") }
    return when {
        link.host in own -> byPath ?: parts.firstOrNull()?.let { LinkName(username.orEmpty(), it) }
        link.host == apiHost -> byPath
        link.host.endsWith(".$root") -> {
            val account = link.host.removeSuffix(".$root")
            if (account.isEmpty() || '.' in account || parts.isEmpty()) null else LinkName(account, parts[0])
        }
        else -> null
    }
}

private val tag = Regex("""([A-Za-z0-9][A-Za-z0-9._-]*)/([A-Za-z0-9_-]{1,128})""")

private fun tagged(value: String): LinkName? =
    tag.matchEntire(value.trim())?.destructured?.let { (username, slug) -> LinkName(username, slug) }
