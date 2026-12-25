package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.core.ViewerKind
import me.azraftaohid.miniclient.core.renamedUploadName
import me.azraftaohid.miniclient.editing.DocumentSaver
import me.azraftaohid.miniclient.editing.Draft
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.editing.RemoteVersion
import me.azraftaohid.miniclient.editing.SaveResult
import me.azraftaohid.miniclient.editing.sha256Of
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.ui.common.isUsableName
import me.azraftaohid.miniclient.ui.markdown.MarkdownSource

internal sealed interface EditorContent {
    data object Loading : EditorContent

    /** @property address null if not even the draft could be read */
    data class Failed(val error: ServerError, val address: ServerAddress?) : EditorContent

    /** The file cannot be edited without damaging it, or is too large (`A-5`, `A-6`). */
    data class ReadOnly(val file: RemoteRef, val reason: String) : EditorContent

    /**
     * The only state in which anything can be saved (`INV-11`).
     *
     * @property name of the file. The user can change it until a new file has been saved.
     */
    class Editable(val text: TextFieldState, val name: TextFieldState) : EditorContent
}

/**
 * The user wants to leave with unsaved changes.
 *
 * @property canKeep whether the phone holds the draft
 * @property canDiscard false during a save, and while the draft is needed to finish an interrupted one
 */
internal data class LeaveQuestion(val canKeep: Boolean, val canDiscard: Boolean)

/** What is shown of a Markdown file. On a wide screen, the preview is next to the text. */
internal enum class EditorTab { EDIT, PREVIEW }

/** What the user has to decide about a save. */
internal sealed interface SaveQuestion {
    /** The [result] of the last save. See [dialogFor]. */
    data class About(val result: SaveResult) : SaveQuestion

    /** The draft remembers that a replace of the file [name] was interrupted before the editor was opened. */
    data class Interrupted(val name: String) : SaveQuestion

    /** The name for a Save As. */
    data class Name(val suggestion: String) : SaveQuestion
}

/**
 * @property serverId empty until the draft has been read
 * @property name of the file as the draft has it. Empty until the draft has been read.
 * @property canRename whether this is a new file that was never saved
 * @property hasChanges whether the draft has unsaved changes. This lags behind the typing for up to a second.
 * @property question what the user has to decide about a save, or null
 * @property notice what the user has to know about the last save, or null
 * @property wordWrap null until the setting has been read. Changing it here does not change the setting.
 * @property find null while the find bar is closed
 * @property jumps changes whenever the text has to scroll to the selection
 * @property preview what links and images in a Markdown file refer to, or null for other files
 * @property tab matters only for Markdown
 * @property isClosed whether the screen has to close
 */
internal data class EditorState(
    val serverId: String = "",
    val name: String = "",
    val content: EditorContent = EditorContent.Loading,
    val canRename: Boolean = false,
    val hasChanges: Boolean = false,
    val isSaving: Boolean = false,
    val leaving: LeaveQuestion? = null,
    val question: SaveQuestion? = null,
    val notice: String? = null,
    val lineNumbers: Boolean = true,
    val wordWrap: Boolean? = null,
    val find: EditorFind? = null,
    val jumps: Int = 0,
    val preview: MarkdownSource? = null,
    val tab: EditorTab = EditorTab.EDIT,
    val isClosed: Boolean = false,
)

/**
 * One open editor. Its text is copied to the draft with [draftId] within a second (`INV-17`), so a rotation or a killed
 * app loses nothing. The file is read only if the draft does not have its content yet (`INV-23`).
 */
internal class EditorViewModel(
    private val draftId: String,
    private val drafts: DraftStore,
    private val files: RemoteFiles,
    private val saver: DocumentSaver,
    private val servers: ServerStore,
    private val settings: SettingsStore,
) : ViewModel() {
    private val current = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = current.asStateFlow()

    /** The newest version of the draft that this has seen. */
    private var draft: Draft? = null

    /** What was last given to the [drafts] to store, or null if that is unknown. */
    private var sent: Pair<String, String>? = null

    /** The copies that [EditorState.notice] names. */
    private var shownLeftovers = emptyList<RemotePath>()

    /** The user confirms the guarded replace once per open editor (`A-2`). */
    private var isReplaceConfirmed = false

    /** Whether the editor closes as soon as the text is saved, also if there are questions before that. */
    private var leavesWhenSaved = false
    private var loading: Job? = null
    private var copying: Job? = null
    private var searching: Job? = null

    init {
        drafts.setOpen(draftId, true)
        load()
        viewModelScope.launch {
            settings.settings.collect { new ->
                current.update { it.copy(lineNumbers = new.lineNumbers, wordWrap = it.wordWrap ?: new.wordWrap) }
            }
        }
    }

    override fun onCleared() = drafts.setOpen(draftId, false)

    private val editable: EditorContent.Editable? get() = current.value.content as? EditorContent.Editable

    // Loading

    /** Opens the draft. Call this again only after a failure. */
    fun load() {
        if (editable != null) return
        loading?.cancel()
        current.update { it.copy(content = EditorContent.Loading) }
        loading = viewModelScope.launch {
            val content = try {
                val found = drafts.find(draftId) ?: return@launch close()
                accept(found)
                if (found.isLoaded) edit(found) else read(found) ?: return@launch close()
            } catch (e: ServerException) {
                val address = draft?.let { servers.find(it.serverId)?.address ?: return@launch close() }
                EditorContent.Failed(e.error, address)
            }
            ensureActive()
            val interrupted = draft?.unfinishedReplace?.takeIf { !saver.isBusy(draftId) }
            current.update {
                it.copy(
                    content = content,
                    question = interrupted?.let { replace -> SaveQuestion.Interrupted(replace.target.name.orEmpty()) },
                )
            }
            if (content is EditorContent.Editable) startCopying(content)
        }
    }

    /** Returns null if the draft was deleted. */
    private suspend fun read(new: Draft): EditorContent? {
        val file = RemoteRef(new.serverId, new.path)
        val bytes = try {
            files.readBytes(new.serverId, new.path, Limits.EDIT_TEXT)
        } catch (e: ServerException) {
            if (e.error !is ServerError.TooLarge) throw e
            val limit = FileTypes.formatBytes(Limits.EDIT_TEXT)
            return EditorContent.ReadOnly(file, "This file is larger than $limit, which is the most that can be edited here.")
        }
        val (document, sha256) = withContext(Dispatchers.Default) { TextDocument.decodeOrNull(bytes) to sha256Of(bytes) }
        if (document == null) {
            return EditorContent.ReadOnly(
                file,
                "This file is not plain UTF-8 text. Saving it from here would damage the characters that this app " +
                    "cannot read.",
            )
        }
        return drafts.loaded(new.id, document, sha256)?.let {
            accept(it)
            edit(it)
        }
    }

    private fun edit(loaded: Draft): EditorContent.Editable {
        val name = loaded.path.name.orEmpty()
        sent = loaded.document.text to name
        return EditorContent.Editable(TextFieldState(loaded.document.text), TextFieldState(name))
    }

    private fun accept(new: Draft) {
        // Two answers can arrive in the wrong order.
        if (new.changedAt < (draft?.changedAt ?: 0)) return
        draft = new
        val isMarkdown = FileTypes.viewerKind(new.path.name.orEmpty()) == ViewerKind.MARKDOWN
        current.update {
            it.copy(
                preview = if (isMarkdown) MarkdownSource(files, new.serverId, new.path) else null,
                serverId = new.serverId,
                name = new.path.name.orEmpty(),
                canRename = new.isNewFile && new.unfinishedReplace == null,
                hasChanges = new.isDirty,
            )
        }
    }

    // The draft

    private fun startCopying(content: EditorContent.Editable) {
        copying = viewModelScope.launch {
            // While this waits or stores, changes add up to one. Constant typing does not put it off.
            snapshotFlow { content.text.text to content.name.text }.collect {
                delay(COPY_DELAY_MS)
                try {
                    copyToDraft()
                } catch (e: ServerException) {
                    current.update { it.copy(notice = e.error.message) }
                }
            }
        }
    }

    /**
     * Stores the text and the name of a new file. Finishes even if the screen is closed. Calls are carried out in their
     * order.
     *
     * @return false if the draft was deleted, for example together with its server. Then the editor closes.
     */
    private suspend fun copyToDraft(): Boolean {
        val content = editable ?: return true
        val now = content.text.text.toString() to content.name.text.toString()
        if (now == sent) return true
        sent = now
        val (text, name) = now
        val stored = try {
            withContext(NonCancellable) {
                drafts.update(draftId) {
                    val canRename = it.isNewFile && it.unfinishedReplace == null && isUsableName(name)
                    val path = if (canRename) requireNotNull(it.path.parent).child(name) else it.path
                    it.copy(document = it.document.copy(text = text), path = path)
                }
            }
        } catch (e: ServerException) {
            sent = null
            throw e
        }
        if (stored == null) close() else accept(stored)
        return stored != null
    }

    /** Call this when the screen is no longer visible, because Android can kill the app then. */
    fun onHidden() {
        viewModelScope.launch {
            try {
                copyToDraft()
            } catch (e: ServerException) {
                current.update { it.copy(notice = e.error.message) }
            }
        }
    }

    /** Closes the editor if its draft was deleted while another screen was open. */
    fun onShown() {
        if (editable == null) return
        viewModelScope.launch {
            try {
                if (drafts.find(draftId) == null) close()
            } catch (_: ServerException) {
                // Then the next copy fails too, and says so.
            }
        }
    }

    // Saving

    /** @param thenLeave closes the editor if the save succeeds */
    fun save(thenLeave: Boolean = false) {
        if (editable?.let { isUsableName(it.name.text.toString()) } != true || current.value.isSaving) return
        leavesWhenSaved = thenLeave
        perform { saver.save(draftId, it) }
    }

    /** Replaces the version that the user was asked about, whatever way the server needs for that. */
    fun overwrite() {
        val conflict = result() as? SaveResult.Conflict ?: return
        perform(agreed = conflict.found) { saver.overwrite(draftId, it, conflict) }
    }

    /** "Replace" is the answer to several questions. It always means the file in the question (`EDIT-09`). */
    fun replace() {
        val question = when (val result = result()) {
            is SaveResult.NameTaken -> return overwrite()
            is SaveResult.NeedsGuardedReplace -> result
            is SaveResult.StoredAsRenamedCopy -> result.takeIf { it.canDelete }?.replaceOriginal()
            else -> null
        } ?: return
        isReplaceConfirmed = true
        perform { saver.replace(draftId, it, question) }
    }

    /** Asks for the name of a Save As. */
    fun askForName() {
        val path = draft?.path ?: return
        current.update { it.copy(question = SaveQuestion.Name(renamedUploadName(path.segments.last(), 1))) }
    }

    /** Saves the text as [name] in the same folder. If that file exists, the next question is about it (`EDIT-09`). */
    fun saveAs(name: String) {
        val folder = draft?.path?.parent ?: return
        if (!isUsableName(name)) return
        perform { saver.saveAs(draftId, it, folder.child(name)) }
    }

    /** Finishes a replace that was interrupted. The text can be newer than the one that is being saved. */
    fun continueReplace() = perform { saver.recoverInterruptedReplace(draftId) }

    /** The editor goes on with the copy that the server has made. */
    fun keepCopy() = perform { _ ->
        saver.keepCopy(draftId)?.let(SaveResult::Saved) ?: SaveResult.DraftDeleted
    }

    /** Deletes the copy that the server has made. The text stays unsaved. */
    fun deleteCopy() {
        val copy = (result() as? SaveResult.StoredAsRenamedCopy)?.copyPath ?: return
        leavesWhenSaved = false
        perform { _ ->
            val notice = if (saver.deleteCopy(draftId)) {
                "${copy.quoted} was deleted. The original is unchanged, and your text is kept as a draft on this phone."
            } else {
                "${copy.quoted} was not deleted, because somebody has changed it or deleted the original."
            }
            current.update { it.copy(notice = notice) }
            null
        }
    }

    /** The file that the question is about. */
    fun questionTarget(): RemotePath? = (result() as? SaveResult.Conflict)?.target

    private fun result(): SaveResult? = (current.value.question as? SaveQuestion.About)?.result

    /** Leaves everything as it is. The next save asks again. */
    fun dismissQuestion() {
        leavesWhenSaved = false
        current.update { it.copy(question = null) }
    }

    /**
     * Stores the draft, does [action] with the text, and shows what came of it.
     *
     * @param agreed the version on the server that the user has just agreed to replace, or null
     * @param action returns null if there was nothing to do
     */
    private fun perform(agreed: RemoteVersion? = null, action: suspend (text: String) -> SaveResult?) {
        val content = editable ?: return
        if (current.value.isSaving) return
        current.update { it.copy(isSaving = true, notice = null, question = null, leaving = null) }
        viewModelScope.launch {
            try {
                if (!copyToDraft()) return@launch
                val text = content.text.text.toString()
                // The saver stores it too, in case it is newer.
                sent = text to content.name.text.toString()
                show(action(text)?.let { replaceIfConfirmed(text, it, agreed) })
            } catch (e: ServerException) {
                sent = null
                refreshDraft()
                leavesWhenSaved = false
                current.update { it.copy(isSaving = false, notice = failureNotice(e.error)) }
            }
        }
    }

    /** Does not ask for the guarded replace again, or if the user has just agreed to replace this very version. */
    private suspend fun replaceIfConfirmed(text: String, result: SaveResult, agreed: RemoteVersion?): SaveResult {
        val replace = when (result) {
            is SaveResult.NeedsGuardedReplace -> result
            is SaveResult.StoredAsRenamedCopy -> result.takeIf { it.canDelete }?.replaceOriginal()
            else -> null
        }
        if (replace == null || !(isReplaceConfirmed || replace.original == agreed)) return result
        isReplaceConfirmed = true
        return saver.replace(draftId, text, replace)
    }

    /** @param result null if there was nothing to do */
    private suspend fun show(result: SaveResult?) {
        when (result) {
            is SaveResult.Saved -> {
                accept(result.draft)
                shownLeftovers = result.leftovers
            }
            SaveResult.DraftDeleted -> return close()
            // Such a result can have changed what the draft remembers.
            else -> refreshDraft()
        }
        showName()
        val leftovers = (result as? SaveResult.Saved)?.leftovers.orEmpty()
        val notice = leftoversNotice(leftovers)?.let { "Saved. $it" } ?: current.value.notice
        val question = result?.takeIf { dialogFor(it) != null }?.let(SaveQuestion::About)
        current.update { it.copy(isSaving = false, notice = notice, question = question) }
        if (question == null && notice == null && leavesWhenSaved) leave()
    }

    /** After a Save As, the field for the name still has the old one. */
    private fun showName() {
        val name = draft?.takeIf { !it.isNewFile }?.path?.name ?: return
        val field = editable?.name?.takeIf { it.text.toString() != name } ?: return
        field.setTextAndPlaceCursorAtEnd(name)
        sent = sent?.copy(second = name)
    }

    private suspend fun refreshDraft() = try {
        drafts.find(draftId)?.let(::accept)
    } catch (_: ServerException) {
        // The result of the save matters more.
    }

    fun dismissNotice() {
        current.update { it.copy(notice = null) }
        viewModelScope.launch {
            try {
                forgetLeftovers()
            } catch (_: ServerException) {
                // The next save names them again.
            }
        }
    }

    /** The user has seen them, so the draft does not have to remember them any more. */
    private suspend fun forgetLeftovers() {
        if (shownLeftovers.isEmpty()) return
        saver.forgetLeftovers(draftId, shownLeftovers)
        shownLeftovers = emptyList()
        refreshDraft()
    }

    // Tools

    fun toggleWordWrap() = current.update { it.copy(wordWrap = it.wordWrap != true) }

    fun selectTab(tab: EditorTab) = current.update { it.copy(tab = tab) }

    fun openFind() {
        if (current.value.find == null) current.update { it.copy(find = EditorFind(), tab = EditorTab.EDIT) }
    }

    fun closeFind() {
        searching?.cancel()
        current.update { it.copy(find = null) }
    }

    /** Selects the first match from the cursor on, and counts all of them for as long as the bar is open. */
    fun find(text: String) = search { it.copy(text = text) }

    fun toggleMatchCase() = search { it.copy(matchCase = !it.matchCase) }

    private fun search(change: (FindQuery) -> FindQuery) {
        val field = editable?.text ?: return
        val query = change(current.value.find?.query ?: return)
        updateFind { it.copy(query = query, matches = null, current = -1, report = null) }
        if (field.selectNearest(query)) jump()
        searching?.cancel()
        searching = viewModelScope.launch {
            var counted: String? = null
            var matches = IntArray(0)
            snapshotFlow { field.text.toString() to field.selection }.collectLatest { (text, selection) ->
                if (text != counted) {
                    // A pause in typing saves most of the work.
                    if (counted != null) delay(COUNT_DELAY_MS)
                    matches = withContext(Dispatchers.Default) { query.matchesIn(text) { ensureActive() } }
                    counted = text
                }
                updateFind {
                    it.copy(matches = matches, current = selectedMatch(matches, query.text.length, selection))
                }
            }
        }
    }

    fun findNext() = withFind { if (selectNext(it.query)) jump() }

    fun findPrevious() = withFind { if (selectPrevious(it.query)) jump() }

    fun setReplacement(text: String) = updateFind { it.copy(replacement = text) }

    fun replaceMatch() = withFind { find ->
        val count = replaceCurrent(find.query, find.replacement)
        if (count > 0) jump()
        updateFind { it.copy(report = replacedReport(count)) }
    }

    fun replaceAllMatches() = withFind { find ->
        val count = replaceAll(find.query, find.replacement)
        updateFind { it.copy(report = replacedReport(count)) }
    }

    private fun withFind(action: TextFieldState.(EditorFind) -> Unit) {
        val find = current.value.find?.takeIf { it.query.text.isNotEmpty() } ?: return
        editable?.text?.action(find)
    }

    private fun updateFind(change: (EditorFind) -> EditorFind) =
        current.update { state -> state.copy(find = state.find?.let(change)) }

    private fun jump() = current.update { it.copy(jumps = it.jumps + 1) }

    // Leaving

    /** Closes the editor, or asks first if there are unsaved changes. */
    fun leave() {
        if (editable == null) return finish(deleteDraft = true)
        viewModelScope.launch {
            val isStored = try {
                if (!copyToDraft()) return@launch
                forgetLeftovers()
                true
            } catch (_: ServerException) {
                false
            }
            val state = current.value
            if (isStored && draft?.hasWork == false) return@launch finish(deleteDraft = true)
            val canDiscard = !state.isSaving && draft?.unfinishedReplace == null
            current.update { it.copy(leaving = LeaveQuestion(canKeep = isStored, canDiscard)) }
        }
    }

    fun stay() = current.update { it.copy(leaving = null) }

    fun keepDraft() {
        if (current.value.leaving?.canKeep == true) finish(deleteDraft = false)
    }

    fun discard() {
        if (current.value.leaving?.canDiscard == true) finish(deleteDraft = true)
    }

    private fun finish(deleteDraft: Boolean) {
        loading?.cancel()
        copying?.cancel()
        viewModelScope.launch {
            try {
                if (deleteDraft) withContext(NonCancellable) { drafts.delete(draftId) }
            } finally {
                close()
            }
        }
    }

    private fun close() {
        copying?.cancel()
        current.update { it.copy(isClosed = true, isSaving = false, leaving = null) }
    }

    private companion object {
        /** Leaves half a second for storing the draft (`INV-17`). */
        const val COPY_DELAY_MS = 500L
        const val COUNT_DELAY_MS = 150L
    }
}

private fun failureNotice(error: ServerError): String =
    if (error == ServerError.CannotStore) error.message else "${error.message} Your text is kept as a draft on this phone."

/** Names the files that a save has left on the server, or returns null if there are none. */
internal fun leftoversNotice(leftovers: List<RemotePath>): String? = when (leftovers.size) {
    0 -> null
    1 -> "The server still has the temporary file ${leftovers.single().quoted}. You can delete it in its folder."
    else -> "The server still has the temporary files ${leftovers.joinToString { it.quoted }}. You can delete them in " +
        "their folder."
}
