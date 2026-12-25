package me.azraftaohid.miniclient.transfers

import android.content.ContentResolver
import android.content.Intent
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.FileNotFoundException
import java.io.InputStream

/** @property size in bytes, or null if the other app does not say. It can be wrong. */
class SourceDetails(val name: String?, val size: Long?)

/**
 * The files that the user has chosen for uploading. They belong to other apps, which decide what is possible. All
 * functions block.
 *
 * It is `open` only because JVM tests have no `ContentResolver`. They keep the files in memory.
 */
open class UploadSources(private val resolver: ContentResolver) {
    /**
     * Keeps access to the file after a restart, if the other app allows that. Call this soon after the user has chosen
     * the file. Without it, an upload that is interrupted has to be chosen again.
     */
    open fun keepAccess(uri: String) {
        try {
            resolver.takePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // For example, the photo picker gives access only for now.
        }
    }

    /** Gives back what [keepAccess] has taken, because Android keeps only a limited number. */
    open fun releaseAccess(uri: String) {
        try {
            resolver.releasePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // There was none.
        }
    }

    open fun detailsOf(uri: String): SourceDetails = try {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        resolver.query(uri.toUri(), columns, null, null, null)?.use {
            if (!it.moveToFirst()) return@use null
            // An app can leave out columns that it does not know.
            val name = it.getColumnIndex(columns[0])
            val size = it.getColumnIndex(columns[1])
            SourceDetails(
                name = if (name < 0) null else it.getString(name),
                size = if (size < 0 || it.isNull(size)) null else it.getLong(size).takeIf { bytes -> bytes >= 0 },
            )
        }
    } catch (_: RuntimeException) {
        // Other apps can fail in any way. Reading the file will tell what is wrong.
        null
    } ?: SourceDetails(name = null, size = null)

    /** Can fail with any exception. */
    open fun open(uri: String): InputStream =
        resolver.openInputStream(uri.toUri()) ?: throw FileNotFoundException("The other app did not open the file")
}
