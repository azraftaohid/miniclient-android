package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.nameProblem
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

@Composable
internal fun NewFolderDialog(action: FolderAction.NewFolder, onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val problem = nameProblem(name)
    val canCreate = name.isNotBlank() && problem == null && !action.isRunning
    val create = { if (canCreate) onCreate(name) }
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = { Text("New folder", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    enabled = !action.isRunning,
                    isError = problem != null,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.primary,
                        unfocusedBorderColor = colors.outline,
                    ),
                    supportingText = problem?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    modifier = Modifier.fillMaxWidth().testTag("folder_name"),
                )
                Progress(action)
            }
        },
        confirmButton = { PrimaryPillButton("Create", create, enabled = canCreate) },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
            ) { Text("Cancel") }
        },
        modifier = Modifier
            .border(1.dp, colors.outline, MaterialTheme.shapes.extraLarge)
            .testTag("new_folder_dialog"),
    )
}

@Composable
internal fun DeleteEntryDialog(action: FolderAction.Delete, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val entry = action.entry
    val warning = symlinkWarning(entry)
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = { Text("Delete \"${entry.name}\"?", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (warning != null) {
                    Surface(
                        color = colors.errorContainer,
                        contentColor = colors.onErrorContainer,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, palette.errorBorder),
                        modifier = Modifier.fillMaxWidth().testTag("symlink_warning"),
                    ) { Text(warning, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp)) }
                }
                Text(
                    when {
                        warning != null -> "This cannot be undone."
                        entry.isFolder -> "This deletes the folder and everything in it on the server. It cannot be undone."
                        else -> "This deletes the file on the server. It cannot be undone."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                Progress(action)
            }
        },
        confirmButton = {
            PrimaryPillButton(
                text = if (warning == null) "Delete" else "Delete the target",
                onClick = onDelete,
                enabled = !action.isRunning,
                containerColor = colors.error,
                contentColor = colors.onError,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
            ) { Text("Cancel") }
        },
        modifier = Modifier
            .border(1.dp, palette.errorBorder, MaterialTheme.shapes.extraLarge)
            .testTag("delete_entry_dialog"),
    )
}

/** What really happens when a symlink is deleted (`OD-19`, `B-16`, `N-1`), or null for other items. */
internal fun symlinkWarning(entry: RemoteEntry): String? {
    if (!entry.isSymlink) return null
    val target = entry.symlinkTarget?.let { "\"$it\"" } ?: "what it points to"
    return "This is a symlink. The server does not delete the link. It deletes $target, even if that is outside the " +
        "shared folder."
}

@Composable
private fun Progress(action: FolderAction) {
    val colors = MaterialTheme.colorScheme
    if (action.isRunning) {
        LinearProgressIndicator(
            Modifier.fillMaxWidth(),
            color = colors.primary,
            trackColor = colors.surfaceContainerHigh,
        )
    }
    action.error?.let {
        Text(it.message, color = colors.error, modifier = Modifier.testTag("action_error"))
    }
}
