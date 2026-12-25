package me.azraftaohid.miniclient.editing

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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
 * @property isLoaded false until the editor has read the file completely. Until then, [document] is empty, and nothing
 *   may be saved (`INV-11`).
 * @property isDirty whether the text differs from the version with [baselineSha256]. [DraftStore] sets it. A draft
 *   without changes can still have one of the next three properties, and must not simply be deleted then.
 * @property activeSave the normal save that has begun and is not known to have finished
 * @property unfinishedReplace the guarded replace that has begun and is not known to have finished. Its target can be
 *   missing on the server until [DocumentSaver.recoverInterruptedReplace] or the next save has finished it.
 * @property leftovers copies that saves of this draft have made on the server, and that can still be there. Every
 *   successful save names them, until the user has seen them and [DocumentSaver.forgetLeftovers] was called.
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
    val isLoaded: Boolean = true,
    val isDirty: Boolean = false,
    val activeSave: ActiveSave? = null,
    val unfinishedReplace: ActiveSave? = null,
    val leftovers: List<RemotePath> = emptyList(),
    val changedAt: Long = 0,
) {
    val isNewFile: Boolean get() = isLoaded && baselineSha256 == null

    /** Whether something would be lost or forgotten without this draft. */
    val hasWork: Boolean
        get() = isDirty || activeSave != null || unfinishedReplace != null || leftovers.isNotEmpty()
}

/**
 * The draft with other journals. A copy on the server that only the old ones knew becomes one of the
 * [Draft.leftovers], so that no copy is forgotten by accident. To forget one, use [without].
 */
internal fun Draft.withJournals(
    save: ActiveSave? = activeSave,
    replace: ActiveSave? = unfinishedReplace,
): Draft {
    val copies = leftovers + listOfNotNull(activeSave?.copy, unfinishedReplace?.copy)
    return copy(
        activeSave = save,
        unfinishedReplace = replace,
        leftovers = copies.distinct() - setOfNotNull(save?.copy, replace?.copy),
    )
}

/** The draft once [copy] is gone, or the user has decided about it. Journals that are about it end. */
internal fun Draft.without(copy: RemotePath): Draft {
    val draft = withJournals(
        save = activeSave?.takeIf { it.copy != copy },
        replace = unfinishedReplace?.takeIf { it.copy != copy },
    )
    return draft.copy(leftovers = draft.leftovers - copy)
}

/**
 * How far a save has come. It is written before the server is asked to change anything, so that the app still
 * knows after a kill what the server may have done.
 *
 * @property target the file being saved. With Save As, this is not the draft's own file.
 * @property sha256 of the text being saved, which can be older than the draft's
 * @property originalSha256 what [target] held before, or null if it did not exist. A guarded replace deletes only
 *   this version.
 * @property copy another file on the server that holds the text being saved, or will hold it after
 *   [SaveStep.UPLOAD_COPY]
 * @property expectedCopy where the server has stored the last upload under the real name if it renames duplicates
 *   (`B-25`). Without an answer, only the content of this file tells.
 */
@Serializable
data class ActiveSave(
    val step: SaveStep,
    val target: RemotePath,
    val sha256: String,
    val originalSha256: String?,
    val copy: RemotePath? = null,
    val expectedCopy: RemotePath? = null,
) {
    /** Whether [target] can be missing on the server because of this save. */
    val canTargetBeMissing: Boolean get() = step == SaveStep.DELETE_ORIGINAL || step == SaveStep.UPLOAD_REPLACEMENT
}

/** The steps of a guarded replace come last, and in their order (Blueprint section 3.6). */
@Serializable
enum class SaveStep {
    /** The text is being uploaded under the real name. Without an answer, it may or may not have been stored. */
    UPLOAD,

    /** The server stored the text as [ActiveSave.copy], and the user has not yet chosen what to do with it. */
    RENAMED,

    /** Step 1: the text is being uploaded as [ActiveSave.copy], which was never known to be complete until now. */
    UPLOAD_COPY,

    /** Step 2: the copy was complete, and the original is being compared once more. */
    CHECK_ORIGINAL,

    /** Step 3: the original is being deleted. From here on, it can be missing because of this replace. */
    DELETE_ORIGINAL,

    /** Step 4: the text is being uploaded under the real name. */
    UPLOAD_REPLACEMENT,

    /** Step 5: the real name holds the text, and the copy is being deleted. */
    DELETE_COPY,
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
    private val open: MutableSet<String> = ConcurrentHashMap.newKeySet()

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

    /**
     * A draft for a file that the editor still has to read, with [loaded].
     *
     * @param isSymlink whether the server marks the file as a symlink
     */
    suspend fun createUnloaded(file: RemoteRef, isSymlink: Boolean): Draft = exclusively {
        val id = UUID.randomUUID().toString()
        write(Draft(id, file.serverId, file.path, TextDocument(""), isSymlink = isSymlink, isLoaded = false))
    }

    /** Stores the content of the draft's file. Returns null if the draft was deleted. */
    suspend fun loaded(id: String, document: TextDocument, baselineSha256: String): Draft? =
        update(id) { it.copy(document = document, baselineSha256 = baselineSha256, isLoaded = true) }

    /** Returns null if there is no such draft, or it is damaged. */
    suspend fun find(id: String): Draft? = exclusively { read(folderOf(id)) }

    /**
     * The draft of a server that [matches] and must not be lost, or null. After a Save As, a file can have several.
     * Then this is the one changed last.
     */
    suspend fun findWork(serverId: String, matches: (Draft) -> Boolean): Draft? =
        listFor(serverId).filter { it.hasWork && matches(it) }.maxByOrNull { it.changedAt }

    suspend fun listFor(serverId: String): List<Draft> =
        exclusively { folders().mapNotNull(::read).filter { it.serverId == serverId } }

    /** The drafts of all servers whose guarded replace was interrupted, for example because the app was killed. */
    suspend fun listUnfinishedReplaces(): List<Draft> =
        exclusively { folders().mapNotNull(::read).filter { it.unfinishedReplace != null } }

    /** Replaces the text. Does nothing and returns null if the draft was deleted. */
    suspend fun updateText(id: String, text: String): Draft? =
        update(id) {
            check(it.isLoaded) { "The file has not been read yet" }
            it.copy(document = it.document.copy(text = text))
        }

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

    /** Call this while an editor has the draft, so that [deleteUnused] keeps it. */
    fun setOpen(id: String, isOpen: Boolean) {
        if (isOpen) open += id else open -= id
    }

    /**
     * Deletes the drafts that nobody needs. An editor that was closed by Android instead of the user leaves one. Call
     * this only when no such editor can come back.
     */
    suspend fun deleteUnused() = exclusively {
        for (folder in folders()) {
            if (folder.name !in open && read(folder)?.hasWork == false) folder.deleteRecursively()
        }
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
            sync(folder)
        } catch (e: IOException) {
            unfinished.delete()
            // Only succeeds if it is empty, because there is no earlier version of the draft.
            folder.delete()
            throw ServerException(ServerError.CannotStore, e)
        }
        return current
    }

    /** Otherwise a power failure could bring back the last version, which does not know what a save was about to do. */
    private fun sync(folder: File) {
        try {
            FileChannel.open(folder.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
            // Not every file system can do this. The draft is stored anyway.
        }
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
