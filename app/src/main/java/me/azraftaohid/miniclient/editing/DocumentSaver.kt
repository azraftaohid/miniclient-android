package me.azraftaohid.miniclient.editing

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.core.isRenamedUploadName
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage

/**
 * What came of a save. Unless it is [Saved], the text stays as a draft on the phone.
 *
 * The other results are questions or notices for the user. Their `target` is always the file that they are about,
 * which is not the draft's own file after a Save As (`EDIT-09`).
 */
sealed interface SaveResult {
    /**
     * The target holds exactly the text that was saved (`INV-14`).
     *
     * @property draft now belongs to the target. It is dirty if the text was changed during the save.
     */
    data class Saved(val draft: Draft) : SaveResult

    /** The draft was deleted before or during the save, for example together with its server. */
    data object DraftDeleted : SaveResult

    /**
     * The target is not what the user expects, so nothing was uploaded, or somebody changed it at the same time.
     * The user can agree to replace what was [found] with [DocumentSaver.overwrite], or choose Save As.
     */
    sealed interface Conflict : SaveResult {
        val target: RemotePath
        val found: RemoteVersion
    }

    /** Somebody else changed the file since it was opened or last saved (`EDIT-10`). The user can also view it. */
    data class RemoteChanged(override val target: RemotePath, override val found: RemoteVersion) : Conflict

    /** Somebody else deleted the file. The user can create it again. */
    data class MissingOnServer(override val target: RemotePath) : Conflict {
        override val found get() = RemoteVersion.MISSING
    }

    /** A new file or a Save As has the name of an existing file. */
    data class NameTaken(override val target: RemotePath, override val found: RemoteVersion) : Conflict

    /**
     * The server does not overwrite, so only a guarded replace can save the text as [target]. The user must
     * confirm it (`OD-6`). S-17 carries it out.
     *
     * @property original what the target holds, and the only version that may be replaced
     * @property copy a file on the server that already holds the text, or null
     */
    data class NeedsGuardedReplace(
        val target: RemotePath,
        val original: RemoteVersion,
        val copy: RemotePath? = null,
    ) : SaveResult

    /** The target cannot be replaced safely. Nothing was changed. */
    data class SaveAsOnly(val target: RemotePath, val reason: Reason) : SaveResult {
        enum class Reason {
            /** An upload would replace the link, and a delete would remove the file it points to (`B-16`, `B-17`). */
            SYMLINK,

            /** The server neither overwrites nor deletes. */
            CANNOT_DELETE,

            /** A folder has this name. */
            FOLDER,

            /** The file is too large to be compared, so nobody can tell what would be lost. */
            TOO_LARGE,
        }
    }

    /**
     * The server kept the original, and stored the text as [copyPath] (`B-6`, `EDIT-02`). The user can choose
     * [replaceOriginal], [DocumentSaver.keepCopy] or [DocumentSaver.deleteCopy].
     *
     * @property canDelete if false, only keeping both is possible
     */
    data class StoredAsRenamedCopy(
        val target: RemotePath,
        val original: RemoteVersion,
        val copyPath: RemotePath,
        val canDelete: Boolean,
    ) : SaveResult {
        /** The guarded replace that the user chose. Its first step is already done, because the copy exists. */
        fun replaceOriginal(): NeedsGuardedReplace {
            check(canDelete) { "The server does not allow deleting" }
            return NeedsGuardedReplace(target, original, copyPath)
        }
    }

    /**
     * The server kept the original of [target] and stored the text under another name, but no single file can be
     * identified as this copy (`EDIT-02`).
     */
    data class StoredUnderUnknownName(val target: RemotePath) : SaveResult
}

/** The content of a file on the server. [sha256] is null if there is no file. */
data class RemoteVersion(val sha256: String?) {
    companion object {
        val MISSING = RemoteVersion(null)
    }
}

/**
 * Saves drafts to the server (Blueprint section 3.6). A save goes on when its screen is closed, and is tied to its
 * draft's ID and to nothing else (`INV-16`). Saves of the same draft run one after the other.
 *
 * All functions throw a [ServerException] if they fail. The text is then safe in the draft, except after
 * [ServerError.CannotStore].
 *
 * @param scope lives as long as the app
 */
class DocumentSaver(
    private val drafts: DraftStore,
    private val files: RemoteFiles,
    private val scope: CoroutineScope,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Saves [text] as the draft's own file. */
    suspend fun save(draftId: String, text: String): SaveResult = save(draftId, text, target = null, agreed = null)

    /** Saves [text] as [target]. If this succeeds, the draft belongs to that file from then on. */
    suspend fun saveAs(draftId: String, text: String, target: RemotePath): SaveResult =
        save(draftId, text, target, agreed = null)

    /**
     * Saves [text] as the target of [conflict], after the user agreed to replace what was found there. If the
     * server has something else by now, the result is a new conflict.
     */
    suspend fun overwrite(draftId: String, text: String, conflict: SaveResult.Conflict): SaveResult =
        save(draftId, text, conflict.target, conflict.found)

    private suspend fun save(
        draftId: String,
        text: String,
        target: RemotePath?,
        agreed: RemoteVersion?,
    ): SaveResult {
        // Step 1, so that the text is safe before any network use, even if an earlier save is still running. The text
        // is not written again when this save's turn comes, because the draft can have a newer one by then.
        val stored = scope.async(start = CoroutineStart.UNDISPATCHED) { drafts.updateText(draftId, text) }
        return inTurn(draftId) {
            stored.await()
            val draft = drafts.find(draftId) ?: return@inTurn SaveResult.DraftDeleted
            val result = try {
                NormalSave(draft, draft.document.copy(text = text), target ?: draft.path, agreed).run()
            } catch (e: ServerException) {
                if (drafts.find(draftId) == null) SaveResult.DraftDeleted else throw e
            }
            // If the server was deleted too, a file only seems to be missing.
            if (result is SaveResult.Saved || drafts.find(draftId) != null) result else SaveResult.DraftDeleted
        }
    }

    /**
     * "Keep both": the draft belongs to the renamed copy from now on.
     *
     * @return the draft, or null if it was deleted
     */
    suspend fun keepCopy(draftId: String): Draft? = inTurn(draftId) {
        drafts.update(draftId) { draft ->
            val save = draft.renamedSave
            val copy = save?.copy ?: return@update draft
            draft.copy(path = copy, baselineSha256 = save.sha256, isSymlink = false, activeSave = null)
        }
    }

    /**
     * "Delete the copy": the original stays on the server, and the text stays in the draft. This deletes only the
     * copy that the draft's last save created, and only if it still holds that text (`INV-12`).
     *
     * @return false if somebody has changed the copy, which then stays
     */
    suspend fun deleteCopy(draftId: String): Boolean = inTurn(draftId) {
        val draft = drafts.find(draftId) ?: return@inTurn true
        val save = draft.renamedSave
        val copy = save?.copy ?: return@inTurn true
        val found = versionOf(draft.serverId, copy, Limits.VIEW_TEXT)
        val isUnchanged = found == RemoteVersion(save.sha256)
        if (isUnchanged) files.deleteEntry(draft.serverId, copy)
        drafts.update(draftId) { it.copy(activeSave = null) }
        isUnchanged || found == RemoteVersion.MISSING
    }

    /** Only this step has a copy that is a question for the user, and not part of a guarded replace. */
    private val Draft.renamedSave: ActiveSave? get() = activeSave?.takeIf { it.step == SaveStep.RENAMED }

    /**
     * Runs [block] after all earlier calls for this draft, and to its end, even if the caller is cancelled. It queues
     * up before it changes threads. Otherwise the older of two texts could be saved last.
     */
    private suspend fun <T> inTurn(draftId: String, block: suspend () -> T): T =
        scope.async(start = CoroutineStart.UNDISPATCHED) {
            locks.computeIfAbsent(draftId) { Mutex() }.withLock { block() }
        }.await()

    /** Returns null if the file is larger than [limitBytes], and so is none of the versions that the app knows. */
    private suspend fun versionOf(serverId: String, file: RemotePath, limitBytes: Long): RemoteVersion? = try {
        RemoteVersion(sha256Of(files.readBytes(serverId, file, limitBytes)))
    } catch (e: ServerException) {
        when (e.error) {
            ServerError.NotFound -> RemoteVersion.MISSING
            is ServerError.TooLarge -> null
            else -> throw e
        }
    }

    /**
     * One attempt to store [document] as [target], from step 2 on.
     *
     * @param draft as it was when the attempt began. Its text can be newer than [document].
     * @param agreed the version that the user agreed to replace, or null if there was no question yet
     */
    private inner class NormalSave(
        private val draft: Draft,
        document: TextDocument,
        private val target: RemotePath,
        private val agreed: RemoteVersion?,
    ) {
        private val folder = requireNotNull(target.parent) { "The server's root is not a file" }
        private val isOwnFile = target == draft.path
        private val bytes = document.encode()
        private val new = RemoteVersion(sha256Of(bytes))

        /** What the target holds if nobody else has touched it. */
        private val expected = if (isOwnFile) RemoteVersion(draft.baselineSha256) else RemoteVersion.MISSING

        suspend fun run(): SaveResult {
            // Step 2: what is there now?
            val before = list()
            val entry = before.entries.find { it.name == target.name }
            if (entry?.isFolder == true) return SaveResult.SaveAsOnly(target, Reason.FOLDER)
            // The page does not list every file, so one that was opened before is read anyway.
            val current = if (entry == null && expected == RemoteVersion.MISSING) expected else targetVersion()
            if (current == null) return SaveResult.SaveAsOnly(target, Reason.TOO_LARGE)
            val isSymlink = entry?.isSymlink == true || (isOwnFile && draft.isSymlink)
            if (current == new) return saved(isSymlink)
            if (isSymlink) return SaveResult.SaveAsOnly(target, Reason.SYMLINK)

            // An earlier upload did succeed, although its answer was lost. That is not a change by somebody else.
            val isEarlierUpload = draft.activeSave?.let { it.target == target && it.sha256 == current.sha256 } == true
            if (current != expected && !isEarlierUpload && current != agreed) return conflictWith(current)

            // The user has not answered the question about this copy yet. Another upload would only add a second one.
            findEarlierCopy(before)?.let { return storedAs(it, original = current) }

            // Step 3: upload under the real name.
            drafts.update(draft.id) {
                val known = if (isEarlierUpload) it.savedAs(current, isSymlink = false) else it
                known.copy(activeSave = progress(SaveStep.UPLOAD, current))
            } ?: return SaveResult.DraftDeleted
            val failure = try {
                files.uploadText(draft.serverId, target, bytes)
                null
            } catch (e: ServerException) {
                e
            }
            if (failure?.error is ServerError.NameTaken) {
                return refused(failure, current, canDelete = entry?.canDelete ?: before.canDelete)
            }

            // Step 4: neither an answer nor a lost connection tells what the server did, but the file does.
            val outcome = try {
                findOutcome(before, current, isConfirmed = failure == null)
            } catch (e: ServerException) {
                // The first failure says more than the failed check, but "not confirmed" says less.
                throw if (failure == null || failure.error == ServerError.NotConfirmed) e else failure
            }
            return outcome ?: throw failure ?: ServerException(ServerError.NotConfirmed)
        }

        /** The server does not overwrite. */
        private suspend fun refused(failure: ServerException, current: RemoteVersion, canDelete: Boolean): SaveResult {
            if (current == RemoteVersion.MISSING) {
                // Somebody created the file after step 2, so the user did not agree to replace it.
                val found = targetVersion()
                if (found == null || found == RemoteVersion.MISSING) throw failure
                return finished(conflictWith(found))
            }
            return finished(
                if (canDelete) {
                    SaveResult.NeedsGuardedReplace(target, current)
                } else {
                    SaveResult.SaveAsOnly(target, Reason.CANNOT_DELETE)
                },
            )
        }

        /** Returns null if the text cannot be found, and nothing explains where it is. */
        private suspend fun findOutcome(
            before: RemotePage.Folder,
            original: RemoteVersion,
            isConfirmed: Boolean,
        ): SaveResult? {
            val found = targetVersion()
            if (found == new) return saved(isSymlink = false)
            findRenamedCopy(before)?.let { return storedAs(it, original) }
            return when {
                !isConfirmed || found == null || found == RemoteVersion.MISSING -> null
                found == original -> finished(SaveResult.StoredUnderUnknownName(target))
                // The text was there, and somebody has already replaced it.
                else -> finished(conflictWith(found))
            }
        }

        /**
         * The file that the server created for this upload instead of the target. It has a name that miniserve would
         * choose (`B-25`), was not there before, and holds exactly the uploaded text. Returns null unless there is
         * exactly one, because any other file could be somebody else's (`EDIT-02`).
         */
        private suspend fun findRenamedCopy(before: RemotePage.Folder): RemoteEntry? {
            val name = target.segments.last()
            val namesBefore = before.entries.mapTo(mutableSetOf()) { it.name }
            return list().entries
                // An upload never creates a folder or a symlink.
                .filter { !it.isFolder && !it.isSymlink && it.name !in namesBefore && isRenamedUploadName(it.name, name) }
                .filter { holdsNewText(it) }
                .singleOrNull()
        }

        /** The renamed copy that an earlier save created from the same text, if it is still as it was. */
        private suspend fun findEarlierCopy(before: RemotePage.Folder): RemoteEntry? {
            val earlier = draft.renamedSave?.takeIf { it.target == target && it.sha256 == new.sha256 }
            val name = earlier?.copy?.name ?: return null
            return before.entries.find { it.name == name && !it.isSymlink }?.takeIf { holdsNewText(it) }
        }

        private suspend fun holdsNewText(file: RemoteEntry): Boolean =
            versionOf(draft.serverId, folder.child(file.name), bytes.size.toLong()) == new

        /** Asks the user what to do with [copy], and remembers it for the answer. */
        private suspend fun storedAs(copy: RemoteEntry, original: RemoteVersion): SaveResult {
            val copyPath = folder.child(copy.name)
            drafts.update(draft.id) { it.copy(activeSave = progress(SaveStep.RENAMED, original, copyPath)) }
            return SaveResult.StoredAsRenamedCopy(target, original, copyPath, copy.canDelete)
        }

        private suspend fun list(): RemotePage.Folder =
            files.open(draft.serverId, folder, Sorting()) as? RemotePage.Folder
                // Without a listing, nobody can tell what a save would replace.
                ?: throw ServerException(ServerError.NotMiniserve)

        /** Everything that can be opened can also be compared, and so can the new text. */
        private suspend fun targetVersion(): RemoteVersion? =
            versionOf(draft.serverId, target, maxOf(Limits.VIEW_TEXT, bytes.size.toLong()))

        private fun conflictWith(found: RemoteVersion): SaveResult.Conflict = when {
            found == RemoteVersion.MISSING -> SaveResult.MissingOnServer(target)
            expected == RemoteVersion.MISSING -> SaveResult.NameTaken(target, found)
            else -> SaveResult.RemoteChanged(target, found)
        }

        private fun progress(step: SaveStep, original: RemoteVersion, copy: RemotePath? = null) =
            ActiveSave(step, target, requireNotNull(new.sha256), original.sha256, copy)

        private fun Draft.savedAs(version: RemoteVersion, isSymlink: Boolean): Draft =
            copy(path = target, baselineSha256 = version.sha256, isSymlink = isSymlink, activeSave = null)

        private suspend fun saved(isSymlink: Boolean): SaveResult =
            drafts.update(draft.id) { it.savedAs(new, isSymlink) }?.let(SaveResult::Saved) ?: SaveResult.DraftDeleted

        /** Nothing is left to find out about the upload. */
        private suspend fun finished(result: SaveResult): SaveResult {
            drafts.update(draft.id) { it.copy(activeSave = null) }
            return result
        }
    }
}
