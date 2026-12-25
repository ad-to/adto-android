package app.adto.internal

/**
 * Says whether a link that arrives is a new tap, or the same one delivered
 * again: an activity can hand its link on to another, and the launch link is
 * asked for again and again. Times are those of [Clock.monoMs].
 */
internal class LinkDeduper(private val windowMs: Long = 10_000) {
    private var firstSystemLink: String? = null
    private val launchLinks = mutableSetOf<String>()
    private val recent = mutableMapOf<String, Long>()

    /**
     * Whether to handle [url]. [launch]: it is the answer to "which link started
     * the app", which counts once in a process, however late it is asked for.
     * [inApp]: the app itself passed it on.
     */
    fun isNew(url: String, nowMs: Long, launch: Boolean = false, inApp: Boolean = false): Boolean {
        recent.values.removeAll { nowMs - it > windowMs }
        if (launch) {
            if (!launchLinks.add(url) || url == firstSystemLink) return false
        } else if (!inApp && firstSystemLink == null) {
            firstSystemLink = url
        }
        if (url in recent) return false
        recent[url] = nowMs
        return true
    }
}
