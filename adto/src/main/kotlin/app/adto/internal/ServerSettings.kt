package app.adto.internal

import app.adto.AdtoError
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** When the app's settings are read from the server, and who waits for them. */
internal class ServerSettings(
    private val core: Core,
    private val store: SdkSettingsStore,
    /** Says to the server which app this is. */
    private val packageName: suspend () -> String?,
) {
    private class Fetch(val generation: Int, val answer: Deferred<SdkSettings?>)

    private var fetch: Fetch? = null

    /** The last ones known, also when they are old. On the line. */
    val current: SdkSettings? get() = store.settings

    /** On the line: the request whose answer will be [current] soon. Null when there is none. */
    val onItsWay: Deferred<SdkSettings?>? get() = fetch?.takeIf { it.answer.isActive && core.canSend(it.generation) }?.answer

    /**
     * On the line: runs [work] once the settings are there. Without any, it waits
     * for the server, but not longer than [START_WAIT_MS]: a first start is on a
     * cold connection. The request goes on after that, and its answer is kept.
     */
    fun beforeStart(work: () -> Unit) {
        val waits = current == null
        val fetch = refresh()
        if (fetch == null || !waits) return work()
        var begun = false
        val begin = {
            if (!begun) {
                begun = true
                work()
            }
        }
        val timer = core.scheduler.after(START_WAIT_MS, begin)
        core.jobs.launch {
            fetch.await()
            core.line.post {
                timer.cancel()
                begin()
            }
        }
    }

    /** On the line: asks the server when the settings are not [fresh][SdkSettingsStore.isFresh]. */
    fun refresh(): Deferred<SdkSettings?>? = if (store.isFresh) null else begin(core.generation)

    /** For jobs: asks the server now. Null when it did not answer, or collection is off. */
    suspend fun fetch(generation: Int): SdkSettings? = core.line.run { begin(generation) }?.await()

    /**
     * For jobs: the account that this key belongs to, which a link on the
     * account's own domain does not name. The person who tapped it is looking at
     * the app, so this waits only [ACCOUNT_WAIT_MS].
     */
    suspend fun accountName(generation: Int): String? =
        core.line.run { current?.username?.ifEmpty { null } }
            ?: withTimeoutOrNull(ACCOUNT_WAIT_MS) { fetch(generation) }?.username?.ifEmpty { null }

    /** On the line. One request at a time: who comes later gets its answer too. */
    private fun begin(generation: Int): Deferred<SdkSettings?>? {
        if (!core.canSend(generation)) return null
        fetch?.let { if (it.generation == generation && it.answer.isActive) return it.answer }
        val answer = core.jobs.async {
            try {
                read(generation)
            } catch (e: Exception) {
                core.parts.log.debug { "The app settings were not read: ${(e as? AdtoError)?.forLog ?: e.javaClass.simpleName}" }
                null
            }
        }
        fetch = Fetch(generation, answer)
        return answer
    }

    private suspend fun read(generation: Int): SdkSettings? {
        val app = withTimeoutOrNull(PACKAGE_WAIT_MS) { packageName() }
        val query = app?.let { "?package=${encodeQueryPart(it)}" }.orEmpty()
        val answer = core.api.report(ApiRequest("GET", "/api/v1/sdk-config$query", "Failed to read the app settings"), generation) ?: return null
        val settings = answer.body.toSdkSettings()
        // An empty answer, or one that is about something else, would be kept as settings with all the defaults.
        if (settings.appId.isEmpty()) {
            core.parts.log.debug { "The app settings were not read: the answer names no app" }
            return null
        }
        return core.line.run {
            if (!it.canSend(generation)) return@run null
            store.save(settings)
            settings
        }
    }

    companion object {
        const val START_WAIT_MS = 2500L
        const val ACCOUNT_WAIT_MS = 1500L
        private const val PACKAGE_WAIT_MS = 3000L
    }
}
