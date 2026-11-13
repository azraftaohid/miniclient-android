package com.example.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream

data class LocalUriMetadata(
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?
)

data class DownloadTarget(
    val uri: Uri?,
    val displayPath: String,
    val file: File?,
    val openOutputStream: () -> OutputStream,
    val finalizeTarget: () -> Unit = {},
    val abortTarget: () -> Unit = {}
)

object DownloadSaver {

    fun queryUriMetadata(context: Context, uri: Uri): LocalUriMetadata {
        val resolver = context.contentResolver
        var name = "upload_file"
        var size = -1L

        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }

        val mime = resolver.getType(uri) ?: FileTypeUtils.guessMimeType(name)
        return LocalUriMetadata(name, size, mime)
    }

    fun prepareDownloadTarget(
        context: Context,
        fileName: String,
        mimeType: String?
    ): DownloadTarget {
        val resolvedMime = mimeType?.substringBefore(';')?.trim()?.ifBlank { null }
            ?: FileTypeUtils.guessMimeType(fileName)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MiniClient")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (itemUri != null) {
                return DownloadTarget(
                    uri = itemUri,
                    displayPath = "Downloads/MiniClient/$fileName",
                    file = null,
                    openOutputStream = {
                        resolver.openOutputStream(itemUri)
                            ?: error("Unable to open MediaStore output stream")
                    },
                    finalizeTarget = {
                        val done = ContentValues().apply {
                            put(MediaStore.Downloads.IS_PENDING, 0)
                        }
                        resolver.update(itemUri, done, null, null)
                    },
                    abortTarget = {
                        runCatching { resolver.delete(itemUri, null, null) }
                    }
                )
            }
        }

        val appDownloadsDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "MiniClient")
        appDownloadsDir.mkdirs()
        val destFile = uniqueFile(appDownloadsDir, fileName)
        val fileUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            destFile
        )
        return DownloadTarget(
            uri = fileUri,
            displayPath = destFile.absolutePath,
            file = destFile,
            openOutputStream = { destFile.outputStream() },
            abortTarget = { runCatching { destFile.delete() } }
        )
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val stem = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        var idx = 1
        while (candidate.exists()) {
            val nextName = if (ext.isNotEmpty() && fileName.contains('.')) {
                "$stem-$idx.$ext"
            } else {
                "$stem-$idx"
            }
            candidate = File(dir, nextName)
            idx++
        }
        return candidate
    }

    fun openUri(context: Context, uri: Uri, mimeType: String?) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType?.substringBefore(';')?.trim() ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "Open with").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
    }

    fun shareUri(context: Context, uri: Uri, mimeType: String?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType?.substringBefore(';')?.trim() ?: "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share file").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
    }
}
