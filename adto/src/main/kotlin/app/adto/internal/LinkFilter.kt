package app.adto.internal

private val signInSchemes = listOf(
    Regex("""^fb\d+$"""),
    Regex("""^li\d+$"""),
    Regex("""^pdk\d+$"""),
    Regex("""^twitterkit-"""),
    Regex("""^com\.googleusercontent\.apps\.\d+-"""),
    Regex("""oauth"""),
)

private val tokens = listOf("access_token", "id_token", "oauth_token")
private val tokenInFragment = Regex("(^|[&?])(${tokens.joinToString("|")})=")

/**
 * Whether [url] is the way back from a sign-in with another service. It can
 * carry the user's token, so it is never reported and never given to a link
 * listener.
 */
internal fun isSignInCallback(url: LinkUrl): Boolean =
    url.scheme != "http" && url.scheme != "https" && signInSchemes.any { it.containsMatchIn(url.scheme) } ||
        url.pairs.any { (key, _) -> key.lowercase() in tokens } ||
        tokenInFragment.containsMatchIn(url.fragment)
