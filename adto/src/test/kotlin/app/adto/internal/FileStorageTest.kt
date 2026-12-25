package app.adto.internal

import android.system.ErrnoException
import android.system.OsConstants
import app.adto.device.StateFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On this computer's real disk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileStorageTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val folder get() = temporary.root
    private val storage = FileStorage { folder }
    private val file = StateFile.SDK_STATE

    private fun read(storage: Storage = this.storage) = when (val result = storage.read(file)) {
        is ReadResult.Found -> result.bytes.toString(Charsets.UTF_8)
        else -> result
    }

    @Test
    fun `reads what it wrote`() {
        assertEquals(ReadResult.Missing, read())
        storage.write(file, "one".toByteArray())
        storage.write(file, "{\"é\":2}".toByteArray())
        assertEquals("{\"é\":2}", read())
        assertEquals("under the name every SDK uses, and nothing beside it", listOf(".adto_sdk_state.json"), folder.list()!!.toList())
        storage.write(file, ByteArray(0))
        assertEquals("", read())
    }

    @Test
    fun `a write that was cut off changes nothing and is in nobody's way`() {
        storage.write(file, "old".toByteArray())
        File(folder, "${file.fileName}.tmp").writeText("ne")
        assertEquals("old", read())
        storage.write(file, "new".toByteArray())
        assertEquals("new", read())
        assertEquals(1, folder.list()!!.size)
    }

    @Test
    fun `deletes the file and what a cut-off write left`() {
        storage.delete(file)
        storage.write(file, "x".toByteArray())
        File(folder, "${file.fileName}.tmp").writeText("y")
        storage.delete(file)
        assertEquals(0, folder.list()!!.size)
    }

    @Test
    fun `what cannot be read is not missing`() {
        // A folder in the place of the file: it is there, but no read works.
        File(folder, file.fileName).resolve("inside").mkdirs()
        assertEquals(ReadResult.Unreadable, read())
        assertThrows(IOException::class.java) { storage.write(file, "x".toByteArray()) }
        assertThrows(IOException::class.java) { storage.delete(file) }
    }

    @Test
    fun `without a folder nothing is missing and nothing is saved`() {
        val none = FileStorage { null }
        assertEquals(ReadResult.Unreadable, read(none))
        assertThrows(IOException::class.java) { none.write(file, ByteArray(0)) }
        assertThrows(IOException::class.java) { none.delete(file) }
    }

    @Test
    fun `only the system's own word makes a file missing`() {
        fun missing(errno: Int) = isMissing(
            File(folder, "x"),
            FileNotFoundException().apply { initCause(ErrnoException("open", errno)) },
        )
        assertTrue(missing(OsConstants.ENOENT))
        for (errno in listOf(OsConstants.EACCES, OsConstants.EIO, OsConstants.EMFILE)) assertFalse("$errno", missing(errno))
        assertFalse("the folder cannot be listed", isMissing(File(folder, "no/x"), FileNotFoundException()))
    }
}
