package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import com.example.data.local.AppDatabase
import com.example.data.local.ServerProfile
import com.example.data.local.ServerRepository
import com.example.data.local.SettingsRepository
import com.example.data.local.ThemeMode
import com.example.data.local.UserSettings
import com.example.data.model.ArchiveType
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.model.MiniserveEntry
import com.example.data.model.SortMethod
import com.example.data.model.SortOrder
import com.example.data.model.TransferDirection
import com.example.data.model.TransferItem
import com.example.data.model.TransferStatus
import com.example.data.model.ViewerKind
import com.example.data.network.MiniserveClient
import com.example.data.network.MiniserveException
import com.example.data.network.MiniserveHtmlParser
import com.example.data.network.OkHttpClientFactory
import com.example.util.DownloadSaver
import com.example.util.FileTypeUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ConnectUiState(
    val urlInput: String = "",
    val labelInput: String = "",
    val usernameInput: String = "",
    val passwordInput: String = "",
    val allowInsecureTls: Boolean = false,
    val editingProfileId: Long = 0L,
    val isConnecting: Boolean = false,
    val healthCheckPassed: Boolean? = null,
    val errorMessage: String? = null
)

data class BrowserUiState(
    val isLoading: Boolean = false,
    val listing: DirectoryListing? = null,
    val sortMethod: SortMethod = SortMethod.NAME,
    val sortOrder: SortOrder = SortOrder.ASC,
    val dirsFirst: Boolean = true,
    val searchQuery: String = "",
    val dirSizes: Map<String, String> = emptyMap(),
    val errorMessage: String? = null,
    val authRequired: Boolean = false,
    val pendingUrl: String? = null
)

data class ViewerUiState(
    val isLoading: Boolean = false,
    val fileUrl: String = "",
    val fileName: String = "",
    val relativePath: String = "",
    val viewerKind: ViewerKind = ViewerKind.BINARY,
    val rawText: String? = null,
    val serverRenderedHtml: String? = null,
    val pdfCacheFile: File? = null,
    val contentType: String? = null,
    val sizeDisplay: String? = null,
    val modifiedDate: String? = null,
    val rmAction: String? = null,
    val uploadAction: String? = null,
    val errorMessage: String? = null
)

data class EditorUiState(
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val fileUrl: String = "",
    val fileName: String = "untitled.txt",
    val uploadAction: String = "",
    val rmAction: String? = null,
    val isNewFile: Boolean = true,
    val content: String = "",
    val originalContent: String = "",
    val undoStack: List<String> = emptyList(),
    val redoStack: List<String> = emptyList(),
    val conflictMessage: String? = null,
    val errorMessage: String? = null,
    val saveSucceeded: Boolean = false
) {
    val hasUnsavedChanges: Boolean
        get() = content != originalContent || (isNewFile && content.isNotEmpty())
}

private sealed class RetrySpec {
    data class DownloadFile(
        val endpoint: EndpointConnection,
        val fileUrl: String,
        val fileName: String,
        val mimeType: String?
    ) : RetrySpec()

    data class DownloadArchive(
        val endpoint: EndpointConnection,
        val dirUrl: String,
        val archiveName: String,
        val archiveType: ArchiveType
    ) : RetrySpec()

    data class UploadUri(
        val endpoint: EndpointConnection,
        val uploadActionUrl: String,
        val uri: Uri,
        val fileName: String,
        val mimeType: String?,
        val sizeBytes: Long
    ) : RetrySpec()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val serverRepository = ServerRepository(AppDatabase.getInstance(appContext).serverProfileDao())
    private val settingsRepository = SettingsRepository(appContext)
    private val client = MiniserveClient()

    val savedServers: StateFlow<List<ServerProfile>> = serverRepository.savedServers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userSettings: StateFlow<UserSettings> = settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserSettings())

    private val _activeEndpoint = MutableStateFlow<EndpointConnection?>(null)
    val activeEndpoint: StateFlow<EndpointConnection?> = _activeEndpoint.asStateFlow()

    private val _imageLoader = MutableStateFlow(
        OkHttpClientFactory.createImageLoader(appContext, OkHttpClientFactory.create(EndpointConnection(name = "default", baseUrl = "http://localhost")))
    )
    val imageLoader: StateFlow<ImageLoader> = _imageLoader.asStateFlow()

    private val _connectState = MutableStateFlow(ConnectUiState())
    val connectState: StateFlow<ConnectUiState> = _connectState.asStateFlow()

    private val _browserState = MutableStateFlow(BrowserUiState())
    val browserState: StateFlow<BrowserUiState> = _browserState.asStateFlow()

    private val _viewerState = MutableStateFlow(ViewerUiState())
    val viewerState: StateFlow<ViewerUiState> = _viewerState.asStateFlow()

    private val _editorState = MutableStateFlow(EditorUiState())
    val editorState: StateFlow<EditorUiState> = _editorState.asStateFlow()

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val retrySpecs = ConcurrentHashMap<String, RetrySpec>()
    private var dirSizeJob: Job? = null
    private var lastLoadedPrefsInitialized = false

    init {
        viewModelScope.launch {
            userSettings.collect { settings ->
                if (!lastLoadedPrefsInitialized) {
                    lastLoadedPrefsInitialized = true
                    _browserState.update {
                        it.copy(
                            sortMethod = settings.defaultSortMethod,
                            sortOrder = settings.defaultSortOrder,
                            dirsFirst = settings.dirsFirst
                        )
                    }
                } else {
                    _browserState.update { it.copy(dirsFirst = settings.dirsFirst) }
                }
            }
        }
    }

    // --- Connect Form Management ---

    fun updateConnectForm(
        url: String? = null,
        label: String? = null,
        username: String? = null,
        password: String? = null,
        allowInsecureTls: Boolean? = null
    ) {
        _connectState.update { cur ->
            cur.copy(
                urlInput = url ?: cur.urlInput,
                labelInput = label ?: cur.labelInput,
                usernameInput = username ?: cur.usernameInput,
                passwordInput = password ?: cur.passwordInput,
                allowInsecureTls = allowInsecureTls ?: cur.allowInsecureTls,
                errorMessage = null,
                healthCheckPassed = if (url != null) null else cur.healthCheckPassed
            )
        }
    }

    fun editSavedProfile(profile: ServerProfile) {
        _connectState.value = ConnectUiState(
            urlInput = profile.baseUrl,
            labelInput = profile.name,
            usernameInput = profile.username,
            passwordInput = profile.password,
            allowInsecureTls = profile.allowInsecureTls,
            editingProfileId = profile.id
        )
    }

    fun clearConnectForm() {
        _connectState.value = ConnectUiState()
    }

    fun deleteSavedProfile(id: Long) {
        viewModelScope.launch {
            serverRepository.delete(id)
            emitMessage("Server profile removed")
        }
    }

    fun connectFromForm(onConnected: (DirectoryListing) -> Unit) {
        val form = _connectState.value
        val normalized = MiniserveClient.normalizeEndpointUrl(form.urlInput)
        val parsed = normalized.toHttpUrlOrNull()
        if (parsed == null) {
            _connectState.update { it.copy(errorMessage = "Enter a valid http:// or https:// endpoint URL.") }
            return
        }
        val label = form.labelInput.trim().ifBlank { parsed.host + if (parsed.port != 80 && parsed.port != 443) ":${parsed.port}" else "" }
        val endpoint = EndpointConnection(
            id = form.editingProfileId,
            name = label,
            baseUrl = normalized,
            username = form.usernameInput.trim(),
            password = form.passwordInput,
            allowInsecureTls = form.allowInsecureTls
        )
        connectToEndpoint(endpoint, saveProfile = true, onConnected = onConnected)
    }

    fun connectSavedProfile(profile: ServerProfile, onConnected: (DirectoryListing) -> Unit) {
        connectToEndpoint(profile.toEndpointConnection(), saveProfile = true, onConnected = onConnected)
    }

    fun connectToEndpoint(
        endpoint: EndpointConnection,
        saveProfile: Boolean = true,
        onConnected: (DirectoryListing) -> Unit
    ) {
        viewModelScope.launch {
            _connectState.update { it.copy(isConnecting = true, errorMessage = null, healthCheckPassed = null) }
            val healthy = client.checkHealth(endpoint)
            _connectState.update { it.copy(healthCheckPassed = healthy) }

            try {
                val settings = userSettings.value
                val listing = client.fetchListing(
                    endpoint = endpoint,
                    targetUrl = endpoint.baseUrl,
                    sortMethod = settings.defaultSortMethod,
                    sortOrder = settings.defaultSortOrder
                )
                val savedId = if (saveProfile) {
                    serverRepository.saveOrUpdate(
                        ServerProfile(
                            id = endpoint.id,
                            name = endpoint.name,
                            baseUrl = endpoint.baseUrl,
                            username = endpoint.username,
                            password = endpoint.password,
                            allowInsecureTls = endpoint.allowInsecureTls,
                            lastConnectedAt = System.currentTimeMillis(),
                            lastPath = listing.relativePath
                        )
                    )
                } else {
                    endpoint.id
                }
                val active = endpoint.copy(id = savedId)
                updateActiveEndpoint(active)

                _connectState.update { it.copy(isConnecting = false, editingProfileId = 0L) }
                _browserState.update {
                    it.copy(
                        isLoading = false,
                        listing = listing,
                        sortMethod = settings.defaultSortMethod,
                        sortOrder = settings.defaultSortOrder,
                        dirsFirst = settings.dirsFirst,
                        searchQuery = "",
                        dirSizes = emptyMap(),
                        errorMessage = null,
                        authRequired = false,
                        pendingUrl = null
                    )
                }
                resolveDirSizes(active, listing)
                onConnected(listing)
            } catch (e: MiniserveException.Unauthorized) {
                val partialActive = endpoint
                updateActiveEndpoint(partialActive)
                _connectState.update {
                    it.copy(
                        isConnecting = false,
                        errorMessage = "Authentication required (401). Enter username and password."
                    )
                }
            } catch (e: Exception) {
                _connectState.update {
                    it.copy(
                        isConnecting = false,
                        errorMessage = e.message ?: "Unable to connect to miniserve endpoint."
                    )
                }
            }
        }
    }

    private fun updateActiveEndpoint(endpoint: EndpointConnection) {
        _activeEndpoint.value = endpoint
        _imageLoader.value = OkHttpClientFactory.createImageLoader(
            appContext,
            OkHttpClientFactory.create(endpoint)
        )
    }

    // --- Browser Operations ---

    fun navigateToDirectory(url: String) {
        val endpoint = _activeEndpoint.value ?: return
        loadDirectory(endpoint, url)
    }

    fun refreshCurrentDirectory() {
        val endpoint = _activeEndpoint.value ?: return
        val currentUrl = _browserState.value.listing?.currentUrl ?: endpoint.baseUrl
        loadDirectory(endpoint, currentUrl)
    }

    fun navigateUpDirectory(): Boolean {
        val listing = _browserState.value.listing ?: return false
        if (listing.isRoot || listing.breadcrumbs.size <= 1) return false
        val parentCrumb = listing.breadcrumbs.dropLast(1).lastOrNull()
        val parentUrl = parentCrumb?.href ?: return false
        navigateToDirectory(parentUrl)
        return true
    }

    fun updateSearchQuery(query: String) {
        _browserState.update { it.copy(searchQuery = query) }
    }

    fun submitSearch() {
        val endpoint = _activeEndpoint.value ?: return
        val currentUrl = _browserState.value.listing?.currentUrl ?: endpoint.baseUrl
        loadDirectory(endpoint, currentUrl)
    }

    fun clearSearch() {
        _browserState.update { it.copy(searchQuery = "") }
        submitSearch()
    }

    fun setSort(method: SortMethod, order: SortOrder) {
        _browserState.update { it.copy(sortMethod = method, sortOrder = order) }
        val endpoint = _activeEndpoint.value ?: return
        val currentUrl = _browserState.value.listing?.currentUrl ?: endpoint.baseUrl
        loadDirectory(endpoint, currentUrl)
    }

    fun toggleDirsFirst() {
        val next = !_browserState.value.dirsFirst
        _browserState.update { it.copy(dirsFirst = next) }
        viewModelScope.launch { settingsRepository.setDirsFirst(next) }
    }

    fun submitBasicAuthRetry(username: String, password: String) {
        val current = _activeEndpoint.value ?: return
        val updated = current.copy(username = username.trim(), password = password)
        updateActiveEndpoint(updated)
        viewModelScope.launch {
            if (updated.id != 0L) {
                serverRepository.saveOrUpdate(
                    ServerProfile(
                        id = updated.id,
                        name = updated.name,
                        baseUrl = updated.baseUrl,
                        username = updated.username,
                        password = updated.password,
                        allowInsecureTls = updated.allowInsecureTls,
                        lastPath = _browserState.value.listing?.relativePath ?: "/"
                    )
                )
            }
        }
        val target = _browserState.value.pendingUrl ?: _browserState.value.listing?.currentUrl ?: updated.baseUrl
        loadDirectory(updated, target)
    }

    fun dismissAuthPrompt() {
        _browserState.update { it.copy(authRequired = false) }
    }

    private fun loadDirectory(endpoint: EndpointConnection, url: String) {
        viewModelScope.launch {
            val state = _browserState.value
            _browserState.update { it.copy(isLoading = true, errorMessage = null, authRequired = false) }
            try {
                val listing = client.fetchListing(
                    endpoint = endpoint,
                    targetUrl = url,
                    sortMethod = state.sortMethod,
                    sortOrder = state.sortOrder,
                    searchQuery = state.searchQuery
                )
                _browserState.update {
                    it.copy(
                        isLoading = false,
                        listing = listing,
                        dirSizes = emptyMap(),
                        errorMessage = null,
                        authRequired = false,
                        pendingUrl = null
                    )
                }
                if (endpoint.id != 0L) {
                    serverRepository.touchLastConnected(endpoint.id, listing.relativePath)
                }
                resolveDirSizes(endpoint, listing)
            } catch (e: MiniserveException.Unauthorized) {
                _browserState.update {
                    it.copy(
                        isLoading = false,
                        authRequired = true,
                        pendingUrl = url,
                        errorMessage = "Authentication required"
                    )
                }
            } catch (e: Exception) {
                _browserState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Failed to load directory"
                    )
                }
            }
        }
    }

    private fun resolveDirSizes(endpoint: EndpointConnection, listing: DirectoryListing) {
        dirSizeJob?.cancel()
        val apiRoute = listing.capabilities.dirSizeApiRoute ?: return
        val dirEntries = listing.entries.filter { it.isDirectory }.take(40)
        if (dirEntries.isEmpty()) return

        dirSizeJob = viewModelScope.launch {
            val semaphore = Semaphore(4)
            dirEntries.forEach { entry ->
                launch {
                    semaphore.withPermit {
                        val pathname = entry.href.toHttpUrlOrNull()?.encodedPath ?: entry.relativePath
                        val size = client.fetchDirSize(endpoint, apiRoute, pathname)
                        if (!size.isNullOrBlank()) {
                            _browserState.update { cur ->
                                cur.copy(dirSizes = cur.dirSizes + (entry.href to size))
                            }
                        }
                    }
                }
            }
        }
    }

    fun createDirectory(name: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val endpoint = _activeEndpoint.value ?: return
        val mkdirAction = _browserState.value.listing?.capabilities?.mkdirAction
        if (mkdirAction.isNullOrBlank()) {
            emitMessage("Directory creation is disabled on this server.")
            return
        }
        viewModelScope.launch {
            try {
                client.createDirectory(endpoint, mkdirAction, cleanName)
                emitMessage("Created folder \"$cleanName\"")
                refreshCurrentDirectory()
            } catch (e: Exception) {
                emitMessage(e.message ?: "Failed to create folder")
            }
        }
    }

    fun deleteEntry(entry: MiniserveEntry) {
        val endpoint = _activeEndpoint.value ?: return
        val rmAction = entry.rmAction
        if (rmAction.isNullOrBlank()) {
            emitMessage("Delete is not enabled for this item.")
            return
        }
        viewModelScope.launch {
            try {
                client.deleteItem(endpoint, rmAction)
                emitMessage("Deleted \"${entry.displayName}\"")
                refreshCurrentDirectory()
            } catch (e: Exception) {
                emitMessage(e.message ?: "Failed to delete item")
            }
        }
    }

    // --- Viewer Operations ---

    fun openViewer(
        fileUrl: String,
        fileName: String,
        relativePath: String,
        sizeDisplay: String? = null,
        modifiedDate: String? = null,
        rmAction: String? = null,
        uploadAction: String? = null
    ) {
        val endpoint = _activeEndpoint.value ?: return
        val kind = FileTypeUtils.classifyFile(fileName)
        _viewerState.value = ViewerUiState(
            isLoading = kind != ViewerKind.IMAGE && kind != ViewerKind.MEDIA,
            fileUrl = fileUrl,
            fileName = fileName,
            relativePath = relativePath,
            viewerKind = kind,
            sizeDisplay = sizeDisplay,
            modifiedDate = modifiedDate,
            rmAction = rmAction,
            uploadAction = uploadAction
        )

        when (kind) {
            ViewerKind.MARKDOWN, ViewerKind.CODE -> {
                viewModelScope.launch {
                    try {
                        val raw = client.fetchRawText(endpoint, fileUrl)
                        var serverHtml: String? = null
                        if (kind == ViewerKind.MARKDOWN) {
                            val candidate = runCatching { client.fetchViewerHtml(endpoint, fileUrl) }.getOrNull()
                            if (candidate != null && MiniserveHtmlParser.isMiniserveViewerHtml(candidate)) {
                                serverHtml = candidate
                            }
                        }
                        _viewerState.update {
                            it.copy(
                                isLoading = false,
                                rawText = raw.text,
                                serverRenderedHtml = serverHtml,
                                contentType = raw.contentType,
                                sizeDisplay = sizeDisplay ?: FileTypeUtils.formatBytes(raw.sizeBytes)
                            )
                        }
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
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val cacheDir = File(appContext.cacheDir, "pdf_preview").apply { mkdirs() }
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

    // --- Editor Operations ---

    fun openEditor(
        fileUrl: String,
        fileName: String,
        uploadAction: String,
        rmAction: String?,
        isNewFile: Boolean
    ) {
        val endpoint = _activeEndpoint.value ?: return
        if (isNewFile) {
            _editorState.value = EditorUiState(
                isLoading = false,
                fileUrl = fileUrl,
                fileName = fileName,
                uploadAction = uploadAction,
                rmAction = rmAction,
                isNewFile = true,
                content = "",
                originalContent = ""
            )
            return
        }

        _editorState.value = EditorUiState(
            isLoading = true,
            fileUrl = fileUrl,
            fileName = fileName,
            uploadAction = uploadAction,
            rmAction = rmAction,
            isNewFile = false
        )

        viewModelScope.launch {
            try {
                val raw = client.fetchRawText(endpoint, fileUrl)
                _editorState.update {
                    it.copy(
                        isLoading = false,
                        content = raw.text,
                        originalContent = raw.text,
                        undoStack = emptyList(),
                        redoStack = emptyList()
                    )
                }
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
        _editorState.update { cur ->
            if (cur.content == newText) return@update cur
            val nextUndo = (cur.undoStack + cur.content).takeLast(40)
            cur.copy(
                content = newText,
                undoStack = nextUndo,
                redoStack = emptyList(),
                errorMessage = null,
                saveSucceeded = false
            )
        }
    }

    fun undoEditor() {
        _editorState.update { cur ->
            if (cur.undoStack.isEmpty()) return@update cur
            val previous = cur.undoStack.last()
            cur.copy(
                content = previous,
                undoStack = cur.undoStack.dropLast(1),
                redoStack = (cur.redoStack + cur.content).takeLast(40)
            )
        }
    }

    fun redoEditor() {
        _editorState.update { cur ->
            if (cur.redoStack.isEmpty()) return@update cur
            val next = cur.redoStack.last()
            cur.copy(
                content = next,
                undoStack = (cur.undoStack + cur.content).takeLast(40),
                redoStack = cur.redoStack.dropLast(1)
            )
        }
    }

    fun saveEditor(replaceExistingViaDelete: Boolean = false, overrideFileName: String? = null) {
        val endpoint = _activeEndpoint.value ?: return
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

        viewModelScope.launch {
            _editorState.update {
                it.copy(isSaving = true, errorMessage = null, conflictMessage = null, saveSucceeded = false)
            }
            try {
                if (replaceExistingViaDelete && !state.rmAction.isNullOrBlank()) {
                    client.deleteItem(endpoint, state.rmAction)
                }
                client.uploadTextContent(
                    endpoint = endpoint,
                    uploadActionUrl = state.uploadAction,
                    fileName = targetName,
                    content = state.content
                )
                _editorState.update {
                    it.copy(
                        isSaving = false,
                        fileName = targetName,
                        originalContent = state.content,
                        isNewFile = false,
                        saveSucceeded = true,
                        conflictMessage = null
                    )
                }
                emitMessage("Saved \"$targetName\"")
                refreshCurrentDirectory()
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

    // --- Transfer Queue (Uploads & Downloads) ---

    fun enqueueFileDownload(entry: MiniserveEntry) {
        val endpoint = _activeEndpoint.value ?: return
        enqueueRawDownload(endpoint, entry.href, entry.displayName, FileTypeUtils.guessMimeType(entry.displayName))
    }

    fun enqueueRawDownload(
        endpoint: EndpointConnection? = _activeEndpoint.value,
        fileUrl: String,
        fileName: String,
        mimeType: String?
    ) {
        val active = endpoint ?: return
        val id = UUID.randomUUID().toString()
        val spec = RetrySpec.DownloadFile(active, fileUrl, fileName, mimeType)
        retrySpecs[id] = spec
        val item = TransferItem(
            id = id,
            fileName = fileName,
            direction = TransferDirection.DOWNLOAD,
            status = TransferStatus.QUEUED,
            remotePath = fileUrl,
            mimeType = mimeType
        )
        prependTransfer(item)
        emitMessage("Downloading $fileName…")
        launchDownloadJob(id, spec)
    }

    fun enqueueArchiveDownload(archiveType: ArchiveType) {
        val endpoint = _activeEndpoint.value ?: return
        val listing = _browserState.value.listing ?: return
        val baseName = listing.breadcrumbs.lastOrNull()?.name?.takeIf { it.isNotBlank() && it != "/" }
            ?: "miniserve-folder"
        val safeBase = baseName.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        val archiveName = "$safeBase.${archiveType.extension}"
        val id = UUID.randomUUID().toString()
        val spec = RetrySpec.DownloadArchive(endpoint, listing.currentUrl, archiveName, archiveType)
        retrySpecs[id] = spec
        val item = TransferItem(
            id = id,
            fileName = archiveName,
            direction = TransferDirection.DOWNLOAD,
            status = TransferStatus.QUEUED,
            remotePath = listing.currentUrl,
            mimeType = "application/octet-stream"
        )
        prependTransfer(item)
        emitMessage("Downloading archive $archiveName…")
        launchArchiveJob(id, spec)
    }

    fun enqueueUploads(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val endpoint = _activeEndpoint.value ?: return
        val uploadAction = _browserState.value.listing?.capabilities?.uploadAction
        if (uploadAction.isNullOrBlank()) {
            emitMessage("Uploads are disabled on this directory.")
            return
        }

        uris.forEach { uri ->
            val meta = DownloadSaver.queryUriMetadata(appContext, uri)
            val id = UUID.randomUUID().toString()
            val spec = RetrySpec.UploadUri(
                endpoint = endpoint,
                uploadActionUrl = uploadAction,
                uri = uri,
                fileName = meta.displayName,
                mimeType = meta.mimeType,
                sizeBytes = meta.sizeBytes
            )
            retrySpecs[id] = spec
            val item = TransferItem(
                id = id,
                fileName = meta.displayName,
                direction = TransferDirection.UPLOAD,
                totalBytes = meta.sizeBytes,
                status = TransferStatus.QUEUED,
                remotePath = uploadAction,
                mimeType = meta.mimeType
            )
            prependTransfer(item)
            launchUploadJob(id, spec)
        }
        emitMessage("Queued ${uris.size} file${if (uris.size == 1) "" else "s"} for upload")
    }

    private fun launchDownloadJob(id: String, spec: RetrySpec.DownloadFile) {
        val job = viewModelScope.launch(Dispatchers.IO) {
            updateTransfer(id) { it.copy(status = TransferStatus.ACTIVE, errorMessage = null) }
            val target = runCatching {
                DownloadSaver.prepareDownloadTarget(appContext, spec.fileName, spec.mimeType)
            }.getOrElse { err ->
                updateTransfer(id) {
                    it.copy(status = TransferStatus.FAILED, errorMessage = err.message ?: "Cannot create download file")
                }
                return@launch
            }

            try {
                val (bytes, respMime) = client.downloadToStream(
                    endpoint = spec.endpoint,
                    fileUrl = spec.fileUrl,
                    forceDownloadParam = true,
                    onCallCreated = { activeCalls[id] = it },
                    onProgress = { read, total ->
                        updateTransfer(id) {
                            it.copy(bytesTransferred = read, totalBytes = total)
                        }
                    },
                    outputProvider = target.openOutputStream
                )
                target.finalizeTarget()
                updateTransfer(id) {
                    it.copy(
                        status = TransferStatus.COMPLETED,
                        bytesTransferred = bytes,
                        totalBytes = if (it.totalBytes > 0) it.totalBytes else bytes,
                        savedUriString = target.uri?.toString(),
                        savedDisplayPath = target.displayPath,
                        mimeType = respMime ?: spec.mimeType
                    )
                }
                emitMessage("Saved ${spec.fileName} to ${target.displayPath}")
            } catch (ce: CancellationException) {
                target.abortTarget()
                updateTransfer(id) { it.copy(status = TransferStatus.CANCELLED) }
            } catch (e: Exception) {
                target.abortTarget()
                val currentStatus = _transfers.value.firstOrNull { it.id == id }?.status
                if (currentStatus != TransferStatus.CANCELLED) {
                    updateTransfer(id) {
                        it.copy(status = TransferStatus.FAILED, errorMessage = e.message ?: "Download failed")
                    }
                }
            } finally {
                activeCalls.remove(id)
                activeJobs.remove(id)
            }
        }
        activeJobs[id] = job
    }

    private fun launchArchiveJob(id: String, spec: RetrySpec.DownloadArchive) {
        val job = viewModelScope.launch(Dispatchers.IO) {
            updateTransfer(id) { it.copy(status = TransferStatus.ACTIVE, errorMessage = null) }
            val target = runCatching {
                DownloadSaver.prepareDownloadTarget(appContext, spec.archiveName, "application/octet-stream")
            }.getOrElse { err ->
                updateTransfer(id) {
                    it.copy(status = TransferStatus.FAILED, errorMessage = err.message ?: "Cannot create archive file")
                }
                return@launch
            }

            try {
                val (bytes, respMime) = client.downloadToStream(
                    endpoint = spec.endpoint,
                    fileUrl = spec.dirUrl,
                    archiveType = spec.archiveType,
                    forceDownloadParam = false,
                    onCallCreated = { activeCalls[id] = it },
                    onProgress = { read, total ->
                        updateTransfer(id) { it.copy(bytesTransferred = read, totalBytes = total) }
                    },
                    outputProvider = target.openOutputStream
                )
                target.finalizeTarget()
                updateTransfer(id) {
                    it.copy(
                        status = TransferStatus.COMPLETED,
                        bytesTransferred = bytes,
                        totalBytes = if (it.totalBytes > 0) it.totalBytes else bytes,
                        savedUriString = target.uri?.toString(),
                        savedDisplayPath = target.displayPath,
                        mimeType = respMime ?: "application/octet-stream"
                    )
                }
                emitMessage("Saved ${spec.archiveName} to ${target.displayPath}")
            } catch (ce: CancellationException) {
                target.abortTarget()
                updateTransfer(id) { it.copy(status = TransferStatus.CANCELLED) }
            } catch (e: Exception) {
                target.abortTarget()
                val currentStatus = _transfers.value.firstOrNull { it.id == id }?.status
                if (currentStatus != TransferStatus.CANCELLED) {
                    updateTransfer(id) {
                        it.copy(status = TransferStatus.FAILED, errorMessage = e.message ?: "Archive download failed")
                    }
                }
            } finally {
                activeCalls.remove(id)
                activeJobs.remove(id)
            }
        }
        activeJobs[id] = job
    }

    private fun launchUploadJob(id: String, spec: RetrySpec.UploadUri) {
        val job = viewModelScope.launch(Dispatchers.IO) {
            updateTransfer(id) { it.copy(status = TransferStatus.ACTIVE, errorMessage = null) }
            try {
                val sha256 = appContext.contentResolver.openInputStream(spec.uri)?.use { stream ->
                    MiniserveClient.sha256Hex(stream)
                }
                updateTransfer(id) { it.copy(sha256Hex = sha256) }

                client.uploadFile(
                    endpoint = spec.endpoint,
                    uploadActionUrl = spec.uploadActionUrl,
                    fileName = spec.fileName,
                    mimeType = spec.mimeType,
                    contentLength = spec.sizeBytes,
                    sha256Hex = sha256,
                    inputStreamProvider = {
                        appContext.contentResolver.openInputStream(spec.uri)
                            ?: error("Cannot read selected file")
                    },
                    onCallCreated = { activeCalls[id] = it },
                    onProgress = { sent, total ->
                        updateTransfer(id) { it.copy(bytesTransferred = sent, totalBytes = total) }
                    }
                )
                updateTransfer(id) {
                    it.copy(
                        status = TransferStatus.COMPLETED,
                        bytesTransferred = if (spec.sizeBytes > 0) spec.sizeBytes else it.bytesTransferred
                    )
                }
                emitMessage("Uploaded ${spec.fileName}")
                refreshCurrentDirectory()
            } catch (ce: CancellationException) {
                updateTransfer(id) { it.copy(status = TransferStatus.CANCELLED) }
            } catch (e: Exception) {
                val currentStatus = _transfers.value.firstOrNull { it.id == id }?.status
                if (currentStatus != TransferStatus.CANCELLED) {
                    updateTransfer(id) {
                        it.copy(status = TransferStatus.FAILED, errorMessage = e.message ?: "Upload failed")
                    }
                }
            } finally {
                activeCalls.remove(id)
                activeJobs.remove(id)
            }
        }
        activeJobs[id] = job
    }

    fun cancelTransfer(id: String) {
        updateTransfer(id) { it.copy(status = TransferStatus.CANCELLED) }
        activeCalls[id]?.cancel()
        activeJobs[id]?.cancel()
    }

    fun retryTransfer(id: String) {
        val spec = retrySpecs[id] ?: return
        when (spec) {
            is RetrySpec.DownloadFile -> launchDownloadJob(id, spec)
            is RetrySpec.DownloadArchive -> launchArchiveJob(id, spec)
            is RetrySpec.UploadUri -> launchUploadJob(id, spec)
        }
    }

    fun clearFinishedTransfers() {
        _transfers.update { list ->
            list.filter { it.status == TransferStatus.ACTIVE || it.status == TransferStatus.QUEUED }
        }
    }

    private fun prependTransfer(item: TransferItem) {
        _transfers.update { listOf(item) + it }
    }

    private fun updateTransfer(id: String, transform: (TransferItem) -> TransferItem) {
        _transfers.update { list ->
            list.map { if (it.id == id) transform(it) else it }
        }
    }

    // --- Settings ---

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDefaultSort(method: SortMethod, order: SortOrder) {
        viewModelScope.launch { settingsRepository.setDefaultSort(method, order) }
    }

    fun setDirsFirst(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDirsFirst(enabled) }
    }

    fun setWordWrap(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWordWrap(enabled) }
    }

    fun setLineNumbers(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLineNumbers(enabled) }
    }

    private fun emitMessage(msg: String) {
        _snackbarEvents.tryEmit(msg)
    }
}
