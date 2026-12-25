package app.adto.internal

import android.system.ErrnoException
import android.system.OsConstants
import app.adto.device.StateFile
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

/** The files in the SDK's folder. [folder] is asked each time: the user can delete the app's data while it runs. */
internal class FileStorage(private val folder: () -> File?) : Storage {
    override fun read(file: StateFile): ReadResult {
        val folder = folder() ?: return ReadResult.Unreadable
        val path = File(folder, file.fileName)
        return try {
            ReadResult.Found(FileInputStream(path).use { it.readBytes() })
        } catch (e: FileNotFoundException) {
            if (isMissing(path, e)) ReadResult.Missing else ReadResult.Unreadable
        } catch (_: Exception) {
            ReadResult.Unreadable
        }
    }

    /** Into a file beside it, which then takes its place: a process that ends in between leaves the old one whole. */
    override fun write(file: StateFile, bytes: ByteArray) {
        val folder = folder() ?: throw IOException("the SDK has no folder")
        val beside = beside(folder, file)
        FileOutputStream(beside).use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!beside.renameTo(File(folder, file.fileName))) throw IOException("${file.fileName} could not be replaced")
    }

    override fun delete(file: StateFile) {
        val folder = folder() ?: throw IOException("the SDK has no folder")
        // The one beside it holds what a cut-off write wanted to save, so it has to go too.
        for (path in listOf(File(folder, file.fileName), beside(folder, file))) {
            if (!path.delete() && !isMissing(path, null)) throw IOException("${path.name} could not be deleted")
        }
    }

    private fun beside(folder: File, file: StateFile) = File(folder, "${file.fileName}.tmp")
}

/**
 * Whether there is no [path], as opposed to one that cannot be opened: Java has
 * the same exception for both, and `File.exists()` is false for both. Android
 * puts the system's own answer in the exception. Without one, the folder's list
 * has to say it.
 */
internal fun isMissing(path: File, e: FileNotFoundException?): Boolean {
    val system = e?.cause as? ErrnoException
    if (system != null) return system.errno == OsConstants.ENOENT
    return path.parentFile?.list()?.let { path.name !in it } == true
}
