package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.editing.Draft
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.TonalPillButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

internal sealed interface EditorLaunch {
    /**
     * There is an earlier draft, and the user decides about it.
     *
     * @property isInterrupted whether a save of it was interrupted. Then it cannot be discarded, because it knows
     *   where the server holds the only complete file.
     */
    data class AskAboutDraft(val draftId: String, val name: String, val isInterrupted: Boolean) : EditorLaunch

    /** The screen now shows the editor, and calls [EditorLauncher.dismiss]. */
    data class Open(val draftId: String) : EditorLaunch

    data class Failed(val message: String) : EditorLaunch
}

/**
 * Opens the editor from another screen. An editor always has a draft, so this finds or creates it first (Blueprint
 * section 3.6, "Opening the editor").
 *
 * @param scope of the screen's ViewModel
 */
internal class EditorLauncher(private val drafts: DraftStore, private val scope: CoroutineScope) {
    private val current = MutableStateFlow<EditorLaunch?>(null)
    val state: StateFlow<EditorLaunch?> = current.asStateFlow()

    private var work: Job? = null
    private var find: suspend () -> Draft? = { null }
    private var create: suspend () -> Draft? = { null }

    /** @param check throws if the file cannot be edited at all */
    fun edit(file: RemoteRef, isSymlink: Boolean = false, check: suspend () -> Unit = {}) = start(
        find = {
            check()
            drafts.findWork(file.serverId) { it.path == file.path }
        },
        create = { drafts.createUnloaded(file, isSymlink) },
    )

    /**
     * Starts a new file in [folder]. A draft whose file is not in the folder can be found only here, so it comes first.
     *
     * @param names of everything in the folder
     */
    fun createFile(folder: RemoteRef, names: Set<String>) = start(
        find = { drafts.findWork(folder.serverId) { it.path.parent == folder.path && it.path.name !in names } },
        create = { drafts.create(RemoteRef(folder.serverId, folder.path.child(freeName(names))), TextDocument("")) },
    )

    fun resume() {
        val question = current.value as? EditorLaunch.AskAboutDraft ?: return
        current.value = EditorLaunch.Open(question.draftId)
    }

    /** Deletes the draft in the question. If there is another one, asks about that. */
    fun discard() {
        val question = current.value as? EditorLaunch.AskAboutDraft ?: return
        if (question.isInterrupted) return
        run {
            drafts.delete(question.draftId)
            next()
        }
    }

    fun dismiss() {
        work?.cancel()
        current.value = null
    }

    private fun start(find: suspend () -> Draft?, create: suspend () -> Draft?) {
        // A second tap would otherwise create a second draft.
        if (work?.isActive == true || current.value != null) return
        this.find = find
        this.create = create
        run(::next)
    }

    private suspend fun next(): EditorLaunch? {
        val earlier = find()
        if (earlier != null) {
            return EditorLaunch.AskAboutDraft(
                earlier.id, earlier.path.name.orEmpty(), isInterrupted = earlier.unfinishedReplace != null,
            )
        }
        // No other editor is open now, so nothing can come back to these.
        drafts.deleteUnused()
        return create()?.let { EditorLaunch.Open(it.id) }
    }

    private fun run(block: suspend () -> EditorLaunch?) {
        work?.cancel()
        current.value = null
        work = scope.launch {
            val result = try {
                block()
            } catch (e: ServerException) {
                EditorLaunch.Failed(e.error.message)
            }
            ensureActive()
            current.value = result
        }
    }

    private fun freeName(names: Set<String>): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) "notes.md" else "notes-$it.md" }.first { it !in names }
}

/** Shows what [launcher] asks or says. @param onOpen shows the editor for a draft ID */
@Composable
internal fun EditorLaunchDialogs(launcher: EditorLauncher, onOpen: (draftId: String) -> Unit) {
    val launch by launcher.state.collectAsStateWithLifecycle()
    when (val shown = launch) {
        null -> Unit
        is EditorLaunch.Open -> LaunchedEffect(shown) {
            launcher.dismiss()
            onOpen(shown.draftId)
        }
        is EditorLaunch.AskAboutDraft -> {
            val colors = MaterialTheme.colorScheme
            val palette = MiniClientTheme.palette
            AlertDialog(
                onDismissRequest = launcher::dismiss,
                shape = MaterialTheme.shapes.extraLarge,
                containerColor = colors.surfaceContainer,
                title = { Text("Resume your draft?", style = MaterialTheme.typography.headlineSmall) },
                text = {
                    Text(
                        if (shown.isInterrupted) {
                            "The last save of \"${shown.name}\" was interrupted. Resume the draft to finish it."
                        } else {
                            "This phone has unsaved changes to \"${shown.name}\"."
                        },
                        Modifier.verticalScroll(rememberScrollState()),
                    )
                },
                confirmButton = {
                    PrimaryPillButton("Resume draft", launcher::resume, Modifier.testTag("draft_resume"))
                },
                dismissButton = {
                    if (shown.isInterrupted) {
                        TextButton(
                            onClick = launcher::dismiss,
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
                        ) { Text("Cancel") }
                    } else {
                        TonalPillButton(
                            text = "Discard draft",
                            onClick = launcher::discard,
                            containerColor = colors.errorContainer,
                            contentColor = colors.error,
                            borderColor = palette.errorBorder,
                            modifier = Modifier.testTag("draft_discard"),
                        )
                    }
                },
                modifier = Modifier
                    .border(1.dp, colors.outline, MaterialTheme.shapes.extraLarge)
                    .testTag("draft_question"),
            )
        }
        is EditorLaunch.Failed -> {
            val colors = MaterialTheme.colorScheme
            AlertDialog(
                onDismissRequest = launcher::dismiss,
                shape = MaterialTheme.shapes.extraLarge,
                containerColor = colors.surfaceContainer,
                text = { Text(shown.message) },
                confirmButton = { PrimaryPillButton("OK", launcher::dismiss) },
                modifier = Modifier
                    .border(1.dp, colors.outline, MaterialTheme.shapes.extraLarge)
                    .testTag("editor_launch_failed"),
            )
        }
    }
}
