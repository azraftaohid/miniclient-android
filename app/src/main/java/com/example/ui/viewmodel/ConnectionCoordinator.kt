package com.example.ui.viewmodel

import com.example.data.local.ServerProfile
import com.example.data.local.ServerRepository
import com.example.data.local.SettingsRepository
import com.example.data.local.UserSettings
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.network.MiniserveClient
import com.example.data.network.MiniserveException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class ConnectUiState(
    val urlInput: String = "",
    val labelInput: String = "",
    val usernameInput: String = "",
    val passwordInput: String = "",
    val allowInsecureTls: Boolean = false,
    val editingProfileId: Long = 0L,
    val isConnecting: Boolean = false,
    val errorMessage: String? = null
)

class ConnectionCoordinator(
    private val scope: CoroutineScope,
    private val serverRepository: ServerRepository,
    private val settingsRepository: SettingsRepository,
    private val client: MiniserveClient,
    private val onProfilesMutated: () -> Unit,
    private val onEndpointActivated: (EndpointConnection, DirectoryListing, UserSettings) -> Unit,
    private val onPartialEndpointActivated: (EndpointConnection) -> Unit,
    private val emitMessage: (String) -> Unit
) {
    private val _connectState = MutableStateFlow(ConnectUiState())
    val connectState: StateFlow<ConnectUiState> = _connectState.asStateFlow()

    private var connectJob: Job? = null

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
                errorMessage = null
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
        scope.launch {
            serverRepository.delete(id)
            onProfilesMutated()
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
        val label = form.labelInput.trim().ifBlank {
            parsed.host + if (parsed.port != 80 && parsed.port != 443) ":${parsed.port}" else ""
        }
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
        connectJob?.cancel()
        connectJob = scope.launch {
            _connectState.update { it.copy(isConnecting = true, errorMessage = null) }
            try {
                val settings = settingsRepository.settingsFlow.first()
                val normalizedBase = MiniserveClient.normalizeEndpointUrl(endpoint.baseUrl)
                val normalizedEndpoint = endpoint.copy(baseUrl = normalizedBase)

                val listing = client.fetchListing(
                    endpoint = normalizedEndpoint,
                    targetUrl = normalizedEndpoint.baseUrl,
                    sortMethod = settings.defaultSortMethod,
                    sortOrder = settings.defaultSortOrder
                )

                val canonicalBase = MiniserveClient.resolveCanonicalBaseUrl(normalizedBase, listing.currentUrl)
                val resolvedEndpoint = normalizedEndpoint.copy(baseUrl = canonicalBase)

                val savedId = if (saveProfile) {
                    if (endpoint.id != 0L) onProfilesMutated()
                    serverRepository.saveOrUpdate(
                        ServerProfile(
                            id = resolvedEndpoint.id,
                            name = resolvedEndpoint.name,
                            baseUrl = resolvedEndpoint.baseUrl,
                            username = resolvedEndpoint.username,
                            password = resolvedEndpoint.password,
                            allowInsecureTls = resolvedEndpoint.allowInsecureTls,
                            lastConnectedAt = System.currentTimeMillis(),
                            lastPath = listing.relativePath
                        )
                    )
                } else {
                    resolvedEndpoint.id
                }

                val active = resolvedEndpoint.copy(id = savedId)
                _connectState.update { it.copy(isConnecting = false, editingProfileId = 0L, errorMessage = null) }
                onEndpointActivated(active, listing, settings)
                onConnected(listing)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: MiniserveException.Unauthorized) {
                onPartialEndpointActivated(endpoint)
                _connectState.update {
                    it.copy(
                        isConnecting = false,
                        errorMessage = "Authentication required (401). Enter username and password."
                    )
                }
            } catch (e: Exception) {
                val healthy = runCatching { client.checkHealth(endpoint) }.getOrDefault(false)
                val diagnostic = if (healthy) {
                    "Server is reachable, but listing failed: ${e.message ?: "Unknown error"}"
                } else {
                    e.message ?: "Unable to connect to miniserve endpoint."
                }
                _connectState.update {
                    it.copy(
                        isConnecting = false,
                        errorMessage = diagnostic
                    )
                }
            }
        }
    }
}
