package me.azraftaohid.miniclient.storage

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException

/**
 * One small JSON file. An update either replaces the whole file or changes nothing (`M-3`).
 *
 * A file that cannot be read is copied to `damaged/` in [noBackupFiles], and [default] takes its place.
 * Create only one store per file.
 *
 * @param scope lives as long as the store. Cancelling it closes the file.
 */
class JsonStore<T>(
    file: File,
    noBackupFiles: File,
    serializer: KSerializer<T>,
    default: T,
    scope: CoroutineScope = defaultScope(),
) {
    private val store = DataStoreFactory.create(
        serializer = JsonFileSerializer(serializer, default),
        corruptionHandler = ReplaceFileCorruptionHandler {
            // DataStore overwrites the file as soon as this returns.
            keepDamaged(file, noBackupFiles.resolve(DAMAGED_FOLDER))
            default
        },
        scope = scope,
        produceFile = { file },
    )

    /** The current content, and every later one. */
    val data: Flow<T> = store.data

    /**
     * Runs one update at a time. [transform] gets the current content and returns the new one. Fails with
     * [ServerError.CannotStore] if that cannot be written, for example because the phone is full.
     */
    suspend fun update(transform: (T) -> T): T = try {
        store.updateData { transform(it) }
    } catch (e: IOException) {
        throw ServerException(ServerError.CannotStore, e)
    }

    private fun keepDamaged(file: File, folder: File) {
        try {
            file.copyTo(folder.resolve("${file.name}-${System.currentTimeMillis()}"), overwrite = true)
        } catch (_: IOException) {
            // For example, the disk is full. An app that never starts again would be worse than losing the copy.
        }
    }

    companion object {
        const val DAMAGED_FOLDER = "damaged"

        fun defaultScope(): CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }
}

private val json = Json {
    // A backup can come from another version of the app.
    ignoreUnknownKeys = true
    coerceInputValues = true
}

private class JsonFileSerializer<T>(private val serializer: KSerializer<T>, override val defaultValue: T) : Serializer<T> {
    override suspend fun readFrom(input: InputStream): T = try {
        json.decodeFromString(serializer, input.readBytes().decodeToString(throwOnInvalidSequence = true))
    } catch (e: IllegalArgumentException) {
        // Broken JSON, or values that the types refuse.
        throw CorruptionException("Not readable", e)
    } catch (e: CharacterCodingException) {
        throw CorruptionException("Not UTF-8", e)
    }

    override suspend fun writeTo(t: T, output: OutputStream) =
        output.write(json.encodeToString(serializer, t).encodeToByteArray())
}
