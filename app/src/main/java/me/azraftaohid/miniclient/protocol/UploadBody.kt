package me.azraftaohid.miniclient.protocol

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink

private const val CHUNK_BYTES = 64 * 1024

/**
 * A file that is ready to be uploaded. It always has a hash, because without one the server keeps a
 * file that was cut off (`B-7`, `INV-15`).
 *
 * @property sha256 in lower-case hex digits
 * @property open called once for each upload. The stream is closed afterwards.
 */
class UploadFile private constructor(
    val name: String,
    val size: Long,
    val sha256: String,
    internal val open: () -> InputStream,
) {
    /** The same file under another name. */
    fun named(name: String): UploadFile = UploadFile(checkedName(name), size, sha256, open)

    companion object {
        /**
         * Reads the whole file once to calculate its hash, which the server needs before the content.
         *
         * @param onProgress receives the number of bytes read so far, on a background thread
         * @throws ServerException if the file cannot be read, or its name cannot be sent
         */
        suspend fun prepare(
            name: String,
            onProgress: (Long) -> Unit = {},
            open: () -> InputStream,
        ): UploadFile = withContext(Dispatchers.IO) {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            readLocal(open).use { input ->
                val buffer = ByteArray(CHUNK_BYTES)
                while (true) {
                    ensureActive()
                    val count = readLocal { input.read(buffer) }
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                    size += count
                    onProgress(size)
                }
            }
            UploadFile(checkedName(name), size, digest.digest().toHex(), open)
        }

        fun of(name: String, bytes: ByteArray): UploadFile {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return UploadFile(checkedName(name), bytes.size.toLong(), digest.toHex()) { bytes.inputStream() }
        }

        /** The name is sent in a header, which cannot hold control characters. */
        private fun checkedName(name: String): String {
            if (!RemotePath.isValidName(name) || name.any { it < ' ' || it == '\u007F' }) {
                throw ServerException(ServerError.InvalidName(name))
            }
            return name
        }
    }
}

/**
 * The form that miniserve expects for an upload.
 *
 * @param isActive becomes false when the upload is cancelled. Cancelling the call closes the
 *   connection, and this also stops reading from a file that never touches it.
 * @param onProgress receives the number of bytes sent so far, on one of OkHttp's threads
 */
internal class UploadBody(
    private val file: UploadFile,
    private val isActive: () -> Boolean = { true },
    private val onProgress: (Long) -> Unit = {},
) : RequestBody() {
    private val boundary = UUID.randomUUID().toString()

    // OkHttp's own helper would turn a quote into %22, which miniserve stores as it is (B-9).
    private val head = Buffer().writeUtf8(
        "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"file_to_upload\"; filename=\"${escape(file.name)}\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n",
    ).readByteString()
    private val tail = "\r\n--$boundary--\r\n"

    override fun contentType(): MediaType = "multipart/form-data; boundary=$boundary".toMediaType()

    override fun contentLength(): Long = head.size + file.size + tail.length

    /** OkHttp must not send an upload twice by itself, because the first one may have been stored. */
    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        sink.write(head)
        readLocal(file.open).use { input ->
            val buffer = ByteArray(CHUNK_BYTES)
            var sent = 0L
            while (sent < file.size) {
                // Not a CancellationException, which would crash OkHttp's thread.
                if (!isActive()) throw IOException("Cancelled")
                val count = readLocal { input.read(buffer, 0, minOf(buffer.size.toLong(), file.size - sent).toInt()) }
                if (count < 0) throw ServerException(ServerError.UnreadableUpload)
                sink.write(buffer, 0, count)
                sent += count
                onProgress(sent)
            }
        }
        sink.writeUtf8(tail)
    }

    private fun escape(name: String) = name.replace("\\", "\\\\").replace("\"", "\\\"")
}

/**
 * Reports a problem with the phone's own file as such, and not as a lost connection. Catches everything,
 * because files can come from other apps, and any other exception would crash OkHttp's thread.
 */
private inline fun <T> readLocal(read: () -> T): T = try {
    read()
} catch (e: Exception) {
    throw ServerException(ServerError.UnreadableUpload, e)
}
