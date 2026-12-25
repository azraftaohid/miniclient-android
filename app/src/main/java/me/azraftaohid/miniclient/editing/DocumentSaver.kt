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
import me.azraftaohid.miniclient.core.renamedUploadName
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.files.TaggedBytes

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
     * @property leftovers copies that this save or earlier ones have made, and that are still on the server. The save
     *   counts anyway, but the user has to hear of them. Then call [DocumentSaver.forgetLeftovers].
     */
    data class Saved(val draft: Draft, val leftovers: List<RemotePath> = emptyList()) : SaveResult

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
     * confirm it (`OD-6`). Then [DocumentSaver.replace] carries it out.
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

            /** A folder has this name. miniserve would delete it with everything in it. */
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

    /**
     * A guarded replace could not go on, and the draft remembers it (`INV-13`). The [target] can be missing on the
     * server until [DocumentSaver.recoverInterruptedReplace] has finished the replace.
     *
     * @property copyPath holds the complete text on the server, or null if the app has seen that it does not any more
     * @property error what stopped the replace
     */
    data class ReplaceInterrupted(
        val target: RemotePath,
        val copyPath: RemotePath?,
        val error: ServerError,
    ) : SaveResult {
        val message: String
            get() = if (copyPath == null) {
                "Your text is safe on this phone."
            } else {
                "Your text is safe on the server as \"${copyPath.name}\" and on this phone."
            }
    }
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
 * Every save first settles a guarded replace of the draft that was interrupted, because its file can be missing on the
 * server. No save forgets a copy that it has made there: the copy is removed, or the draft remembers it until the user
 * has heard of it. Only what somebody else has made of a copy is not mentioned, because the user could delete it.
 *
 * @param scope lives as long as the app
 * @param clock in milliseconds since 1970
 */
class DocumentSaver(
    private val drafts: DraftStore,
    private val files: RemoteFiles,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val guardedReplace = GuardedReplace(drafts, files, clock)
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Whether a save of the draft is running. Then its unfinished replace was not interrupted. */
    fun isBusy(draftId: String): Boolean = locks[draftId]?.isLocked == true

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
    ): SaveResult = storeThen(draftId, text, target) { draft, document ->
        NormalSave(draft, document, target ?: draft.path, agreed).run()
    }

    /**
     * Replaces the target of [question] by [text], after the user confirmed it (`OD-6`). Only the version in the
     * question is ever deleted. If the server has something else by now, the result is a conflict.
     */
    suspend fun replace(draftId: String, text: String, question: SaveResult.NeedsGuardedReplace): SaveResult =
        storeThen(draftId, text, question.target, isReplace = true) { draft, document ->
            guardedReplace.start(draft, document.encode(), question)
        }

    /**
     * Finishes the guarded replace that the draft remembers, for example after the app was killed. It saves the text
     * that the user confirmed, even if the draft has a newer one by now.
     *
     * @return null if there is nothing to finish. If the result is a question, the draft can go on remembering the
     *   replace, for example because the server shows another folder today.
     */
    suspend fun recoverInterruptedReplace(draftId: String): SaveResult? = inTurn(draftId) {
        if (drafts.find(draftId)?.unfinishedReplace == null) return@inTurn null
        unlessDeleted(draftId) {
            findInterruptedUpload(draftId)?.let { guardedReplace.recover(it) } ?: SaveResult.DraftDeleted
        }
    }

    /**
     * What all saves have in common.
     *
     * @param target the file that this save is about, or null for the draft's own
     * @param isReplace whether this is a guarded replace
     * @param block receives the draft as it is by then, and its document with [text]
     */
    private suspend fun storeThen(
        draftId: String,
        text: String,
        target: RemotePath?,
        isReplace: Boolean = false,
        block: suspend (Draft, TextDocument) -> SaveResult,
    ): SaveResult {
        // Step 1, so that the text is safe before any network use, even if an earlier save is still running. The text
        // is not written again when this save's turn comes, because the draft can have a newer one by then.
        val stored = scope.async(start = CoroutineStart.UNDISPATCHED) { drafts.updateText(draftId, text) }
        return inTurn(draftId) {
            stored.await()
            unlessDeleted(draftId) {
                var draft = findInterruptedUpload(draftId) ?: return@unlessDeleted SaveResult.DraftDeleted
                draft.unfinishedReplace?.let { earlier ->
                    val open = guardedReplace.settle(draft)
                    val isSameFile = earlier.target == (target ?: draft.path)
                    if (open != null && open.comesFirst(isSameFile, isReplace)) return@unlessDeleted open
                    draft = drafts.find(draftId) ?: return@unlessDeleted SaveResult.DraftDeleted
                }
                block(draft, draft.document.copy(text = text))
            }
        }
    }

    /**
     * As long as a file can be missing because of a replace, bringing it back comes first. But if the server is there
     * and does not take the file back, perhaps for ever, the user must still be able to save the text as another file.
     * Only a second replace has to wait in any case, because the draft can remember just one missing file.
     */
    private fun SaveResult.comesFirst(isSameFile: Boolean, isReplace: Boolean): Boolean = when (this) {
        is SaveResult.ReplaceInterrupted -> isSameFile || isReplace || error.meansNoConnection
        // A question about the file. A save of the same file asks it again, or was the answer.
        else -> isReplace && !isSameFile
    }

    /**
     * If the answer to an upload was lost, the server can have stored it under another name (`B-6`). Then the draft
     * remembers this copy like any other, and the next save does not add a second one.
     *
     * @return the draft as it is now, or null if it was deleted
     */
    private suspend fun findInterruptedUpload(draftId: String): Draft? {
        val draft = drafts.find(draftId)
        val upload = draft?.activeSave?.takeIf { it.step == SaveStep.UPLOAD }
        val copy = upload?.expectedCopy ?: return draft
        var found: RemoteVersion? = null
        val failure = failureOf { found = files.versionOf(draft.serverId, copy, Limits.VIEW_TEXT) }
        // The next upload would make the draft forget this one. Anything else that is wrong with that name can stay so
        // for ever, and must not keep the user from saving.
        if (failure?.error?.meansNoConnection == true) throw failure
        if (found != RemoteVersion(upload.sha256)) return draft
        val renamed = upload.copy(step = SaveStep.RENAMED, copy = copy, expectedCopy = null)
        return drafts.update(draftId) { it.withJournals(save = renamed) }
    }

    /** Returns what [block] returns, or [SaveResult.DraftDeleted] if the draft is gone and nothing was saved. */
    private suspend fun unlessDeleted(draftId: String, block: suspend () -> SaveResult): SaveResult {
        val result = try {
            block()
        } catch (e: ServerException) {
            if (drafts.find(draftId) == null) SaveResult.DraftDeleted else throw e
        }
        // If the server was deleted too, a file only seems to be missing.
        return if (result is SaveResult.Saved || drafts.find(draftId) != null) result else SaveResult.DraftDeleted
    }

    /**
     * "Keep both": the draft belongs to the renamed copy from now on. If somebody has changed or deleted the copy while
     * the question was open, the text counts as not saved.
     *
     * @return the draft, or null if it was deleted
     */
    suspend fun keepCopy(draftId: String): Draft? = inTurn(draftId) {
        val draft = drafts.find(draftId) ?: return@inTurn null
        val save = draft.renamedSave
        val copy = save?.copy ?: return@inTurn draft
        val found = files.versionOf(draft.serverId, copy, Limits.VIEW_TEXT)
        val baseline = save.sha256.takeIf { found == RemoteVersion(it) }
        drafts.update(draftId) { it.without(copy).copy(path = copy, baselineSha256 = baseline, isSymlink = false) }
    }

    /**
     * "Delete the copy": the original stays on the server, and the text stays in the draft. This deletes only the
     * copy that the draft's last save created, and only if it still holds that text (`INV-12`).
     *
     * @return false if the copy stays, because somebody has changed it, or has deleted the original
     */
    suspend fun deleteCopy(draftId: String): Boolean = inTurn(draftId) {
        val draft = drafts.find(draftId) ?: return@inTurn true
        val save = draft.renamedSave
        val copy = save?.copy ?: return@inTurn true
        val page = files.listFolder(draft.serverId, folderOf(copy))
        // Then the copy is the only complete file, and the next save asks what to do with it.
        if (page.entryOf(save.target)?.isFolder != false) return@inTurn false
        val entry = page.entryOf(copy)
        val lookedAt = clock()
        val found = when {
            entry == null -> RemoteVersion.MISSING
            // miniserve would delete the file behind the link (B-16).
            entry.isFolder || entry.isSymlink -> null
            else -> files.versionOf(draft.serverId, copy, Limits.VIEW_TEXT)
        }
        val isUnchanged = found == RemoteVersion(save.sha256)
        if (isUnchanged) files.deleteEntry(draft.serverId, copy, lookedAt)
        drafts.update(draftId) { it.without(copy) }
        isUnchanged || found == RemoteVersion.MISSING
    }

    /** Call this once the user has seen [shown], which were in [SaveResult.Saved.leftovers]. */
    suspend fun forgetLeftovers(draftId: String, shown: List<RemotePath>) {
        drafts.update(draftId) { it.copy(leftovers = it.leftovers - shown.toSet()) }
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
        private val folder = folderOf(target)
        private val isOwnFile = target == draft.path
        private val bytes = document.encode()
        private val new = RemoteVersion(sha256Of(bytes))

        /** What the target holds if nobody else has touched it. */
        private val expected = if (isOwnFile) RemoteVersion(draft.baselineSha256) else RemoteVersion.MISSING

        suspend fun run(): SaveResult {
            // Step 2: what is there now?
            var lookedAt = clock()
            val before = files.listFolder(draft.serverId, folder)
            val entry = before.entryOf(target)
            if (entry?.isFolder == true) return SaveResult.SaveAsOnly(target, Reason.FOLDER)
            // The page does not list every file, so one that was opened before is read anyway.
            val isNew = entry == null && expected == RemoteVersion.MISSING
            if (!isNew) lookedAt = clock()
            val current = if (isNew) RemoteVersion.MISSING else targetVersion()
            if (current == null) return SaveResult.SaveAsOnly(target, Reason.TOO_LARGE)
            val isSymlink = entry?.isSymlink == true || (isOwnFile && draft.isSymlink)
            if (current == new) return saved(before, isSymlink)
            if (isSymlink) return SaveResult.SaveAsOnly(target, Reason.SYMLINK)

            // An earlier upload did succeed, although its answer was lost. That is not a change by somebody else.
            val isEarlierUpload = draft.activeSave?.let { it.target == target && it.sha256 == current.sha256 } == true
            if (current != expected && !isEarlierUpload && current != agreed) return conflictWith(current)

            // The user has not answered the question about this copy yet. Another upload would only add a second one.
            findEarlierCopy(before)?.let { copy ->
                if (current != RemoteVersion.MISSING) return storedAs(copy, original = current)
                // There is no original that would have to be deleted, so there is nothing to ask. But a draft can
                // remember only one replace, so with another one, this is an ordinary upload, and the copy is named.
                if (draft.unfinishedReplace == null) {
                    val replace = SaveResult.NeedsGuardedReplace(target, current, folder.child(copy.name))
                    return guardedReplace.start(draft, bytes, replace)
                }
            }

            // Step 3: upload under the real name.
            drafts.update(draft.id) {
                val known = if (isEarlierUpload) it.savedAs(target, current, isSymlink = false) else it
                known.withJournals(
                    save = progress(SaveStep.UPLOAD, current).copy(expectedCopy = before.renamedPathOf(target)),
                    // From here on, an earlier replace must not come back. But nobody may forget a missing file.
                    replace = it.unfinishedReplace?.takeIf { old -> old.canTargetBeMissing },
                )
            } ?: return SaveResult.DraftDeleted
            val failure = failureOf { files.uploadText(draft.serverId, target, bytes, lookedAt) }
            if (failure?.error is ServerError.NameTaken) {
                return refused(failure, current, canDelete = entry?.canDelete ?: before.canDelete)
            }

            // Step 4: neither an answer nor a lost connection tells what the server did, but the file does.
            val outcome = checkAfter(failure) { findOutcome(before, current, isConfirmed = failure == null) }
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
            if (found == new) return saved(before, isSymlink = false)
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
            return files.listFolder(draft.serverId, folder).entries
                // An upload never creates a folder or a symlink.
                .filter { !it.isFolder && !it.isSymlink && it.name !in namesBefore && isRenamedUploadName(it.name, name) }
                .filter { holdsNewText(it) }
                .singleOrNull()
        }

        /** The copy that an earlier save created from the same text, if it is still as it was. */
        private suspend fun findEarlierCopy(before: RemotePage.Folder): RemoteEntry? {
            val earlier = draft.renamedSave?.takeIf { it.target == target && it.sha256 == new.sha256 }
            return earlier?.copy?.let { before.entryOf(it) }?.takeIf { !it.isSymlink && holdsNewText(it) }
        }

        private suspend fun holdsNewText(file: RemoteEntry): Boolean =
            files.versionOf(draft.serverId, folder.child(file.name), bytes.size.toLong()) == new

        /** Asks the user what to do with [copy], and remembers it for the answer. */
        private suspend fun storedAs(copy: RemoteEntry, original: RemoteVersion): SaveResult {
            val copyPath = folder.child(copy.name)
            drafts.update(draft.id) { it.withJournals(save = progress(SaveStep.RENAMED, original, copyPath)) }
            return SaveResult.StoredAsRenamedCopy(target, original, copyPath, copy.canDelete)
        }

        /** Everything that can be opened can also be compared, and so can the new text. */
        private suspend fun targetVersion(): RemoteVersion? =
            files.versionOf(draft.serverId, target, maxOf(Limits.VIEW_TEXT, bytes.size.toLong()))

        private fun conflictWith(found: RemoteVersion): SaveResult.Conflict = when {
            found == RemoteVersion.MISSING -> SaveResult.MissingOnServer(target)
            expected == RemoteVersion.MISSING -> SaveResult.NameTaken(target, found)
            else -> SaveResult.RemoteChanged(target, found)
        }

        private fun progress(step: SaveStep, original: RemoteVersion, copy: RemotePath? = null) =
            ActiveSave(step, target, requireNotNull(new.sha256), original.sha256, copy)

        private suspend fun saved(before: RemotePage.Folder, isSymlink: Boolean): SaveResult =
            drafts.finishSave(draft.id, files, before) {
                it.savedAs(target, new, isSymlink).withJournals(save = null, replace = null)
            }

        /** Nothing is left to find out about the upload. */
        private suspend fun finished(result: SaveResult): SaveResult {
            drafts.update(draft.id) { it.withJournals(save = null) }
            return result
        }
    }
}

/** The draft after [target] was found to hold [version] of its text. */
internal fun Draft.savedAs(target: RemotePath, version: RemoteVersion, isSymlink: Boolean): Draft =
    copy(path = target, baselineSha256 = version.sha256, isSymlink = isSymlink)

/**
 * Stores with [change] that a save has succeeded, and names the copies that are still on the server.
 *
 * @param page a list of the folder that the save was about, or null
 */
internal suspend fun DraftStore.finishSave(
    draftId: String,
    files: RemoteFiles,
    page: RemotePage.Folder?,
    change: (Draft) -> Draft,
): SaveResult {
    val saved = update(draftId, change) ?: return SaveResult.DraftDeleted
    val gone = saved.leftovers.groupBy(::folderOf).flatMap { (folder, copies) ->
        var list = page?.takeIf { it.path == folder }
        if (list == null) failureOf { list = files.listFolder(saved.serverId, folder) }
        // Without a list, a copy can still be there.
        copies.filter { copy -> copy == saved.path || list?.let { it.entryOf(copy) == null } == true }
    }
    if (gone.isEmpty()) return SaveResult.Saved(saved, saved.leftovers)
    var draft: Draft? = saved
    // The save has succeeded, even if the phone cannot store this.
    failureOf { draft = update(draftId) { it.copy(leftovers = it.leftovers - gone.toSet()) } }
    return draft?.let { SaveResult.Saved(it, saved.leftovers - gone.toSet()) } ?: SaveResult.DraftDeleted
}

internal fun folderOf(file: RemotePath): RemotePath = requireNotNull(file.parent) { "The server's root is not a file" }

/** The entry of [file], which must belong to this folder, or null if the server does not show it. */
internal fun RemotePage.Folder.entryOf(file: RemotePath): RemoteEntry? = entries.find { it.name == file.name }

/** Where a server that renames duplicates stores an upload of [file] (`B-25`), as far as this list shows. */
internal fun RemotePage.Folder.renamedPathOf(file: RemotePath): RemotePath {
    val taken = entries.mapTo(mutableSetOf()) { it.name }
    val names = generateSequence(1) { it + 1 }.map { renamedUploadName(file.segments.last(), it) }
    return folderOf(file).child(names.first { it !in taken })
}

/**
 * @property bytes null if there is no file
 * @property tag see [TaggedBytes.tag]
 */
internal class RemoteContent(val bytes: ByteArray?, val tag: String? = null) {
    val version = RemoteVersion(bytes?.let(::sha256Of))
}

/**
 * Reads [file] to compare it. Returns null if it is larger than [limitBytes], and so is none of the versions that the
 * app knows.
 */
internal suspend fun RemoteFiles.contentOf(serverId: String, file: RemotePath, limitBytes: Long): RemoteContent? = try {
    readTagged(serverId, file, limitBytes).let { RemoteContent(it.bytes, it.tag) }
} catch (e: ServerException) {
    when (e.error) {
        ServerError.NotFound -> RemoteContent(bytes = null)
        is ServerError.TooLarge -> null
        else -> throw e
    }
}

/** Like [contentOf], if only the version matters. */
internal suspend fun RemoteFiles.versionOf(serverId: String, file: RemotePath, limitBytes: Long): RemoteVersion? =
    contentOf(serverId, file, limitBytes)?.version

/** Fails if the server shows no list, because then nobody can tell what a save would replace. */
internal suspend fun RemoteFiles.listFolder(serverId: String, folder: RemotePath): RemotePage.Folder =
    open(serverId, folder, Sorting()) as? RemotePage.Folder ?: throw ServerException(ServerError.NotMiniserve)

/** Whether the request can have failed only because of the connection, so that another one can succeed later. */
internal val ServerError.meansNoConnection: Boolean
    get() = this is ServerError.UnknownHost || this is ServerError.Unreachable || this == ServerError.ConnectionLost

/** Why [change] failed, or null. After a failure too, only the files on the server tell what has happened (`B-2`). */
internal suspend fun failureOf(change: suspend () -> Unit): ServerException? = try {
    change()
    null
} catch (e: ServerException) {
    e
}

/**
 * Looks with [check] what a request has done that may have failed with [failure]. If the check fails too, the first
 * failure says more, but "not confirmed" says less.
 */
internal suspend fun <T> checkAfter(failure: ServerException?, check: suspend () -> T): T = try {
    check()
} catch (e: ServerException) {
    throw if (failure == null || failure.error == ServerError.NotConfirmed) e else failure
}
