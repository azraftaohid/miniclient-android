package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
internal fun FindReplaceBar(find: EditorFind, viewModel: EditorViewModel, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    // After a rotation, the keyboard should not open again.
    LaunchedEffect(Unit) { if (find.query.text.isEmpty()) focus.requestFocus() }
    val hasMatches = find.matches?.isNotEmpty() == true
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = find.query.text,
                onValueChange = viewModel::find,
                placeholder = { Text("Find") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.findNext() }),
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("editor_find_field"),
            )
            IconToggleButton(
                checked = find.query.matchCase,
                onCheckedChange = { viewModel.toggleMatchCase() },
                modifier = Modifier.testTag("editor_match_case"),
            ) { Text("Aa", Modifier.semantics { contentDescription = "Match case" }) }
            IconButton(viewModel::findPrevious, Modifier.testTag("editor_find_previous"), enabled = hasMatches) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Previous match")
            }
            IconButton(viewModel::findNext, Modifier.testTag("editor_find_next"), enabled = hasMatches) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Next match")
            }
            IconButton(viewModel::closeFind, Modifier.testTag("editor_find_close")) {
                Icon(Icons.Filled.Close, contentDescription = "Close the find bar")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = find.replacement,
                onValueChange = viewModel::setReplacement,
                placeholder = { Text("Replace with") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.weight(1f).testTag("editor_replace_field"),
            )
            val canReplace = find.query.text.isNotEmpty()
            TextButton(viewModel::replaceMatch, Modifier.testTag("editor_replace"), enabled = canReplace) {
                Text("Replace")
            }
            TextButton(viewModel::replaceAllMatches, Modifier.testTag("editor_replace_all"), enabled = canReplace) {
                Text("All", Modifier.semantics { contentDescription = "Replace all" })
            }
        }
        Text(
            listOfNotNull(find.countText.ifEmpty { null }, find.report).joinToString(" • "),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("editor_find_count"),
        )
    }
}
