package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.ui.common.label
import me.azraftaohid.miniclient.ui.common.labelFor
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowseTopBar(state: BrowseState, viewModel: BrowseViewModel, onOpenAncestor: (RemotePath) -> Unit) {
    val colors = MaterialTheme.colorScheme
    TopAppBar(
        windowInsets = WindowInsets(0, 0, 0, 0),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.background,
            scrolledContainerColor = colors.background,
        ),
        title = {
            Text(
                state.server?.name ?: "Browse",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            state.path?.parent?.let { parent ->
                IconButton({ onOpenAncestor(parent) }, Modifier.testTag("browse_up")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up one folder")
                }
            }
        },
        actions = {
            if (!state.isClosed) {
                IconButton(viewModel::toggleFilter, Modifier.testTag("filter_toggle")) {
                    val label = if (state.filter == null) "Filter this folder" else "Close the filter"
                    if (state.filter != null) {
                        Surface(
                            modifier = Modifier.size(36.dp),
                            shape = CircleShape,
                            color = colors.primaryContainer,
                            contentColor = colors.primary,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Search, contentDescription = label, modifier = Modifier.size(20.dp))
                            }
                        }
                    } else {
                        Icon(Icons.Filled.Search, contentDescription = label)
                    }
                }
                state.sorting?.let { SortMenu(it, viewModel::setSorting) }
                IconButton(viewModel::refresh, Modifier.testTag("browse_refresh")) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                }
            }
        },
    )
}

@Composable
private fun SortMenu(sorting: Sorting, onChange: ((Sorting) -> Sorting) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme

    @Composable
    fun Option(text: String, isSelected: Boolean, tag: String, change: (Sorting) -> Sorting) {
        DropdownMenuItem(
            text = { Text(text) },
            leadingIcon = {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    if (isSelected) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = colors.primary)
                    }
                }
            },
            onClick = {
                isOpen = false
                onChange(change)
            },
            modifier = Modifier.semantics { selected = isSelected }.testTag(tag),
        )
    }

    Box {
        IconButton({ isOpen = true }, Modifier.testTag("sort_button")) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort")
        }
        DropdownMenu(
            expanded = isOpen,
            onDismissRequest = { isOpen = false },
            shape = MaterialTheme.shapes.medium,
            containerColor = colors.surfaceContainer,
        ) {
            SortField.entries.forEach { field ->
                Option(field.label, field == sorting.field, "sort_${field.name.lowercase()}") { it.copy(field = field) }
            }
            HorizontalDivider(color = colors.outlineVariant)
            SortDirection.entries.forEach { direction ->
                val name = if (direction == SortDirection.ASC) "Ascending" else "Descending"
                Option(
                    "$name (${direction.labelFor(sorting.field)})",
                    direction == sorting.direction,
                    "order_${direction.name.lowercase()}",
                ) { it.copy(direction = direction) }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Option("Folders first", sorting.foldersFirst, "sort_folders_first") {
                it.copy(foldersFirst = !sorting.foldersFirst)
            }
        }
    }
}

/** Filters while typing. There is no button to start a search on the server (`A-13`). */
@Composable
internal fun FilterBar(filter: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    // Coming back to a folder that is still filtered should not open the keyboard.
    LaunchedEffect(Unit) { if (filter.isEmpty()) focus.requestFocus() }
    OutlinedTextField(
        value = filter,
        onValueChange = onChange,
        placeholder = { Text("Filter this folder") },
        singleLine = true,
        shape = CircleShape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outline,
            focusedContainerColor = colors.surfaceContainerLow,
            unfocusedContainerColor = colors.surfaceContainerLow,
        ),
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = colors.primary) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        trailingIcon = {
            if (filter.isNotEmpty()) {
                IconButton({ onChange("") }, Modifier.testTag("filter_clear")) {
                    Icon(Icons.Filled.Close, contentDescription = "Clear the filter")
                }
            }
        },
        modifier = modifier.fillMaxWidth().focusRequester(focus).testTag("filter_field"),
    )
}

/** The way from the server's root to [path]. The last part is the folder itself. */
@Composable
internal fun Breadcrumbs(path: RemotePath, onOpen: (RemotePath) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(
        modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 16.dp).testTag("breadcrumbs"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (depth in 0..path.segments.size) {
            if (depth > 0) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            val target = RemotePath(path.segments.take(depth))
            Crumb(target, onClick = if (target == path) null else ({ onOpen(target) }), Modifier.testTag("crumb_$depth"))
        }
    }
}

/** The touch target is larger than what is drawn (`BUILD-05`). */
@Composable
private fun Crumb(target: RemotePath, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val isCurrent = onClick == null
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.heightIn(min = 30.dp),
            shape = MaterialTheme.shapes.small,
            color = if (isCurrent) colors.primaryContainer else colors.surfaceContainer,
            contentColor = if (isCurrent) colors.onPrimaryContainer else colors.onSurfaceVariant,
            border = BorderStroke(1.dp, if (isCurrent) palette.primaryBorder else colors.outlineVariant),
        ) {
            Box(
                Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                val name = target.name
                if (name == null) {
                    Icon(Icons.Filled.Home, contentDescription = "Top folder", modifier = Modifier.size(16.dp))
                } else {
                    Text(
                        name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
