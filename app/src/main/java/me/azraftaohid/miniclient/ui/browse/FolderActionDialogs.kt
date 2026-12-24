package me.azraftaohid.miniclient.ui.browse

import android.content.ClipData
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.files.RemoteEntry

@Composable
internal fun NewFolderDialog(action: FolderAction.NewFolder, onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val problem = folderNameProblem(name)
    val canCreate = name.isNotBlank() && problem == null && !action.isRunning
    val create = { if (canCreate) onCreate(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    enabled = !action.isRunning,
                    isError = problem != null,
                    supportingText = problem?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    modifier = Modifier.fillMaxWidth().testTag("folder_name"),
                )
                Progress(action)
            }
        },
        confirmButton = { TextButton(create, enabled = canCreate) { Text("Create") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        modifier = Modifier.testTag("new_folder_dialog"),
    )
}

/** Why this cannot be the name of a new folder, or null. An empty name is only unfinished. */
internal fun folderNameProblem(name: String): String? = when {
    name.isEmpty() -> null
    // miniserve would read a backslash as a slash.
    '/' in name || '\\' in name -> "A name cannot contain / or \\."
    !RemotePath.isValidName(name) -> "This name cannot be used."
    else -> null
}

@Composable
internal fun DeleteEntryDialog(action: FolderAction.Delete, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val entry = action.entry
    val warning = symlinkWarning(entry)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete \"${entry.name}\"?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (warning != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.testTag("symlink_warning"),
                    ) { Text(warning, Modifier.padding(12.dp)) }
                }
                Text(
                    when {
                        warning != null -> "This cannot be undone."
                        entry.isFolder -> "This deletes the folder and everything in it on the server. It cannot be undone."
                        else -> "This deletes the file on the server. It cannot be undone."
                    },
                )
                Progress(action)
            }
        },
        confirmButton = {
            TextButton(onDelete, enabled = !action.isRunning) {
                Text(if (warning == null) "Delete" else "Delete the target", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        modifier = Modifier.testTag("delete_entry_dialog"),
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
    if (action.isRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
    action.error?.let {
        Text(it.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("action_error"))
    }
}

@Composable
internal fun rememberLinkCopier(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return { link ->
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Link", link)))
            // Newer versions of Android say so themselves.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
