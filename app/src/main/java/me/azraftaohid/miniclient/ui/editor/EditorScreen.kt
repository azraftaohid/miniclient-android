package me.azraftaohid.miniclient.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.ui.common.CompactPillButton
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.SegmentedPillRow
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.TonalPillButton
import me.azraftaohid.miniclient.ui.common.isUsableName
import me.azraftaohid.miniclient.ui.common.nameProblem
import me.azraftaohid.miniclient.ui.markdown.MarkdownSource
import me.azraftaohid.miniclient.ui.markdown.MarkdownView

/**
 * Edits one text file.
 *
 * @param onClose returns to the screen before
 * @param onView closes the editor and shows the file in the viewer
 * @param onViewAbove shows a file in the viewer, and leaves the editor open
 * @param onOpenFolder shows a folder that a link in the preview leads to
 */
@Composable
internal fun EditorScreen(
    viewModel: EditorViewModel,
    onClose: () -> Unit,
    onView: (RemoteRef) -> Unit,
    onViewAbove: (RemoteRef) -> Unit,
    onOpenFolder: (RemoteRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler { if (state.find != null) viewModel.closeFind() else viewModel.leave() }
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
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().testTag("editor_progress"),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
            state.notice?.let { Notice(it, viewModel::dismissNotice) }
            when (val content = state.content) {
                EditorContent.Loading -> Unit
                is EditorContent.Failed -> LoadFailure(content, viewModel::load)
                is EditorContent.ReadOnly -> ReadOnlyExplanation(content) { onView(content.file) }
                is EditorContent.Editable -> {
                    if (state.canRename) NameField(content, isEnabled = !state.isSaving)
                    val source = state.preview
                    if (source == null) {
                        TextEditor(state, content, viewModel, Modifier.weight(1f))
                    } else {
                        MarkdownEditor(
                            state, content, source, viewModel,
                            onOpenFile = { onViewAbove(RemoteRef(state.serverId, it)) },
                            onOpenFolder = { onOpenFolder(RemoteRef(state.serverId, it)) },
                            Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
    state.question?.let { question ->
        SaveQuestionDialog(question, viewModel, onView = { onViewAbove(RemoteRef(state.serverId, it)) })
    }
    state.leaving?.let { LeaveDialog(state.name, it, viewModel) }
}

/** The text with its tools. */
@Composable
private fun TextEditor(
    state: EditorState,
    content: EditorContent.Editable,
    viewModel: EditorViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        state.find?.let { FindReplaceBar(it, viewModel) }
        state.wordWrap?.let {
            EditorTextArea(content.text, state.lineNumbers, it, state.jumps, Modifier.weight(1f))
        }
        SymbolBar(content.text, state.name)
    }
}

/** One of the two tabs shows the preview: alone, or next to the text if there is room for both. */
@Composable
private fun MarkdownEditor(
    state: EditorState,
    content: EditorContent.Editable,
    source: MarkdownSource,
    viewModel: EditorViewModel,
    onOpenFile: (RemotePath) -> Unit,
    onOpenFolder: (RemotePath) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val isWide = maxWidth >= 600.dp
        Column(Modifier.fillMaxSize()) {
            SegmentedPillRow(
                options = EditorTab.entries.map { tab ->
                    tab.name.lowercase() to when {
                        tab == EditorTab.EDIT -> "Edit"
                        isWide -> "Edit and preview"
                        else -> "Preview"
                    }
                },
                selectedIndex = state.tab.ordinal,
                onSelect = { index -> viewModel.selectTab(EditorTab.entries[index]) },
                tagPrefix = "editor_tab",
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            )
            val showsPreview = state.tab == EditorTab.PREVIEW
            val isSplit = isWide && showsPreview
            // Keeps the scroll position while only the preview is visible.
            val saved = rememberSaveableStateHolder()
            Row(
                modifier = if (isSplit) {
                    Modifier.weight(1f).padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                } else {
                    Modifier.weight(1f)
                },
                horizontalArrangement = Arrangement.spacedBy(if (isSplit) 12.dp else 0.dp),
            ) {
                if (isWide || !showsPreview) {
                    if (isSplit) {
                        ExpressiveCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            saved.SaveableStateProvider("text") {
                                TextEditor(state, content, viewModel, Modifier.fillMaxSize())
                            }
                        }
                    } else {
                        saved.SaveableStateProvider("text") {
                            TextEditor(state, content, viewModel, Modifier.weight(1f))
                        }
                    }
                }
                if (showsPreview) {
                    if (isSplit) {
                        ExpressiveCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Preview(content.text, source, onOpenFile, onOpenFolder, Modifier.fillMaxSize())
                        }
                    } else {
                        Preview(content.text, source, onOpenFile, onOpenFolder, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
}

/** Shows the text as the viewer would (`OD-16`). It follows after a pause in typing. */
@Composable
private fun Preview(
    text: TextFieldState,
    source: MarkdownSource,
    onOpenFile: (RemotePath) -> Unit,
    onOpenFolder: (RemotePath) -> Unit,
    modifier: Modifier = Modifier,
) {
    var shown by remember(text) { mutableStateOf(text.text.toString()) }
    LaunchedEffect(text) {
        snapshotFlow { text.text.toString() }.collectLatest {
            if (it != shown) delay(PREVIEW_DELAY_MS)
            shown = it
        }
    }
    // Typing can make the text longer than any file that is opened here.
    val isTooLarge = remember(shown) { shown.encodeToByteArray().size > Limits.RENDER_MARKDOWN }
    if (isTooLarge) {
        EmptyState(
            "Too large to render", "Only documents of up to ${FileTypes.formatBytes(Limits.RENDER_MARKDOWN)} have a preview.",
            modifier,
        )
    } else {
        MarkdownView(shown, source, onOpenFile, onOpenFolder, modifier.testTag("editor_preview"))
    }
}

private const val PREVIEW_DELAY_MS = 350L

@Composable
private fun ToolsMenu(state: EditorState, viewModel: EditorViewModel) {
    var isOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        IconButton({ isOpen = true }, Modifier.testTag("editor_menu")) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More tools")
        }
        DropdownMenu(
            expanded = isOpen,
            onDismissRequest = { isOpen = false },
            shape = MaterialTheme.shapes.medium,
            containerColor = colors.surfaceContainer,
        ) {
            DropdownMenuItem(
                text = { Text("Find and replace") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                onClick = {
                    isOpen = false
                    viewModel.openFind()
                },
                modifier = Modifier.testTag("editor_find"),
            )
            val wraps = state.wordWrap == true
            DropdownMenuItem(
                text = { Text("Wrap long lines") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.WrapText, contentDescription = null) },
                trailingIcon = { if (wraps) Icon(Icons.Filled.Check, contentDescription = null, tint = colors.primary) },
                onClick = {
                    isOpen = false
                    viewModel.toggleWordWrap()
                },
                modifier = Modifier.semantics { selected = wraps }.testTag("editor_wrap"),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorTopBar(state: EditorState, viewModel: EditorViewModel) {
    val colors = MaterialTheme.colorScheme
    TopAppBar(
        windowInsets = WindowInsets(0, 0, 0, 0),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.background,
            scrolledContainerColor = colors.background,
        ),
        title = {
            Column {
                Text(
                    if (state.canRename) "New file" else state.name,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.isSaving || state.hasChanges) {
                    Text(
                        if (state.isSaving) "• Saving…" else "• Not saved yet",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
                CompactPillButton(
                    text = "Save",
                    onClick = { viewModel.save() },
                    enabled = hasName && !state.isSaving,
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                    modifier = Modifier.testTag("editor_save"),
                )
            }
            if (content != null) ToolsMenu(state, viewModel)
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
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(
        state = content.name,
        enabled = isEnabled,
        label = { Text("File name") },
        isError = problem != null,
        supportingText = problem?.let { { Text(it) } },
        lineLimits = TextFieldLineLimits.SingleLine,
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outline,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).testTag("editor_name"),
    )
}

@Composable
private fun Notice(text: String, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("editor_notice"),
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                Modifier.weight(1f).padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp).testTag("editor_notice_ok"),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.primary),
            ) { Text("OK") }
        }
    }
}

@Composable
private fun LoadFailure(failure: EditorContent.Failed, onRetry: () -> Unit) {
    if (failure.address == null) {
        EmptyState("This draft cannot be opened", failure.error.message)
    } else {
        // The folder screen can update the address and ask for a password.
        ServerErrorCard(
            failure.error, failure.address, onUpdate = null,
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp), onRetry,
        )
    }
}

@Composable
private fun ReadOnlyExplanation(content: EditorContent.ReadOnly, onView: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp).testTag("editor_read_only"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("This file cannot be edited", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(content.reason, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        PrimaryPillButton("Open in viewer", onView, Modifier.testTag("editor_view"))
    }
}

@Composable
private fun LeaveDialog(name: String, question: LeaveQuestion, viewModel: EditorViewModel) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = viewModel::stay,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainer,
        title = { Text("Leave with unsaved changes?", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Text(
                when {
                    !question.canKeep -> "\"$name\" has unsaved changes, and this phone cannot store them as a draft. " +
                        "There may not be enough free space."
                    question.canDiscard -> "\"$name\" has unsaved changes. You can keep them on this phone as a draft."
                    else -> "\"$name\" is not completely saved yet. The draft on this phone is needed to finish it."
                },
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            PrimaryPillButton("Save", { viewModel.save(thenLeave = true) }, Modifier.testTag("leave_save"))
        },
        dismissButton = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (question.canDiscard) {
                    TextButton(
                        onClick = viewModel::discard,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("leave_discard"),
                    ) {
                        Text("Discard", color = colors.error)
                    }
                }
                if (question.canKeep) {
                    TonalPillButton("Keep draft", viewModel::keepDraft, Modifier.testTag("leave_keep"))
                }
            }
        },
        modifier = Modifier
            .border(1.dp, colors.outline, MaterialTheme.shapes.extraLarge)
            .testTag("leave_dialog"),
    )
}
