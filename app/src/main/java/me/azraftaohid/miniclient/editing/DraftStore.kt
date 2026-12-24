package me.azraftaohid.miniclient.editing

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.TextDocument

/**
 * The text of an editor, and what a save has to know about its file. It outlives the editor and the app (`OD-7`).
 *
 * @property id the only thing that identifies a draft, also in routes and saves (`INV-16`)
 * @property path the file that an ordinary save writes. Save As changes it only after it has succeeded (`EDIT-09`).
 * @property baselineSha256 the content that the file had on the server when it was opened or last saved, or null if
 *   the text was never on the server
 * @property isSymlink whether the server marked the file as a symlink, which is never overwritten (`B-17`)
 * @property isDirty whether the text differs from the version with [baselineSha256]. [DraftStore] sets it.
 * @property activeSave the save that has begun and is not known to have finished
 * @property changedAt when the draft was last written, in milliseconds since 1970. [DraftStore] sets it.
 */
@Serializable
data class Draft(
    val id: String,
    val serverId: String,
    val path: RemotePath,
    val document: TextDocument,
    val baselineSha256: String? = null,
    val isSymlink: Boolean = false,
    val isDirty: Boolean = false,
    val activeSave: ActiveSave? = null,
    val changedAt: Long = 0,
) {
    val isNewFile: Boolean get() = baselineSha256 == null
}

/**
 * How far a save has come. It is written before the server is asked to change anything, so that the app still
 * knows after a kill what the server may have done.
 *
 * @property target the file being saved. With Save As, this is not the draft's own file.
 * @property sha256 of the text being saved, which can be older than the draft's
 * @property originalSha256 what [target] held before, or null if it did not exist
 * @property copy another file on the server that holds the text being saved
 */
@Serializable
data class ActiveSave(
    val step: SaveStep,
    val target: RemotePath,
    val sha256: String,
    val originalSha256: String?,
    val copy: RemotePath? = null,
)

/** S-17 adds the steps of the guarded replace. */
@Serializable
enum class SaveStep {
    /** The text is being uploaded under the real name. Without an answer, it may or may not have been stored. */
    UPLOAD,

    /** The server stored the text as [ActiveSave.copy], and the user has not yet chosen what to do with it. */
    RENAMED,
}

/** The SHA-256 of [bytes], in lower-case hex digits. */
fun sha256Of(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * The drafts on this phone, in one folder each. They are never part of a backup.
 *
 * Every change replaces the whole draft or nothing, so a killed app leaves the text and its details as they were
 * before or after the change (`INV-17`). Changes are made in the order of the calls. Create only one store per folder.
 *
 * All functions throw a [ServerException] with [ServerError.CannotStore] if the phone's storage fails.
 */
class DraftStore(noBackupFiles: File) {
    private val root = noBackupFiles.resolve(PATH)
    private val access = Mutex()

    /**
     * @param baselineSha256 of the file's bytes on the server, or null for a new file
     * @param isSymlink whether the server marks the file as a symlink
     */
    suspend fun create(
        file: RemoteRef,
        document: TextDocument,
        baselineSha256: String? = null,
        isSymlink: Boolean = false,
    ): Draft = exclusively {
        val id = UUID.randomUUID().toString()
        write(Draft(id, file.serverId, file.path, document, baselineSha256, isSymlink))
    }

    /** Returns null if there is no such draft, or it is damaged. */
    suspend fun find(id: String): Draft? = exclusively { read(folderOf(id)) }

    /** The draft of [file]. After a Save As there can be several, and then this is the one changed last. */
    suspend fun findFor(file: RemoteRef): Draft? =
        listFor(file.serverId).filter { it.path == file.path }.maxByOrNull { it.changedAt }

    suspend fun listFor(serverId: String): List<Draft> =
        exclusively { folders().mapNotNull(::read).filter { it.serverId == serverId } }

    /** Replaces the text. Does nothing and returns null if the draft was deleted. */
    suspend fun updateText(id: String, text: String): Draft? =
        update(id) { it.copy(document = it.document.copy(text = text)) }

    /**
     * Runs one update at a time, so that an editor and a save can change the same draft.
     *
     * @return the new draft, or null if it was deleted. An update never brings it back (`INV-8`).
     */
    suspend fun update(id: String, transform: (Draft) -> Draft): Draft? =
        exclusively { read(folderOf(id))?.let { write(transform(it)) } }

    suspend fun delete(id: String) {
        exclusively { folderOf(id).deleteRecursively() }
    }

    /**
     * Deletes all drafts of a server (`INV-8`). Damaged ones are deleted too, because they could belong to it, and
     * nobody can open them any more.
     */
    suspend fun deleteForServer(serverId: String) = exclusively {
        for (folder in folders()) {
            val draft = read(folder)
            if (draft == null || draft.serverId == serverId) folder.deleteRecursively()
        }
    }

    /** Waits before it changes threads. The other way round, a later call could overtake an earlier one. */
    private suspend fun <T> exclusively(block: () -> T): T =
        access.withLock { withContext(Dispatchers.IO) { block() } }

    private fun folders(): List<File> = root.listFiles().orEmpty().filter { it.isDirectory }

    private fun folderOf(id: String): File {
        // An empty name would stand for all drafts.
        require(RemotePath.isValidName(id)) { "Not a draft ID: \"$id\"" }
        return root.resolve(id)
    }

    /** Returns null if the folder has no draft, or only a damaged one. */
    private fun read(folder: File): Draft? {
        val file = folder.resolve(DRAFT_FILE)
        if (!file.exists()) return null
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            // The draft is still there, and must not be taken for a deleted or damaged one.
            throw ServerException(ServerError.CannotStore, e)
        }
        return try {
            json.decodeFromString<Draft>(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: CharacterCodingException) {
            null
        } catch (_: IllegalArgumentException) {
            // Broken JSON, or values that the types refuse.
            null
        }
    }

    private fun write(draft: Draft): Draft {
        val current = draft.copy(isDirty = draft.differsFromBaseline(), changedAt = System.currentTimeMillis())
        val folder = folderOf(draft.id)
        val unfinished = folder.resolve(UNFINISHED_FILE)
        try {
            folder.mkdirs()
            FileOutputStream(unfinished).use {
                it.write(json.encodeToString(current).encodeToByteArray())
                // Otherwise a power failure could leave an empty file under the final name.
                it.fd.sync()
            }
            Files.move(unfinished.toPath(), folder.resolve(DRAFT_FILE).toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            unfinished.delete()
            // Only succeeds if it is empty, because there is no earlier version of the draft.
            folder.delete()
            throw ServerException(ServerError.CannotStore, e)
        }
        return current
    }

    private fun Draft.differsFromBaseline(): Boolean =
        if (baselineSha256 == null) document.text.isNotEmpty() else sha256Of(document.encode()) != baselineSha256

    companion object {
        /** Below the app's `noBackupFilesDir`. */
        const val PATH = "drafts"

        private const val DRAFT_FILE = "draft.json"
        private const val UNFINISHED_FILE = "draft.json.tmp"

        private val json = Json {
            // A draft can come from another version of the app.
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
