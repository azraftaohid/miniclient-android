package me.azraftaohid.miniclient.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.isUsableName
import me.azraftaohid.miniclient.ui.common.nameProblem

/**
 * Edits one text file.
 *
 * @param onClose returns to the screen before
 * @param onView closes the editor and shows the file in the viewer
 * @param onViewAbove shows the file in the viewer, and leaves the editor open
 */
@Composable
internal fun EditorScreen(
    viewModel: EditorViewModel,
    onClose: () -> Unit,
    onView: (RemoteRef) -> Unit,
    onViewAbove: (RemoteRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(onBack = viewModel::leave)
    LaunchedEffect(state.isClosed) { if (state.isClosed) onClose() }
    LifecycleStartEffect(viewModel) {
        viewModel.onShown()
        onStopOrDispose { viewModel.onHidden() }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { EditorTopBar(state, viewModel) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (state.isSaving || state.content == EditorContent.Loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("editor_progress"))
            }
            state.notice?.let { Notice(it, viewModel::dismissNotice) }
            when (val content = state.content) {
                EditorContent.Loading -> Unit
                is EditorContent.Failed -> LoadFailure(content, viewModel::load)
                is EditorContent.ReadOnly -> ReadOnlyExplanation(content) { onView(content.file) }
                is EditorContent.Editable -> {
                    if (state.canRename) NameField(content, isEnabled = !state.isSaving)
                    EditorTextArea(content.text, state.lineNumbers, Modifier.weight(1f))
                }
            }
        }
    }
    state.question?.let { question ->
        SaveQuestionDialog(question, viewModel, onView = { onViewAbove(RemoteRef(state.serverId, it)) })
    }
    state.leaving?.let { LeaveDialog(state.name, it, viewModel) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorTopBar(state: EditorState, viewModel: EditorViewModel) {
    TopAppBar(
        windowInsets = WindowInsets(0, 0, 0, 0),
        title = {
            Column {
                Text(if (state.canRename) "New file" else state.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.isSaving || state.hasChanges) {
                    Text(
                        if (state.isSaving) "Saving…" else "Not saved yet",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("editor_status"),
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(viewModel::leave, Modifier.testTag("editor_back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close the editor")
            }
        },
        actions = {
            val content = state.content as? EditorContent.Editable
            if (content != null) {
                UndoButtons(content)
            }
            // It stays visible, but does nothing until the file has loaded (`INV-11`).
            if (state.content !is EditorContent.ReadOnly) {
                val hasName by remember(content) {
                    derivedStateOf { content != null && isUsableName(content.name.text.toString()) }
                }
                IconButton({ viewModel.save() }, Modifier.testTag("editor_save"), enabled = hasName && !state.isSaving) {
                    Icon(Icons.Filled.Save, contentDescription = "Save")
                }
            }
        },
    )
}

@Composable
private fun UndoButtons(content: EditorContent.Editable) {
    val undo = content.text.undoState
    IconButton(undo::undo, Modifier.testTag("editor_undo"), enabled = undo.canUndo) {
        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
    }
    IconButton(undo::redo, Modifier.testTag("editor_redo"), enabled = undo.canRedo) {
        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
    }
}

@Composable
private fun NameField(content: EditorContent.Editable, isEnabled: Boolean) {
    val problem by remember(content) { derivedStateOf { nameProblem(content.name.text.toString()) } }
    OutlinedTextField(
        state = content.name,
        enabled = isEnabled,
        label = { Text("File name") },
        isError = problem != null,
        supportingText = problem?.let { { Text(it) } },
        lineLimits = TextFieldLineLimits.SingleLine,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("editor_name"),
    )
}

@Composable
private fun Notice(text: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("editor_notice"),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            TextButton(onDismiss, Modifier.testTag("editor_notice_ok")) { Text("OK") }
        }
    }
}

@Composable
private fun LoadFailure(failure: EditorContent.Failed, onRetry: () -> Unit) {
    if (failure.address == null) {
        EmptyState("This draft cannot be opened", failure.error.message)
    } else {
        // The folder screen can update the address and ask for a password.
        ServerErrorCard(failure.error, failure.address, onUpdate = null, Modifier.padding(16.dp), onRetry)
    }
}

@Composable
private fun ReadOnlyExplanation(content: EditorContent.ReadOnly, onView: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp).testTag("editor_read_only"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("This file cannot be edited", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(content.reason, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Button(onView, Modifier.testTag("editor_view")) { Text("Open in viewer") }
    }
}

@Composable
private fun LeaveDialog(name: String, question: LeaveQuestion, viewModel: EditorViewModel) {
    AlertDialog(
        onDismissRequest = viewModel::stay,
        title = { Text("Leave with unsaved changes?") },
        text = {
            Text(
                when {
                    !question.canKeep -> "\"$name\" has unsaved changes, and this phone cannot store them as a draft. " +
                        "There may not be enough free space."
                    question.canDiscard -> "\"$name\" has unsaved changes. You can keep them on this phone as a draft."
                    else -> "\"$name\" is not completely saved yet. The draft on this phone is needed to finish it."
                },
            )
        },
        confirmButton = {
            TextButton({ viewModel.save(thenLeave = true) }, Modifier.testTag("leave_save")) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (question.canDiscard) {
                    TextButton(viewModel::discard, Modifier.testTag("leave_discard")) {
                        Text("Discard", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (question.canKeep) {
                    TextButton(viewModel::keepDraft, Modifier.testTag("leave_keep")) { Text("Keep draft") }
                }
            }
        },
        modifier = Modifier.testTag("leave_dialog"),
    )
}
