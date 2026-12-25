package app.adto.testing

import app.adto.device.StateFile
import app.adto.internal.ReadResult
import app.adto.internal.Storage
import java.io.IOException

/** The state folder in memory. A relaunch keeps it. */
internal class FakeStorage : Storage {
    val files = mutableMapOf<StateFile, ByteArray>()

    /** What a write that was cut off left beside a file. */
    val leftovers = mutableMapOf<StateFile, ByteArray>()

    val failReads = mutableSetOf<StateFile>()
    val failWrites = mutableSetOf<StateFile>()
    val failDeletes = mutableSetOf<StateFile>()

    /** Every operation so far, such as `write SDK_STATE`. */
    val log = mutableListOf<String>()

    /** Reads, writes and deletes so far. */
    val operations get() = log.size

    /** Called in every operation, before it is done, with its name as in [log]. */
    var during: ((String) -> Unit)? = null

    /** This one fails, counted from 1 like [operations]. */
    var failOperation: Int? = null

    /** The process ends in this one: a write leaves half of its bytes in [leftovers], and nothing works after it. */
    var cutOperation: Int? = null

    /** The same at the next operation of this name, as in [log]. */
    var cutAt: String? = null
    private var dead = false

    fun text(file: StateFile): String? = files[file]?.toString(Charsets.UTF_8)

    fun put(file: StateFile, text: String) {
        files[file] = text.toByteArray()
    }

    /** A new process on the same files. */
    fun relaunch() {
        dead = false
        cutOperation = null
        cutAt = null
        failOperation = null
    }

    override fun read(file: StateFile): ReadResult = when {
        !begin("read", file) || file in failReads -> ReadResult.Unreadable
        else -> files[file]?.let { ReadResult.Found(it.copyOf()) } ?: ReadResult.Missing
    }

    override fun write(file: StateFile, bytes: ByteArray) {
        val alive = !dead
        val begun = begin("write", file)
        if (alive && dead) leftovers[file] = bytes.copyOf(bytes.size / 2)
        if (!begun || file in failWrites) throw IOException("the test let this write fail")
        files[file] = bytes.copyOf()
    }

    override fun delete(file: StateFile) {
        if (!begin("delete", file) || file in failDeletes) throw IOException("the test let this delete fail")
        files -= file
        leftovers -= file
    }

    private fun begin(name: String, file: StateFile): Boolean {
        log += "$name $file"
        during?.invoke(log.last())
        if (operations == cutOperation || log.last() == cutAt) dead = true
        return !dead && operations != failOperation
    }
}
