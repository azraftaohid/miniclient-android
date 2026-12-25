package me.azraftaohid.miniclient.editing

import java.util.UUID
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.extensionOf
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage

/**
 * Replaces a file on a server that does not overwrite (Blueprint section 3.6, `EDIT-01`): stores the new text as a
 * copy under another name, checks the original, deletes it, stores the text under the real name, and deletes the copy.
 *
 * The server always holds a complete file, the original or the new text (`INV-13`). Each step is written to the draft
 * before its request is sent, so that [recover] can go on after the app was killed. A lost answer or a kill says
 * nothing about the last request, so what the server holds decides, and not only the recorded step.
 *
 * @param clock in milliseconds since 1970
 * @param newCopyName gives the name of a copy, without an extension: a random UUID (version 4)
 */
internal class GuardedReplace(
    private val drafts: DraftStore,
    private val files: RemoteFiles,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newCopyName: () -> String = { UUID.randomUUID().toString() },
) {
    /** Carries out the replace that the user confirmed with [question]. [bytes] is the new text. */
    suspend fun start(draft: Draft, bytes: ByteArray, question: SaveResult.NeedsGuardedReplace): SaveResult {
        val sha256 = sha256Of(bytes)
        // If the user has typed on since the normal save, its copy holds an older text and is of no use here.
        val earlier = draft.activeSave?.takeIf { it.copy == question.copy }
        val copy = question.copy.takeIf { earlier == null || earlier.sha256 == sha256 }
        val progress = ActiveSave(
            // A renamed copy was complete when the normal save found it.
            step = if (copy == null) SaveStep.UPLOAD_COPY else SaveStep.CHECK_ORIGINAL,
            target = question.target,
            sha256 = sha256,
            originalSha256 = question.original.sha256,
            copy = copy ?: newCopyOf(question.target),
        )
        // Before the first request, so that a kill at any time leaves something to recover.
        drafts.update(draft.id) { it.withJournals(save = null, replace = progress) } ?: return SaveResult.DraftDeleted
        return Attempt(draft, progress, bytes, isSettling = false).start()
    }

    /** Finishes the unfinished replace of [draft]. */
    suspend fun recover(draft: Draft): SaveResult = attemptFor(draft, isSettling = false).recover()

    /**
     * Makes way for another save of [draft]. Finishes its unfinished replace only if the target can be missing because
     * of it, and gives it up otherwise.
     *
     * @return null, unless the target can still be missing. Then it is the problem or the question about that.
     */
    suspend fun settle(draft: Draft): SaveResult? = attemptFor(draft, isSettling = true).settle()

    private fun attemptFor(draft: Draft, isSettling: Boolean): Attempt {
        val progress = requireNotNull(draft.unfinishedReplace) { "The draft has no unfinished replace" }
        return Attempt(draft, progress, draft.document.encode(), isSettling)
    }

    /**
     * The result never starts with a dot, and keeps the extension, because servers can filter names by both. Without
     * the rest of the original name, it fits for every file, unless the extension alone is too long. Then it has none.
     */
    private fun newCopyOf(target: RemotePath): RemotePath {
        val name = newCopyName()
        val withExtension = name + extensionOf(target.segments.last())
        val fits = withExtension.encodeToByteArray().size <= LONGEST_NAME
        return folderOf(target).child(if (fits) withExtension else name)
    }

    /** What became of the copy when the app wanted to remove it. */
    private enum class CopyState {
        /** Its name is free. */
        GONE,

        /**
         * Its name stands for something else now: for what somebody has written there, or for the target itself,
         * because a tool has linked equal files. If the app called this a copy, the user could delete it.
         */
        TAKEN,

        /** The app cannot delete it, but nobody needs it either. */
        STAYS,

        /** Nothing else on the server holds the text, or nothing else is complete. */
        NEEDED,
    }

    /**
     * One run through the steps, from wherever the server's files show that they stand.
     *
     * @param progress as it is in the draft on the disk
     * @param text of the draft, which can be newer than the text that is being saved
     * @param isSettling whether this only makes way for another save
     */
    private inner class Attempt(
        private val draft: Draft,
        private var progress: ActiveSave,
        text: ByteArray,
        private val isSettling: Boolean,
    ) {
        private val target = progress.target
        private val new = RemoteVersion(progress.sha256)
        private val original = RemoteVersion(progress.originalSha256)
        private val limitBytes = maxOf(Limits.VIEW_TEXT, text.size.toLong())
        private val copy: RemotePath get() = requireNotNull(progress.copy)

        /** The text that is being saved, or null as long as only the copy on the server has it. */
        private var bytes: ByteArray? = text.takeIf { sha256Of(it) == progress.sha256 }

        /** If true, the target can be missing because of this replace, or hold a part of its own upload. */
        private var mayHaveTouchedTarget = progress.step >= SaveStep.DELETE_ORIGINAL

        /** If false, the copy can be an upload of this replace that was cut off. */
        private var wasCopyComplete = progress.step > SaveStep.UPLOAD_COPY

        // What the two files held when this run last read them. Null means unknown, for example after a request that
        // can have changed them, or for a file that is too large. Nothing is deleted without looking here.
        private var seenTarget: RemoteVersion? = null
        private var seenCopy: RemoteVersion? = null
        private var targetTag: String? = null

        /** When this run last asked for the target. The answer can be much older than its arrival. */
        private var targetLookedAt = 0L

        /** Whether a folder has the target's name. Then [seenTarget] is null. */
        private var isFolder = false
        private var lastPage: RemotePage.Folder? = null

        suspend fun start(): SaveResult = try {
            if (wasCopyComplete) readCopy()
            replace()
        } catch (e: ServerException) {
            interruptedBy(e)
        }

        suspend fun recover(): SaveResult = try {
            look()
            when {
                seenTarget == new -> finish()
                isCopyLost() -> askWithoutCopy()
                // The text was in its place already, so somebody has changed or deleted the file after this replace.
                progress.step == SaveStep.DELETE_COPY -> stop()
                seenTarget == RemoteVersion.MISSING && mayHaveTouchedTarget ->
                    if (bytes == null) SaveResult.MissingOnServer(target) else uploadReplacement()
                seenTarget == original -> replace()
                else -> stop()
            }
        } catch (e: ServerException) {
            interruptedBy(e)
        }

        suspend fun settle(): SaveResult? {
            try {
                look()
                when {
                    seenTarget == new -> finish()
                    isCopyLost() -> return askWithoutCopy().takeIf { progress.canTargetBeMissing }
                    seenTarget == RemoteVersion.MISSING && progress.canTargetBeMissing ->
                        if (bytes == null) return SaveResult.MissingOnServer(target) else uploadReplacement()
                    else -> letGoOfCopy()
                }
            } catch (e: ServerException) {
                // As long as the original is safe, nothing may keep the user from saving. The journal stays as it is.
                if (progress.canTargetBeMissing) return interruption(e)
            }
            return null
        }

        /**
         * Somebody has deleted the copy, or this is not even the same folder, because the server shows another one at
         * the same address today.
         */
        private fun isCopyLost(): Boolean = seenCopy == RemoteVersion.MISSING && when (progress.step) {
            // It may never have been there.
            SaveStep.UPLOAD_COPY -> seenTarget != original
            // It can be this replace that has deleted it.
            SaveStep.DELETE_COPY -> seenTarget == RemoteVersion.MISSING
            else -> true
        }

        /** The user decides how to go on, and the journal stays, in case this is the wrong folder. */
        private fun askWithoutCopy(): SaveResult = if (seenTarget == original && original != RemoteVersion.MISSING) {
            SaveResult.NeedsGuardedReplace(target, original)
        } else {
            conflict()
        }

        /** The journal stays as it is. Before step 2, nothing has changed, and in step 5, the text is in its place. */
        private fun interruptedBy(e: ServerException): SaveResult {
            if (progress.step == SaveStep.UPLOAD_COPY || progress.step == SaveStep.DELETE_COPY) throw e
            return interruption(e)
        }

        private fun interruption(e: ServerException): SaveResult.ReplaceInterrupted {
            // Until this run has looked, the journal tells that the copy was complete.
            val isListed = lastPage?.let { it.entryOf(copy)?.isFolder == false } ?: true
            val isComplete = if (seenCopy != null) seenCopy == new else isListed
            return SaveResult.ReplaceInterrupted(target, copy.takeIf { isComplete }, e.error)
        }

        /** All five steps. The target held the original or was not read yet. */
        private suspend fun replace(): SaveResult {
            if (seenCopy != new) completeCopy()?.let { return it }

            // Step 2. The upload of the copy can have taken long, and only a new list shows whether the file has been
            // moved away since then and has left a link.
            if (!record(SaveStep.CHECK_ORIGINAL)) return giveUp(SaveResult.DraftDeleted)
            val page = list()
            refusalFor(page)?.let { return it }
            // Somebody has deleted the copy since then. Without it, the original must stay.
            if (page.entryOf(copy) == null && readCopy() != new) throw ServerException(ServerError.NotConfirmed)
            // This is the last request before the original is deleted, so nobody has much time to change it.
            readTarget()
            return when {
                seenTarget == new -> finish()
                seenTarget == RemoteVersion.MISSING && (mayHaveTouchedTarget || original == seenTarget) ->
                    uploadReplacement()
                seenTarget == original -> deleteOriginal() ?: uploadReplacement()
                else -> stop()
            }
        }

        /**
         * Why the original must not be replaced (`B-16`, `B-17`), or null. The normal save has checked this too, but it
         * can have changed since then.
         */
        private suspend fun refusalFor(page: RemotePage.Folder): SaveResult? {
            val entry = page.entryOf(target)
            val canDelete = original == RemoteVersion.MISSING || (entry?.canDelete ?: page.canDelete)
            val reason = when {
                entry?.isFolder == true -> Reason.FOLDER
                entry?.isSymlink == true || (draft.isSymlink && target == draft.path) -> Reason.SYMLINK
                (!canDelete || !page.canUpload) && seenCopy == new -> {
                    // The original cannot be deleted, or nobody could bring the file back after that.
                    store { it.rememberingCopy() }
                    return SaveResult.StoredAsRenamedCopy(target, original, copy, canDelete = false)
                }
                !canDelete -> Reason.CANNOT_DELETE
                else -> return null
            }
            isFolder = reason == Reason.FOLDER
            return giveUp(SaveResult.SaveAsOnly(target, reason))
        }

        /** Step 1. Returns null once the copy was read and is complete, or else the result that ends the replace. */
        private suspend fun completeCopy(): SaveResult? {
            val page = list()
            refusalFor(page)?.let { return it }
            // Without the text, the user has to confirm the replace again, with the draft's newer text.
            val text = bytes ?: return giveUp(SaveResult.NeedsGuardedReplace(target, original))
            val state = when {
                // Somebody has changed or deleted it since.
                wasCopyComplete -> CopyState.TAKEN
                page.entryOf(copy) == null -> CopyState.GONE
                else -> removeCopy()
            }
            if (state != CopyState.GONE && !useNewCopy(page, state)) return giveUp(SaveResult.DraftDeleted)

            val failure = failureOf { files.uploadText(draft.serverId, copy, text) }
            checkAfter(failure) { readCopy() }
            if (seenCopy == new) return null
            // Then nothing is left to clean up later.
            if (seenCopy == RemoteVersion.MISSING) store { it.without(copy) }
            throw failure ?: ServerException(ServerError.NotConfirmed)
        }

        /** Step 3, and the only place that deletes the original (`INV-12`). Returns null once it is gone. */
        private suspend fun deleteOriginal(): SaveResult? {
            check(seenCopy == new && seenTarget == original) { "Deleting this file could lose data" }
            if (!record(SaveStep.DELETE_ORIGINAL)) return giveUp(SaveResult.DraftDeleted)
            mayHaveTouchedTarget = true
            seenTarget = null
            val failure = failureOf { files.deleteEntry(draft.serverId, target, targetLookedAt) } ?: return null
            checkAfter(failure) { readTarget() }
            return when (seenTarget) {
                RemoteVersion.MISSING -> null
                new -> finish()
                original -> throw failure
                else -> stop()
            }
        }

        /**
         * Step 4. The target is missing, so from here on, only the server can keep the text from being stored: neither
         * a full phone nor a deleted draft.
         */
        private suspend fun uploadReplacement(): SaveResult {
            val text = checkNotNull(bytes)
            progress = progress.copy(expectedCopy = lastPage?.renamedPathOf(target))
            recordIfPossible(SaveStep.UPLOAD_REPLACEMENT)
            mayHaveTouchedTarget = true
            seenTarget = null
            val failure = failureOf { files.uploadText(draft.serverId, target, text) }
            checkAfter(failure) { readTarget() }
            if (seenTarget == new) return finish()
            if (seenTarget == RemoteVersion.MISSING) throw failure ?: ServerException(ServerError.NotConfirmed)

            // Somebody has created the file again, or this is the upload itself, cut off by a full disk.
            rememberRenamedUpload()
            return when {
                seenTarget == original -> throw failure ?: ServerException(ServerError.NotConfirmed)
                failure == null || failure.error is ServerError.NameTaken || isFolder -> stop()
                // The user first hears what went wrong.
                else -> throw failure
            }
        }

        /** Step 5. The target holds the text, so the save has succeeded, whatever becomes of the copy. */
        private suspend fun finish(): SaveResult {
            recordIfPossible(SaveStep.DELETE_COPY)
            val page = lastPage
            val tag = targetTag
            val state = try {
                removeCopy()
            } catch (e: ServerException) {
                // The save counts anyway, unless the app has seen since then that somebody has changed the file.
                val isListed = lastPage === page || lastPage?.entryOf(target)?.isFolder == false
                val isUnchanged = seenTarget == new || (seenTarget == null && !isFolder && tag == null)
                if (!isListed || !isUnchanged) throw e
                seenTarget = new
                CopyState.STAYS
            }
            if (seenTarget != new) {
                // Somebody has changed or deleted the file in the meantime.
                store { it.afterReplace(state) }
                return conflict()
            }
            return drafts.finishSave(draft.id, files, lastPage) {
                // If this only makes way for another save, that one decides to which file the draft belongs, and still
                // needs to know about the last upload.
                val isOther = isSettling && it.path != target
                val saved = if (isOther) it else it.savedAs(target, new, isSymlink = false)
                val lastSave = it.activeSave?.takeIf { save -> isSettling || save.step != SaveStep.UPLOAD }
                saved.withJournals(save = lastSave).afterReplace(state)
            }
        }

        /** The draft at the end of the replace. */
        private fun Draft.afterReplace(state: CopyState): Draft = when (state) {
            CopyState.GONE, CopyState.TAKEN -> without(copy)
            CopyState.STAYS -> withJournals(replace = null)
            CopyState.NEEDED -> rememberingCopy()
        }

        /** Like after a normal save that the server stored under another name, the user or the next save decides. */
        private fun Draft.rememberingCopy(): Draft =
            withJournals(save = progress.copy(step = SaveStep.RENAMED, expectedCopy = null), replace = null)

        /** The target is not the version that the user agreed to replace, so it stays as it is. */
        private suspend fun stop(): SaveResult = giveUp(conflict())

        private fun conflict(): SaveResult {
            val found = seenTarget
            return when {
                isFolder -> SaveResult.SaveAsOnly(target, Reason.FOLDER)
                found == null -> SaveResult.SaveAsOnly(target, Reason.TOO_LARGE)
                found == RemoteVersion.MISSING -> SaveResult.MissingOnServer(target)
                else -> SaveResult.RemoteChanged(target, found)
            }
        }

        private suspend fun giveUp(result: SaveResult): SaveResult {
            letGoOfCopy()
            return result
        }

        /** Ends the replace. */
        private suspend fun letGoOfCopy() {
            // If this fails, the journal stays, so that a later save tries again.
            failureOf {
                val state = removeCopy()
                store { it.afterReplace(state) }
            }
        }

        /** The only place that deletes the copy (`INV-12`), and only if the server has a complete file without it. */
        private suspend fun removeCopy(): CopyState {
            val page = list()
            val entry = page.entryOf(copy) ?: return CopyState.GONE
            // miniserve would delete a folder with everything in it, and the file behind a link (B-16).
            if (entry.isFolder || entry.isSymlink) return CopyState.TAKEN
            lookAgain()
            // The last request before the delete, so nobody has much time to write something else into the copy.
            val lookedAt = clock()
            val content = files.contentOf(draft.serverId, copy, limitBytes) ?: return CopyState.TAKEN
            if (content.version == RemoteVersion.MISSING) return CopyState.GONE
            if (content.version == new) {
                if (!isTargetComplete()) return CopyState.NEEDED
                // A tool that saves space can have replaced one of two equal files by a link to the other. Most servers
                // do not mark links, but both names have the same tag then.
                val isLink = page.entryOf(target)?.isSymlink == true
                val isSameFile = if (content.tag == null) isLink else content.tag == targetTag
                if (isSameFile) return CopyState.TAKEN
            } else {
                val text = bytes
                if (wasCopyComplete || (text != null && !content.isStartOf(text))) return CopyState.TAKEN
                // Nobody can tell any more whether this is an older text that was cut off.
                if (text == null) return CopyState.STAYS
            }
            if (!entry.canDelete) return CopyState.STAYS
            seenCopy = null
            files.deleteEntry(draft.serverId, copy, lookedAt)
            return CopyState.GONE
        }

        /**
         * Whether a complete file has the real name, as far as this run knows. Once this replace has touched the
         * target, anything but the two known versions can be its own upload, cut off by a full disk.
         */
        private fun isTargetComplete(): Boolean = when {
            isFolder || seenTarget == RemoteVersion.MISSING -> false
            seenTarget == new || seenTarget == original -> true
            else -> !mayHaveTouchedTarget
        }

        /** Whether this is an upload of [text] that has lost its end. Then nobody else has written into it. */
        private fun RemoteContent.isStartOf(text: ByteArray): Boolean =
            bytes != null && bytes.size < text.size && text.copyOf(bytes.size).contentEquals(bytes)

        /** Changes the draft if possible. If the phone cannot store it, a recovery finds the same out again. */
        private suspend fun store(change: (Draft) -> Draft) {
            failureOf { drafts.update(draft.id, change) }
        }

        /**
         * A server that renames has stored step 4 under a third name if the target was there again (`B-6`). Nobody can
         * be sure enough of that to delete a file, but the user has to hear of it.
         */
        private suspend fun rememberRenamedUpload() {
            val path = progress.expectedCopy ?: return
            failureOf {
                if (files.versionOf(draft.serverId, path, limitBytes) != new) return@failureOf
                drafts.update(draft.id) { it.copy(leftovers = (it.leftovers + path).distinct()) }
            }
        }

        /**
         * Writes [step] to the disk, before its request is sent. The step never goes back, because the draft must not
         * forget that the original can be missing.
         *
         * @return false if the draft was deleted
         */
        private suspend fun record(step: SaveStep): Boolean {
            val next = progress.copy(step = maxOf(progress.step, step))
            drafts.update(draft.id) { it.withJournals(replace = next) } ?: return false
            progress = next
            return true
        }

        /** Like [record], for the steps that must go on without the draft. */
        private suspend fun recordIfPossible(step: SaveStep) {
            val next = progress.copy(step = maxOf(progress.step, step))
            progress = next
            store { it.withJournals(replace = next) }
        }

        /**
         * Starts step 1 again with another name, about which nothing is known yet.
         *
         * @param state of the copy so far
         * @return false if the draft was deleted
         */
        private suspend fun useNewCopy(page: RemotePage.Folder, state: CopyState): Boolean {
            val old = copy
            val name = generateSequence { newCopyOf(target) }.first { page.entryOf(it) == null }
            // First here. If the phone cannot store it, the text is not known to be safe under any name.
            val next = progress.copy(step = SaveStep.UPLOAD_COPY, copy = name)
            progress = next
            wasCopyComplete = false
            seenCopy = null
            val stored = drafts.update(draft.id) {
                (if (state == CopyState.TAKEN) it.without(old) else it).withJournals(replace = next)
            }
            return stored != null
        }

        /**
         * Reads what the server holds. The target comes last, so that nothing lies between this look and what follows.
         * To bring the target back, nobody needs the list, so it does not matter if the server shows none.
         */
        private suspend fun look() {
            failureOf { list() }
            readCopy()
            readTarget()
            // Somebody has created the file again, so the last upload can have got another name.
            val isUnexpected = seenTarget != new && seenTarget != RemoteVersion.MISSING
            if (progress.step == SaveStep.UPLOAD_REPLACEMENT && isUnexpected) rememberRenamedUpload()
        }

        /** Looks at the target once more, but reads it only if its tag does not tell that it is still as it was. */
        private suspend fun lookAgain() {
            val known = targetTag
            if (known != null) {
                var tag: String? = null
                val failure = failureOf { tag = files.tagOf(draft.serverId, target) }
                if (failure?.error?.meansNoConnection == true) throw failure
                if (tag == known) return
            }
            readTarget()
        }

        private suspend fun readTarget() {
            seenTarget = null
            targetTag = null
            isFolder = false
            targetLookedAt = clock()
            try {
                val content = files.contentOf(draft.serverId, target, limitBytes)
                seenTarget = content?.version
                targetTag = content?.tag
            } catch (e: ServerException) {
                // miniserve leads from the name of a folder to its page (B-22).
                if (e.error != ServerError.NotAFile || list().entryOf(target)?.isFolder != true) throw e
                isFolder = true
            }
        }

        private suspend fun readCopy(): RemoteVersion? {
            seenCopy = null
            val content = try {
                files.contentOf(draft.serverId, copy, limitBytes)
            } catch (e: ServerException) {
                // Perhaps a folder. In any case, it is not the text.
                if (e.error != ServerError.NotAFile) throw e
                null
            }
            if (content?.version == new) {
                bytes = content.bytes
                wasCopyComplete = true
            }
            return content?.version.also { seenCopy = it }
        }

        private suspend fun list(): RemotePage.Folder =
            files.listFolder(draft.serverId, folderOf(target)).also { lastPage = it }
    }

    private companion object {
        /** What common file systems allow, in bytes. */
        const val LONGEST_NAME = 255
    }
}
