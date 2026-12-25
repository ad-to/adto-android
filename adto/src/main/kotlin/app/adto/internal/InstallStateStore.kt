package app.adto.internal

import app.adto.device.StateFile
import java.util.UUID

internal enum class InstallStatus(val wireName: String) {
    /** A try began. Its app may have been closed before the answer. */
    PENDING("pending"),

    /** The server has the install. */
    TRACKED("tracked"),

    FAILED("failed"),

    /** Not registered in two weeks, so no longer tried. */
    ABANDONED("abandoned"),
}

/** How far the registration of this install is, as every AdTo SDK saves it. Times are on the phone's clock. */
internal data class InstallState(
    val status: InstallStatus,
    /** The same for every try, so that the server counts one install. */
    val attemptId: String,
    val attempt: Int,
    /** The first try. */
    val createdAtMs: Long,
    /** The last one. */
    val attemptedAtMs: Long? = null,
    val trackedAtMs: Long? = null,
    /** When the last one failed. */
    val lastAttemptAtMs: Long? = null,
    val lastError: String? = null,
    val installId: String? = null,
    /** When Android first installed the app. Another time than the phone's: the file is from another install. */
    val firstInstallTime: Long? = null,
    /** The store's answer was final, and the server has it. */
    val referrerClaimed: Boolean = false,
    val referrerStatus: String? = null,
    /** How many later starts asked the stores again. */
    val referrerLaunches: Int = 0,
    /** The server has a referrer, though the store's answer was not final. */
    val referrerSent: Boolean = false,
    /** Only for iOS. */
    val asaClaimed: Boolean = false,
    /** The id that the server lost. This registration replaces it. */
    val recoveredFrom: String? = null,
) {
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "v" to VERSION,
        "status" to status.wireName,
        "install_attempt_id" to attemptId,
        "attempt" to attempt,
        "created_at" to IsoTime.write(createdAtMs),
        "attempted_at" to attemptedAtMs?.let(IsoTime::write),
        "tracked_at" to trackedAtMs?.let(IsoTime::write),
        "last_attempt_at" to lastAttemptAtMs?.let(IsoTime::write),
        "last_error" to lastError,
        "install_id" to installId,
        "package_first_install_ts" to firstInstallTime,
        "referrer_claimed" to referrerClaimed,
        "referrer_status" to referrerStatus,
        "referrer_launches" to referrerLaunches,
        "referrer_sent" to referrerSent,
        "asa_claimed" to asaClaimed,
        "recovered_from" to recoveredFrom,
        "plugin_version" to SDK_VERSION,
    ).filterValues { it != null }

    companion object {
        private const val VERSION = 2L

        /** Null when it is not a whole one. */
        fun from(json: Map<String, Any?>): InstallState? {
            if (json.long("v") != VERSION) return null
            return InstallState(
                status = InstallStatus.entries.find { it.wireName == json.string("status") } ?: return null,
                attemptId = json.string("install_attempt_id")?.ifEmpty { null } ?: return null,
                attempt = json.long("attempt")?.toInt() ?: 1,
                createdAtMs = json.time("created_at") ?: return null,
                attemptedAtMs = json.time("attempted_at"),
                trackedAtMs = json.time("tracked_at"),
                lastAttemptAtMs = json.time("last_attempt_at"),
                lastError = json.string("last_error"),
                installId = json.string("install_id")?.ifEmpty { null },
                firstInstallTime = json.long("package_first_install_ts"),
                referrerClaimed = json.bool("referrer_claimed") == true,
                referrerStatus = json.string("referrer_status"),
                referrerLaunches = json.long("referrer_launches")?.toInt() ?: 0,
                referrerSent = json.bool("referrer_sent") == true,
                asaClaimed = json.bool("asa_claimed") == true,
                recoveredFrom = json.string("recovered_from"),
            )
        }
    }
}

/** What a try to register the install finds. */
internal sealed interface InstallDecision {
    /** Register now. That is saved already. */
    class Start(val state: InstallState) : InstallDecision

    /** The try of a process that has ended may still be on its way. */
    class Busy(val againInMs: Long) : InstallDecision

    /** Registered, or given up. */
    object Settled : InstallDecision
}

/** The file that says whether this install is registered. A write that fails holds in memory. On the line only. */
internal class InstallStateStore(private val storage: Storage, private val clock: Clock, private val log: Logger) {
    /** Null until it was read, and when there is none. */
    var current: InstallState? = null
        private set

    /** Whether the last look found a file from another phone. */
    var isForeign: Boolean = false
        private set

    /** As the phone says it, once that is known. */
    private var firstInstallTime: Long? = null

    /**
     * What is saved for this install. Changes no file. One that is damaged, that
     * cannot be read, or that came here from another phone counts as none, so the
     * install is registered again. The server knows the phone by its device id.
     * Without one, when the app does not let the SDK collect it, the server counts
     * a second install. That is still better than one that is missing.
     */
    fun load(firstInstallTime: Long?): InstallState? {
        if (firstInstallTime != null) this.firstInstallTime = firstInstallTime
        val saved = current ?: read()
        val here = this.firstInstallTime
        val there = saved?.firstInstallTime
        isForeign = here != null && there != null && here != there
        current = saved.takeIf { !isForeign }
        return current
    }

    private fun read(): InstallState? {
        val file = storage.read(StateFile.INSTALL) as? ReadResult.Found ?: return null
        return Json.readObject(file.bytes.toString(Charsets.UTF_8).trimStart('\uFEFF'))?.let(InstallState::from)
    }

    /** What to do now. A try that is to start is noted before it does. */
    fun begin(firstInstallTime: Long?): InstallDecision {
        val now = clock.wallMs()
        val saved = load(firstInstallTime)
            ?: return start(InstallState(InstallStatus.PENDING, newAttemptId(), 1, now, attemptedAtMs = now, firstInstallTime = this.firstInstallTime))
        if (saved.status == InstallStatus.TRACKED) return InstallDecision.Settled
        val pending = saved.status == InstallStatus.PENDING
        val age = saved.attemptedAtMs?.let { now - it }
        if (pending && age != null && age in 0 until LONGEST_TRY_MS) return InstallDecision.Busy(LONGEST_TRY_MS - age + 1000)
        // Older versions gave up after ten tries, so an install that is given up can still be young.
        if (isTooOld(saved)) {
            if (saved.status != InstallStatus.ABANDONED) save(saved.copy(status = InstallStatus.ABANDONED, lastAttemptAtMs = now))
            return InstallDecision.Settled
        }
        return start(
            saved.copy(
                status = InstallStatus.PENDING,
                attempt = saved.attempt + 1,
                attemptedAtMs = now,
                lastError = if (pending) INTERRUPTED else saved.lastError,
                // The first try may not have learned it.
                firstInstallTime = saved.firstInstallTime ?: this.firstInstallTime,
            ),
        )
    }

    /** Whether nobody will register this install any more: the server has it, or the tries are over. */
    val isSettled: Boolean
        get() = current?.let { it.status == InstallStatus.TRACKED || it.status == InstallStatus.ABANDONED && isTooOld(it) } == true

    private fun isTooOld(state: InstallState) = clock.wallMs() - state.createdAtMs >= GIVE_UP_AFTER_MS

    private fun start(state: InstallState): InstallDecision {
        save(state)
        return InstallDecision.Start(state)
    }

    /** Changes what is saved. Nothing when nothing is. */
    fun update(change: (InstallState) -> InstallState) {
        current?.let { save(change(it)) }
    }

    /**
     * The server lost install [lostId]: the next try registers a new one that
     * names it. False when that was begun before: the server says so in every
     * answer until it has the new one.
     */
    fun beginRecovery(lostId: String): Boolean {
        val saved = load(null)
        if (saved?.recoveredFrom == lostId) return false
        save(
            InstallState(
                InstallStatus.FAILED,
                newAttemptId(),
                attempt = 0,
                createdAtMs = clock.wallMs(),
                firstInstallTime = saved?.firstInstallTime ?: firstInstallTime,
                referrerClaimed = saved?.referrerClaimed == true,
                referrerStatus = saved?.referrerStatus,
                asaClaimed = saved?.asaClaimed == true,
                recoveredFrom = lostId,
            ),
        )
        return true
    }

    private fun newAttemptId() = UUID.randomUUID().toString()

    private fun save(state: InstallState) {
        current = state
        try {
            storage.write(StateFile.INSTALL, Json.write(state.toJson()).toByteArray())
        } catch (e: Exception) {
            log.debug { "The state of the install could not be saved: ${e.javaClass.simpleName}" }
        }
    }

    private companion object {
        /** More than the reads of the phone, two requests and the pause between them take. */
        const val LONGEST_TRY_MS = 90_000L

        const val GIVE_UP_AFTER_MS = 14 * 86_400_000L
    }
}
