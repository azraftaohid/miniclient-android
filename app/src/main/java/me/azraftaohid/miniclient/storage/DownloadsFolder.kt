package me.azraftaohid.miniclient.storage

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.core.content.contentValuesOf
import androidx.core.net.toUri
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException

/**
 * The files in `Downloads/MiniClient`. Other apps see a file only after [publish] (`INV-21`). Until then, it belongs to
 * the app alone, and Android deletes it by itself if that takes several days.
 *
 * Files are identified by their address in Android's `MediaStore`. All functions block. Create only one instance.
 *
 * It is `open` only because JVM tests have no `MediaStore`. They keep the files in an ordinary folder.
 */
open class DownloadsFolder(private val resolver: ContentResolver) {

    /**
     * Creates an empty file that no other app sees. If the name is taken, Android adds a number to it.
     *
     * Fails with [ServerError.DownloadRefused] if Android does not create it (`XFER-01`).
     */
    // One at a time, because Android 10 refuses a second file of the same name until the first one was opened.
    @Synchronized
    open fun create(name: String, mimeType: String): UnfinishedDownload {
        val values = contentValuesOf(
            MediaStore.MediaColumns.DISPLAY_NAME to name,
            MediaStore.MediaColumns.MIME_TYPE to typeFor(name, mimeType),
            MediaStore.MediaColumns.RELATIVE_PATH to "${Environment.DIRECTORY_DOWNLOADS}/MiniClient",
            MediaStore.MediaColumns.IS_PENDING to 1,
        )
        val uri = refusable { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }
            ?: throw ServerException(ServerError.DownloadRefused(null))
        try {
            return refusable { openFile(uri) }
        } catch (e: ServerException) {
            deleteUnfinished(uri.toString())
            throw e
        }
    }

    /**
     * Opens a file from [create] again, to go on after its last byte. Returns null if Android has removed it.
     *
     * If only the content is gone, the file is empty.
     */
    open fun open(uri: String): UnfinishedDownload? = try {
        openFile(uri.toUri())
    } catch (_: IOException) {
        forget(uri)
    } catch (_: RuntimeException) {
        // For example, Android does not know any more that the file belongs to this app.
        forget(uri)
    }

    /** Whether the file is complete and visible to other apps. False also if there is no such file. */
    open fun isPublished(uri: String): Boolean = try {
        // A query hides unfinished files, or says that they are unfinished. That depends on the version of Android.
        resolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)
            ?.use { it.moveToFirst() && it.getInt(0) == 0 } == true
    } catch (_: RuntimeException) {
        false
    }

    /**
     * Makes a complete file visible to other apps. Close it first.
     *
     * Fails with [ServerError.DownloadRefused], also if Android has removed the file in the meantime.
     */
    open fun publish(uri: String) {
        val values = contentValuesOf(MediaStore.MediaColumns.IS_PENDING to 0)
        val count = refusable { resolver.update(uri.toUri(), values, null, null) }
        if (count == 0) throw ServerException(ServerError.DownloadRefused("The file is no longer there."))
    }

    /** Deletes a file that was not published. Does nothing if it was, or if there is no such file. */
    open fun deleteUnfinished(uri: String) {
        try {
            resolver.delete(uri.toUri(), "${MediaStore.MediaColumns.IS_PENDING}=1", null)
        } catch (_: RuntimeException) {
            // Android deletes unfinished files by itself after some days.
        }
    }

    private fun forget(uri: String): UnfinishedDownload? {
        // An entry without a file, or one that cannot be opened, is of no use.
        deleteUnfinished(uri)
        return null
    }

    private fun openFile(uri: Uri): UnfinishedDownload {
        val file = resolver.openFileDescriptor(uri, "rw") ?: throw FileNotFoundException("Android did not open it")
        val output = ParcelFileDescriptor.AutoCloseOutputStream(file)
        try {
            // Android fills in the size column only when the file is published.
            val length = file.statSize
            if (length < 0) throw IOException("Not an ordinary file")
            moveTo(file, length)
            return UnfinishedDownload(uri.toString(), length, output) {
                orIOException { Os.ftruncate(file.fileDescriptor, 0) }
                moveTo(file, 0)
            }
        } catch (e: IOException) {
            output.close()
            throw e
        }
    }

    private fun moveTo(file: ParcelFileDescriptor, position: Long) {
        orIOException { Os.lseek(file.fileDescriptor, position, OsConstants.SEEK_SET) }
    }

    private inline fun <T> orIOException(block: () -> T): T = try {
        block()
    } catch (e: ErrnoException) {
        throw IOException(e.message, e)
    }

    /** Android's provider reports failures with many types of exceptions. Their text is all that says what is wrong. */
    private inline fun <T> refusable(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw ServerException(ServerError.DownloadRefused(e.message), e)
    } catch (e: RuntimeException) {
        throw ServerException(ServerError.DownloadRefused(e.message), e)
    }

    /**
     * Android changes a name that does not fit the type. For example, `Makefile` would become `Makefile.txt`. The name
     * matters more, so such a file gets another type.
     */
    private fun typeFor(name: String, wanted: String): String {
        val types = MimeTypeMap.getSingleton()
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val usualType = types.getMimeTypeFromExtension(extension)
        val usualExtension = types.getExtensionFromMimeType(wanted)
        val fits = usualType == wanted || usualExtension == null || usualExtension == extension
        return if (fits) wanted else usualType ?: "application/octet-stream"
    }
}

/**
 * A file in the Downloads folder that is still being written, open at its end. Use it on one thread at a time. All
 * functions block, and fail with [ServerError.CannotStore].
 *
 * @property uri the file's address, for [DownloadsFolder]
 * @param length the number of bytes that the file has already
 * @param truncate cuts the file to zero, and moves [output] to the start
 */
class UnfinishedDownload(
    val uri: String,
    length: Long,
    private val output: FileOutputStream,
    private val truncate: () -> Unit,
) : Closeable {

    /** The number of bytes in the file, and so the position of the next one. */
    var length: Long = length
        private set

    /** Appends the first [count] of the [bytes]. */
    fun write(bytes: ByteArray, count: Int) {
        storing { output.write(bytes, 0, count) }
        length += count
    }

    /** Removes everything that was written. */
    fun restart() {
        storing(truncate)
        length = 0
    }

    /** Waits until the content is on the disk. Otherwise a power failure could damage a file that is complete. */
    fun sync() = storing { output.fd.sync() }

    override fun close() = storing { output.close() }

    private inline fun storing(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            throw ServerException(ServerError.CannotStore, e)
        }
    }
}
