package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.UserSettings
import com.example.ui.components.MarkdownDocumentView
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalIsDarkTheme
import com.example.ui.viewmodel.EditorUiState
import com.example.util.FileTypeUtils
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun EditorScreen(
    state: EditorUiState,
    settings: UserSettings,
    onBackConfirmed: () -> Unit,
    onFileNameChange: (String) -> Unit,
    onInsertSymbol: (String) -> Unit,
    onReplaceNext: (String, String) -> Boolean,
    onReplaceAll: (String, String) -> Int,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSaveClick: () -> Unit,
    onResolveConflictOverwrite: () -> Unit,
    onResolveConflictSaveAs: (String) -> Unit,
    onDismissConflict: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDarkTheme.current
    var showDiscardDialog by remember { mutableStateOf(false) }
    var showFindReplace by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var showMarkdownPreview by remember { mutableStateOf(false) }
    var saveAsName by remember(state.fileName) { mutableStateOf(suggestCopyName(state.fileName)) }

    val isMarkdown = remember(state.fileName) {
        FileTypeUtils.detectLanguage(state.fileName) == "markdown"
    }

    val currentText = state.textFieldState.text.toString()
    val hasUnsavedChanges = currentText != state.originalContent ||
        (state.isNewFile && currentText.isNotEmpty())
    val undoState = state.textFieldState.undoState

    val handleBack = {
        if (hasUnsavedChanges) {
            showDiscardDialog = true
        } else {
            onBackConfirmed()
        }
    }

    BackHandler(enabled = hasUnsavedChanges) {
        showDiscardDialog = true
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text(
                            text = if (state.isNewFile) "New File" else state.fileName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val lineCount = remember(currentText) { currentText.count { it == '\n' } + 1 }
                        val statusTag = when {
                            state.isSaving -> "Saving…"
                            hasUnsavedChanges -> "Unsaved • $lineCount lines"
                            else -> "$lineCount lines • ${currentText.length} chars"
                        }
                        Text(
                            text = statusTag,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasUnsavedChanges) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = handleBack,
                        modifier = Modifier.testTag("editor_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Close editor"
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onUndo,
                        enabled = undoState.canUndo,
                        modifier = Modifier.testTag("editor_undo_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
                    }
                    IconButton(
                        onClick = onRedo,
                        enabled = undoState.canRedo,
                        modifier = Modifier.testTag("editor_redo_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
                    }
                    IconButton(
                        onClick = { showFindReplace = !showFindReplace },
                        modifier = Modifier.testTag("editor_find_button")
                    ) {
                        Icon(Icons.Filled.FindReplace, contentDescription = "Find and replace")
                    }
                    if (isMarkdown) {
                        IconButton(
                            onClick = { showMarkdownPreview = !showMarkdownPreview },
                            modifier = Modifier.testTag("editor_preview_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Preview,
                                contentDescription = "Toggle Markdown preview",
                                tint = if (showMarkdownPreview) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    Button(
                        onClick = onSaveClick,
                        enabled = !state.isSaving && !state.isLoading,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .testTag("editor_save_button")
                    ) {
                        if (state.isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            if (state.isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 920.dp)
                ) {
                    if (state.isNewFile) {
                        OutlinedTextField(
                            value = state.fileName,
                            onValueChange = onFileNameChange,
                            label = { Text("Filename") },
                            placeholder = { Text("notes.md") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("editor_filename_input")
                        )
                    }

                    AnimatedVisibility(visible = showFindReplace) {
                        Surface(
                            tonalElevation = 2.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = findQuery,
                                        onValueChange = { findQuery = it },
                                        label = { Text("Find") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = replaceQuery,
                                        onValueChange = { replaceQuery = it },
                                        label = { Text("Replace") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = { showFindReplace = false }) {
                                        Icon(Icons.Filled.Close, contentDescription = "Close find bar")
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { onReplaceNext(findQuery, replaceQuery) },
                                        enabled = findQuery.isNotEmpty()
                                    ) {
                                        Text("Replace Next")
                                    }
                                    Button(
                                        onClick = { onReplaceAll(findQuery, replaceQuery) },
                                        enabled = findQuery.isNotEmpty()
                                    ) {
                                        Text("Replace All")
                                    }
                                }
                            }
                        }
                    }

                    if (!state.errorMessage.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    if (showMarkdownPreview && isMarkdown) {
                        MarkdownDocumentView(
                            markdown = currentText,
                            isDark = isDark,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp)
                        )
                    } else {
                        val vScroll = rememberScrollState()
                        val lineCount = remember(currentText) { currentText.count { it == '\n' } + 1 }
                        val gutterMinWidth = remember(lineCount) {
                            val digits = lineCount.toString().length.coerceAtLeast(2)
                            (digits * 9 + 16).dp
                        }
                        var layoutResultProvider by remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
                        val density = LocalDensity.current

                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(vScroll)
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            if (settings.showLineNumbers) {
                                DisableSelection {
                                    val layout = layoutResultProvider?.invoke()
                                    if (layout != null) {
                                        val totalHeightDp = with(density) { layout.size.height.toDp() }
                                        Box(
                                            modifier = Modifier
                                                .width(gutterMinWidth)
                                                .height(totalHeightDp)
                                                .padding(end = 12.dp)
                                        ) {
                                            var lineNum = 1
                                            for (vLine in 0 until layout.lineCount) {
                                                val isLogicalStart = vLine == 0 ||
                                                    runCatching {
                                                        val startOffset = layout.getLineStart(vLine)
                                                        startOffset > 0 && currentText.getOrNull(startOffset - 1) == '\n'
                                                    }.getOrDefault(true)
                                                if (isLogicalStart) {
                                                    val topPx = layout.getLineTop(vLine).roundToInt()
                                                    Text(
                                                        text = "$lineNum",
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 14.sp,
                                                        lineHeight = 22.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                                        modifier = Modifier.offset { IntOffset(0, topPx) }
                                                    )
                                                    lineNum++
                                                }
                                            }
                                        }
                                    } else {
                                        Text(
                                            text = (1..lineCount).joinToString("\n"),
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 14.sp,
                                            lineHeight = 22.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                            modifier = Modifier
                                                .width(gutterMinWidth)
                                                .padding(end = 12.dp)
                                        )
                                    }
                                }
                            }
                            BasicTextField(
                                state = state.textFieldState,
                                textStyle = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 14.sp,
                                    lineHeight = 22.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                onTextLayout = { getResult ->
                                    layoutResultProvider = getResult
                                },
                                decorator = { innerTextField ->
                                    Box(modifier = Modifier.fillMaxWidth()) {
                                        if (currentText.isEmpty()) {
                                            Text(
                                                text = "Start typing file content…",
                                                style = TextStyle(
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 14.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                                )
                                            )
                                        }
                                        innerTextField()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .testTag("editor_text_field")
                            )
                        }

                        HorizontalDivider()
                        SymbolAccessoryBar(
                            onInsertSymbol = onInsertSymbol
                        )
                    }
                }
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard Unsaved Changes?") },
            text = { Text("You have unsaved edits in ${state.fileName}. Leaving now will discard them.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardDialog = false
                        onBackConfirmed()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text("Keep Editing")
                }
            }
        )
    }

    if (!state.conflictMessage.isNullOrBlank()) {
        AlertDialog(
            onDismissRequest = onDismissConflict,
            title = { Text("File Already Exists (409)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = state.conflictMessage + " You can save under a new filename" +
                            if (!state.rmAction.isNullOrBlank()) {
                                " or delete the existing file first and upload your edited version."
                            } else {
                                "."
                            },
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = saveAsName,
                        onValueChange = { saveAsName = it },
                        label = { Text("Save as new filename") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!state.rmAction.isNullOrBlank()) {
                        OutlinedButton(onClick = onResolveConflictOverwrite) {
                            Text("Replace")
                        }
                    }
                    Button(
                        onClick = { onResolveConflictSaveAs(saveAsName) },
                        enabled = saveAsName.isNotBlank()
                    ) {
                        Text("Save As")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissConflict) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SymbolAccessoryBar(onInsertSymbol: (String) -> Unit) {
    val symbols = listOf(
        "TAB" to "    ",
        "{" to "{",
        "}" to "}",
        "(" to "(",
        ")" to ")",
        "[" to "[",
        "]" to "]",
        "#" to "#",
        "*" to "*",
        "`" to "`",
        "\"" to "\"",
        "=" to "="
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        symbols.forEach { (label, value) ->
            TextButton(
                onClick = { onInsertSymbol(value) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = label,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

private fun suggestCopyName(fileName: String): String {
    val stem = fileName.substringBeforeLast('.', fileName)
    val ext = fileName.substringAfterLast('.', "")
    return if (ext.isNotEmpty() && fileName.contains('.')) {
        "${stem}_edited.$ext"
    } else {
        "${stem}_edited"
    }
}
