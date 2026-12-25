package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.editing.SaveResult
import me.azraftaohid.miniclient.editing.SaveResult.SaveAsOnly.Reason
import me.azraftaohid.miniclient.ui.common.isUsableName
import me.azraftaohid.miniclient.ui.common.nameProblem

/** What a question offers. The labels are the only place that names the choices. */
internal enum class SaveChoice(val label: String, val isDestructive: Boolean = false) {
    OVERWRITE("Overwrite", isDestructive = true),
    CREATE_AGAIN("Create it again"),
    REPLACE("Replace", isDestructive = true),
    REPLACE_ORIGINAL("Replace the original", isDestructive = true),
    CONTINUE("Continue"),
    RETRY("Retry"),
    KEEP_BOTH("Keep both"),
    DELETE_COPY("Delete the copy", isDestructive = true),
    VIEW_SERVER_VERSION("View server version"),
    SAVE_AS("Save As"),
}

/** The dialog for a question, without a button to cancel it. */
internal class SaveDialogContent(val title: String, val text: String, val choices: List<SaveChoice>)

private const val DRAFT_IS_SAFE = "Your text is kept as a draft on this phone."

/** What the user hears about [result] and can do, or null if there is nothing to decide. */
internal fun dialogFor(result: SaveResult): SaveDialogContent? = when (result) {
    is SaveResult.Saved, SaveResult.DraftDeleted -> null
    is SaveResult.RemoteChanged -> SaveDialogContent(
        "Changed on the server",
        "Somebody has changed ${result.target.quoted} since you opened or saved it. Overwriting it deletes their " +
            "changes. $DRAFT_IS_SAFE",
        listOf(SaveChoice.OVERWRITE, SaveChoice.SAVE_AS, SaveChoice.VIEW_SERVER_VERSION),
    )
    is SaveResult.MissingOnServer -> SaveDialogContent(
        "Deleted on the server",
        "${result.target.quoted} is not on the server any more. $DRAFT_IS_SAFE",
        listOf(SaveChoice.CREATE_AGAIN, SaveChoice.SAVE_AS),
    )
    is SaveResult.NameTaken -> SaveDialogContent(
        "Name already exists",
        "This folder already has a file named ${result.target.quoted}. Replacing it deletes what is in it now.",
        listOf(SaveChoice.REPLACE, SaveChoice.SAVE_AS, SaveChoice.VIEW_SERVER_VERSION),
    )
    is SaveResult.NeedsGuardedReplace -> SaveDialogContent(
        "The server does not overwrite files",
        "The app can replace ${result.target.quoted} step by step: it uploads your text under a temporary name, deletes " +
            "the old file, uploads your text under the real name, and deletes the temporary file. For a moment, the " +
            "file is missing under its real name. You are asked only once while this editor is open.",
        listOf(SaveChoice.REPLACE, SaveChoice.SAVE_AS),
    )
    is SaveResult.SaveAsOnly -> SaveDialogContent(
        "This file cannot be replaced",
        when (result.reason) {
            Reason.SYMLINK -> "${result.target.quoted} is a symlink. Saving would replace the link and leave the file " +
                "that it points to as it is."
            Reason.CANNOT_DELETE -> "The server neither overwrites ${result.target.quoted} nor allows deleting it."
            Reason.FOLDER -> "${result.target.quoted} is a folder now."
            Reason.TOO_LARGE -> "${result.target.quoted} is too large to be compared, so nobody can tell what would be lost."
        } + " You can save your text under another name.",
        listOf(SaveChoice.SAVE_AS),
    )
    is SaveResult.StoredAsRenamedCopy -> SaveDialogContent(
        "Stored under another name",
        "The server kept the original ${result.target.quoted} and stored your text as ${result.copyPath.quoted}." +
            if (result.canDelete) "" else " It does not allow deleting either of them.",
        if (result.canDelete) {
            listOf(SaveChoice.REPLACE_ORIGINAL, SaveChoice.KEEP_BOTH, SaveChoice.DELETE_COPY)
        } else {
            listOf(SaveChoice.KEEP_BOTH)
        },
    )
    is SaveResult.StoredUnderUnknownName -> SaveDialogContent(
        "Stored under another name",
        "The server kept the original ${result.target.quoted} and stored your text under a name that the app cannot " +
            "find out. Look into the folder for it. $DRAFT_IS_SAFE",
        listOf(SaveChoice.SAVE_AS),
    )
    is SaveResult.ReplaceInterrupted -> SaveDialogContent(
        "${result.target.quoted} is not completely saved",
        "${result.error.message}\n\n${result.message}",
        listOf(SaveChoice.RETRY, SaveChoice.SAVE_AS),
    )
}

internal val RemotePath.quoted: String get() = "\"$name\""

/** Shows [question]. @param onView shows a file of the server in the viewer */
@Composable
internal fun SaveQuestionDialog(question: SaveQuestion, viewModel: EditorViewModel, onView: (RemotePath) -> Unit) {
    val choose = { choice: SaveChoice ->
        when (choice) {
            SaveChoice.OVERWRITE, SaveChoice.CREATE_AGAIN -> viewModel.overwrite()
            SaveChoice.REPLACE, SaveChoice.REPLACE_ORIGINAL -> viewModel.replace()
            SaveChoice.CONTINUE, SaveChoice.RETRY -> viewModel.continueReplace()
            SaveChoice.KEEP_BOTH -> viewModel.keepCopy()
            SaveChoice.DELETE_COPY -> viewModel.deleteCopy()
            SaveChoice.SAVE_AS -> viewModel.askForName()
            SaveChoice.VIEW_SERVER_VERSION -> viewModel.questionTarget()?.let {
                viewModel.dismissQuestion()
                onView(it)
            }
        }
        Unit
    }
    when (question) {
        is SaveQuestion.About -> dialogFor(question.result)?.let { SaveDialog(it, choose, viewModel::dismissQuestion) }
        is SaveQuestion.Interrupted -> SaveDialog(interruptedDialog(question.name), choose, viewModel::dismissQuestion)
        is SaveQuestion.Name -> SaveAsDialog(question.suggestion, viewModel::saveAs, viewModel::dismissQuestion)
    }
}

private fun interruptedDialog(name: String) = SaveDialogContent(
    "Finish saving \"$name\"?",
    "The last save was interrupted. Until it is finished, the file can be missing on the server or have a temporary " +
        "copy there. $DRAFT_IS_SAFE",
    listOf(SaveChoice.CONTINUE),
)

@Composable
private fun SaveDialog(content: SaveDialogContent, onChoose: (SaveChoice) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(content.title) },
        text = { Text(content.text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            // Up to four, which do not fit next to each other.
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                for (choice in content.choices) {
                    TextButton({ onChoose(choice) }, Modifier.testTag("save_${choice.name.lowercase()}")) {
                        val colors = MaterialTheme.colorScheme
                        Text(choice.label, color = if (choice.isDestructive) colors.error else colors.primary)
                    }
                }
                TextButton(onDismiss, Modifier.testTag("save_cancel")) { Text("Cancel") }
            }
        },
        modifier = Modifier.testTag("save_question"),
    )
}

@Composable
private fun SaveAsDialog(suggestion: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(suggestion) }
    val problem = nameProblem(name)
    val save = { if (isUsableName(name)) onSave(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save As") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("File name in the same folder") },
                singleLine = true,
                isError = problem != null,
                supportingText = problem?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().testTag("save_as_name"),
            )
        },
        confirmButton = {
            TextButton(save, Modifier.testTag("save_as_ok"), enabled = isUsableName(name)) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        modifier = Modifier.testTag("save_as_dialog"),
    )
}

/** Shows that a save was interrupted, wherever the user is in the app. @param onOpen shows the editor for a draft ID */
@Composable
internal fun InterruptedSaveDialog(state: RecoveryState, viewModel: RecoveryViewModel, onOpen: (String) -> Unit) {
    val message = state.message
    AlertDialog(
        onDismissRequest = viewModel::close,
        title = { Text(if (message == null) "Finish saving \"${state.name}\"?" else state.name) },
        text = {
            Text(
                message ?: ("The app was closed while it replaced this file on \"${state.serverName}\". Until the save is " +
                    "finished, the file can be missing there. Your text is safe on this phone."),
                Modifier.verticalScroll(rememberScrollState()).testTag("recovery_message"),
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (state.canContinue) {
                    TextButton(viewModel::finishSave, Modifier.testTag("recovery_continue"), enabled = !state.isRunning) {
                        Text(if (state.isRunning) "Saving…" else "Continue")
                    }
                }
                if (state.needsEditor) {
                    TextButton(
                        onClick = {
                            viewModel.close()
                            onOpen(state.draftId)
                        },
                        modifier = Modifier.testTag("recovery_open"),
                    ) { Text("Open the editor") }
                }
                TextButton(viewModel::close, Modifier.testTag("recovery_close")) {
                    Text(if (state.canContinue) "Later" else "OK")
                }
            }
        },
        modifier = Modifier.testTag("recovery_dialog"),
    )
}
