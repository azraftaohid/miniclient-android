package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import coil.ImageLoader
import com.example.data.AppContainer
import com.example.data.local.ServerProfile
import com.example.data.local.StartupBehavior
import com.example.data.local.ThemeMode
import com.example.data.local.UserSettings
import com.example.data.model.ArchiveType
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.model.MiniserveEntry
import com.example.data.model.SortMethod
import com.example.data.model.SortOrder
import com.example.data.model.TransferItem
import com.example.ui.navigation.BrowserRoute
import com.example.ui.navigation.ConnectRoute
import com.example.ui.navigation.EditorRoute
import com.example.ui.navigation.ViewerRoute
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(
    application: Application,
    private val container: AppContainer = AppContainer(application),
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : AndroidViewModel(application) {

    companion object {
        private const val KEY_ACTIVE_ENDPOINT_ID = "active_endpoint_id"
        private const val KEY_CURRENT_BROWSE_URL = "current_browse_url"

        fun Factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    ?: error("Application missing from CreationExtras")
                val savedState = extras.createSavedStateHandle()
                return MainViewModel(app, container, savedState) as T
            }
        }
    }

    private val serverRepository = container.serverRepository
    private val settingsRepository = container.settingsRepository

    val savedServers: StateFlow<List<ServerProfile>> = serverRepository.savedServers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userSettings: StateFlow<UserSettings> = settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserSettings())

    private val _activeEndpoint = MutableStateFlow<EndpointConnection?>(null)
    val activeEndpoint: StateFlow<EndpointConnection?> = _activeEndpoint.asStateFlow()

    private val _startupReady = MutableStateFlow(false)
    val startupReady: StateFlow<Boolean> = _startupReady.asStateFlow()

    private val _initialStartRoute = MutableStateFlow<Any>(ConnectRoute)
    val initialStartRoute: StateFlow<Any> = _initialStartRoute.asStateFlow()

    private val _imageLoader = MutableStateFlow(container.imageLoader)
    val imageLoader: StateFlow<ImageLoader> = _imageLoader.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val browserCoordinator = BrowserCoordinator(
        scope = viewModelScope,
        client = container.miniserveClient,
        serverRepository = serverRepository,
        settingsRepository = settingsRepository,
        activeEndpointProvider = { _activeEndpoint.value },
        onUpdateActiveEndpoint = { updateActiveEndpoint(it) },
        onBrowseUrlChanged = { url -> savedStateHandle[KEY_CURRENT_BROWSE_URL] = url },
        emitMessage = { emitMessage(it) }
    )

    private val connectionCoordinator = ConnectionCoordinator(
        scope = viewModelScope,
        serverRepository = serverRepository,
        settingsRepository = settingsRepository,
        client = container.miniserveClient,
        onProfilesMutated = { container.onProfilesMutated() },
        onEndpointActivated = { active, listing, settings ->
            updateActiveEndpoint(active)
            browserCoordinator.onEndpointConnected(active, listing, settings)
        },
        onPartialEndpointActivated = { partial -> updateActiveEndpoint(partial) },
        emitMessage = { emitMessage(it) }
    )

    private val documentSessionCoordinator = DocumentSessionCoordinator(
        scope = viewModelScope,
        appContext = container.appContext,
        client = container.miniserveClient,
        activeEndpointProvider = { _activeEndpoint.value },
        currentListingProvider = { browserCoordinator.browserState.value.listing },
        onDirectoryMutated = { actionUrl, onRefreshed ->
            browserCoordinator.onDirectoryMutated(actionUrl, onRefreshed)
        },
        emitMessage = { emitMessage(it) }
    )

    private val transferQueueCoordinator = TransferQueueCoordinator(
        scope = viewModelScope,
        appContext = container.appContext,
        client = container.miniserveClient,
        activeEndpointProvider = { _activeEndpoint.value },
        currentListingProvider = { browserCoordinator.browserState.value.listing },
        onDirectoryMutated = { actionUrl -> browserCoordinator.onDirectoryMutated(actionUrl) },
        emitMessage = { emitMessage(it) }
    )

    val connectState: StateFlow<ConnectUiState> = connectionCoordinator.connectState
    val browserState: StateFlow<BrowserUiState> = browserCoordinator.browserState
    val viewerState: StateFlow<ViewerUiState> = documentSessionCoordinator.viewerState
    val editorState: StateFlow<EditorUiState> = documentSessionCoordinator.editorState
    val transfers: StateFlow<List<TransferItem>> = transferQueueCoordinator.transfers

    init {
        viewModelScope.launch {
            // 1. Await actual persisted settings and apply sort/dirsFirst before any directory fetch
            val firstRealSettings = settingsRepository.settingsFlow.first()
            browserCoordinator.applyInitialSettings(firstRealSettings)

            // 2. Check process-death state first; otherwise resolve cold-start endpoint behavior
            val restoredId = savedStateHandle.get<Long>(KEY_ACTIVE_ENDPOINT_ID) ?: 0L
            if (restoredId != 0L) {
                val restoredProfile = serverRepository.findById(restoredId)
                if (restoredProfile != null) {
                    val endpoint = restoredProfile.toEndpointConnection()
                    updateActiveEndpoint(endpoint)
                    _initialStartRoute.value = BrowserRoute
                    val restoredUrl = savedStateHandle.get<String>(KEY_CURRENT_BROWSE_URL) ?: endpoint.baseUrl
                    browserCoordinator.loadDirectory(
                        endpoint = endpoint,
                        url = restoredUrl,
                        scrollPolicy = ScrollPolicy.RESET_TO_TOP
                    )
                }
            } else {
                val startupProfile: ServerProfile? = when (firstRealSettings.startupBehavior) {
                    StartupBehavior.LAST_OPENED -> {
                        serverRepository.savedServers.first().firstOrNull()
                    }
                    StartupBehavior.SPECIFIC_ENDPOINT -> {
                        val pinnedId = firstRealSettings.startupEndpointId
                        val found = if (pinnedId != 0L) serverRepository.findById(pinnedId) else null
                        if (found == null && pinnedId != 0L) {
                            settingsRepository.setStartupEndpointId(0L)
                        }
                        found
                    }
                    StartupBehavior.CONNECT_TAB -> null
                }

                if (startupProfile != null) {
                    val endpoint = startupProfile.toEndpointConnection()
                    updateActiveEndpoint(endpoint)
                    _initialStartRoute.value = BrowserRoute
                    browserCoordinator.loadDirectory(
                        endpoint = endpoint,
                        url = endpoint.baseUrl,
                        scrollPolicy = ScrollPolicy.RESET_TO_TOP
                    )
                } else {
                    _initialStartRoute.value = ConnectRoute
                }
            }

            _startupReady.value = true

            settingsRepository.settingsFlow.collect { settings ->
                browserCoordinator.syncDirsFirst(settings.dirsFirst)
            }
        }
    }

    private fun updateActiveEndpoint(endpoint: EndpointConnection) {
        _activeEndpoint.value = endpoint
        container.updateActiveEndpoint(endpoint)
        if (endpoint.id != 0L) {
            savedStateHandle[KEY_ACTIVE_ENDPOINT_ID] = endpoint.id
        }
    }

    private suspend fun restoreEndpointIfNeeded(routeEndpointId: Long): EndpointConnection? {
        _activeEndpoint.value?.let { return it }
        val candidateId = if (routeEndpointId != 0L) {
            routeEndpointId
        } else {
            savedStateHandle.get<Long>(KEY_ACTIVE_ENDPOINT_ID) ?: 0L
        }
        if (candidateId == 0L) return null
        return serverRepository.findById(candidateId)?.toEndpointConnection()?.also { restored ->
            updateActiveEndpoint(restored)
        }
    }

    fun ensureBrowserRestored() {
        if (_activeEndpoint.value != null && (browserState.value.listing != null || browserState.value.isLoading)) {
            return
        }
        viewModelScope.launch {
            val endpoint = restoreEndpointIfNeeded(0L) ?: return@launch
            if (browserState.value.listing == null && !browserState.value.isLoading) {
                val targetUrl = savedStateHandle.get<String>(KEY_CURRENT_BROWSE_URL) ?: endpoint.baseUrl
                browserCoordinator.loadDirectory(
                    endpoint = endpoint,
                    url = targetUrl,
                    scrollPolicy = ScrollPolicy.RESET_TO_TOP
                )
            }
        }
    }

    fun ensureViewerLoaded(route: ViewerRoute) {
        viewModelScope.launch {
            val endpoint = restoreEndpointIfNeeded(route.endpointId) ?: return@launch
            documentSessionCoordinator.openViewer(
                fileUrl = route.fileUrl,
                fileName = route.fileName,
                relativePath = route.relativePath,
                sizeDisplay = route.sizeDisplay,
                modifiedDate = route.modifiedDate,
                rmAction = route.rmAction,
                uploadAction = route.uploadAction,
                forceReload = false
            )
            if (browserState.value.listing == null && !browserState.value.isLoading) {
                val browseUrl = savedStateHandle.get<String>(KEY_CURRENT_BROWSE_URL) ?: endpoint.baseUrl
                browserCoordinator.loadDirectory(endpoint, browseUrl)
            }
        }
    }

    fun ensureEditorLoaded(route: EditorRoute) {
        viewModelScope.launch {
            restoreEndpointIfNeeded(route.endpointId) ?: return@launch
            documentSessionCoordinator.openEditor(
                fileUrl = route.fileUrl,
                fileName = route.fileName,
                uploadAction = route.uploadAction,
                rmAction = route.rmAction,
                isNewFile = route.isNewFile,
                forceReload = false
            )
        }
    }

    // --- Connect Form Delegation ---

    fun updateConnectForm(
        url: String? = null,
        label: String? = null,
        username: String? = null,
        password: String? = null,
        allowInsecureTls: Boolean? = null
    ) = connectionCoordinator.updateConnectForm(url, label, username, password, allowInsecureTls)

    fun editSavedProfile(profile: ServerProfile) = connectionCoordinator.editSavedProfile(profile)

    fun clearConnectForm() = connectionCoordinator.clearConnectForm()

    fun deleteSavedProfile(id: Long) {
        viewModelScope.launch {
            if (userSettings.value.startupEndpointId == id) {
                settingsRepository.setStartupEndpointId(0L)
            }
        }
        connectionCoordinator.deleteSavedProfile(id)
    }

    fun connectFromForm(onConnected: (DirectoryListing) -> Unit) =
        connectionCoordinator.connectFromForm(onConnected)

    fun connectSavedProfile(profile: ServerProfile, onConnected: (DirectoryListing) -> Unit) =
        connectionCoordinator.connectSavedProfile(profile, onConnected)

    fun connectToEndpoint(
        endpoint: EndpointConnection,
        saveProfile: Boolean = true,
        onConnected: (DirectoryListing) -> Unit
    ) = connectionCoordinator.connectToEndpoint(endpoint, saveProfile, onConnected)

    // --- Browser Delegation ---

    fun saveBrowserScrollPosition(url: String?, index: Int, offset: Int) =
        browserCoordinator.saveScrollPosition(url, index, offset)

    fun navigateToDirectory(url: String) = browserCoordinator.navigateToDirectory(url)

    fun navigateToRootDirectory() = browserCoordinator.navigateToRootDirectory()

    fun refreshCurrentDirectory() = browserCoordinator.refreshCurrentDirectory(isPullRefresh = true)

    fun navigateUpDirectory(): Boolean = browserCoordinator.navigateUpDirectory()

    fun updateSearchQuery(query: String) = browserCoordinator.updateSearchQuery(query)

    fun submitSearch() = browserCoordinator.submitSearch()

    fun clearSearch() = browserCoordinator.clearSearch()

    fun setSort(method: SortMethod, order: SortOrder) = browserCoordinator.setSort(method, order)

    fun toggleDirsFirst() = browserCoordinator.toggleDirsFirst()

    fun submitBasicAuthRetry(username: String, password: String) =
        browserCoordinator.submitBasicAuthRetry(username, password)

    fun dismissAuthPrompt() = browserCoordinator.dismissAuthPrompt()

    fun createDirectory(name: String) = browserCoordinator.createDirectory(name)

    fun deleteEntry(entry: MiniserveEntry) = browserCoordinator.deleteEntry(entry)

    // --- Viewer & Editor Delegation ---

    fun openViewer(
        fileUrl: String,
        fileName: String,
        relativePath: String,
        sizeDisplay: String? = null,
        modifiedDate: String? = null,
        rmAction: String? = null,
        uploadAction: String? = null
    ) = documentSessionCoordinator.openViewer(
        fileUrl = fileUrl,
        fileName = fileName,
        relativePath = relativePath,
        sizeDisplay = sizeDisplay,
        modifiedDate = modifiedDate,
        rmAction = rmAction,
        uploadAction = uploadAction,
        forceReload = true
    )

    fun openEditor(
        fileUrl: String,
        fileName: String,
        uploadAction: String,
        rmAction: String?,
        isNewFile: Boolean
    ) = documentSessionCoordinator.openEditor(
        fileUrl = fileUrl,
        fileName = fileName,
        uploadAction = uploadAction,
        rmAction = rmAction,
        isNewFile = isNewFile,
        forceReload = true
    )

    fun updateEditorFileName(name: String) = documentSessionCoordinator.updateEditorFileName(name)

    fun updateEditorContent(newText: String) = documentSessionCoordinator.updateEditorContent(newText)

    fun insertSymbolInEditor(symbol: String) = documentSessionCoordinator.insertSymbolAtCursor(symbol)

    fun replaceNextInEditor(find: String, replace: String): Boolean =
        documentSessionCoordinator.replaceNextInEditor(find, replace)

    fun replaceAllInEditor(find: String, replace: String): Int =
        documentSessionCoordinator.replaceAllInEditor(find, replace)

    fun undoEditor() = documentSessionCoordinator.undoEditor()

    fun redoEditor() = documentSessionCoordinator.redoEditor()

    fun saveEditor(replaceExistingViaDelete: Boolean = false, overrideFileName: String? = null) =
        documentSessionCoordinator.saveEditor(replaceExistingViaDelete, overrideFileName)

    fun dismissEditorConflict() = documentSessionCoordinator.dismissEditorConflict()

    // --- Transfer Queue Delegation ---

    fun enqueueFileDownload(entry: MiniserveEntry) = transferQueueCoordinator.enqueueFileDownload(entry)

    fun enqueueRawDownload(
        endpoint: EndpointConnection? = _activeEndpoint.value,
        fileUrl: String,
        fileName: String,
        mimeType: String?
    ) = transferQueueCoordinator.enqueueRawDownload(endpoint, fileUrl, fileName, mimeType)

    fun enqueueArchiveDownload(archiveType: ArchiveType) =
        transferQueueCoordinator.enqueueArchiveDownload(archiveType)

    fun enqueueUploads(uris: List<Uri>) = transferQueueCoordinator.enqueueUploads(uris)

    fun cancelTransfer(id: String) = transferQueueCoordinator.cancelTransfer(id)

    fun cancelAllTransfers() = transferQueueCoordinator.cancelAllTransfers()

    fun retryTransfer(id: String) = transferQueueCoordinator.retryTransfer(id)

    fun clearFinishedTransfers() = transferQueueCoordinator.clearFinishedTransfers()

    // --- Settings ---

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setStartupBehavior(behavior: StartupBehavior) {
        viewModelScope.launch {
            val fallbackId = if (behavior == StartupBehavior.SPECIFIC_ENDPOINT) {
                savedServers.value.firstOrNull()?.id
            } else {
                null
            }
            settingsRepository.setStartupBehavior(behavior, fallbackId)
        }
    }

    fun setStartupEndpointId(endpointId: Long) {
        viewModelScope.launch { settingsRepository.setStartupEndpointId(endpointId) }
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
