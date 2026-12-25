package app.adto.internal

import app.adto.device.StateFile
import java.io.IOException

/** The AdTo link that last opened the app. Every later event names it, so the server can credit it. */
internal class LastOpen(
    val slug: String,
    val clickId: String?,
    /** On the phone's clock. */
    val openedAtMs: Long,
    /** The server's clock minus the phone's at that moment; null when no answer had told the time yet. */
    val clockGapMs: Long?,
) {
    fun toJson(): Map<String, Any?> = buildMap {
        put("slug", slug)
        if (clickId != null) put("click_id", clickId)
        put("opened_at", IsoTime.write(openedAtMs))
        if (clockGapMs != null) put("clock_gap_ms", clockGapMs)
    }

    companion object {
        fun from(json: Map<String, Any?>?): LastOpen? {
            val slug = json?.string("slug")?.ifEmpty { null } ?: return null
            val openedAt = json.time("opened_at") ?: return null
            return LastOpen(slug, validClickId(json.string("click_id")), openedAt, json["clock_gap_ms"] as? Long)
        }
    }
}

/** A click id as the server writes it, or null: it refuses an event that names any other. */
internal fun validClickId(id: String?): String? =
    id?.takeIf { it.length in 8..32 && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' } }

/**
 * What the SDK knows for good: the app's choice about collection, the customer,
 * the install's id, the last link and the day of the last ping. Read when it is
 * made, and kept in memory. On the line only.
 *
 * Every write saves all of it. Only a no that could not be saved is an error;
 * anything else holds in memory, and the next write brings it to the disk.
 */
internal class SdkStateStore(
    private val storage: Storage,
    private val log: Logger,
    /** The choice until the app makes one. */
    private val enabledByDefault: Boolean,
) {
    /** The app's own choice, when it made one. */
    private var choice: Boolean? = null

    /**
     * There may be a saved choice, but nobody knows which. Collection is off, and
     * nothing is written over the file until the app answers or it can be read.
     */
    var unreadable = false
        private set

    /** [unreadable] because the file is damaged, so reading it again does not help. */
    var corrupt = false
        private set

    val enabled: Boolean get() = !unreadable && (choice ?: enabledByDefault)

    /**
     * What the app reports is dropped: a no, or a choice that may be one. Without
     * any choice it is not: with collection off by default, it waits for one.
     */
    val denied: Boolean get() = unreadable || choice == false

    /** Set by `identify`, on every later event. */
    var customerId: String? = null
        private set

    /** The values of the last `identify` that was queued, so that a repeat sends nothing. */
    var lastIdentify: String? = null
        private set

    var lastOpen: LastOpen? = null
        private set

    /** The server's id of this install. */
    var installId: String? = null
        private set

    /** The UTC day (`2026-12-25`) of the last ping that the server took. */
    var pingDay: String? = null
        private set

    /** The file of a no still names a customer or a link. */
    private var leftPersonal = false

    /** A logout made in this process that the state file does not know of. */
    private var loggedOut = false

    /** The file that says so may be there. */
    private var marked = false

    init {
        read()
    }

    /** Reads the files. False when the choice is still not known. */
    fun read(): Boolean {
        marked = storage.isThere(StateFile.LOGOUT)
        try {
            take(storage.read(StateFile.SDK_STATE), forgetCustomer = marked || loggedOut)
        } catch (e: Throwable) {
            // Whatever a strange file does, it does not end the app, and it is not "nothing saved".
            log.debug { "The saved state was not read: ${e.javaClass.simpleName}" }
            unreadable = true
            corrupt = false
        }
        if (unreadable) {
            // The disk may not have taken it when it was made.
            if (loggedOut) mark()
            return false
        }
        if (marked || loggedOut) save()
        return true
    }

    private fun take(file: ReadResult, forgetCustomer: Boolean) {
        val bytes = when (file) {
            is ReadResult.Found -> file.bytes
            ReadResult.Missing -> {
                unreadable = false
                return
            }
            ReadResult.Unreadable -> throw IOException("the file cannot be read")
        }
        val text = bytes.toString(Charsets.UTF_8).trimStart(BYTE_ORDER_MARK)
        val json = try {
            Json.read(text)
        } catch (_: IOException) {
            // A write that was cut short keeps the start, and the choice comes first.
            choice = savedChoice(text)
            unreadable = choice == null
            corrupt = unreadable
            leftPersonal = choice == false
            return
        }
        val state = json.asObject()
        if (state == null || "enabled" in state && state["enabled"] !is Boolean) {
            unreadable = true
            corrupt = true
            return
        }
        unreadable = false
        corrupt = false
        choice = state.bool("enabled")
        installId = state.string("install_id")
        pingDay = state.string("ping_day")
        if (denied) {
            leftPersonal = PERSONAL.any { it in state }
            return
        }
        if (!forgetCustomer) {
            customerId = state.string("customer_id")
            lastIdentify = state.string("last_identify")
        }
        lastOpen = LastOpen.from(state.obj("last_open"))
    }

    // --- the choice ---

    fun allow() {
        choice = true
        unreadable = false
        corrupt = false
        save()
    }

    /**
     * The no holds in memory whatever happens. Throws when it could not be saved,
     * after one more try. Then a logout is noted, so that the next start, which
     * reads the old choice, does not go on with the old customer.
     */
    fun deny() {
        choice = false
        unreadable = false
        corrupt = false
        customerId = null
        lastIdentify = null
        lastOpen = null
        try {
            saveNo()
        } catch (e: Exception) {
            noteLogout()
            throw e
        }
    }

    /** After a start or a read that found a no: takes the customer and the link out of its file. Throws when it cannot. */
    fun clearPersonal() {
        if (leftPersonal) saveNo()
    }

    // --- everything else ---

    /**
     * [identifyKey]: the values of the `identify` that was queued with it. Nothing
     * under a no. A logout (null) that cannot be saved is noted beside the file,
     * or the customer would be back at the next start.
     */
    fun setCustomer(customerId: String?, identifyKey: String?) {
        if (denied) return
        this.customerId = customerId
        lastIdentify = identifyKey
        if (!save() && customerId == null) noteLogout()
    }

    /** For a logout while the choice is [unreadable] too: the state file stays as it is, and one beside it says that its customer is gone. */
    fun noteLogout() {
        loggedOut = true
        mark()
    }

    fun setInstallId(id: String?) {
        if (installId == id) return
        installId = id
        save()
    }

    fun setPingDay(day: String) {
        if (pingDay == day) return
        pingDay = day
        save()
    }

    /** Nothing under a no. */
    fun setLastOpen(open: LastOpen) {
        if (denied) return
        lastOpen = open
        save()
    }

    /** The server does not know the link of [refused]: [previous] stands again, unless another link came after it. */
    fun undoLastOpen(refused: LastOpen, previous: LastOpen?) {
        if (lastOpen !== refused) return
        lastOpen = previous
        save()
    }

    // --- disk ---

    private fun save(): Boolean {
        // The file may hold a no.
        if (unreadable) return false
        return try {
            write()
            true
        } catch (e: Exception) {
            log.debug { "The state could not be saved: $e" }
            false
        }
    }

    private fun saveNo() {
        try {
            write()
        } catch (_: Exception) {
            write()
        }
    }

    private fun write() {
        val state = buildMap {
            // First, so that a file that was cut short still has it.
            choice?.let { put("enabled", it) }
            if (!denied) customerId?.let { put("customer_id", it) }
            installId?.let { put("install_id", it) }
            if (!denied) lastIdentify?.let { put("last_identify", it) }
            if (!denied) lastOpen?.let { put("last_open", it.toJson()) }
            pingDay?.let { put("ping_day", it) }
        }
        storage.write(StateFile.SDK_STATE, Json.write(state).toByteArray())
        leftPersonal = false
        // The file no longer names a customer who logged out.
        loggedOut = false
        if (!marked) return
        try {
            storage.delete(StateFile.LOGOUT)
            marked = false
        } catch (e: Exception) {
            log.debug { "The note about the logout could not be deleted: $e" }
        }
    }

    private fun mark() {
        marked = true
        try {
            storage.write(StateFile.LOGOUT, "{}".toByteArray())
        } catch (e: Exception) {
            log.debug { "The logout could not be noted: $e" }
        }
    }

    /** Also when it cannot be read: better a customer too few than one who left. */
    private fun Storage.isThere(file: StateFile): Boolean = try {
        read(file) !== ReadResult.Missing
    } catch (_: Throwable) {
        true
    }

    private companion object {
        const val BYTE_ORDER_MARK = '\uFEFF'
        val PERSONAL = listOf("customer_id", "last_identify", "last_open")
    }
}

/**
 * The top-level `enabled` of a JSON object that is damaged somewhere else, or
 * null. Walks over the strings and brackets, so that a key inside a string or a
 * nested value is never taken, nor anything after the object.
 */
internal fun savedChoice(text: String): Boolean? {
    fun isSpace(c: Char) = c.isWhitespace() || c == '\uFEFF'
    fun afterSpace(from: Int): Int {
        var i = from
        while (i < text.length && isSpace(text[i])) i++
        return i
    }

    /** The first position after the string that starts at [from]. */
    fun afterString(from: Int): Int {
        var i = from + 1
        while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
        return (i + 1).coerceAtMost(text.length)
    }

    var i = afterSpace(0)
    if (text.getOrNull(i) != '{') return null
    var depth = 0
    while (i < text.length) {
        when (text[i]) {
            '{', '[' -> depth++
            '}', ']' -> if (--depth == 0) return null
            '"' -> {
                val end = afterString(i)
                val colon = afterSpace(end)
                if (depth == 1 && text.substring(i, end) == "\"enabled\"" && text.getOrNull(colon) == ':') {
                    val value = afterSpace(colon + 1)
                    if (text.startsWith("true", value)) return true
                    if (text.startsWith("false", value)) return false
                }
                i = end
                continue
            }
        }
        i++
    }
    return null
}
