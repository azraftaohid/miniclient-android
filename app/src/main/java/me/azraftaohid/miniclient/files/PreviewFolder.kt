package me.azraftaohid.miniclient.files

import java.io.File
import java.io.IOException
import java.util.UUID
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException

/**
 * Holds server files on the phone while they are being viewed (`SEC-04`).
 *
 * @param root has one folder per server ID, so that they can be deleted together with the server (`INV-8`)
 */
class PreviewFolder(private val root: File) {
    /** Creates an empty file with a random name. Call [delete] when it is no longer shown. */
    @Synchronized
    fun create(serverId: String, extension: String): File = try {
        val folder = root.resolve(serverId).apply { mkdirs() }
        folder.resolve("${UUID.randomUUID()}.$extension").apply { createNewFile() }
    } catch (e: IOException) {
        throw ServerException(ServerError.CannotStore, e)
    }

    /** Deletes the file, and its folder if that is empty now. */
    @Synchronized
    fun delete(file: File) {
        file.delete()
        file.parentFile?.delete()
    }
}
