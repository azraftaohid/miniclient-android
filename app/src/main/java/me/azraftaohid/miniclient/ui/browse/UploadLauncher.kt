package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.UploadSources
import me.azraftaohid.miniclient.ui.common.TonalPillButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

/** @property name null if the app that owns the file does not tell */
internal data class ChosenFile(val uri: String, val name: String?)

/** @property files whose names exist in the [folder]. The question is about the first one, or all of them. */
internal data class NameQuestion(val folder: RemoteRef, val files: List<ChosenFile>)

/**
 * Starts uploads from the folder screen, and first asks about names that exist already (`OD-18`, `INV-22`).
 *
 * The folder's page can be outdated, so the engine checks every name again. It then asks on the Transfers screen.
 *
 * @param scope of the screen's ViewModel. Use it only on the main thread.
 */
internal class UploadLauncher(
    private val transfers: TransferEngine,
    private val sources: UploadSources,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow<NameQuestion?>(null)
    val question: StateFlow<NameQuestion?> = current.asStateFlow()

    /** @param taken the names of everything in the [folder] */
    fun start(uris: List<String>, folder: RemoteRef, taken: Set<String>) = launch {
        val files = withContext(Dispatchers.IO) { uris.distinct().map { ChosenFile(it, sources.detailsOf(it).name) } }
        val (clashing, free) = files.partition { it.name in taken }
        if (clashing.isNotEmpty()) current.value = NameQuestion(folder, clashing)
        // Two files from different places can have the same name. Neither exists, so there is nothing to ask.
        val repeated = free.groupBy { it.name }.filterValues { it.size > 1 }.keys
        for (file in free) upload(file, folder, if (file.name in repeated) ExistingName.KEEP_BOTH else ExistingName.ASK)
    }

    /** @param isForAll whether [choice] is meant for all files in the question, or only for the first one */
    fun answer(choice: ExistingName, isForAll: Boolean) {
        val question = current.value ?: return
        val answered = if (isForAll) question.files else question.files.take(1)
        val rest = question.files.drop(answered.size)
        current.value = if (rest.isEmpty()) null else question.copy(files = rest)
        if (choice == ExistingName.SKIP) return
        launch {
            val replaced = mutableSetOf<String?>()
            for (file in answered) {
                // Another chosen file with this name must not replace the one before it.
                val isRepeated = choice == ExistingName.REPLACE && !replaced.add(file.name)
                upload(file, question.folder, if (isRepeated) ExistingName.KEEP_BOTH else choice)
            }
        }
    }

    /** Uploads none of the files in the question. */
    fun dismiss() {
        current.value = null
    }

    private suspend fun upload(file: ChosenFile, folder: RemoteRef, ifExists: ExistingName) {
        transfers.upload(file.uri, folder, ifExists, file.name)
    }

    /** Leaving the folder must not lose the files that come last. */
    private fun launch(block: suspend () -> Unit) {
        scope.launch { withContext(NonCancellable) { block() } }
    }
}

@Composable
internal fun ExistingNameDialog(launcher: UploadLauncher) {
    val question by launcher.question.collectAsStateWithLifecycle()
    question?.let { ExistingNameDialog(it, launcher::answer, launcher::dismiss) }
}

@Composable
private fun ExistingNameDialog(
    question: NameQuestion,
    onAnswer: (ExistingName, isForAll: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val count = question.files.size
    var isForAll by rememberSaveable { mutableStateOf(true) }
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = {
            Text(
                if (count == 1) "File already exists" else "$count files already exist",
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "This folder already has \"${question.files.first().name}\". What should happen to the new file?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                if (count > 1) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(isForAll, role = Role.Checkbox) { isForAll = it }
                            .testTag("clash_for_all"),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(isForAll, onCheckedChange = null)
                        Text("Apply to all ($count conflicts)", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val answer = { choice: ExistingName -> onAnswer(choice, isForAll || count == 1) }
                TonalPillButton("Skip", { answer(ExistingName.SKIP) }, Modifier.testTag("clash_skip"))
                TonalPillButton("Replace", { answer(ExistingName.REPLACE) }, Modifier.testTag("clash_replace"))
                TonalPillButton(
                    text = "Keep both",
                    onClick = { answer(ExistingName.KEEP_BOTH) },
                    modifier = Modifier.testTag("clash_keep_both"),
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                    borderColor = palette.primaryBorder,
                )
            }
        },
        modifier = Modifier
            .border(1.dp, colors.outline, MaterialTheme.shapes.extraLarge)
            .testTag("clash_dialog"),
    )
}
