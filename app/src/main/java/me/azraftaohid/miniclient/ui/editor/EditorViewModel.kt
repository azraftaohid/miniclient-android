package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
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
import me.azraftaohid.miniclient.editing.DocumentSaver
import me.azraftaohid.miniclient.editing.Draft
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.editing.SaveResult
import me.azraftaohid.miniclient.editing.sha256Of
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.ui.common.isUsableName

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

/**
 * @property name of the file as the draft has it. Empty until the draft has been read.
 * @property canRename whether this is a new file that was never saved
 * @property hasChanges whether the draft has unsaved changes. This lags behind the typing for up to a second.
 * @property notice what the user has to know about the last save, or null
 * @property isClosed whether the screen has to close
 */
internal data class EditorState(
    val name: String = "",
    val content: EditorContent = EditorContent.Loading,
    val canRename: Boolean = false,
    val hasChanges: Boolean = false,
    val isSaving: Boolean = false,
    val leaving: LeaveQuestion? = null,
    val notice: String? = null,
    val lineNumbers: Boolean = true,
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
    private var loading: Job? = null
    private var copying: Job? = null

    init {
        load()
        viewModelScope.launch {
            settings.settings.collect { new -> current.update { it.copy(lineNumbers = new.lineNumbers) } }
        }
    }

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
            current.update { it.copy(content = content) }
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
        current.update {
            it.copy(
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
        val content = editable ?: return
        if (current.value.isSaving || !isUsableName(content.name.text.toString())) return
        current.update { it.copy(isSaving = true, notice = null, leaving = null) }
        viewModelScope.launch {
            val result = try {
                if (!copyToDraft()) return@launch
                val text = content.text.text.toString()
                // The saver stores it too, in case it is newer.
                sent = text to content.name.text.toString()
                saver.save(draftId, text)
            } catch (e: ServerException) {
                sent = null
                current.update { it.copy(isSaving = false, notice = failureNotice(e.error)) }
                return@launch
            }
            show(result)
            if (thenLeave && current.value.notice == null) leave()
        }
    }

    private suspend fun show(result: SaveResult) {
        when (result) {
            is SaveResult.Saved -> {
                accept(result.draft)
                shownLeftovers = result.leftovers
            }
            SaveResult.DraftDeleted -> return close()
            // Such a result can have changed what the draft remembers.
            else -> refreshDraft()
        }
        current.update { it.copy(isSaving = false, notice = noticeFor(result)) }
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
    }
}

private fun failureNotice(error: ServerError): String =
    if (error == ServerError.CannotStore) error.message else "${error.message} Your text is kept as a draft on this phone."

/** What the user has to know about a save, or null if everything went well. S-19 turns the questions into dialogs. */
private fun noticeFor(result: SaveResult): String? {
    val problem = when (result) {
        SaveResult.DraftDeleted -> return null
        is SaveResult.Saved -> {
            if (result.leftovers.isEmpty()) return null
            return "Saved. The server still has ${result.leftovers.joinToString { "\"${it.name}\"" }}, a copy that this " +
                "app has made."
        }
        is SaveResult.ReplaceInterrupted -> return "${result.error.message} ${result.message}"
        is SaveResult.RemoteChanged -> "\"${result.target.name}\" was changed on the server since you opened it."
        is SaveResult.MissingOnServer -> "\"${result.target.name}\" was deleted on the server."
        is SaveResult.NameTaken -> "\"${result.target.name}\" already exists."
        is SaveResult.NeedsGuardedReplace -> "The server does not overwrite files."
        is SaveResult.SaveAsOnly -> "\"${result.target.name}\" cannot be replaced safely."
        is SaveResult.StoredAsRenamedCopy ->
            "The server kept the original and stored your text as \"${result.copyPath.name}\"."
        is SaveResult.StoredUnderUnknownName -> "The server kept the original and stored your text under another name."
    }
    return "Not saved. $problem Your text is kept as a draft on this phone."
}
