package app.adto.internal

import app.adto.device.StateFile
import java.util.UUID
import kotlinx.coroutines.launch

/**
 * The events that are not sent yet, oldest first: one JSON object on each line
 * of a file, so that they outlive the process. They go out in batches while the
 * queue is started. On the line only.
 *
 * A line is kept as the text it was, whatever another version put in it. It
 * leaves the file when the server has it, or will never take it. After a batch
 * that has to stay, new events wait for the next tick.
 */
internal class EventQueue(private val core: Core) {
    private class Entry(
        val text: String,
        /** When the event happened, on the phone's clock. */
        val atMs: Long?,
    )

    private val storage = core.parts.storage
    private val log = core.parts.log

    /** Null until the file is read. */
    private var entries: MutableList<Entry>? = null

    private enum class Closed {
        /** The file cannot be read. It is left alone: writing new events would replace it. */
        UNREADABLE,

        /** The file could not be deleted. Nobody may read it or add to it any more. */
        NOT_CLEARED,
    }

    /** Set while new events are dropped, and none is sent. */
    private var closed: Closed? = null

    private var started = false
    private var timer: Cancellable? = null
    private var sending = false

    /** Started again while an older flush still waits for its end: that one sends nothing any more. */
    private var flushAgain = false

    /** The last batch has to be sent again. New events do not start that before the next tick, or each of them would. */
    private var waitsForTick = false

    /** Who waits for the end of the running flush. */
    private val waiting = mutableListOf<() -> Unit>()

    /** How many events are stored. */
    val size: Int get() = load()?.size ?: 0

    /**
     * Stores [event], also while the queue is stopped. Dropped: everything under a
     * no, what JSON cannot hold, and what is too large.
     */
    fun add(event: Map<String, Any?>) {
        if (core.denied) return
        val named = if (event["client_event_id"] != null) event else event + ("client_event_id" to UUID.randomUUID().toString())
        val text = try {
            Json.write(named)
        } catch (_: IllegalArgumentException) {
            return log.debug { "An event is dropped: it holds a value that JSON does not have" }
        }
        if (text.toByteArray().size > MAX_EVENT_BYTES) return log.debug { "An event is dropped: it is larger than 32 KB" }
        val entries = load() ?: return log.debug { "An event is dropped: the stored ones cannot be read" }
        entries += Entry(text, named.time("client_timestamp"))
        if (entries.size > MAX_EVENTS) {
            log.debug { "The oldest event is dropped: too many wait" }
            entries.subList(0, entries.size - MAX_EVENTS).clear()
        }
        save()
        if (entries.size >= FLUSH_AT && !waitsForTick) flush()
    }

    /** The newest stored event of this [type]. */
    fun last(type: String): Map<String, Any?>? =
        load().orEmpty().asReversed().firstNotNullOfOrNull { entry ->
            // A look at the text first: reading a thousand events takes time.
            if ("\"$type\"" in entry.text) Json.readObject(entry.text)?.takeIf { it["type"] == type } else null
        }

    /** From now on events are sent: every half a minute, when many wait, and at [flush]. */
    fun start() {
        if (started) return
        started = true
        flushAgain = sending
        waitsForTick = false
        waitForTick()
    }

    private fun waitForTick() {
        timer = core.scheduler.after(TICK_MS) {
            waitForTick()
            waitsForTick = false
            flush()
        }
    }

    /** Nothing new is sent. Events are still stored. */
    fun stop() {
        started = false
        flushAgain = false
        timer?.cancel()
        timer = null
    }

    /** Forgets every event, on the disk too, without reading it. Throws when the file may still be there. */
    fun clear() {
        entries = mutableListOf()
        closed = Closed.NOT_CLEARED
        storage.delete(StateFile.EVENT_QUEUE)
        closed = null
    }

    /** The app is on the screen. A file that could not be read may be readable now. */
    fun readAgain() {
        if (closed != Closed.UNREADABLE) return
        closed = null
        flush()
    }

    /** Sends the oldest events. [done] is called on the line when that has ended; at once when there is nothing to do. */
    fun flush(done: () -> Unit = {}) {
        if (!started) return done()
        waiting += done
        if (!sending) sendBatch()
    }

    private fun sendBatch() {
        dropOld()
        val batch = load().orEmpty().take(BATCH)
        if (batch.isEmpty()) return ended()
        sending = true
        val generation = core.generation
        val telemetry = core.telemetry
        core.jobs.launch {
            var outcome = BatchOutcome.KEEP
            try {
                outcome = telemetry.sendBatch(batch.mapNotNull { Json.readObject(it.text) }, generation)
            } catch (e: Exception) {
                log.debug { "The events were not sent: ${e.javaClass.simpleName}" }
            } finally {
                core.save { sent(batch, outcome) }
            }
        }
    }

    private fun sent(batch: List<Entry>, outcome: BatchOutcome) {
        sending = false
        // A batch from before a stop says nothing about the next one.
        waitsForTick = outcome == BatchOutcome.KEEP && !flushAgain
        if (outcome != BatchOutcome.KEEP) {
            if (outcome == BatchOutcome.REFUSED) log.debug { "${batch.size} events are dropped: the server will not take them" }
            // These very ones: after a clear, or when too many waited, the first ones are others by now.
            if (load()?.removeAll { entry -> batch.any { it === entry } } == true) save()
        }
        if (flushAgain) {
            flushAgain = false
            sendBatch()
        } else {
            ended()
        }
    }

    private fun ended() {
        val done = waiting.toList()
        waiting.clear()
        done.forEach { it() }
    }

    /** The server takes no event that is older. */
    private fun dropOld() {
        val oldest = core.parts.clock.wallMs() - MAX_AGE_MS
        if (load()?.removeAll { it.atMs != null && it.atMs < oldest } == true) save()
    }

    /** Null while the queue is [closed]. */
    private fun load(): MutableList<Entry>? {
        if (closed != null) return null
        entries?.let { return it }
        val text = when (val file = storage.read(StateFile.EVENT_QUEUE)) {
            is ReadResult.Found -> file.bytes.toString(Charsets.UTF_8).trimStart('\uFEFF')
            ReadResult.Missing -> ""
            ReadResult.Unreadable -> {
                closed = Closed.UNREADABLE
                log.debug { "The stored events cannot be read. Events are off until they can, which is tried when the user comes back." }
                return null
            }
        }
        return text.lineSequence().mapNotNull(::entryOf).toMutableList().also { entries = it }
    }

    /** Null for half a line, and for one that could be read but never sent. It must not hold up the others. */
    private fun entryOf(line: String): Entry? {
        val event = Json.readObject(line) ?: return null
        return try {
            Json.write(event)
            Entry(line, event.time("client_timestamp"))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun save() {
        val entries = load() ?: return
        try {
            storage.write(StateFile.EVENT_QUEUE, buildString { entries.forEach { append(it.text).append('\n') } }.toByteArray())
        } catch (e: Exception) {
            log.debug { "The events could not be saved: $e" }
        }
    }

    companion object {
        const val FLUSH_AT = 20
        const val BATCH = 100
        const val MAX_EVENTS = 1000
        const val MAX_EVENT_BYTES = 32 * 1024
        const val TICK_MS = 30_000L
        const val MAX_AGE_MS = 7 * 86_400_000L
    }
}
