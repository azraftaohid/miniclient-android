package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import me.azraftaohid.miniclient.ui.common.CompactPillButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

@Composable
internal fun FindReplaceBar(find: EditorFind, viewModel: EditorViewModel, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    // After a rotation, the keyboard should not open again.
    LaunchedEffect(Unit) { if (find.query.text.isEmpty()) focus.requestFocus() }
    val hasMatches = find.matches?.isNotEmpty() == true
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surfaceContainerLow,
        unfocusedContainerColor = colors.surfaceContainerLow,
        focusedBorderColor = colors.primary,
        unfocusedBorderColor = colors.outline,
    )
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outline),
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = find.query.text,
                    onValueChange = viewModel::find,
                    placeholder = { Text("Find") },
                    singleLine = true,
                    shape = CircleShape,
                    colors = fieldColors,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { viewModel.findNext() }),
                    modifier = Modifier.weight(1f).focusRequester(focus).testTag("editor_find_field"),
                )
                IconToggleButton(
                    checked = find.query.matchCase,
                    onCheckedChange = { viewModel.toggleMatchCase() },
                    modifier = Modifier.testTag("editor_match_case"),
                ) {
                    if (find.query.matchCase) {
                        Surface(
                            modifier = Modifier.size(36.dp),
                            shape = CircleShape,
                            color = colors.primaryContainer,
                            contentColor = colors.primary,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    "Aa",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    modifier = Modifier.semantics { contentDescription = "Match case" },
                                )
                            }
                        }
                    } else {
                        Text(
                            "Aa",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            modifier = Modifier.semantics { contentDescription = "Match case" },
                        )
                    }
                }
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
            Row(
                Modifier.padding(end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = find.replacement,
                    onValueChange = viewModel::setReplacement,
                    placeholder = { Text("Replace with") },
                    singleLine = true,
                    shape = CircleShape,
                    colors = fieldColors,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    modifier = Modifier.weight(1f).testTag("editor_replace_field"),
                )
                val canReplace = find.query.text.isNotEmpty()
                CompactPillButton(
                    text = "Replace",
                    onClick = viewModel::replaceMatch,
                    enabled = canReplace,
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                    borderColor = palette.primaryBorder,
                    modifier = Modifier.testTag("editor_replace"),
                )
                CompactPillButton(
                    text = "All",
                    onClick = viewModel::replaceAllMatches,
                    enabled = canReplace,
                    contentDescription = "Replace all",
                    containerColor = colors.surfaceContainerHigh,
                    contentColor = colors.onSurface,
                    borderColor = colors.outline,
                    modifier = Modifier.testTag("editor_replace_all"),
                )
            }
            Text(
                listOfNotNull(find.countText.ifEmpty { null }, find.report).joinToString(" • "),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                color = colors.primary,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("editor_find_count"),
            )
        }
    }
}
