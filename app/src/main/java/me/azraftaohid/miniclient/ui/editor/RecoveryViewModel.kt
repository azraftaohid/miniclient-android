package me.azraftaohid.miniclient.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.editing.DocumentSaver
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.editing.SaveResult
import me.azraftaohid.miniclient.servers.ServerStore

/**
 * An interrupted save, and what has become of it.
 *
 * @property message the result of finishing it, or null before that
 * @property canContinue whether the save can still be finished from here
 * @property needsEditor whether the user has to decide something in the editor
 */
internal data class RecoveryState(
    val draftId: String,
    val name: String,
    val serverName: String,
    val isRunning: Boolean = false,
    val message: String? = null,
    val canContinue: Boolean = true,
    val needsEditor: Boolean = false,
)

/** Finds guarded replaces that were interrupted, for example because the app was killed, and finishes them. */
internal class RecoveryViewModel(
    private val drafts: DraftStore,
    private val saver: DocumentSaver,
    private val servers: ServerStore,
) : ViewModel() {
    private val current = MutableStateFlow<RecoveryState?>(null)

    /** Null if there is nothing to finish. */
    val state: StateFlow<RecoveryState?> = current.asStateFlow()

    /** The user has decided to finish these later. The app asks again when it starts. */
    private val postponed = mutableSetOf<String>()

    /** Looks for interrupted saves again. The editor finishes them too. */
    fun check() {
        viewModelScope.launch {
            val found = try {
                drafts.listUnfinishedReplaces().firstOrNull { it.id !in postponed && !saver.isBusy(it.id) }
            } catch (_: ServerException) {
                return@launch
            }
            val server = found?.let { servers.find(it.serverId) }
            // The user is still reading, or waiting.
            if (current.value?.run { isRunning || message != null } == true) return@launch
            current.value = found?.unfinishedReplace?.let {
                RecoveryState(found.id, it.target.name.orEmpty(), server?.name.orEmpty())
            }
        }
    }

    fun finishSave() {
        val save = current.value ?: return
        if (save.isRunning) return
        current.value = save.copy(isRunning = true)
        viewModelScope.launch {
            val done = save.copy(isRunning = false, canContinue = false)
            current.value = try {
                when (val result = saver.recoverInterruptedReplace(save.draftId)) {
                    // Something else has finished it in the meantime.
                    null -> done.copy(message = "The file is saved.")
                    SaveResult.DraftDeleted -> null
                    is SaveResult.Saved -> {
                        saver.forgetLeftovers(save.draftId, result.leftovers)
                        val newer = "This phone still has newer changes to it as a draft."
                        done.copy(
                            message = listOfNotNull(
                                "The file is saved.", leftoversNotice(result.leftovers), newer.takeIf { result.draft.isDirty },
                            ).joinToString(" "),
                        )
                    }
                    is SaveResult.ReplaceInterrupted -> save.copy(message = "${result.error.message} ${result.message}")
                    else -> done.copy(message = dialogFor(result)?.text.orEmpty(), needsEditor = true)
                }
            } catch (e: ServerException) {
                save.copy(message = "${e.error.message} Your text is safe on this phone.")
            }
        }
    }

    /** Closes the dialog, and goes on with the next interrupted save if there is one. */
    fun close() {
        val save = current.value ?: return
        if (save.isRunning) return
        postponed += save.draftId
        current.update { null }
        check()
    }
}
