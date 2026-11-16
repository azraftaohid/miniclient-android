package com.example.ui.viewmodel

import com.example.data.local.ServerProfile
import com.example.data.local.ServerRepository
import com.example.data.local.SettingsRepository
import com.example.data.local.UserSettings
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.model.MiniserveEntry
import com.example.data.model.SortMethod
import com.example.data.model.SortOrder
import com.example.data.network.MiniserveClient
import com.example.data.network.MiniserveException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ScrollPolicy {
    RESET_TO_TOP,
    RESTORE_SAVED,
    PRESERVE_CURRENT
}

data class ScrollCommand(
    val id: Long,
    val targetUrl: String,
    val index: Int,
    val offset: Int
)

data class BrowserUiState(
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val listing: DirectoryListing? = null,
    val sortMethod: SortMethod = SortMethod.NAME,
    val sortOrder: SortOrder = SortOrder.ASC,
    val dirsFirst: Boolean = true,
    val searchQuery: String = "",
    val serverSearchActive: Boolean = false,
    val dirSizes: Map<String, String> = emptyMap(),
    val errorMessage: String? = null,
    val authRequired: Boolean = false,
    val pendingUrl: String? = null,
    val scrollCommand: ScrollCommand? = null
)

class BrowserCoordinator(
    private val scope: CoroutineScope,
    private val client: MiniserveClient,
    private val serverRepository: ServerRepository,
    private val settingsRepository: SettingsRepository,
    private val activeEndpointProvider: () -> EndpointConnection?,
    private val onUpdateActiveEndpoint: (EndpointConnection) -> Unit,
    private val onBrowseUrlChanged: (String) -> Unit,
    private val emitMessage: (String) -> Unit
) {
    private val _browserState = MutableStateFlow(BrowserUiState())
    val browserState: StateFlow<BrowserUiState> = _browserState.asStateFlow()

    private val scrollCache = mutableMapOf<String, Pair<Int, Int>>()
    private var nextScrollCommandId = 1L

    private var directoryLoadJob: Job? = null
    private var dirSizeJob: Job? = null

    fun saveScrollPosition(url: String?, index: Int, offset: Int) {
        if (url.isNullOrBlank()) return
        scrollCache[url.trimEnd('/')] = index.coerceAtLeast(0) to offset.coerceAtLeast(0)
    }

    fun applyInitialSettings(settings: UserSettings) {
        _browserState.update {
            it.copy(
                sortMethod = settings.defaultSortMethod,
                sortOrder = settings.defaultSortOrder,
                dirsFirst = settings.dirsFirst
            )
        }
    }

    fun syncDirsFirst(dirsFirst: Boolean) {
        _browserState.update { it.copy(dirsFirst = dirsFirst) }
    }

    fun onEndpointConnected(
        endpoint: EndpointConnection,
        listing: DirectoryListing,
        settings: UserSettings
    ) {
        directoryLoadJob?.cancel()
        val normalizedKey = listing.currentUrl.trimEnd('/')
        scrollCache[normalizedKey] = 0 to 0
        val cmd = ScrollCommand(
            id = nextScrollCommandId++,
            targetUrl = listing.currentUrl,
            index = 0,
            offset = 0
        )
        _browserState.update {
            it.copy(
                isLoading = false,
                isRefreshing = false,
                listing = listing,
                sortMethod = settings.defaultSortMethod,
                sortOrder = settings.defaultSortOrder,
                dirsFirst = settings.dirsFirst,
                searchQuery = "",
                serverSearchActive = false,
                dirSizes = emptyMap(),
                errorMessage = null,
                authRequired = false,
                pendingUrl = null,
                scrollCommand = cmd
            )
        }
        onBrowseUrlChanged(listing.currentUrl)
        resolveDirSizes(endpoint, listing)
    }

    fun navigateToDirectory(url: String) {
        val endpoint = activeEndpointProvider() ?: return
        _browserState.update { it.copy(searchQuery = "", serverSearchActive = false) }
        loadDirectory(
            endpoint = endpoint,
            url = url,
            isPullRefresh = false,
            useServerSearch = false,
            scrollPolicy = ScrollPolicy.RESET_TO_TOP
        )
    }

    fun navigateToRootDirectory() {
        val endpoint = activeEndpointProvider() ?: return
        val state = _browserState.value
        val currentListing = state.listing
        val cleanAtRoot = currentListing != null &&
            currentListing.isRoot &&
            currentListing.currentUrl.trimEnd('/') == endpoint.baseUrl.trimEnd('/') &&
            !state.serverSearchActive &&
            state.errorMessage == null &&
            !state.authRequired &&
            !state.isLoading

        if (cleanAtRoot && currentListing != null) {
            scrollCache[currentListing.currentUrl.trimEnd('/')] = 0 to 0
            val cmd = ScrollCommand(
                id = nextScrollCommandId++,
                targetUrl = currentListing.currentUrl,
                index = 0,
                offset = 0
            )
            _browserState.update {
                it.copy(
                    searchQuery = "",
                    scrollCommand = cmd
                )
            }
        } else {
            _browserState.update {
                it.copy(
                    searchQuery = "",
                    serverSearchActive = false,
                    errorMessage = null,
                    authRequired = false
                )
            }
            loadDirectory(
                endpoint = endpoint,
                url = endpoint.baseUrl,
                isPullRefresh = false,
                useServerSearch = false,
                scrollPolicy = ScrollPolicy.RESET_TO_TOP
            )
        }
    }

    fun refreshCurrentDirectory(isPullRefresh: Boolean = true, onRefreshed: ((DirectoryListing) -> Unit)? = null) {
        val endpoint = activeEndpointProvider() ?: return
        val state = _browserState.value
        val currentUrl = state.listing?.currentUrl ?: endpoint.baseUrl
        loadDirectory(
            endpoint = endpoint,
            url = currentUrl,
            isPullRefresh = isPullRefresh && state.listing != null,
            useServerSearch = state.serverSearchActive,
            scrollPolicy = ScrollPolicy.PRESERVE_CURRENT,
            onLoaded = onRefreshed
        )
    }

    fun onDirectoryMutated(actionOrTargetUrl: String, onRefreshed: ((DirectoryListing) -> Unit)? = null) {
        val endpoint = activeEndpointProvider() ?: return
        val currentListing = _browserState.value.listing ?: return
        if (matchesCurrentDirectory(currentListing, actionOrTargetUrl)) {
            refreshCurrentDirectory(isPullRefresh = false, onRefreshed = onRefreshed)
        }
    }

    private fun matchesCurrentDirectory(listing: DirectoryListing, actionUrl: String): Boolean {
        val parsedAction = actionUrl.toHttpUrlOrNull() ?: return true
        val queryPath = parsedAction.queryParameter("path")
        if (!queryPath.isNullOrBlank()) {
            val normalizedQuery = queryPath.trimEnd('/').ifEmpty { "/" }
            val normalizedCurrent = listing.relativePath.trimEnd('/').ifEmpty { "/" }
            return normalizedQuery == normalizedCurrent
        }
        return true
    }

    fun navigateUpDirectory(): Boolean {
        val endpoint = activeEndpointProvider() ?: return false
        val listing = _browserState.value.listing ?: return false
        if (listing.isRoot || listing.breadcrumbs.size <= 1) return false
        val parentCrumb = listing.breadcrumbs.dropLast(1).lastOrNull()
        val parentUrl = parentCrumb?.href ?: return false
        _browserState.update { it.copy(searchQuery = "", serverSearchActive = false) }
        loadDirectory(
            endpoint = endpoint,
            url = parentUrl,
            isPullRefresh = false,
            useServerSearch = false,
            scrollPolicy = ScrollPolicy.RESTORE_SAVED
        )
        return true
    }

    fun updateSearchQuery(query: String) {
        _browserState.update { it.copy(searchQuery = query) }
    }

    fun submitSearch() {
        val endpoint = activeEndpointProvider() ?: return
        val state = _browserState.value
        val currentUrl = state.listing?.currentUrl ?: endpoint.baseUrl
        val hasQuery = state.searchQuery.isNotBlank()
        _browserState.update { it.copy(serverSearchActive = hasQuery) }
        loadDirectory(endpoint, currentUrl, isPullRefresh = false, useServerSearch = hasQuery)
    }

    fun clearSearch() {
        val wasServerSearch = _browserState.value.serverSearchActive
        _browserState.update { it.copy(searchQuery = "", serverSearchActive = false) }
        if (wasServerSearch) {
            val endpoint = activeEndpointProvider() ?: return
            val currentUrl = _browserState.value.listing?.currentUrl ?: endpoint.baseUrl
            loadDirectory(endpoint, currentUrl, isPullRefresh = false, useServerSearch = false)
        }
    }

    fun setSort(method: SortMethod, order: SortOrder) {
        _browserState.update { it.copy(sortMethod = method, sortOrder = order) }
        val endpoint = activeEndpointProvider() ?: return
        val state = _browserState.value
        val currentUrl = state.listing?.currentUrl ?: endpoint.baseUrl
        loadDirectory(endpoint, currentUrl, isPullRefresh = false, useServerSearch = state.serverSearchActive)
    }

    fun toggleDirsFirst() {
        val next = !_browserState.value.dirsFirst
        _browserState.update { it.copy(dirsFirst = next) }
        scope.launch { settingsRepository.setDirsFirst(next) }
    }

    fun submitBasicAuthRetry(username: String, password: String) {
        val current = activeEndpointProvider() ?: return
        val updated = current.copy(username = username.trim(), password = password)
        onUpdateActiveEndpoint(updated)
        scope.launch {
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
        loadDirectory(updated, target, isPullRefresh = false, useServerSearch = _browserState.value.serverSearchActive)
    }

    fun dismissAuthPrompt() {
        _browserState.update { it.copy(authRequired = false) }
    }

    fun loadDirectory(
        endpoint: EndpointConnection,
        url: String,
        isPullRefresh: Boolean = false,
        useServerSearch: Boolean = false,
        scrollPolicy: ScrollPolicy = ScrollPolicy.PRESERVE_CURRENT,
        onLoaded: ((DirectoryListing) -> Unit)? = null
    ) {
        directoryLoadJob?.cancel()
        dirSizeJob?.cancel()
        directoryLoadJob = scope.launch {
            val state = _browserState.value
            _browserState.update {
                it.copy(
                    isLoading = !isPullRefresh,
                    isRefreshing = isPullRefresh,
                    errorMessage = null,
                    authRequired = false
                )
            }
            try {
                val listing = client.fetchListing(
                    endpoint = endpoint,
                    targetUrl = url,
                    sortMethod = state.sortMethod,
                    sortOrder = state.sortOrder,
                    searchQuery = if (useServerSearch) state.searchQuery else null
                )
                val normalizedKey = listing.currentUrl.trimEnd('/')
                val nextScrollCmd = when (scrollPolicy) {
                    ScrollPolicy.RESET_TO_TOP -> {
                        scrollCache[normalizedKey] = 0 to 0
                        ScrollCommand(
                            id = nextScrollCommandId++,
                            targetUrl = listing.currentUrl,
                            index = 0,
                            offset = 0
                        )
                    }
                    ScrollPolicy.RESTORE_SAVED -> {
                        val (savedIndex, savedOffset) = scrollCache[normalizedKey] ?: (0 to 0)
                        ScrollCommand(
                            id = nextScrollCommandId++,
                            targetUrl = listing.currentUrl,
                            index = savedIndex,
                            offset = savedOffset
                        )
                    }
                    ScrollPolicy.PRESERVE_CURRENT -> null
                }
                _browserState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        listing = listing,
                        dirSizes = emptyMap(),
                        errorMessage = null,
                        authRequired = false,
                        pendingUrl = null,
                        scrollCommand = nextScrollCmd ?: it.scrollCommand
                    )
                }
                onBrowseUrlChanged(listing.currentUrl)
                if (endpoint.id != 0L) {
                    serverRepository.touchLastConnected(endpoint.id, listing.relativePath)
                }
                resolveDirSizes(endpoint, listing)
                onLoaded?.invoke(listing)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: MiniserveException.Unauthorized) {
                _browserState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        authRequired = true,
                        pendingUrl = url,
                        errorMessage = "Authentication required"
                    )
                }
            } catch (e: Exception) {
                _browserState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = e.message ?: "Failed to load directory"
                    )
                }
            } finally {
                _browserState.update {
                    it.copy(isLoading = false, isRefreshing = false)
                }
            }
        }
    }

    private fun resolveDirSizes(endpoint: EndpointConnection, listing: DirectoryListing) {
        dirSizeJob?.cancel()
        val apiRoute = listing.capabilities.dirSizeApiRoute ?: return
        val dirEntries = listing.entries.filter { it.isDirectory }.take(40)
        if (dirEntries.isEmpty()) return

        dirSizeJob = scope.launch {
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
        val endpoint = activeEndpointProvider() ?: return
        val mkdirAction = _browserState.value.listing?.capabilities?.mkdirAction
        if (mkdirAction.isNullOrBlank()) {
            emitMessage("Directory creation is disabled on this server.")
            return
        }
        scope.launch {
            try {
                client.createDirectory(endpoint, mkdirAction, cleanName)
                emitMessage("Created folder \"$cleanName\"")
                onDirectoryMutated(mkdirAction)
            } catch (e: Exception) {
                emitMessage(e.message ?: "Failed to create folder")
            }
        }
    }

    fun deleteEntry(entry: MiniserveEntry) {
        val endpoint = activeEndpointProvider() ?: return
        val rmAction = entry.rmAction
        if (rmAction.isNullOrBlank()) {
            emitMessage("Delete is not enabled for this item.")
            return
        }
        scope.launch {
            try {
                client.deleteItem(endpoint, rmAction)
                emitMessage("Deleted \"${entry.displayName}\"")
                onDirectoryMutated(rmAction)
            } catch (e: Exception) {
                emitMessage(e.message ?: "Failed to delete item")
            }
        }
    }
}
