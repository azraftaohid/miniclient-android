package me.azraftaohid.miniclient.transfers

import android.content.ContentResolver
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.storage.DownloadsFolder
import me.azraftaohid.miniclient.storage.UnfinishedDownload

/**
 * Takes the place of Android's MediaStore, which the JVM does not have. The files survive a restart of the app.
 *
 * [published] is what other apps would see. An unfinished file is in a folder of its own, named after its ID.
 */
internal class DownloadsInFolder(root: File) : DownloadsFolder(object : ContentResolver(null) {}) {
    private val unfinishedFiles = root.resolve("unfinished").apply { mkdirs() }
    private val publishedFiles = root.resolve("published").apply { mkdirs() }

    /** One file per published download. It is named after the ID, and holds the name in [publishedFiles]. */
    private val records = root.resolve("records").apply { mkdirs() }

    /** The types that were given to Android, by file name. */
    val mimeTypes: MutableMap<String, String> = ConcurrentHashMap()

    /** Why Android refuses to create files, or null if it does not. */
    @Volatile var refusal: String? = null

    /** Runs before bytes are written, with their number. An exception takes the place of writing them. */
    @Volatile var onWrite: (Int) -> Unit = {}

    val unfinished: List<File>
        get() = unfinishedFiles.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }
    val published: List<File> get() = publishedFiles.listFiles().orEmpty().sortedBy { it.name }

    @Synchronized
    override fun create(name: String, mimeType: String): UnfinishedDownload {
        refusal?.let { throw ServerException(ServerError.DownloadRefused(it)) }
        mimeTypes[name] = mimeType
        val id = UUID.randomUUID().toString()
        val file = unfinishedFiles.resolve(id).apply { mkdirs() }.resolve(name)
        check(file.createNewFile())
        return open(file, PREFIX + id)
    }

    override fun open(uri: String): UnfinishedDownload? {
        check(!isPublished(uri)) { "Other apps can see this file already, so it must not change" }
        return unfinishedFile(uri)?.let { open(it, uri) }
    }

    private fun open(file: File, uri: String): UnfinishedDownload {
        val access = RandomAccessFile(file, "rw")
        access.seek(access.length())
        val output = object : FileOutputStream(access.fd) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                onWrite(len)
                super.write(b, off, len)
            }

            override fun close() = access.close()
        }
        return UnfinishedDownload(uri, access.length(), output) {
            access.setLength(0)
            access.seek(0)
        }
    }

    override fun isPublished(uri: String): Boolean = records.resolve(uri.removePrefix(PREFIX)).exists()

    @Synchronized
    override fun publish(uri: String) {
        if (isPublished(uri)) return
        val file = unfinishedFile(uri) ?: throw ServerException(ServerError.DownloadRefused("There is no such file"))
        // Android chooses a free name in the same way.
        val extension = file.name.drop(file.nameWithoutExtension.length)
        val names = generateSequence(1) { it + 1 }.map { "${file.nameWithoutExtension} ($it)$extension" }
        val target = (sequenceOf(file.name) + names).map(publishedFiles::resolve).first { !it.exists() }
        check(file.renameTo(target))
        records.resolve(uri.removePrefix(PREFIX)).writeText(target.name)
        file.parentFile?.delete()
    }

    /** Puts a published file back, as if the app had been killed just before [publish]. */
    fun unpublish(uri: String) {
        val record = records.resolve(uri.removePrefix(PREFIX))
        val file = publishedFiles.resolve(record.readText())
        check(file.renameTo(unfinishedFiles.resolve(record.name).apply { mkdirs() }.resolve(file.name)))
        check(record.delete())
    }

    override fun deleteUnfinished(uri: String) {
        unfinishedFiles.resolve(uri.removePrefix(PREFIX)).deleteRecursively()
    }

    private fun unfinishedFile(uri: String): File? =
        unfinishedFiles.resolve(uri.removePrefix(PREFIX)).listFiles()?.singleOrNull()

    private companion object {
        const val PREFIX = "content://downloads/"
    }
}
