package com.example.ui.viewmodel

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.model.ViewerKind
import com.example.data.network.MiniserveClient
import com.example.data.network.MiniserveException
import com.example.util.FileTypeUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class ViewerUiState(
    val isLoading: Boolean = false,
    val fileUrl: String = "",
    val fileName: String = "",
    val relativePath: String = "",
    val viewerKind: ViewerKind = ViewerKind.BINARY,
    val rawText: String? = null,
    val pdfCacheFile: File? = null,
    val contentType: String? = null,
    val sizeDisplay: String? = null,
    val modifiedDate: String? = null,
    val rmAction: String? = null,
    val uploadAction: String? = null,
    val errorMessage: String? = null,
    val loadedEditVersion: Int = 0
)

data class EditorUiState(
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val fileUrl: String = "",
    val fileName: String = "untitled.txt",
    val uploadAction: String = "",
    val rmAction: String? = null,
    val isNewFile: Boolean = true,
    val textFieldState: TextFieldState = TextFieldState(""),
    val originalContent: String = "",
    val conflictMessage: String? = null,
    val errorMessage: String? = null,
    val saveSucceeded: Boolean = false,
    val lastSavedFileUrl: String? = null,
    val lastSavedFileName: String? = null,
    val editVersion: Int = 0
) {
    val content: String
        get() = textFieldState.text.toString()

    val hasUnsavedChanges: Boolean
        get() {
            val currentText = textFieldState.text.toString()
            return currentText != originalContent || (isNewFile && currentText.isNotEmpty())
        }
}

class DocumentSessionCoordinator(
    private val scope: CoroutineScope,
    private val appContext: Context,
    private val client: MiniserveClient,
    private val activeEndpointProvider: () -> EndpointConnection?,
    private val currentListingProvider: () -> DirectoryListing?,
    private val onDirectoryMutated: (String, ((DirectoryListing) -> Unit)?) -> Unit,
    private val emitMessage: (String) -> Unit
) {
    private val _viewerState = MutableStateFlow(ViewerUiState())
    val viewerState: StateFlow<ViewerUiState> = _viewerState.asStateFlow()

    private val _editorState = MutableStateFlow(EditorUiState())
    val editorState: StateFlow<EditorUiState> = _editorState.asStateFlow()

    private var viewerLoadJob: Job? = null
    private var editorLoadJob: Job? = null

    fun openViewer(
        fileUrl: String,
        fileName: String,
        relativePath: String,
        sizeDisplay: String? = null,
        modifiedDate: String? = null,
        rmAction: String? = null,
        uploadAction: String? = null,
        forceReload: Boolean = false
    ) {
        val current = _viewerState.value
        val currentEditVer = _editorState.value.editVersion
        if (!forceReload &&
            current.fileUrl == fileUrl &&
            !current.isLoading &&
            current.errorMessage == null &&
            (current.rawText != null || current.pdfCacheFile != null || current.viewerKind == ViewerKind.IMAGE || current.viewerKind == ViewerKind.MEDIA || current.viewerKind == ViewerKind.BINARY) &&
            current.loadedEditVersion == currentEditVer
        ) {
            return
        }

        val endpoint = activeEndpointProvider() ?: return
        viewerLoadJob?.cancel()

        val kind = FileTypeUtils.classifyFile(fileName)
        _viewerState.value = ViewerUiState(
            isLoading = kind != ViewerKind.IMAGE && kind != ViewerKind.MEDIA && kind != ViewerKind.BINARY,
            fileUrl = fileUrl,
            fileName = fileName,
            relativePath = relativePath,
            viewerKind = kind,
            sizeDisplay = sizeDisplay,
            modifiedDate = modifiedDate,
            rmAction = rmAction,
            uploadAction = uploadAction,
            loadedEditVersion = currentEditVer
        )

        when (kind) {
            ViewerKind.MARKDOWN, ViewerKind.CODE -> {
                viewerLoadJob = scope.launch {
                    try {
                        val raw = client.fetchRawText(endpoint, fileUrl)
                        _viewerState.update {
                            it.copy(
                                isLoading = false,
                                rawText = raw.text,
                                contentType = raw.contentType,
                                sizeDisplay = sizeDisplay ?: FileTypeUtils.formatBytes(raw.sizeBytes),
                                loadedEditVersion = _editorState.value.editVersion
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        _viewerState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = e.message ?: "Failed to load file content"
                            )
                        }
                    }
                }
            }
            ViewerKind.PDF -> {
                viewerLoadJob = scope.launch(Dispatchers.IO) {
                    try {
                        val cacheDir = File(appContext.cacheDir, "pdf_preview").apply { mkdirs() }
                        cleanupOldPdfCacheFiles(cacheDir)
                        val safeName = fileName.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
                        val cacheFile = File(cacheDir, "${System.currentTimeMillis()}_$safeName")
                        val (_, mime) = client.downloadToStream(
                            endpoint = endpoint,
                            fileUrl = fileUrl,
                            forceDownloadParam = false,
                            onProgress = { _, _ -> },
                            outputProvider = { cacheFile.outputStream() }
                        )
                        _viewerState.update {
                            it.copy(
                                isLoading = false,
                                pdfCacheFile = cacheFile,
                                contentType = mime
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        _viewerState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = e.message ?: "Failed to load PDF"
                            )
                        }
                    }
                }
            }
            ViewerKind.IMAGE, ViewerKind.MEDIA, ViewerKind.BINARY -> {
                _viewerState.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun cleanupOldPdfCacheFiles(cacheDir: File) {
        runCatching {
            val files = cacheDir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
            files.drop(2).forEach { it.delete() }
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    fun openEditor(
        fileUrl: String,
        fileName: String,
        uploadAction: String,
        rmAction: String?,
        isNewFile: Boolean,
        forceReload: Boolean = false
    ) {
        val current = _editorState.value
        if (!forceReload &&
            !current.isLoading &&
            current.fileUrl == fileUrl &&
            current.fileName == fileName &&
            current.uploadAction == uploadAction &&
            current.isNewFile == isNewFile &&
            (!isNewFile || current.textFieldState.text.isNotEmpty())
        ) {
            return
        }

        val endpoint = activeEndpointProvider() ?: return
        editorLoadJob?.cancel()

        val freshEmptyState = TextFieldState("")
        freshEmptyState.undoState.clearHistory()

        if (isNewFile) {
            _editorState.value = EditorUiState(
                isLoading = false,
                fileUrl = fileUrl,
                fileName = fileName,
                uploadAction = uploadAction,
                rmAction = rmAction,
                isNewFile = true,
                textFieldState = freshEmptyState,
                originalContent = "",
                editVersion = current.editVersion,
                lastSavedFileUrl = current.lastSavedFileUrl,
                lastSavedFileName = current.lastSavedFileName
            )
            return
        }

        _editorState.value = EditorUiState(
            isLoading = true,
            fileUrl = fileUrl,
            fileName = fileName,
            uploadAction = uploadAction,
            rmAction = rmAction,
            isNewFile = false,
            textFieldState = freshEmptyState,
            originalContent = "",
            editVersion = current.editVersion,
            lastSavedFileUrl = current.lastSavedFileUrl,
            lastSavedFileName = current.lastSavedFileName
        )

        editorLoadJob = scope.launch {
            try {
                val raw = client.fetchRawText(endpoint, fileUrl)
                val loadedTextFieldState = TextFieldState(raw.text)
                loadedTextFieldState.undoState.clearHistory()
                _editorState.update {
                    it.copy(
                        isLoading = false,
                        textFieldState = loadedTextFieldState,
                        originalContent = raw.text,
                        errorMessage = null
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _editorState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Unable to load file for editing"
                    )
                }
            }
        }
    }

    fun updateEditorFileName(name: String) {
        _editorState.update { it.copy(fileName = name, errorMessage = null) }
    }

    fun updateEditorContent(newText: String) {
        val tfState = _editorState.value.textFieldState
        if (tfState.text.toString() == newText) return
        tfState.edit {
            replace(0, length, newText)
        }
        _editorState.update { it.copy(errorMessage = null, saveSucceeded = false) }
    }

    fun insertSymbolAtCursor(symbol: String) {
        val tfState = _editorState.value.textFieldState
        val pairedClosing = mapOf(
            "{" to "}",
            "(" to ")",
            "[" to "]",
            "\"" to "\"",
            "`" to "`"
        )
        tfState.edit {
            val selStart = selection.min
            val selEnd = selection.max
            val closing = pairedClosing[symbol]
            if (selStart != selEnd && closing != null) {
                val selectedText = asCharSequence().subSequence(selStart, selEnd).toString()
                val wrapped = "$symbol$selectedText$closing"
                replace(selStart, selEnd, wrapped)
                selection = TextRange(selStart + symbol.length, selStart + symbol.length + selectedText.length)
            } else {
                replace(selStart, selEnd, symbol)
                val nextCursor = selStart + symbol.length
                selection = TextRange(nextCursor, nextCursor)
            }
        }
        _editorState.update { it.copy(errorMessage = null, saveSucceeded = false) }
    }

    fun replaceNextInEditor(findQuery: String, replaceWith: String): Boolean {
        if (findQuery.isEmpty()) return false
        val tfState = _editorState.value.textFieldState
        val currentText = tfState.text.toString()
        val searchFrom = tfState.selection.max.coerceIn(0, currentText.length)
        var matchIndex = currentText.indexOf(findQuery, startIndex = searchFrom)
        if (matchIndex < 0 && searchFrom > 0) {
            matchIndex = currentText.indexOf(findQuery, startIndex = 0)
        }
        if (matchIndex < 0) return false

        tfState.edit {
            replace(matchIndex, matchIndex + findQuery.length, replaceWith)
            selection = TextRange(matchIndex, matchIndex + replaceWith.length)
        }
        _editorState.update { it.copy(errorMessage = null, saveSucceeded = false) }
        return true
    }

    fun replaceAllInEditor(findQuery: String, replaceWith: String): Int {
        if (findQuery.isEmpty()) return 0
        val tfState = _editorState.value.textFieldState
        val currentText = tfState.text.toString()
        if (!currentText.contains(findQuery)) return 0

        var occurrences = 0
        var idx = 0
        while (true) {
            val found = currentText.indexOf(findQuery, idx)
            if (found < 0) break
            occurrences++
            idx = found + findQuery.length
        }

        val updatedText = currentText.replace(findQuery, replaceWith)
        val firstMatch = currentText.indexOf(findQuery)
        tfState.edit {
            replace(0, length, updatedText)
            if (firstMatch >= 0) {
                val selEnd = (firstMatch + replaceWith.length).coerceAtMost(length)
                selection = TextRange(firstMatch.coerceAtMost(selEnd), selEnd)
            }
        }
        _editorState.update { it.copy(errorMessage = null, saveSucceeded = false) }
        return occurrences
    }

    @OptIn(ExperimentalFoundationApi::class)
    fun undoEditor() {
        val undoState = _editorState.value.textFieldState.undoState
        if (undoState.canUndo) {
            undoState.undo()
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    fun redoEditor() {
        val undoState = _editorState.value.textFieldState.undoState
        if (undoState.canRedo) {
            undoState.redo()
        }
    }

    fun saveEditor(replaceExistingViaDelete: Boolean = false, overrideFileName: String? = null) {
        val endpoint = activeEndpointProvider() ?: return
        val state = _editorState.value
        val targetName = (overrideFileName ?: state.fileName).trim()
        if (targetName.isEmpty()) {
            _editorState.update { it.copy(errorMessage = "File name cannot be empty.") }
            return
        }
        if (state.uploadAction.isBlank()) {
            _editorState.update { it.copy(errorMessage = "Upload is disabled in this directory.") }
            return
        }

        val currentContent = state.textFieldState.text.toString()
        val preSaveEntries = currentListingProvider()?.entries?.map { it.displayName }?.toSet().orEmpty()

        scope.launch {
            _editorState.update {
                it.copy(isSaving = true, errorMessage = null, conflictMessage = null, saveSucceeded = false)
            }
            try {
                if (replaceExistingViaDelete && !state.rmAction.isNullOrBlank()) {
                    client.deleteItem(endpoint, state.rmAction)
                    // Clear rmAction immediately after delete succeeds so if upload fails next,
                    // user buffer remains intact and a retry Save won't re-invoke a stale rmAction.
                    _editorState.update {
                        it.copy(rmAction = null, isNewFile = true)
                    }
                }
                client.uploadTextContent(
                    endpoint = endpoint,
                    uploadActionUrl = state.uploadAction,
                    fileName = targetName,
                    content = currentContent
                )

                val nextEditVersion = _editorState.value.editVersion + 1
                val savedTargetUrl = if (overrideFileName == null && state.fileUrl.isNotBlank()) {
                    state.fileUrl
                } else {
                    null
                }

                _editorState.update {
                    it.copy(
                        isSaving = false,
                        fileName = targetName,
                        originalContent = currentContent,
                        isNewFile = false,
                        saveSucceeded = true,
                        conflictMessage = null,
                        lastSavedFileUrl = savedTargetUrl,
                        lastSavedFileName = targetName,
                        editVersion = nextEditVersion
                    )
                }

                // Refresh ViewerUiState directly if the saved file is currently loaded in the viewer
                if (savedTargetUrl != null && _viewerState.value.fileUrl == savedTargetUrl) {
                    _viewerState.update {
                        it.copy(
                            rawText = currentContent,
                            sizeDisplay = FileTypeUtils.formatBytes(currentContent.toByteArray(Charsets.UTF_8).size.toLong()),
                            loadedEditVersion = nextEditVersion
                        )
                    }
                }

                emitMessage("Saved \"$targetName\"")
                onDirectoryMutated(state.uploadAction) { refreshedListing ->
                    val newEntries = refreshedListing.entries.map { it.displayName }.toSet() - preSaveEntries
                    val stem = targetName.substringBeforeLast('.', targetName)
                    val renamedCandidate = newEntries.firstOrNull { it != targetName && it.startsWith(stem) }
                    if (renamedCandidate != null) {
                        val matchedEntry = refreshedListing.entries.firstOrNull { it.displayName == renamedCandidate }
                        _editorState.update {
                            it.copy(
                                fileName = renamedCandidate,
                                fileUrl = matchedEntry?.href ?: it.fileUrl,
                                rmAction = matchedEntry?.rmAction ?: it.rmAction
                            )
                        }
                        emitMessage("Server saved duplicate as \"$renamedCandidate\"")
                    } else {
                        val matchedEntry = refreshedListing.entries.firstOrNull { it.displayName == targetName }
                        if (matchedEntry != null) {
                            _editorState.update {
                                it.copy(
                                    fileUrl = matchedEntry.href,
                                    rmAction = matchedEntry.rmAction
                                )
                            }
                        }
                    }
                }
            } catch (e: MiniserveException.Conflict) {
                _editorState.update {
                    it.copy(
                        isSaving = false,
                        conflictMessage = e.message ?: "A file named \"$targetName\" already exists on the server."
                    )
                }
            } catch (e: Exception) {
                _editorState.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = e.message ?: "Failed to save file"
                    )
                }
            }
        }
    }

    fun dismissEditorConflict() {
        _editorState.update { it.copy(conflictMessage = null) }
    }
}
